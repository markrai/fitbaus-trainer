// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.database.sqlite.SQLiteDatabase
import com.fitbaus.workout.WorkoutMetric
import com.fitbaus.workout.FinishReason
import com.fitbaus.workout.FrozenWorkoutPlan
import com.fitbaus.workout.WorkoutSummary
import kotlin.math.abs

internal class HistoricalProgressionReader(private val db: SQLiteDatabase) {
    private data class Ride(val id: String, val owner: String?, val archive: String, val hash: String,
        val start: Long?, val end: Long?, val active: Long?, val paused: Long?, val reported: Double?,
        val activity: String?, val flags: Long)

    private fun rides(): List<Ride> = db.rawQuery(
        "SELECT w.session_id,w.source_athlete_id,w.archive_sha256,w.row_sha256,w.started_ms,w.ended_ms," +
            "w.active_ms,w.paused_ms,w.duration_minutes,w.activity,w.quality_flags FROM imported_workout w " +
            "JOIN imported_workout_ownership o ON o.session_id=w.session_id " +
            "JOIN athlete_identity a ON a.slot=1 AND a.athlete_id=o.native_athlete_id " +
            "ORDER BY w.started_ms,w.session_id", null).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                fun long(index: Int): Long? = if (cursor.isNull(index)) null else cursor.getLong(index)
                fun string(index: Int): String? = if (cursor.isNull(index)) null else cursor.getString(index)
                add(Ride(cursor.getString(0), string(1), cursor.getString(2), cursor.getString(3),
                    long(4), long(5), long(6), long(7), if (cursor.isNull(8)) null else cursor.getDouble(8),
                    string(9), cursor.getLong(10)))
            }
        }
    }

    private data class NativeRide(val summary: WorkoutSummary, val epoch: String?)

    private fun nativeRides(): List<NativeRide> = db.rawQuery(
        "SELECT s.session_id,s.athlete_id,s.started_ms,s.ended_ms,s.active_ms,s.paused_ms," +
            "s.unknown_gap,s.finish_reason,w.frozen_plan,w.early_cooldown_ms,w.same_bike_epoch " +
            "FROM workout_summary s JOIN workout_session w ON w.id=s.session_id " +
            "JOIN athlete_identity a ON a.slot=1 AND a.athlete_id=s.athlete_id " +
            "WHERE w.status='COMPLETED' ORDER BY s.started_ms,s.session_id", null).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val plan = if (cursor.isNull(8)) null else FrozenWorkoutPlan(cursor.getString(8))
                val early = if (cursor.isNull(9)) null else cursor.getLong(9)
                val summary = WorkoutSummary(cursor.getString(0), cursor.getString(1), cursor.getLong(2),
                    cursor.getLong(3), cursor.getLong(4), cursor.getLong(5), cursor.getInt(6) != 0,
                    FinishReason.valueOf(cursor.getString(7)), plan, early)
                add(NativeRide(summary, if (cursor.isNull(10)) null else cursor.getString(10)))
            }
        }
    }

    private fun nativeRecovery(summary: WorkoutSummary): HistoryRecovery {
        val duration = summary.activeMs / 1000
        val collector = RecoveryCollector(duration, HistoryRecoveryBoundary.native(summary),
            summary.frozenPlan == null && !summary.unknownGap,
            summary.pausedMs > 0 || summary.unknownGap ||
                abs(summary.endedWallMs - summary.startedWallMs - summary.activeMs - summary.pausedMs) > 5000)
        db.rawQuery("SELECT active_sec,metric,value FROM workout_sample WHERE session_id=? AND active_sec<? " +
            "AND EXISTS(SELECT 1 FROM workout_summary s JOIN athlete_identity a ON a.slot=1 AND a.athlete_id=s.athlete_id " +
            "WHERE s.session_id=workout_sample.session_id) ORDER BY active_sec,metric",
            arrayOf(summary.sessionId, duration.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                collector.observe(WorkoutMetric.valueOf(cursor.getString(1)), cursor.getLong(0), cursor.getDouble(2))
            }
        }
        return collector.result()
    }

    private fun samples(ride: Ride, store: HistoryStore, duration: Long,
        consume: (Long, Map<*, *>) -> Unit) {
        val column = requireNotNull(store.secondColumn)
        db.rawQuery("SELECT $column,original_row_json FROM ${store.table} WHERE session_id=? AND archive_sha256=? " +
            "AND quality_flags=0 AND $column<? ORDER BY $column",
            arrayOf(ride.id, ride.archive, duration.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val row = HistoryJson.parse(cursor.getBlob(1)).historyObject()
                val second = cursor.getLong(0)
                if (row["session_id"] == ride.id && row[column] == second) consume(second, row)
            }
        }
    }

    fun read(detailed: Boolean): HistoricalProgression {
        val snapshot = rides()
        val nativeSnapshot = nativeRides()
        val sameBike = SameBikeReader(db)
        val epoch = sameBike.epoch()
        val training = mutableListOf<HistoricalTrainingRide>()
        val windows = mutableListOf<HistoricalWindow>()
        val recovery = sortedMapOf<String, MutableList<HistoricalPoint>>()
        val rejected = sortedMapOf<String, Int>()
        fun reject(reason: String) { rejected[reason] = (rejected[reason] ?: 0) + 1 }
        val repository = UnifiedHistoryRepository(db)
        for (ride in snapshot) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val record = repository.importedWorkout(HistoryKey(HistoryOrigin.IMPORTED, ride.id)) ?: continue
            try {
                val summary = HistoryJson.parse(record.raw).historyObject()["summary"].historyObject()
                if (summary["external_session_id"] != ride.id ||
                    HistoryQuality.string(summary["athlete_id"]) != ride.owner) {
                    reject("Summary identity mismatch")
                    continue
                }
                val volume = HistoricalProgressionPolicy.training(ride.start, ride.end, ride.active,
                    ride.reported, ride.flags, summary)
                if (volume == null) {
                    reject("Training time unavailable or inconsistent")
                    continue
                }
                training.add(volume)
                if (volume.zones == null) reject("Reported zone minutes unavailable or inconsistent")
                if (!detailed) continue
                if (ride.activity != "bike" || ride.active == null || ride.active < 1000 ||
                    ride.flags and (HistoryQuality.INCOMPLETE_EVIDENCE or HistoryQuality.ATHLETE_MISMATCH) != 0L) {
                    reject("Cardiovascular comparison lacks valid cycling evidence or active time")
                    continue
                }
                val start = requireNotNull(ride.start)
                val end = requireNotNull(ride.end)
                val duration = ride.active / 1000
                val machine = HistoricalProgressionPolicy.machine(summary, ride.id)
                val owner = ride.owner
                val boundary = HistoryRecoveryBoundary.imported(summary, ride.id, duration)
                val canInfer = HistoryRecoveryBoundary.isFreestyle(summary) && owner != null
                val timingCaution = ride.paused != 0L || end - start - ride.active > 5000
                val traceInterval = ((summary["hr_trace"] as? Map<*, *>)?.get("sampling_interval_seconds") as? Number)
                    ?.toLong()?.takeIf { it in 1L..60L } ?: 60L
                val collector = RecoveryCollector(duration, boundary, canInfer, timingCaution, traceInterval)
                val hr = sortedMapOf<Long, Double>()
                samples(ride, HistoryStore.HR, duration) { second, row ->
                    val value = (row["hr"] as? Number)?.toDouble()
                    if (value != null && HistoryQuality.validHr(value)) {
                        hr[second] = value
                        collector.observe(WorkoutMetric.HR, second, value)
                    }
                }
                val load = sortedMapOf<Long, HistoricalLoad>()
                val sourceIds = hashSetOf<String>()
                if (owner != null && (machine != null || canInfer)) {
                    samples(ride, HistoryStore.BIKE, duration) { second, row ->
                        val observation = HistoricalProgressionPolicy.load(row, ride.id, owner, second, start, end)
                        if (observation != null && sourceIds.add(observation.first)) {
                            val value = observation.second
                            load[second] = value
                            collector.observe(WorkoutMetric.WATTS, second, value.watts)
                            collector.observe(WorkoutMetric.RESISTANCE, second, value.resistance.toDouble())
                        }
                    }
                }
                val trace = (summary["hr_trace"] as? Map<*, *>)?.get("samples") as? List<*>
                for (item in trace.orEmpty()) {
                    val row = item as? Map<*, *> ?: continue
                    val second = (row["t"] as? Number)?.toDouble() ?: continue
                    val bpm = (row["hr"] as? Number)?.toDouble() ?: continue
                    if (second.isFinite() && second % 1.0 == 0.0 && second >= 0 && second < duration) {
                        collector.observe(WorkoutMetric.HR, second.toLong(), bpm, trace = true)
                    }
                }
                val result = collector.result()
                if (result.readings.isEmpty()) reject("No supported cooldown recovery readings")
                for (reading in result.readings) {
                    val source = if (result.trace) "summary trace" else "raw HR"
                    val kind = if (result.boundary?.estimated == true) "inferred cooldown" else "recorded cooldown"
                    val timing = if (result.timingCaution) "active clock; pauses uncertain" else "active clock; no recorded pauses"
                    val key = "${reading.targetSecond / 60} min · $source · $kind · $timing"
                    recovery.getOrPut(key) { mutableListOf() }.add(HistoricalPoint(volume.date, reading.drop))
                }
                val uninterrupted = (ride.paused == null || ride.paused == 0L) && end - start - ride.active <= 5000
                if (machine == null || owner == null || !uninterrupted) {
                    reject("Matched workload lacks original owner, comparable machine selection or uninterrupted timing")
                    continue
                }
                val context = if (ride.paused == null) "$machine · pause metadata absent" else machine
                val observations = HistoricalProgressionPolicy.windows(volume.date, context, duration, hr, load)
                if (observations.isEmpty()) reject("No settled paired HR and reported workload window")
                windows.addAll(observations)
            } catch (_: HistoryFormatException) {
                reject("Malformed retained evidence")
            }
        }
        for ((index, ride) in nativeSnapshot.withIndex()) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val summary = ride.summary
            val volume = HistoricalProgressionPolicy.nativeTraining(summary.startedWallMs, summary.endedWallMs,
                summary.activeMs, summary.pausedMs)
            if (volume == null) {
                reject("Native training time unavailable or inconsistent")
                continue
            }
            training.add(volume)
            if (!detailed) continue
            val result = nativeRecovery(summary)
            if (result.readings.isEmpty()) reject("No supported native cooldown recovery readings")
            for (reading in result.readings) {
                val kind = if (result.boundary?.estimated == true) "inferred cooldown" else "recorded cooldown"
                val timing = if (result.timingCaution) "active clock; pauses or gaps uncertain" else "active clock; no recorded pauses"
                val key = "${reading.targetSecond / 60} min · native raw HR · $kind · $timing"
                recovery.getOrPut(key) { mutableListOf() }.add(HistoricalPoint(volume.date, reading.drop))
            }
            val overlapping = (index > 0 && nativeSnapshot[index - 1].summary.endedWallMs > summary.startedWallMs) ||
                (index < nativeSnapshot.lastIndex && nativeSnapshot[index + 1].summary.startedWallMs < summary.endedWallMs)
            if (epoch == null || ride.epoch != epoch.id || summary.startedWallMs < epoch.confirmedMs ||
                summary.unknownGap || summary.pausedMs != 0L || overlapping ||
                abs(summary.endedWallMs - summary.startedWallMs - summary.activeMs) > 5000 ||
                HistoricalProgressionPolicy.date(summary.endedWallMs) != volume.date) {
                reject("Native matched workload lacks current equipment period or uninterrupted timing")
                continue
            }
            val observations = sameBike.windows(summary.sessionId, summary.activeMs)
            if (observations.isEmpty()) reject("No qualifying native settled HR and workload window")
            windows.addAll(observations.map {
                HistoricalWindow(volume.date, "Native bike · current equipment period", it.resistance,
                    it.reportedWatts.toDouble(), it.steadyHr, actualResistance = it.actualResistance)
            })
        }
        check(snapshot == rides() && nativeSnapshot == nativeRides() && epoch == sameBike.epoch()) {
            "History, ownership or equipment changed during analysis; refresh required"
        }
        val comparisons = HistoricalProgressionPolicy.comparisons(windows)
        val zones = (0..4).map { index -> training.sumOf { it.zones?.get(index) ?: 0.0 } }
        return HistoricalProgression(snapshot.size + nativeSnapshot.size, HistoricalProgressionPolicy.weeks(training), zones,
            training.count { it.zones != null }, comparisons.first, comparisons.second, comparisons.third,
            recovery.mapValues { HistoricalProgressionPolicy.daily(it.value) }, windows.count { it.drift == null },
            rejected, detailed, nativeRides = nativeSnapshot.size, importedRides = snapshot.size)
    }
}
