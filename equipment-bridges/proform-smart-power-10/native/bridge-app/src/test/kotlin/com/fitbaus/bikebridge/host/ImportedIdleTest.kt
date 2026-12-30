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
    fun distinguishesStationaryMovementAndUnverifiedSessions() {
        val observations = (0L until 600).map { IdleObservation(it, "poll-$it", 0.0, 0.0) }
        fun classify(rows: List<IdleObservation>, complete: Boolean = true) =
            ImportedIdlePolicy.classify(600, rows.asSequence(), complete)
        assertEquals(ImportedBikeAdmission.STATIONARY, classify(observations))
        assertEquals(ImportedBikeAdmission.UNVERIFIED, classify(emptyList()))
        assertEquals(ImportedBikeAdmission.UNVERIFIED, classify(observations.dropLast(1)))
        assertEquals(ImportedBikeAdmission.UNVERIFIED, classify(observations.map { it.copy(rpm = null) }))
        assertEquals(ImportedBikeAdmission.UNVERIFIED, classify(observations.map { it.copy(sourceId = "same-poll") }))
        assertEquals(ImportedBikeAdmission.UNVERIFIED, classify(observations, complete = false))
        assertEquals(ImportedBikeAdmission.MOVEMENT, classify(listOf(observations.first().copy(rpm = 12.0))))
        assertEquals(ImportedBikeAdmission.MOVEMENT, classify(listOf(observations.first().copy(rpm = null, watts = 35.0))))
        assertEquals(ImportedBikeAdmission.MOVEMENT, classify(observations + observations.first().copy(rpm = 12.0)))
        assertEquals(ImportedBikeAdmission.MOVEMENT, classify(observations + observations.first().copy(watts = 35.0)))
        assertEquals(ImportedBikeAdmission.STATIONARY, classify(observations.map { it.copy(watts = null) }))
        assertEquals(ImportedBikeAdmission.UNVERIFIED, classify(listOf(observations.first().copy(second = 600, rpm = 12.0))))
    }

    @Test
    fun hrAndNonBikeTrainingDoNotRequireMovementTelemetry() {
        assertFalse(ImportedIdlePolicy.requiresMovement("bike", 0))
        assertTrue(ImportedIdlePolicy.requiresMovement("bike", HistoryQuality.NO_VALID_HR))
        assertFalse(ImportedIdlePolicy.requiresMovement("elliptical", HistoryQuality.NO_VALID_HR))
        assertFalse(ImportedIdlePolicy.requiresMovement(null, HistoryQuality.NO_VALID_HR))
        assertNull(ImportedBikeAdmission.MOVEMENT.exclusionReason)
        assertTrue(requireNotNull(ImportedBikeAdmission.UNVERIFIED.exclusionReason).contains("lacks HR and movement"))
    }

    @Test
    fun unverifiedImportedSessionsCannotInflateWeekWhileTelemetrySupportedRidesRemain() {
        val date = java.time.LocalDate.of(2026, 11, 9)
        val legitimate = HistoricalTrainingRide(date, 87.0, null, null)
        val unverified = HistoricalTrainingRide(date.plusDays(1), 173.0, null, null)
        val candidates = listOf(legitimate to listOf(IdleObservation(1, "poll", 60.0, null)),
            unverified to emptyList())
        val admitted = candidates.filter { (_, samples) ->
            ImportedIdlePolicy.classify(10_380, samples.asSequence(), false).exclusionReason == null
        }.map { it.first }
        val week = HistoricalProgressionPolicy.weeks(admitted).single()
        assertEquals(87.0, week.active)
        assertEquals(1, week.rides)
        assertEquals(1, week.trainingDays)
        assertEquals(87.0, week.longestActive)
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
        assertTrue(progression.indexOf("idleReader.exclusionReason(") in 0 until progression.indexOf("training.add(volume)"))
        assertTrue(recommendation.contains("idleReader.exclusionReason("))
        val reader = host.resolve("ImportedIdleReader.kt").readText()
        assertTrue(reader.contains("HistoryQuality.NO_VALID_HR"))
        assertTrue(reader.contains("quality_flags=0"))
        assertFalse(reader.contains("DELETE"))
    }
}
