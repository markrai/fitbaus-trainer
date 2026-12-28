// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.io.File

internal enum class HistoryImportOutcome { IMPORTED, ALREADY_IMPORTED }

internal data class HistoryImportResult(val outcome: HistoryImportOutcome, val receipt: HistoryBundleReceipt)

internal class NativeHistoryImporter(
    private val db: SQLiteDatabase,
    private val availableBytes: () -> Long,
    private val clockMs: () -> Long,
) {
    fun import(file: File, expectedSha: String, linkConfirmed: Boolean = false,
        onProgress: (Long, Long) -> Unit = { _, _ -> }): HistoryImportResult {
        db.beginTransaction()
        try {
            historyRequire(!hasActiveWorkout(), "Finish or discard the active workout before importing")
            val projections = linkedMapOf<String, HistoryWorkoutProjection>()
            var repeated = false
            var processed = 0L
            var total = 0L
            val bikeAthletes = hashSetOf<String>()
            val receipt = HistoryBundleReader.read(file, expectedSha, onHeader = { header ->
                total = header.counts.values.sum()
                onProgress(0L, total)
                repeated = receiptExists(header)
                if (repeated) {
                    db.rawQuery("SELECT COUNT(*) FROM imported_workout WHERE archive_sha256=?",
                        arrayOf(expectedSha)).use {
                        historyRequire(it.moveToFirst() && it.getLong(0) == header.counts.getValue(HistoryStore.WORKOUTS),
                            "Previously imported archive has missing or deleted workouts; reimport is not supported")
                    }
                } else {
                    historyRequire(availableBytes() >= ConsoleStorageMonitor.LOW_BYTES + header.dataBytes * 3,
                        "Insufficient internal storage for history import")
                    insertReceipt(header)
                }
            }) { row ->
                if (linkConfirmed && row.store == HistoryStore.BIKE) {
                    bikeAthletes.add(row.value["athlete_id"].historyString())
                    historyRequire(bikeAthletes.size <= 1, "Multiple source athlete identities; import without linking")
                }
                val flags = when (row.store) {
                    HistoryStore.WORKOUTS -> HistoryWorkoutProjection(row).also {
                        projections[row.key.sessionId] = it
                    }.flags
                    else -> projections[row.key.sessionId]?.sampleFlags(row)
                        ?: HistoryWorkoutProjection.orphanFlags(row)
                }
                if (!repeated) insertRow(row, expectedSha, projections[row.key.sessionId], flags)
                verifyExistingRow(row, expectedSha, flags.takeUnless { row.store == HistoryStore.WORKOUTS })
                processed++
                if (processed % 250L == 0L || processed == total) onProgress(processed, total)
            }
            HistoryWorkoutProjection.flagOverlaps(projections.values)
            for (projection in projections.values) {
                val flags = projection.finishFlags()
                if (repeated) {
                    db.rawQuery("SELECT quality_flags FROM imported_workout WHERE session_id=? AND archive_sha256=?",
                        arrayOf(projection.sessionId, expectedSha)).use {
                        historyRequire(it.moveToFirst() && it.getLong(0) == flags,
                            "Existing imported workout quality flags differ")
                    }
                } else {
                    historyRequire(db.update("imported_workout", ContentValues().apply { put("quality_flags", flags) },
                        "session_id=? AND archive_sha256=?", arrayOf(projection.sessionId, expectedSha)) == 1,
                        "Imported workout missing")
                }
            }
            for (store in HistoryStore.values()) {
                db.rawQuery("SELECT COUNT(*) FROM ${store.table} WHERE archive_sha256=?", arrayOf(expectedSha)).use {
                    historyRequire(it.moveToFirst() && it.getLong(0) == receipt.counts.getValue(store),
                        "Stored import row count mismatch")
                }
            }
            if (linkConfirmed) {
                val athletes = projections.values.mapNotNull { it.athlete }.toSet()
                historyRequire(athletes.size == 1 && bikeAthletes.all { it in athletes },
                    "Cannot link ambiguous source athlete identities; import without linking")
                linkAthlete(athletes.single())
            }
            db.setTransactionSuccessful()
            return HistoryImportResult(
                if (repeated) HistoryImportOutcome.ALREADY_IMPORTED else HistoryImportOutcome.IMPORTED, receipt)
        } finally {
            db.endTransaction()
        }
    }

    private fun linkAthlete(sourceId: String) {
        val native = db.rawQuery("SELECT athlete_id FROM athlete_identity WHERE slot=1", null).use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: java.util.UUID.randomUUID().toString().also { id ->
            db.insertOrThrow("athlete_identity", null, ContentValues().apply {
                put("slot", 1)
                put("athlete_id", id)
            })
        }
        val existing = db.rawQuery("SELECT native_athlete_id FROM history_athlete_link " +
            "WHERE source_package=? AND source_athlete_id=?",
            arrayOf(HistoryBundleReader.SOURCE_PACKAGE, sourceId)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        historyRequire(existing == null || existing == native, "Existing athlete association conflicts")
        if (existing == null) db.insertOrThrow("history_athlete_link", null, ContentValues().apply {
            put("source_package", HistoryBundleReader.SOURCE_PACKAGE)
            put("source_athlete_id", sourceId)
            put("native_athlete_id", native)
            put("confirmed_ms", clockMs())
        })
    }

    private fun hasActiveWorkout(): Boolean = db.rawQuery(
        "SELECT status FROM workout_session WHERE slot=1", null).use {
        it.moveToFirst() && it.getString(0) !in setOf("COMPLETED", "DISCARDED")
    }

    private fun receiptExists(receipt: HistoryBundleReceipt): Boolean = db.rawQuery(
        "SELECT manifest_json, undefined_ledger_json, workout_count, hr_count, bike_count, orphan_hr_count, " +
            "orphan_bike_count, undefined_count, bundle_version, source_package, source_database, source_database_version " +
            "FROM history_import_receipt WHERE archive_sha256=?", arrayOf(receipt.archiveSha256)).use {
        if (!it.moveToFirst()) return@use false
        historyRequire(it.getBlob(0).contentEquals(receipt.manifest) && it.getBlob(1).contentEquals(receipt.ledger) &&
            it.getLong(2) == receipt.counts.getValue(HistoryStore.WORKOUTS) &&
            it.getLong(3) == receipt.counts.getValue(HistoryStore.HR) &&
            it.getLong(4) == receipt.counts.getValue(HistoryStore.BIKE) &&
            it.getLong(5) == receipt.orphanHr && it.getLong(6) == receipt.orphanBike &&
            it.getLong(7) == receipt.undefinedCount && it.getInt(8) == 1 &&
            it.getString(9) == HistoryBundleReader.SOURCE_PACKAGE &&
            it.getString(10) == HistoryBundleReader.SOURCE_DATABASE &&
            it.getInt(11) == HistoryBundleReader.SOURCE_VERSION, "Existing import receipt differs")
        true
    }

    private fun insertReceipt(receipt: HistoryBundleReceipt) {
        db.insertOrThrow("history_import_receipt", null, ContentValues().apply {
            put("archive_sha256", receipt.archiveSha256)
            put("bundle_version", 1)
            put("source_package", HistoryBundleReader.SOURCE_PACKAGE)
            put("source_database", HistoryBundleReader.SOURCE_DATABASE)
            put("source_database_version", HistoryBundleReader.SOURCE_VERSION)
            put("imported_ms", clockMs())
            put("workout_count", receipt.counts.getValue(HistoryStore.WORKOUTS))
            put("hr_count", receipt.counts.getValue(HistoryStore.HR))
            put("bike_count", receipt.counts.getValue(HistoryStore.BIKE))
            put("orphan_hr_count", receipt.orphanHr)
            put("orphan_bike_count", receipt.orphanBike)
            put("undefined_count", receipt.undefinedCount)
            put("manifest_json", receipt.manifest)
            put("undefined_ledger_json", receipt.ledger)
        })
    }

    private fun insertRow(row: HistoryBundleRow, sha: String, projection: HistoryWorkoutProjection?, flags: Long) {
        val values = ContentValues().apply {
            put("session_id", row.key.sessionId)
            put("archive_sha256", sha)
            put("quality_flags", flags)
            put("row_sha256", HistoryBundleReader.sha256(row.raw))
            put("original_row_json", row.raw)
            when (row.store) {
                HistoryStore.WORKOUTS -> {
                    val workout = requireNotNull(projection)
                    put("source_athlete_id", workout.athlete)
                    put("started_ms", workout.started)
                    put("ended_ms", workout.ended)
                    put("intent", workout.intent)
                    put("activity", workout.activity)
                    put("day", workout.day)
                    put("duration_minutes", workout.duration)
                    put("active_ms", workout.active)
                    put("paused_ms", workout.paused)
                    put("cancelled", workout.cancelled?.let { if (it) 1 else 0 })
                }
                HistoryStore.HR -> {
                    put("timestamp_sec", requireNotNull(row.key.second))
                    put("hr", (row.value["hr"] as Number).toDouble())
                }
                HistoryStore.BIKE -> {
                    put("active_sec", requireNotNull(row.key.second))
                    put("source_athlete_id", row.value["athlete_id"].historyString())
                }
            }
        }
        db.insertOrThrow(row.store.table, null, values)
        if (row.store == HistoryStore.WORKOUTS) {
            db.insertOrThrow("imported_workout_preview", null, ContentValues().apply {
                put("session_id", row.key.sessionId)
                put("subtitle", HistoryPresentation.importedSummarySubtitle(row.value["summary"].historyObject()))
            })
        }
    }

    private fun verifyExistingRow(row: HistoryBundleRow, sha: String, flags: Long?) {
        val column = row.store.secondColumn
        val suffix = if (column == null) "" else " AND $column=?"
        val args = if (column == null) arrayOf(row.key.sessionId, sha)
            else arrayOf(row.key.sessionId, sha, requireNotNull(row.key.second).toString())
        db.rawQuery("SELECT row_sha256, original_row_json, quality_flags FROM ${row.store.table} " +
            "WHERE session_id=? AND archive_sha256=?$suffix", args).use {
            historyRequire(it.moveToFirst() && it.getString(0) == HistoryBundleReader.sha256(row.raw) &&
                it.getBlob(1).contentEquals(row.raw) && (flags == null || it.getLong(2) == flags),
                "Stored imported row differs")
        }
    }
}
