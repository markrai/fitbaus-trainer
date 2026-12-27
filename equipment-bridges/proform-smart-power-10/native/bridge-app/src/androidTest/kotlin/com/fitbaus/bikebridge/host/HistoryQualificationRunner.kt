// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import com.fitbaus.workout.WorkoutClock
import com.fitbaus.workout.WorkoutCoordinator
import com.fitbaus.workout.WorkoutResult
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@Suppress("DEPRECATION")
class HistoryQualificationRunner : Instrumentation() {
    private var expectedSha: String? = null

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        expectedSha = arguments?.getString("expectedSha")
        start()
    }

    override fun onStart() {
        val result = Bundle()
        try {
            check(!BuildConfig.PRODUCTION_IDENTITY && BuildConfig.DEBUG)
            check(targetContext.packageName == "com.fitbaus.bikebridge.native")
            val sha = requireNotNull(expectedSha)
            val archive = File(targetContext.filesDir, "history-qualification.zip")
            check(HistoryBundleReader.archiveSha(archive) == sha)
            val name = "history-qualification-${UUID.randomUUID()}.db"
            // SQLiteOpenHelper only implements AutoCloseable from API 29, so use {} fails on the console.
            val store = NativeWorkoutDatabase(targetContext, name)
            try {
                var elapsed = 0L
                val coordinator = WorkoutCoordinator(store, { "qualification-native" },
                    { WorkoutClock(elapsed, 1000L + elapsed) }, { true })
                check(coordinator.restore() == WorkoutResult.APPLIED)
                check(coordinator.start() == WorkoutResult.APPLIED)
                check(runCatching { store.importHistory(archive, sha) }.isFailure)
                elapsed = 60_000L
                check(coordinator.finish("qualification-native") == WorkoutResult.APPLIED)
                val baseline = store.history(0)
                check(baseline.size == 1)
                check(runCatching { store.importHistory(archive, "0".repeat(64)) }.isFailure)
                val imported = store.importHistory(archive, sha)
                check(imported.outcome == HistoryImportOutcome.IMPORTED)
                val repeated = store.importHistory(archive, sha)
                check(repeated.outcome == HistoryImportOutcome.ALREADY_IMPORTED)
                val expectedCount = imported.receipt.counts.getValue(HistoryStore.WORKOUTS) + 1
                var offset = 0
                val keys = HashSet<HistoryKey>()
                while (true) {
                    val page = store.unifiedHistory(offset, 20)
                    if (page.isEmpty()) break
                    check(page.all { keys.add(it.key) })
                    offset += page.size
                }
                check(keys.size.toLong() == expectedCount)
                check(store.nativeWorkout(HistoryKey(HistoryOrigin.NATIVE, "qualification-native")) == baseline.single())
                check(store.history(0) == baseline)
                val before = receiptCount(store)
                val conflicting = File.createTempFile("history-conflict-", ".zip", targetContext.filesDir)
                try {
                    ZipFile(archive).use { original ->
                        ZipOutputStream(conflicting.outputStream()).use { output ->
                            output.setComment("Synthetic archive identity conflict")
                            val entries = original.entries()
                            while (entries.hasMoreElements()) {
                                val entry = entries.nextElement()
                                output.putNextEntry(ZipEntry(entry.name))
                                original.getInputStream(entry).use { it.copyTo(output) }
                                output.closeEntry()
                            }
                        }
                    }
                    val conflictSha = HistoryBundleReader.archiveSha(conflicting)
                    check(conflictSha != sha)
                    if (imported.receipt.counts.values.any { it > 0 }) {
                        check(runCatching { store.importHistory(conflicting, conflictSha) }.isFailure)
                    }
                } finally {
                    conflicting.delete()
                }
                check(receiptCount(store) == before)
                check(store.history(0) == baseline)
                check(store.importHistory(archive, sha).outcome == HistoryImportOutcome.ALREADY_IMPORTED)
                store.readableDatabase.rawQuery("PRAGMA foreign_key_check", null).use { check(!it.moveToFirst()) }
                store.readableDatabase.rawQuery("PRAGMA integrity_check", null).use {
                    check(it.moveToFirst() && it.getString(0) == "ok")
                }
                store.readableDatabase.rawQuery("SELECT COUNT(*) FROM history_athlete_link", null).use {
                    check(it.moveToFirst() && it.getLong(0) == 0L)
                }
                result.putString("database", name)
                result.putLong("workouts", imported.receipt.counts.getValue(HistoryStore.WORKOUTS))
                result.putLong("hr_rows", imported.receipt.counts.getValue(HistoryStore.HR))
                result.putLong("bike_rows", imported.receipt.counts.getValue(HistoryStore.BIKE))
                result.putLong("orphan_hr", imported.receipt.orphanHr)
                result.putLong("orphan_bike", imported.receipt.orphanBike)
                result.putLong("undefined_count", imported.receipt.undefinedCount)
                result.putString("archive_sha256", sha)
            } finally {
                store.close()
            }
            result.putString("status", "ISOLATED_HISTORY_IMPORT_PASS")
            finish(Activity.RESULT_OK, result)
        } catch (error: Exception) {
            result.putString("status", "ISOLATED_HISTORY_IMPORT_FAIL")
            result.putString("error_type", error.javaClass.simpleName)
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private fun receiptCount(store: NativeWorkoutDatabase): Long =
        store.readableDatabase.rawQuery("SELECT COUNT(*) FROM history_import_receipt", null).use {
            check(it.moveToFirst())
            it.getLong(0)
        }
}
