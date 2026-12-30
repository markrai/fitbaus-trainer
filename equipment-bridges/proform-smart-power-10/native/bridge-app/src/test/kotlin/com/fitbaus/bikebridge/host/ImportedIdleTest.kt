// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class ImportedIdleTest {
    @Test
    fun excludesOnlyFullyObservedStationarySessions() {
        val observations = (0L until 600).map { IdleObservation(it, "poll-$it", 0.0, 0.0) }
        fun idle(rows: List<IdleObservation>) = ImportedIdlePolicy.stationary(600, rows.asSequence())
        assertTrue(idle(observations))
        assertFalse(idle(emptyList()))
        assertFalse(idle(observations.dropLast(1)))
        assertFalse(idle(observations.map { it.copy(rpm = null) }))
        assertFalse(idle(observations.map { it.copy(sourceId = "same-poll") }))
        assertFalse(idle(observations + observations.first().copy(rpm = 12.0)))
        assertFalse(idle(observations + observations.first().copy(watts = 35.0)))
        assertTrue(idle(observations.map { it.copy(watts = null) }))
    }

    @Test
    fun onlyFreshMeasuredCadenceAndOwnerBoundRowsCanEstablishIdle() {
        val start = 1797868800000L
        val end = start + 600000
        val sample = mapOf("schemaVersion" to 1L, "athleteId" to "phone", "sessionId" to "ride",
            "activeSec" to 1L, "availability" to "fresh", "sourceSampleId" to "poll",
            "observedAt" to java.time.Instant.ofEpochMilli(start + 1000).toString(), "freshnessMs" to 100,
            "cadenceRpm" to mapOf("value" to 0, "source" to "measured", "freshnessMs" to 100))
        val row = mapOf("session_id" to "ride", "athlete_id" to "phone", "active_sec" to 1L, "sample" to sample)
        fun read(fields: Map<*, *>) = ImportedIdlePolicy.observation(row + ("sample" to fields), "ride", "phone", 1, start, end)
        assertEquals(0.0, read(sample)?.rpm)
        assertNull(read(sample - "cadenceRpm")?.rpm)
        assertNull(read(sample + ("cadenceRpm" to mapOf("value" to 0, "source" to "prescribed", "freshnessMs" to 100)))?.rpm)
        assertNull(read(sample + ("availability" to "stale")))
        assertNull(read(sample + ("athleteId" to "other")))
        assertNull(read(sample + ("freshnessMs" to 3000)))
        assertNull(read(sample - "sourceSampleId"))
    }

    @Test
    fun bothAthleteReadersUseSharedIdleAdmissionWithoutDeletingHistory() {
        val host = File("src/main/kotlin/com/fitbaus/bikebridge/host")
        val progression = host.resolve("HistoricalProgressionReader.kt").readText()
        val recommendation = host.resolve("RecommendationHistoryReader.kt").readText()
        assertTrue(progression.indexOf("idleReader.confirmed(") in 0 until progression.indexOf("training.add(volume)"))
        assertTrue(recommendation.contains("idleReader.confirmed("))
        val reader = host.resolve("ImportedIdleReader.kt").readText()
        assertTrue(reader.contains("HistoryQuality.NO_VALID_HR"))
        assertTrue(reader.contains("quality_flags=0"))
        assertFalse(reader.contains("DELETE"))
    }
}
