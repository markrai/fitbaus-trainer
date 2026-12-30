// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.database.sqlite.SQLiteDatabase
import com.fitbaus.workout.SameBikeDay
import com.fitbaus.workout.SameBikeProgression
import com.fitbaus.workout.SameBikeSample
import com.fitbaus.workout.SameBikeTrend
import com.fitbaus.workout.SameBikeWindow
import com.fitbaus.workout.WorkoutEvidenceSource
import com.fitbaus.workout.WorkoutMetric
import com.fitbaus.workout.WorkoutMetricReading
import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.abs

internal data class SameBikeEpoch(val id: String, val confirmedMs: Long)

internal data class SameBikeComparison(
    val epoch: SameBikeEpoch?,
    val rides: Int = 0,
    val qualifiedRides: Int = 0,
    val windows: Int = 0,
    val bestComparableDates: Int = 0,
    val trend: SameBikeTrend? = null,
    val rejected: Map<String, Int> = emptyMap(),
)

internal class SameBikeReader(private val db: SQLiteDatabase) {
    private data class Ride(val id: String, val started: Long, val ended: Long,
        val active: Long, val paused: Long, val unknownGap: Boolean)

    fun epoch(): SameBikeEpoch? =
        db.rawQuery("SELECT epoch_id,confirmed_ms FROM same_bike_epoch WHERE slot=1", null).use {
            if (it.moveToFirst()) SameBikeEpoch(it.getString(0), it.getLong(1)) else null
        }

    private fun rides(epoch: SameBikeEpoch): List<Ride> = db.rawQuery(
        "SELECT s.session_id,s.started_ms,s.ended_ms,s.active_ms,s.paused_ms,s.unknown_gap " +
            "FROM workout_summary s JOIN workout_session w ON w.id=s.session_id " +
            "JOIN athlete_identity a ON a.athlete_id=s.athlete_id AND a.slot=1 " +
            "WHERE w.same_bike_epoch=? AND s.started_ms>=? AND w.status='COMPLETED' ORDER BY s.started_ms,s.session_id",
        arrayOf(epoch.id, epoch.confirmedMs.toString())).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(Ride(cursor.getString(0), cursor.getLong(1), cursor.getLong(2),
                    cursor.getLong(3), cursor.getLong(4), cursor.getInt(5) != 0))
            }
        }
    }

    fun windows(sessionId: String, activeMs: Long): List<SameBikeWindow> =
        db.rawQuery("SELECT active_sec,metric,value,source_id,received_elapsed_ms,evidence_source FROM workout_sample " +
            "WHERE session_id=? AND active_sec<? ORDER BY active_sec,metric",
            arrayOf(sessionId, (activeMs / 1000).toString())).use { cursor ->
            val samples = sequence {
                while (cursor.moveToNext()) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val source = if (cursor.isNull(5)) WorkoutEvidenceSource.UNKNOWN else
                        WorkoutEvidenceSource.values().firstOrNull { it.name == cursor.getString(5) }
                            ?: WorkoutEvidenceSource.UNKNOWN
                    yield(SameBikeSample(cursor.getLong(0), WorkoutMetric.valueOf(cursor.getString(1)),
                        WorkoutMetricReading(cursor.getInt(2), cursor.getString(3), cursor.getLong(4), source)))
                }
            }
            SameBikeProgression.windows(activeMs / 1000, samples)
        }

    fun read(): SameBikeComparison {
        val epoch = epoch() ?: return SameBikeComparison(null)
        val snapshot = rides(epoch)
        val days = mutableListOf<SameBikeDay>()
        val rejected = sortedMapOf<String, Int>()
        var qualifiedRides = 0
        var count = 0
        fun reject(reason: String) { rejected[reason] = (rejected[reason] ?: 0) + 1 }
        for ((index, ride) in snapshot.withIndex()) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val overlapping = (index > 0 && snapshot[index - 1].ended > ride.started) ||
                (index < snapshot.lastIndex && snapshot[index + 1].started < ride.ended)
            if (ride.unknownGap || ride.paused != 0L || ride.ended < ride.started || ride.active < 0 ||
                abs(ride.ended - ride.started - ride.active) > 5000 || overlapping) {
                reject("Interrupted, paused, overlapping or inconsistent timing")
                continue
            }
            val startDate = Instant.ofEpochMilli(ride.started).atOffset(ZoneOffset.UTC).toLocalDate()
            val endDate = Instant.ofEpochMilli(ride.ended).atOffset(ZoneOffset.UTC).toLocalDate()
            if (startDate != endDate) {
                reject("Crosses UTC date boundary")
                continue
            }
            val windows = windows(ride.id, ride.active)
            if (windows.isEmpty()) {
                reject("No qualifying settled HR and workload window")
                continue
            }
            qualifiedRides++
            count += windows.size
            days.addAll(SameBikeProgression.day(startDate.toString(), windows))
        }
        val best = days.groupBy { Triple(it.resistance, it.actualResistance, it.reportedWatts) }.values
            .maxOfOrNull { rows -> rows.map { it.date }.distinct().size } ?: 0
        val trend = SameBikeProgression.trend(days)
        check(epoch == epoch() && snapshot == rides(epoch)) { "Equipment or history changed during comparison" }
        return SameBikeComparison(epoch, snapshot.size, qualifiedRides, count, best, trend, rejected)
    }
}
