// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class HistoricalProfileOverviewTest {
    private fun summary(version: Int = 3, candidate: Boolean = true, characterized: Boolean = true): Map<*, *> {
        val band = if (candidate) ""","candidatePower":{"minWatts":90,"maxWatts":110}""" else ""
        val shadowOutcome = if (candidate) "candidate" else "fallback"
        val outcome = if (characterized) "characterized" else "not_candidate"
        val raw = """
            {"athlete_id":"phone","external_session_id":"ride","day":"Tuesday","activity":"bike",
             "workout_response":{"schemaVersion":1,"athleteId":"phone","sessionId":"ride"},
             "shadow_prescription_evaluation":{"schemaVersion":1,"resolver":{"id":"personalized-prescription-resolver","version":1},
              "mode":"shadow","activationEligible":false,"athleteId":"phone","workoutSelector":"Tuesday",
              "workoutIntent":"threshold","activity":"bike","resolvedAt":"2026-12-01T12:00:00.000Z",
              "phases":[{"phaseId":"sustain","kind":"work","intensityId":"threshold","outcome":"$shadowOutcome"$band}]},
             "shadow_prescription_characterization":{"schemaVersion":$version,
              "characterizer":{"id":"personalized-prescription-characterization","version":$version},
              "mode":"diagnostic","activationEligible":false,"athleteId":"phone","workoutSessionId":"ride",
              "workoutSelector":"Tuesday","workoutIntent":"threshold","activity":"bike",
              "sourceShadow":{"resolverId":"personalized-prescription-resolver","resolverVersion":1,
               "shadowSchemaVersion":1,"resolvedAt":"2026-12-01T12:00:00.000Z"},
              "phases":[{"phaseId":"sustain","kind":"work","intensityId":"threshold",
               "shadowOutcome":"$shadowOutcome","characterizationOutcome":"$outcome"$band}]}}
        """.trimIndent()
        return HistoryJson.parse(raw.toByteArray()).historyObject()
    }

    @Test
    fun distinguishesRecordedFromCharacterizedReportedEvidenceAcrossVersions() {
        for (version in 1..3) {
            assertEquals(ReportedEvaluation.CHARACTERIZED, HistoricalPersonalization.evaluation(summary(version), "phone", "ride"))
        }
        assertEquals(ReportedEvaluation.RECORDED, HistoricalPersonalization.evaluation(
            summary(candidate = false, characterized = false), "phone", "ride"))
        assertEquals(ReportedEvaluation.RECORDED, HistoricalPersonalization.evaluation(
            summary(characterized = false), "phone", "ride"))
        assertEquals(ReportedEvaluation.MISSING, HistoricalPersonalization.evaluation(emptyMap<String, Any>(), "phone", "ride"))
        assertNotNull(HistoricalPersonalization.shadow(summary(), "phone"))
        assertNull(HistoricalPersonalization.shadow(summary(), "other"))
    }

    @Test
    fun rejectsUnsupportedVersionOwnershipAndSourceMismatch() {
        val row = summary()
        assertEquals(ReportedEvaluation.UNSUPPORTED, HistoricalPersonalization.evaluation(summary(4), "phone", "ride"))
        assertEquals(ReportedEvaluation.UNSUPPORTED, HistoricalPersonalization.evaluation(row, "other", "ride"))
        assertEquals(ReportedEvaluation.UNSUPPORTED, HistoricalPersonalization.evaluation(row, "phone", "other"))
        assertEquals(ReportedEvaluation.UNSUPPORTED, HistoricalPersonalization.evaluation(row - "workout_response", "phone", "ride"))
        assertEquals(ReportedEvaluation.UNSUPPORTED, HistoricalPersonalization.evaluation(row - "shadow_prescription_evaluation", "phone", "ride"))
        assertEquals(ReportedEvaluation.UNSUPPORTED, HistoricalPersonalization.evaluation(
            summary(candidate = false, characterized = true), "phone", "ride"))
        val record = row["shadow_prescription_characterization"].historyObject()
        val source = record["sourceShadow"].historyObject()
        val wrongSource = record + ("sourceShadow" to (source + ("resolvedAt" to "other")))
        assertEquals(ReportedEvaluation.UNSUPPORTED, HistoricalPersonalization.evaluation(
            row + ("shadow_prescription_characterization" to wrongSource), "phone", "ride"))
        val phases = record["phases"].historyArray()
        val wrongBand = phases.single().historyObject() + ("candidatePower" to mapOf("minWatts" to 90, "maxWatts" to 120))
        assertEquals(ReportedEvaluation.UNSUPPORTED, HistoricalPersonalization.evaluation(
            row + ("shadow_prescription_characterization" to (record + ("phases" to listOf(wrongBand)))), "phone", "ride"))
    }
}
