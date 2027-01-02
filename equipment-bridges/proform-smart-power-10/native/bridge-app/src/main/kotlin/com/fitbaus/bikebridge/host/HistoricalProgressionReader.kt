// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.database.sqlite.SQLiteDatabase
import android.util.Log
import com.fitbaus.workout.WorkoutMetric
import com.fitbaus.workout.WorkoutEvidenceSource
import com.fitbaus.workout.FinishReason
import com.fitbaus.workout.FrozenWorkoutPlan
import com.fitbaus.workout.WorkoutSummary
import kotlin.math.abs

internal class HistoricalProgressionReader(private val db: SQLiteDatabase,
    private val importedCache: ImportedProgressionCache? = null) {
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

    private data class NativeObservedSample(val value: Double, val source: String?, val received: Long)
    private data class NativeObservations(val recovery: HistoryRecovery, val pairs: List<ObservedPair>,
        val aerobicHr: Map<Long, AerobicReading>, val aerobicWatts: Map<Long, AerobicReading>,
        val aerobicCadence: Map<Long, AerobicReading>,
        val safeRanges: List<LongRange>)

    private fun nativeObservations(summary: WorkoutSummary, collectPairs: Boolean): NativeObservations {
        val duration = summary.activeMs / 1000
        val collector = RecoveryCollector(duration, HistoryRecoveryBoundary.native(summary),
            summary.frozenPlan == null && !summary.unknownGap,
            summary.pausedMs > 0 || summary.unknownGap ||
                abs(summary.endedWallMs - summary.startedWallMs - summary.activeMs - summary.pausedMs) > 5000)
        val hr = hashMapOf<Long, NativeObservedSample>()
        val watts = hashMapOf<Long, NativeObservedSample>()
        val aerobicHr = hashMapOf<Long, AerobicReading>()
        val aerobicWatts = hashMapOf<Long, AerobicReading>()
        val aerobicCadence = hashMapOf<Long, AerobicReading>()
        val continuityWatts = hashMapOf<Long, AerobicReading>()
        val continuityCadence = hashMapOf<Long, AerobicReading>()
        db.rawQuery("SELECT active_sec,metric,value,evidence_source,received_elapsed_ms,source_id FROM workout_sample WHERE session_id=? AND active_sec<? " +
            "AND EXISTS(SELECT 1 FROM workout_summary s JOIN athlete_identity a ON a.slot=1 AND a.athlete_id=s.athlete_id " +
            "WHERE s.session_id=workout_sample.session_id) ORDER BY active_sec,metric",
            arrayOf(summary.sessionId, duration.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val metric = WorkoutMetric.valueOf(cursor.getString(1))
                val second = cursor.getLong(0)
                val value = cursor.getDouble(2)
                collector.observe(metric, second, value)
                if (collectPairs && !cursor.isNull(3) && !cursor.isNull(4) && !cursor.isNull(5)) {
                    val source = cursor.getString(3)
                    val inPilot = second in ((AerobicPerformance.startSecond - AerobicPerformance.lagSeconds).toLong()
                        until AerobicPerformance.endSecond.toLong())
                    val target = when {
                        metric == WorkoutMetric.HR && source == WorkoutEvidenceSource.DIRECT_HR.name ->
                            aerobicHr.takeIf { inPilot }
                        metric == WorkoutMetric.WATTS && source == WorkoutEvidenceSource.CONTROLLER_REPORTED_WATTS.name ->
                            aerobicWatts.takeIf { inPilot }
                        metric == WorkoutMetric.RPM && source == WorkoutEvidenceSource.CONTROLLER_CADENCE.name ->
                            aerobicCadence.takeIf { inPilot }
                        else -> null
                    }
                    val reading = AerobicReading(value, cursor.getLong(4), cursor.getString(5))
                    target?.put(second, reading)
                    if (summary.pausedMs > 0) {
                        if (metric == WorkoutMetric.WATTS && source == WorkoutEvidenceSource.CONTROLLER_REPORTED_WATTS.name)
                            continuityWatts[second] = reading
                        if (metric == WorkoutMetric.RPM && source == WorkoutEvidenceSource.CONTROLLER_CADENCE.name)
                            continuityCadence[second] = reading
                    }
                }
                if (collectPairs && metric in setOf(WorkoutMetric.HR, WorkoutMetric.WATTS)) {
                    val source = if (cursor.isNull(3)) null else cursor.getString(3)
                    val expected = if (metric == WorkoutMetric.HR) WorkoutEvidenceSource.DIRECT_HR
                        else WorkoutEvidenceSource.CONTROLLER_REPORTED_WATTS
                    if (source == expected.name && !cursor.isNull(4)) {
                        val target = if (metric == WorkoutMetric.HR) hr else watts
                        target[second] = NativeObservedSample(value, source, cursor.getLong(4))
                    }
                }
            }
        }
        val pairs = hr.mapNotNull { (second, heart) ->
            val power = watts[second] ?: return@mapNotNull null
            if (abs(heart.received - power.received) > 1000) null else ObservedPair(second, heart.value, power.value)
        }
        val safe = if (summary.pausedMs == 0L) listOf(0L until duration)
            else ProgressionContinuity.safeRanges(continuityWatts, continuityCadence)
        return NativeObservations(collector.result(), pairs, aerobicHr, aerobicWatts, aerobicCadence, safe)
    }

    private fun samples(ride: Ride, store: HistoryStore, duration: Long, timing: ProgressionTiming,
        consume: (Long, Map<*, *>) -> Unit) {
        val column = requireNotNull(store.secondColumn)
        val stage = if (store == HistoryStore.HR) "imported_hr" else "imported_bike"
        val decodeStage = stage + "_decode"
        val consumeStage = stage + "_consume"
        var rows = 0L
        try {
            timing.measure(stage) {
                db.rawQuery("SELECT $column,original_row_json FROM ${store.table} WHERE session_id=? AND archive_sha256=? " +
                    "AND quality_flags=0 AND $column<? ORDER BY $column",
                    arrayOf(ride.id, ride.archive, duration.toString())).use { cursor ->
                    while (cursor.moveToNext()) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        rows++
                        val raw = cursor.getBlob(1)
                        val second = cursor.getLong(0)
                        val row = timing.measure(decodeStage) { HistoryJson.parse(raw).historyObject() }
                        timing.measure(consumeStage) {
                            if (row["session_id"] == ride.id && row[column] == second) consume(second, row)
                        }
                    }
                }
            }
        } finally {
            timing.rows(stage, rows)
        }
    }

    fun read(detailed: Boolean): HistoricalProgression {
        val timing = ProgressionTiming()
        var completed = false
        try {
            return analyze(detailed, timing).also { completed = true }
        } finally {
            Log.i("FITBAUS_PROGRESSION", timing.report(completed, detailed))
        }
    }

    private fun selectedAthlete(): String? =
        db.rawQuery("SELECT athlete_id FROM athlete_identity WHERE slot=1", null).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    private fun importedContribution(snapshot: List<Ride>, detailed: Boolean,
        timing: ProgressionTiming): ImportedProgressionContribution {
        val training = mutableListOf<HistoricalTrainingRide>()
        val windows = mutableListOf<HistoricalWindow>()
        val observedHr = mutableListOf<ObservedBandPoint>()
        val observedPower = mutableListOf<ObservedBandPoint>()
        fun addObserved(date: java.time.LocalDate, context: String, ranges: List<LongRange>, pairs: Sequence<ObservedPair>) {
            val (hr, power) = ObservedProgression.points(date, context, ranges, pairs)
            observedHr.addAll(hr)
            observedPower.addAll(power)
        }
        val recovery = sortedMapOf<String, MutableList<HistoricalPoint>>()
        val rejected = sortedMapOf<String, Int>()
        fun reject(reason: String) { rejected[reason] = (rejected[reason] ?: 0) + 1 }
        val repository = UnifiedHistoryRepository(db)
        val idleReader = ImportedIdleReader(db)
        val vo2 = mutableListOf<HistoricalVo2Observation>()
        var vo2Absent = 0
        var vo2Rejected = 0
        for (ride in snapshot) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val record = timing.measure("imported_summary_read") {
                repository.importedWorkout(HistoryKey(HistoryOrigin.IMPORTED, ride.id))
            } ?: continue
            try {
                val summary = timing.measure("imported_summary_decode") {
                    HistoryJson.parse(record.raw).historyObject()["summary"].historyObject()
                }
                if (summary["external_session_id"] != ride.id ||
                    HistoryQuality.string(summary["athlete_id"]) != ride.owner) {
                    reject("Summary identity mismatch")
                    continue
                }
                if (summary["vo2_assessment"] == null && summary["vo2_evidence"] == null) vo2Absent++
                else {
                    val observation = HistoricalVo2Projection.observation(summary, ride.owner, ride.id, ride.end)
                    if (observation == null) vo2Rejected++ else vo2.add(observation)
                }
                val volume = HistoricalProgressionPolicy.training(ride.start, ride.end, ride.active,
                    ride.reported, ride.flags, summary)
                if (volume == null) {
                    reject("Training time unavailable or inconsistent")
                    continue
                }
                val exclusion = timing.measure("imported_idle_admission") {
                    idleReader.exclusionReason(ride.id, ride.owner, ride.archive, ride.activity,
                        ride.start, ride.end, ride.active, ride.flags)
                }
                if (exclusion != null) {
                    reject(exclusion)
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
                samples(ride, HistoryStore.HR, duration, timing) { second, row ->
                    val value = (row["hr"] as? Number)?.toDouble()
                    if (value != null && HistoryQuality.validHr(value)) {
                        hr[second] = value
                        collector.observe(WorkoutMetric.HR, second, value)
                    }
                }
                val load = sortedMapOf<Long, HistoricalLoad>()
                val sourceIds = hashSetOf<String>()
                if (owner != null && (machine != null || canInfer)) {
                    samples(ride, HistoryStore.BIKE, duration, timing) { second, row ->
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
                val result = timing.measure("imported_recovery") { collector.result() }
                if (result.readings.isEmpty()) reject("No supported cooldown recovery readings")
                for (reading in result.readings) {
                    val source = if (result.trace) "summary trace" else "raw HR"
                    val kind = if (result.boundary?.estimated == true) "inferred cooldown" else "recorded cooldown"
                    val timing = if (result.timingCaution) "active clock; pauses uncertain" else "active clock; no recorded pauses"
                    val key = "${reading.targetSecond / 60} min · $source · $kind · $timing"
                    recovery.getOrPut(key) { mutableListOf() }.add(HistoricalPoint(volume.date, reading.drop))
                }
                if (machine != null && owner != null && (ride.paused ?: 0L) in 0L..5000L &&
                    abs(end - start - ride.active - (ride.paused ?: 0L)) <= 5000) {
                    val context = "Imported · $machine" + if (ride.paused == null) " · pause metadata absent" else ""
                    timing.measure("imported_observed") {
                        addObserved(volume.date, context, ObservedProgression.importedWork(summary, ride.id, owner,
                            duration, result.boundary ?: boundary), load.asSequence().mapNotNull { (second, value) ->
                            hr[second]?.let { ObservedPair(second, it, value.watts) }
                        })
                    }
                }
                val uninterrupted = (ride.paused == null || ride.paused == 0L) && end - start - ride.active <= 5000
                if (machine == null || owner == null || !uninterrupted) {
                    reject("Matched workload lacks original owner, comparable machine selection or uninterrupted timing")
                    continue
                }
                val context = if (ride.paused == null) "$machine · pause metadata absent" else machine
                val observations = timing.measure("imported_windows") {
                    HistoricalProgressionPolicy.windows(volume.date, context, duration, hr, load)
                }
                if (observations.isEmpty()) reject("No settled paired HR and reported workload window")
                windows.addAll(observations)
            } catch (_: HistoryFormatException) {
                reject("Malformed retained evidence")
            }
        }
        return ImportedProgressionContribution(training, windows, observedHr, observedPower, recovery, rejected,
            Vo2Progression(vo2.sortedBy { it.endedMs }, vo2Absent, vo2Rejected))
    }

    private fun analyze(detailed: Boolean, timing: ProgressionTiming): HistoricalProgression {
        val athlete = selectedAthlete()
        val snapshot = timing.measure("imported_inventory") { rides() }
        val nativeSnapshot = timing.measure("native_inventory") { nativeRides() }
        val sameBike = SameBikeReader(db)
        val epoch = timing.measure("equipment") { sameBike.epoch() }
        val key = if (athlete != null && importedCache != null) ImportedProgressionCodec.key(athlete, detailed,
            snapshot.map { listOf(it.id, it.owner, it.archive, it.hash, it.start, it.end, it.active, it.paused,
                it.reported, it.activity, it.flags) }) else null
        val cached = if (key != null) timing.measure("imported_cache_lookup") { importedCache?.load(key) } else null
        val imported = if (cached != null) timing.measure("imported_cache_hit") { cached }
            else timing.measure("imported_cache_miss") { importedContribution(snapshot, detailed, timing) }
        val training = imported.training.toMutableList()
        val windows = imported.windows.toMutableList()
        val observedHr = imported.observedHr.toMutableList()
        val observedPower = imported.observedPower.toMutableList()
        val aerobicRides = mutableListOf<AerobicRide>()
        val aerobicRejected = sortedMapOf<String, Int>()
        fun rejectAerobic(reason: String) {
            aerobicRejected[reason] = (aerobicRejected[reason] ?: 0) + 1
        }
        fun addObserved(date: java.time.LocalDate, context: String, ranges: List<LongRange>, pairs: Sequence<ObservedPair>) {
            val (hr, power) = ObservedProgression.points(date, context, ranges, pairs)
            observedHr.addAll(hr)
            observedPower.addAll(power)
        }
        val recovery = sortedMapOf<String, MutableList<HistoricalPoint>>().apply {
            imported.recovery.forEach { (context, points) -> put(context, points.toMutableList()) }
        }
        val rejected = imported.rejected.toSortedMap()
        fun reject(reason: String) { rejected[reason] = (rejected[reason] ?: 0) + 1 }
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
            val overlapping = nativeSnapshot.take(index).any { it.summary.endedWallMs > summary.startedWallMs } ||
                (index < nativeSnapshot.lastIndex && nativeSnapshot[index + 1].summary.startedWallMs < summary.endedWallMs)
            val rejection = ProgressionContinuity.rejection(summary.unknownGap, overlapping, summary.pausedMs,
                summary.activeMs, summary.endedWallMs - summary.startedWallMs,
                epoch != null && ride.epoch == epoch.id && summary.startedWallMs >= epoch.confirmedMs,
                HistoricalProgressionPolicy.date(summary.endedWallMs) == volume.date)
            val collectPairs = rejection == null
            val native = timing.measure("native_samples") { nativeObservations(summary, collectPairs) }
            val result = native.recovery
            if (collectPairs) {
                val ranges = ObservedProgression.nativeWork(summary.frozenPlan, summary.activeMs / 1000,
                    summary.earlyCooldownMs)
                val cooldown = result.boundary?.second
                val work = if (cooldown == null) ranges else ranges.mapNotNull {
                    val end = minOf(it.last + 1, cooldown)
                    if (end > it.first) it.first until end else null
                }
                val safeWork = ProgressionContinuity.intersect(work, native.safeRanges)
                timing.measure("native_observed") {
                    addObserved(volume.date, "Native bike · current equipment period", safeWork, native.pairs.asSequence())
                }
                if (summary.pausedMs > 0 && native.safeRanges.isEmpty()) {
                    rejectAerobic("No verified continuous segment after pauses")
                } else {
                    val fit = timing.measure("native_aerobic") {
                        AerobicPerformance.estimate(volume.date, summary.frozenPlan == null, safeWork,
                            native.aerobicHr, native.aerobicWatts, native.aerobicCadence)
                    }
                    fit.ride?.let { aerobicRides.add(it) } ?: rejectAerobic(requireNotNull(fit.reason))
                }
            } else rejectAerobic(requireNotNull(rejection))
            if (result.readings.isEmpty()) reject("No supported native cooldown recovery readings")
            for (reading in result.readings) {
                val kind = if (result.boundary?.estimated == true) "inferred cooldown" else "recorded cooldown"
                val timing = if (result.timingCaution) "active clock; pauses or gaps uncertain" else "active clock; no recorded pauses"
                val key = "${reading.targetSecond / 60} min · native raw HR · $kind · $timing"
                recovery.getOrPut(key) { mutableListOf() }.add(HistoricalPoint(volume.date, reading.drop))
            }
            if (rejection != null) {
                reject("Native matched workload: " + rejection)
                continue
            }
            val observations = timing.measure("native_windows") {
                if (summary.pausedMs == 0L) sameBike.windows(summary.sessionId, summary.activeMs)
                else sameBike.windows(summary.sessionId, summary.activeMs, native.safeRanges)
            }
            if (observations.isEmpty()) reject("No qualifying native settled HR and workload window")
            windows.addAll(observations.map {
                HistoricalWindow(volume.date, "Native bike · current equipment period", it.resistance,
                    it.reportedWatts.toDouble(), it.steadyHr, actualResistance = it.actualResistance)
            })
        }
        timing.measure("verify_inventory") {
            check(snapshot == rides() && nativeSnapshot == nativeRides() && epoch == sameBike.epoch() &&
                athlete == selectedAthlete()) {
                "History, ownership or equipment changed during analysis; refresh required"
            }
        }
        if (cached == null && key != null) timing.measure("imported_cache_store") {
            importedCache?.store(key, imported)
        }
        return timing.measure("aggregate") {
            val comparisons = HistoricalProgressionPolicy.comparisons(windows)
            val zones = (0..4).map { index -> training.sumOf { it.zones?.get(index) ?: 0.0 } }
            HistoricalProgression(snapshot.size + nativeSnapshot.size, HistoricalProgressionPolicy.weeks(training), zones,
                training.count { it.zones != null }, comparisons.first, comparisons.second, comparisons.third,
                recovery.mapValues { HistoricalProgressionPolicy.daily(it.value) }, windows.count { it.drift == null },
                rejected, detailed, nativeRides = nativeSnapshot.size, importedRides = snapshot.size,
                observed = ObservedBands(ObservedProgression.series(observedHr), ObservedProgression.series(observedPower)),
                aerobic = AerobicPilot(aerobicRides, aerobicRejected, epoch != null), vo2 = imported.vo2)
        }
    }
}
