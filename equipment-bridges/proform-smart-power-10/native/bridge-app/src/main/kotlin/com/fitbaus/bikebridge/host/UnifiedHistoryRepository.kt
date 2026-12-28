// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.fitbaus.workout.FrozenWorkoutPlan

internal enum class HistoryOrigin { NATIVE, IMPORTED }

internal data class HistoryKey(val origin: HistoryOrigin, val sessionId: String)

internal data class UnifiedHistoryListing(
    val key: HistoryKey,
    val startedMs: Long?,
    val endedMs: Long?,
    val title: String?,
    val activity: String?,
    val durationMinutes: Double?,
    val activeMs: Long?,
    val pausedMs: Long?,
    val cancelled: Boolean?,
    val qualityFlags: Long,
    val unknownGap: Boolean?,
    val importedSubtitle: String? = null,
)

internal data class ImportedHistoryRecord(val key: HistoryRowKey, val qualityFlags: Long, val raw: ByteArray)

internal class UnifiedHistoryRepository(private val db: SQLiteDatabase) {
    fun list(offset: Int, limit: Int = 20): List<UnifiedHistoryListing> {
        require(offset >= 0 && limit in 1..100)
        val sql = """
            SELECT * FROM (
                SELECT 'NATIVE' AS origin, s.session_id AS sid, s.started_ms AS started, s.ended_ms AS ended,
                       w.frozen_plan AS plan, NULL AS intent, 'bike' AS activity, NULL AS duration,
                       s.active_ms AS active, s.paused_ms AS paused, NULL AS cancelled, 0 AS flags, s.unknown_gap AS gap, NULL AS subtitle
                FROM workout_summary s JOIN workout_session w ON w.id=s.session_id
                WHERE s.athlete_id=(SELECT athlete_id FROM athlete_identity WHERE slot=1)
                UNION ALL
                SELECT 'IMPORTED', w.session_id, w.started_ms, w.ended_ms, NULL, w.intent, w.activity, w.duration_minutes,
                       w.active_ms, w.paused_ms, w.cancelled, w.quality_flags, NULL, p.subtitle
                FROM imported_workout w LEFT JOIN imported_workout_preview p ON p.session_id=w.session_id
                JOIN imported_workout_ownership o ON o.session_id=w.session_id
                WHERE o.native_athlete_id IS NULL OR o.native_athlete_id=(SELECT athlete_id FROM athlete_identity WHERE slot=1)
            )
            ORDER BY started DESC, origin ASC, sid DESC LIMIT ? OFFSET ?
        """.trimIndent()
        return db.rawQuery(sql, arrayOf(limit.toString(), offset.toString())).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val origin = HistoryOrigin.valueOf(cursor.getString(0))
                    val title = if (origin == HistoryOrigin.NATIVE) {
                        cursor.optionalString(4)?.let { FrozenWorkoutPlan(it).plan.name } ?: "Freestyle"
                    } else cursor.optionalString(5)
                    add(UnifiedHistoryListing(
                        HistoryKey(origin, cursor.getString(1)), cursor.optionalLong(2), cursor.optionalLong(3),
                        title, cursor.optionalString(6), cursor.optionalDouble(7), cursor.optionalLong(8),
                        cursor.optionalLong(9), cursor.optionalLong(10)?.let { it != 0L }, cursor.getLong(11),
                        cursor.optionalLong(12)?.let { it != 0L }, cursor.optionalString(13),
                    ))
                }
            }
        }
    }

    fun importedWorkout(key: HistoryKey): ImportedHistoryRecord? {
        require(key.origin == HistoryOrigin.IMPORTED)
        return db.rawQuery("SELECT w.quality_flags,w.original_row_json FROM imported_workout w " +
            "JOIN imported_workout_ownership o ON o.session_id=w.session_id WHERE w.session_id=? AND " +
            "(o.native_athlete_id IS NULL OR o.native_athlete_id=(SELECT athlete_id FROM athlete_identity WHERE slot=1))",
            arrayOf(key.sessionId)).use {
            if (!it.moveToFirst()) null
            else ImportedHistoryRecord(HistoryRowKey(key.sessionId, null), it.getLong(0), it.getBlob(1))
        }
    }

    fun importedSamples(key: HistoryKey, store: HistoryStore, afterSecond: Long = -1,
        limit: Int = 100): List<ImportedHistoryRecord> {
        require(key.origin == HistoryOrigin.IMPORTED && store != HistoryStore.WORKOUTS)
        require(afterSecond >= -1 && limit in 1..100)
        val second = requireNotNull(store.secondColumn)
        return db.rawQuery("SELECT $second,quality_flags,original_row_json FROM ${store.table} " +
            "WHERE session_id=? AND $second>? AND EXISTS(SELECT 1 FROM imported_workout_ownership o " +
            "WHERE o.session_id=${store.table}.session_id AND (o.native_athlete_id IS NULL OR " +
            "o.native_athlete_id=(SELECT athlete_id FROM athlete_identity WHERE slot=1))) ORDER BY $second ASC LIMIT ?",
            arrayOf(key.sessionId, afterSecond.toString(), limit.toString())).use { cursor ->
            buildList {
                var bytes = 0
                while (cursor.moveToNext()) {
                    val raw = cursor.getBlob(2)
                    if (bytes + raw.size > 1024 * 1024 && isNotEmpty()) break
                    add(ImportedHistoryRecord(HistoryRowKey(key.sessionId, cursor.getLong(0)), cursor.getLong(1), raw))
                    bytes += raw.size
                }
            }
        }
    }

    private fun Cursor.optionalLong(index: Int): Long? = if (isNull(index)) null else getLong(index)
    private fun Cursor.optionalDouble(index: Int): Double? = if (isNull(index)) null else getDouble(index)
    private fun Cursor.optionalString(index: Int): String? = if (isNull(index)) null else getString(index)
}
