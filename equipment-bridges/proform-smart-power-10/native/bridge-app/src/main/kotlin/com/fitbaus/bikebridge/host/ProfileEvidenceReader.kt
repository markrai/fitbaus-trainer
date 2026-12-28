// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.database.sqlite.SQLiteDatabase

internal class ProfileEvidenceReader(private val db: SQLiteDatabase) {
    fun read(): ProfileEvidenceInventory {
        val builder = ProfileInventoryBuilder()
        db.rawQuery(
            "SELECT w.session_id,w.source_athlete_id,w.ended_ms,w.quality_flags,w.original_row_json," +
                "EXISTS(SELECT 1 FROM athlete_identity a WHERE a.slot=1 AND a.athlete_id=o.native_athlete_id)," +
                "(SELECT COUNT(*) FROM imported_hr_sample h WHERE h.session_id=w.session_id AND h.archive_sha256=w.archive_sha256 AND h.quality_flags=0)," +
                "(SELECT COUNT(*) FROM imported_bike_telemetry b WHERE b.session_id=w.session_id AND b.archive_sha256=w.archive_sha256 AND b.quality_flags=0),o.claimed " +
                "FROM imported_workout w JOIN imported_workout_ownership o ON o.session_id=w.session_id " +
                "WHERE o.native_athlete_id IS NULL OR o.native_athlete_id=(SELECT athlete_id FROM athlete_identity WHERE slot=1) " +
                "ORDER BY w.ended_ms,w.session_id", null).use { cursor ->
            while (cursor.moveToNext()) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                builder.add(cursor.getString(0), if (cursor.isNull(1)) null else cursor.getString(1),
                    cursor.getInt(5) != 0, if (cursor.isNull(2)) null else cursor.getLong(2),
                    cursor.getLong(3), cursor.getBlob(4), cursor.getLong(6), cursor.getLong(7), cursor.getInt(8) != 0)
            }
        }
        return db.rawQuery(
            "SELECT COUNT(*),COALESCE(SUM(CASE WHEN EXISTS(SELECT 1 FROM workout_sample x WHERE x.session_id=s.session_id " +
                "AND x.metric='HR' AND x.active_sec<s.active_ms/1000) THEN 1 ELSE 0 END),0)," +
                "COALESCE(SUM(CASE WHEN EXISTS(SELECT 1 FROM workout_sample x WHERE x.session_id=s.session_id " +
                "AND x.metric='WATTS' AND x.active_sec<s.active_ms/1000) THEN 1 ELSE 0 END),0) " +
                "FROM workout_summary s JOIN athlete_identity a ON a.athlete_id=s.athlete_id WHERE a.slot=1", null).use {
            check(it.moveToFirst())
            builder.result(it.getInt(0), it.getInt(1), it.getInt(2))
        }
    }
}
