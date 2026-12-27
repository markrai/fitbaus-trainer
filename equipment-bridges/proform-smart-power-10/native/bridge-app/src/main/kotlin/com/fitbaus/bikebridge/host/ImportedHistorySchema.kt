// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

internal object ImportedHistorySchema {
    val statements: List<String> = listOf(
        """
        CREATE TABLE history_import_receipt (
            archive_sha256 TEXT PRIMARY KEY NOT NULL CHECK(length(archive_sha256)=64),
            bundle_version INTEGER NOT NULL CHECK(bundle_version=1),
            source_package TEXT NOT NULL,
            source_database TEXT NOT NULL,
            source_database_version INTEGER NOT NULL,
            imported_ms INTEGER NOT NULL,
            workout_count INTEGER NOT NULL CHECK(workout_count>=0),
            hr_count INTEGER NOT NULL CHECK(hr_count>=0),
            bike_count INTEGER NOT NULL CHECK(bike_count>=0),
            orphan_hr_count INTEGER NOT NULL CHECK(orphan_hr_count BETWEEN 0 AND hr_count),
            orphan_bike_count INTEGER NOT NULL CHECK(orphan_bike_count BETWEEN 0 AND bike_count),
            undefined_count INTEGER NOT NULL CHECK(undefined_count>=0),
            manifest_json BLOB NOT NULL,
            undefined_ledger_json BLOB NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE imported_workout (
            session_id TEXT PRIMARY KEY NOT NULL,
            archive_sha256 TEXT NOT NULL REFERENCES history_import_receipt(archive_sha256),
            source_athlete_id TEXT,
            started_ms INTEGER,
            ended_ms INTEGER,
            intent TEXT,
            activity TEXT,
            day TEXT,
            duration_minutes REAL CHECK(duration_minutes>=0),
            active_ms INTEGER CHECK(active_ms>=0),
            paused_ms INTEGER CHECK(paused_ms>=0),
            cancelled INTEGER CHECK(cancelled IN (0,1)),
            quality_flags INTEGER NOT NULL CHECK(quality_flags>=0),
            row_sha256 TEXT NOT NULL CHECK(length(row_sha256)=64),
            original_row_json BLOB NOT NULL
        )
        """.trimIndent(),
        """
        CREATE INDEX imported_workout_history ON imported_workout(started_ms DESC, session_id DESC)
        """.trimIndent(),
        """
        CREATE INDEX imported_workout_receipt ON imported_workout(archive_sha256)
        """.trimIndent(),
        """
        CREATE TABLE imported_hr_sample (
            session_id TEXT NOT NULL,
            timestamp_sec INTEGER NOT NULL CHECK(timestamp_sec>=0),
            archive_sha256 TEXT NOT NULL REFERENCES history_import_receipt(archive_sha256),
            hr REAL NOT NULL,
            quality_flags INTEGER NOT NULL CHECK(quality_flags>=0),
            row_sha256 TEXT NOT NULL CHECK(length(row_sha256)=64),
            original_row_json BLOB NOT NULL,
            PRIMARY KEY(session_id, timestamp_sec)
        )
        """.trimIndent(),
        """
        CREATE INDEX imported_hr_receipt ON imported_hr_sample(archive_sha256)
        """.trimIndent(),
        """
        CREATE TABLE imported_bike_telemetry (
            session_id TEXT NOT NULL,
            active_sec INTEGER NOT NULL CHECK(active_sec>=0),
            archive_sha256 TEXT NOT NULL REFERENCES history_import_receipt(archive_sha256),
            source_athlete_id TEXT NOT NULL,
            quality_flags INTEGER NOT NULL CHECK(quality_flags>=0),
            row_sha256 TEXT NOT NULL CHECK(length(row_sha256)=64),
            original_row_json BLOB NOT NULL,
            PRIMARY KEY(session_id, active_sec)
        )
        """.trimIndent(),
        """
        CREATE INDEX imported_bike_receipt ON imported_bike_telemetry(archive_sha256)
        """.trimIndent(),
        """
        CREATE TABLE history_athlete_link (
            source_package TEXT NOT NULL,
            source_athlete_id TEXT NOT NULL,
            native_athlete_id TEXT NOT NULL REFERENCES athlete_identity(athlete_id),
            confirmed_ms INTEGER NOT NULL,
            PRIMARY KEY(source_package, source_athlete_id)
        )
        """.trimIndent(),
    )
}

internal data class ImportedWorkoutListing(
    val sessionId: String,
    val archiveSha256: String,
    val sourceAthleteId: String?,
    val startedMs: Long?,
    val endedMs: Long?,
    val intent: String?,
    val activity: String?,
    val day: String?,
    val durationMinutes: Double?,
    val activeMs: Long?,
    val pausedMs: Long?,
    val cancelled: Boolean?,
    val qualityFlags: Long,
)
