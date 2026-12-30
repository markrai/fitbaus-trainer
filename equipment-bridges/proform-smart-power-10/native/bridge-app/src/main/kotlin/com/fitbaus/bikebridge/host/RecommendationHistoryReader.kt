// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.database.sqlite.SQLiteDatabase
import com.fitbaus.workout.FrozenWorkoutPlan

internal class RecommendationHistoryReader(private val db: SQLiteDatabase) {
    fun read(athleteId: String, now: Long): List<RecommendationRide> {
        val since = maxOf(0L, now - 28 * WorkoutRecommendationPolicy.DAY_MS)
        val args = arrayOf(athleteId, since.toString(), now.toString())
        val result = mutableListOf<RecommendationRide>()
        val idleReader = ImportedIdleReader(db)
        db.rawQuery("SELECT s.started_ms,s.ended_ms,s.active_ms,s.unknown_gap,w.frozen_plan,s.paused_ms,w.early_cooldown_ms " +
            "FROM workout_summary s JOIN workout_session w ON w.id=s.session_id " +
            "WHERE s.athlete_id=? AND s.ended_ms>=? AND s.ended_ms<=? AND w.status='COMPLETED' " +
            "ORDER BY s.started_ms LIMIT 1001", args).use { cursor ->
            check(cursor.count <= 1000) { "Recent native history exceeds recommendation budget" }
            while (cursor.moveToNext()) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                if (cursor.getInt(3) != 0) continue
                val start = cursor.getLong(0)
                val end = cursor.getLong(1)
                val active = cursor.getLong(2)
                val timing = HistoricalProgressionPolicy.nativeTraining(start, end, active, cursor.getLong(5))
                    ?: continue
                val frozen = if (cursor.isNull(4)) null else
                    runCatching { FrozenWorkoutPlan(cursor.getString(4)) }.getOrNull()
                val early = if (cursor.isNull(6)) null else cursor.getLong(6)
                val hardMinutes = frozen?.let {
                    WorkoutRecommendationPolicy.completedDemandingMinutes(it, active, early)
                } ?: 0.0
                result.add(RecommendationRide(start, end, requireNotNull(timing.activeMinutes), frozen?.plan?.intent,
                    false, demandingMinutes = hardMinutes))
            }
        }
        db.rawQuery("SELECT w.started_ms,w.ended_ms,w.active_ms,w.duration_minutes,w.intent,w.quality_flags,w.activity," +
            "w.session_id,w.source_athlete_id,CASE WHEN w.intent IN ('threshold','vo2_primer','vo2_priority','vo2_estimation') " +
            "THEN w.original_row_json ELSE NULL END,w.archive_sha256 " +
            "FROM imported_workout w JOIN imported_workout_ownership o ON o.session_id=w.session_id " +
            "WHERE o.native_athlete_id=? AND w.ended_ms>=? AND w.ended_ms<=? AND w.activity IN ('bike','elliptical') " +
            "ORDER BY w.started_ms LIMIT 1001", args).use { cursor ->
            check(cursor.count <= 1000) { "Recent imported history exceeds recommendation budget" }
            while (cursor.moveToNext()) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                if (cursor.isNull(0) || cursor.isNull(1)) continue
                val start = cursor.getLong(0)
                val end = cursor.getLong(1)
                val active = if (cursor.isNull(2)) null else cursor.getLong(2)
                val reported = if (cursor.isNull(3)) null else cursor.getDouble(3)
                val flags = cursor.getLong(5)
                val timing = HistoricalProgressionPolicy.training(start, end, active, reported, flags, emptyMap<String, Any>())
                    ?: continue
                val owner = if (cursor.isNull(8)) null else cursor.getString(8)
                if (idleReader.exclusionReason(cursor.getString(7), owner, cursor.getString(10), cursor.getString(6),
                        start, end, active, flags) != null) continue
                val intent = if (cursor.isNull(4)) null else cursor.getString(4)
                val hardMinutes = if (cursor.isNull(9) || active == null ||
                    flags and (HistoryQuality.INCOMPLETE_EVIDENCE or HistoryQuality.ATHLETE_MISMATCH) != 0L) 0.0
                else try {
                    val summary = HistoryJson.parse(cursor.getBlob(9)).historyObject()["summary"].historyObject()
                    WorkoutRecommendationPolicy.importedDemandingMinutes(summary, cursor.getString(7),
                        if (cursor.isNull(8)) null else cursor.getString(8), active)
                } catch (_: HistoryFormatException) { 0.0 }
                result.add(RecommendationRide(start, end, timing.activeMinutes ?: requireNotNull(timing.reportedMinutes),
                    intent, timing.activeMinutes == null, cursor.getString(6), hardMinutes))
            }
        }
        return result
    }
}
