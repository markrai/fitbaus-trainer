// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.json.JSONObject

class HistoryBundleReaderTest {
    private val workout = """{"session_id":"test","startedAt":"2026-01-01T00:00:00Z","endedAt":"2026-01-01T00:01:00Z","summary":{"external_session_id":"test","startedAt":"2026-01-01T00:00:00Z","endedAt":"2026-01-01T00:01:00Z","duration_minutes":1,"primary_zone":1,"unknown":{"x":[1,2.5,null]}}}"""
    private val hr = """{"session_id":"test","timestamp_sec":4,"hr":0}"""
    private val orphan = """{"session_id":"orphan","timestamp_sec":1,"hr":101}"""
    private val bike = """{"session_id":"test","active_sec":70,"athlete_id":"a","sample":{"sessionId":"test","activeSec":70,"athleteId":"a","observedAt":"2026-01-01T00:01:10Z","availability":"fresh"}}"""
    private val ledger = """[{"store":"workouts","key":"test","path":["summary","optional"]}]"""

    private fun withArchive(workouts: String = "$workout\n", hrs: String = "$hr\n$orphan\n",
        bikes: String = "$bike\n", undefined: String = ledger, changedManifest: (JSONObject) -> Unit = {},
        extra: Boolean = false, action: (File, String) -> Unit) {
        val data = linkedMapOf(
            "workouts.ndjson" to workouts.toByteArray(),
            "hr_samples.ndjson" to hrs.toByteArray(),
            "ordinary_bike_telemetry.ndjson" to bikes.toByteArray(),
            "undefined-properties.json" to undefined.toByteArray(),
        )
        val members = JSONObject()
        for ((name, bytes) in data) members.put(name, JSONObject().put("bytes", bytes.size)
            .put("sha256", HistoryBundleReader.sha256(bytes)))
        val manifest = JSONObject()
            .put("format", "fitbaus-workout-history").put("schema_version", 1)
            .put("source", JSONObject().put("package_id", HistoryBundleReader.SOURCE_PACKAGE)
                .put("database", HistoryBundleReader.SOURCE_DATABASE).put("database_version", 3))
            .put("counts", JSONObject().put("workouts", 1).put("hr_samples", 2).put("ordinary_bike_telemetry", 1))
            .put("members", members).put("undefined_properties_omitted", 1)
            .put("orphan_hr_rows", 1).put("orphan_bike_rows", 0)
        changedManifest(manifest)
        val file = Files.createTempFile("fitbaus-test", ".zip").toFile()
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                for ((name, bytes) in data + ("manifest.json" to manifest.toString().toByteArray())) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
                if (extra) {
                    zip.putNextEntry(ZipEntry("../extra"))
                    zip.closeEntry()
                }
            }
            action(file, HistoryBundleReader.archiveSha(file))
        } finally {
            file.delete()
        }
    }

    @Test
    fun preservesEveryRecordAndLedgerWhileStreaming() {
        withArchive(workouts = "$workout\r\n") { file, sha ->
            val rows = mutableListOf<HistoryBundleRow>()
            var header = false
            val result = HistoryBundleReader.read(file, sha, onHeader = { header = true }) {
                assertTrue(header)
                rows.add(it)
            }
            assertEquals(4, rows.size)
            assertEquals(1L, result.orphanHr)
            assertEquals(1L, result.undefinedCount)
            assertArrayEquals(ledger.toByteArray(), result.ledger)
            assertArrayEquals(workout.toByteArray(), rows.first().raw)
            assertArrayEquals(orphan.toByteArray(), rows[2].raw)
        }
    }

    @Test
    fun rejectsWrongArchiveDigestAndUnexpectedMembers() {
        withArchive { file, _ ->
            assertThrows(HistoryFormatException::class.java) {
                HistoryBundleReader.read(file, "0".repeat(64)) {}
            }
        }
        withArchive(extra = true) { file, sha ->
            assertThrows(HistoryFormatException::class.java) { HistoryBundleReader.read(file, sha) {} }
        }
    }

    @Test
    fun rejectsBadManifestCountsAndDigests() {
        withArchive(changedManifest = { it.put("orphan_hr_rows", 0) }) { file, sha ->
            assertThrows(HistoryFormatException::class.java) { HistoryBundleReader.read(file, sha) {} }
        }
        withArchive(changedManifest = {
            it.getJSONObject("members").getJSONObject("workouts.ndjson").put("sha256", "0".repeat(64))
        }) { file, sha ->
            assertThrows(HistoryFormatException::class.java) { HistoryBundleReader.read(file, sha) {} }
        }
    }

    @Test
    fun rejectsIncorrectIdentityAndLedgerPath() {
        withArchive(workouts = workout.replace("\"external_session_id\":\"test\"", "\"external_session_id\":\"other\"") + "\n") { file, sha ->
            assertThrows(HistoryFormatException::class.java) { HistoryBundleReader.read(file, sha) {} }
        }
        withArchive(undefined = ledger.replace("\"optional\"", "\"duration_minutes\"")) { file, sha ->
            assertThrows(HistoryFormatException::class.java) { HistoryBundleReader.read(file, sha) {} }
        }
    }

    @Test
    fun rejectsInvalidJsonAndNonIntegerKeys() {
        for (value in listOf("""{"a":1,"a":2}""", """{"a":NaN}""", """{"a":01}""",
            """{"a":1e999}""", """{"a":true,}""", """{"a":1} extra""", """{"a":'x'}""")) {
            assertThrows(HistoryFormatException::class.java) { HistoryJson.parse(value.toByteArray()) }
        }
        withArchive(hrs = hr.replace("\"timestamp_sec\":4", "\"timestamp_sec\":4.0") + "\n$orphan\n") { file, sha ->
            assertThrows(HistoryFormatException::class.java) { HistoryBundleReader.read(file, sha) {} }
        }
    }

    @Test
    fun explicitHistoricalTimingIsUsedButConflictingSourcesStayUnknown() {
        fun project(extra: String): HistoryWorkoutProjection {
            val text = workout.replace("\"primary_zone\":1", "\"primary_zone\":1,$extra")
            val bytes = text.toByteArray()
            return HistoryWorkoutProjection(HistoryBundleRow(HistoryStore.WORKOUTS,
                HistoryRowKey("test", null), bytes, HistoryJson.parse(bytes).historyObject()))
        }
        val explicit = project(""" "vo2_evidence":{"schema_version":2,"active_duration_sec":40,"paused_duration_sec":20} """)
        assertEquals(40_000L, explicit.active)
        assertEquals(20_000L, explicit.paused)
        val conflict = project(""" "vo2_evidence":{"schema_version":2,"active_duration_sec":40},"open_ended_timing":{"active_sec":30} """)
        assertEquals(null, conflict.active)
        assertTrue(conflict.flags and HistoryQuality.INVALID_TIMING != 0L)
    }

    @Test
    fun projectsUnknownTimingAndFlagsWithoutChangingOriginalEvidence() {
        withArchive { file, sha ->
            var projection: HistoryWorkoutProjection? = null
            HistoryBundleReader.read(file, sha) { row ->
                when {
                    row.store == HistoryStore.WORKOUTS -> projection = HistoryWorkoutProjection(row)
                    row.key.sessionId == "orphan" -> assertEquals(HistoryQuality.ORPHAN,
                        HistoryWorkoutProjection.orphanFlags(row))
                    row.store == HistoryStore.HR -> assertEquals(HistoryQuality.INVALID_HR,
                        requireNotNull(projection).sampleFlags(row))
                    else -> assertEquals(HistoryQuality.OUTSIDE_DURATION,
                        requireNotNull(projection).sampleFlags(row))
                }
            }
            val result = requireNotNull(projection)
            assertEquals(null, result.active)
            assertEquals(null, result.athlete)
            val flags = result.finishFlags()
            assertTrue(flags and HistoryQuality.NO_VALID_HR != 0L)
            assertTrue(flags and HistoryQuality.UNVERIFIED_ZONES != 0L)
            assertTrue(flags and HistoryQuality.UNKNOWN_ACTIVE_TIME != 0L)
            assertFalse(flags and HistoryQuality.LONG_SESSION != 0L)
        }
    }
}
