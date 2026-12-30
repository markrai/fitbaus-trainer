// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.database.sqlite.SQLiteDatabase

internal data class IdleObservation(val second: Long, val sourceId: String, val rpm: Double?, val watts: Double?)

internal object ImportedIdlePolicy {
    fun observation(row: Map<*, *>, session: String, owner: String, second: Long,
        start: Long, end: Long): IdleObservation? {
        val sample = row["sample"] as? Map<*, *> ?: return null
        if (row["session_id"] != session || row["athlete_id"] != owner || row["active_sec"] != second ||
            sample["schemaVersion"] != 1L || sample["athleteId"] != owner || sample["sessionId"] != session ||
            sample["activeSec"] != second || sample["availability"] != "fresh") return null
        val observed = HistoryQuality.instant(sample["observedAt"]) ?: return null
        if (observed !in start until end) return null
        val source = (sample["sourceSampleId"] as? String)?.takeIf { it.isNotBlank() && it.length <= 256 } ?: return null
        val freshness = HistoryQuality.nonnegative(sample["freshnessMs"])?.takeIf { it <= 2500 } ?: return null
        fun metric(key: String, sources: Set<String>, max: Double): Double? {
            val field = sample[key] as? Map<*, *> ?: return null
            if (field["source"] !in sources || HistoryQuality.nonnegative(field["freshnessMs"]) != freshness) return null
            return HistoryQuality.nonnegative(field["value"])?.takeIf { it <= max }
        }
        val rpm = metric("cadenceRpm", setOf("measured"), 300.0)
        val watts = metric("watts", setOf("measured_watts", "calibrated_watts"), 5000.0)
        return IdleObservation(second, source, rpm, watts)
    }

    fun stationary(duration: Long, observations: Sequence<IdleObservation>): Boolean {
        if (duration !in 1L..10799L) return false
        val sources = hashSetOf<String>()
        val seconds = hashSetOf<Long>()
        for (sample in observations) {
            if (sample.second !in 0 until duration) continue
            if ((sample.rpm ?: 0.0) > 0 || (sample.watts ?: 0.0) > 0) return false
            if (sample.rpm == 0.0 && sources.add(sample.sourceId)) seconds.add(sample.second)
        }
        return seconds.size.toLong() == duration
    }
}

internal class ImportedIdleReader(private val db: SQLiteDatabase) {
    fun confirmed(session: String, owner: String?, archive: String, activity: String?,
        start: Long?, end: Long?, activeMs: Long?, flags: Long): Boolean {
        if (activity != "bike" || owner == null || start == null || end == null ||
            activeMs == null || activeMs <= 0 || activeMs % 1000L != 0L ||
            flags and HistoryQuality.NO_VALID_HR == 0L ||
            flags and (HistoryQuality.INCOMPLETE_EVIDENCE or HistoryQuality.ATHLETE_MISMATCH) != 0L) return false
        val duration = activeMs / 1000
        return db.rawQuery("SELECT active_sec,original_row_json FROM imported_bike_telemetry " +
            "WHERE session_id=? AND archive_sha256=? AND quality_flags=0 AND active_sec<? ORDER BY active_sec",
            arrayOf(session, archive, duration.toString())).use { cursor ->
            if (cursor.count.toLong() != duration) return@use false
            ImportedIdlePolicy.stationary(duration, sequence {
                while (cursor.moveToNext()) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val row = try { HistoryJson.parse(cursor.getBlob(1)).historyObject() }
                    catch (_: HistoryFormatException) { continue }
                    ImportedIdlePolicy.observation(row, session, owner, cursor.getLong(0), start, end)?.let { yield(it) }
                }
            })
        }
    }
}
