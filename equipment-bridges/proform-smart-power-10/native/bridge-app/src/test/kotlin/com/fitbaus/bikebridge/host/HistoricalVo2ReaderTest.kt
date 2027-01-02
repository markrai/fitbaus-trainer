// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HistoricalVo2ReaderTest {
    private fun summary(): Map<String, Any> {
        val stages = listOf(100, 125, 150).mapIndexed { index, watts ->
            val hr = 120 + index * 10
            mapOf("stage_id" to "stage:${index + 1}", "active_start_sec" to (300 + 180 * index).toLong(),
                "active_end_sec" to (480 + 180 * index).toLong(), "status" to "accepted",
                "nominal_duration_sec" to 180L, "actual_duration_sec" to 180L,
                "calibrated_watts_at_70rpm" to watts,
                "hr" to mapOf("sample_count" to 120L, "minute_2_mean_bpm" to hr,
                    "minute_3_mean_bpm" to hr, "final_two_window_delta_bpm" to 0, "steady_state_bpm" to hr),
                "workload" to mapOf("source" to "measured_watts", "estimator_watts" to watts,
                    "calibrated_watts_at_70rpm" to watts, "measured_watts_sample_count" to 90L,
                    "measured_watts_median" to watts, "measured_cadence_sample_count" to 90L,
                    "measured_cadence_median_rpm" to 70, "cadence_in_band_ratio" to 1,
                    "watts_measured" to true, "cadence_measured" to true))
        }
        return mapOf(
            "vo2_evidence" to mapOf("schema_version" to 2L, "active_duration_sec" to 1140L,
                "protocol" to mapOf("protocol_id" to "bike-submax-70rpm", "protocol_version" to 3L,
                    "prescribed_cadence_rpm" to 70L, "stages" to stages)),
            "vo2_assessment" to mapOf("schema_version" to 2L, "estimator_version" to 2L,
                "estimator_id" to "bike-submax-linear-hr-workload", "status" to "estimated",
                "estimate_ml_kg_min" to 40.75, "fit_quality" to "high",
                "accepted_stage_count" to 3L, "eligible_stage_count" to 3L,
                "reason_codes" to emptyList<String>(), "stages_used" to listOf("stage:1", "stage:2", "stage:3"),
                "input_snapshot" to mapOf("age_years" to 40, "weight_kg" to 80,
                    "protocol_id" to "bike-submax-70rpm", "protocol_version" to 3L),
                "diagnostics" to mapOf("slope" to 0.4, "intercept" to 80, "r_squared" to 1, "predicted_max_watts" to 250)))
    }

    @Test
    fun replayAgreesWithoutPromotingAReportedEstimate() {
        val result = requireNotNull(HistoricalVo2Reader.replay(summary()))
        assertEquals(Vo2ReplayStatus.AGREES, result.status)
        assertTrue(result.message.contains("estimator agrees"))
        assertTrue(result.message.contains("physical calibration remain unverified"))
    }

    @Test
    fun missingAndUnsupportedEvidenceAreNotSilentlyRecomputed() {
        assertNull(HistoricalVo2Reader.replay(emptyMap<String, Any>()))
        val raw = summary()
        assertTrue(requireNotNull(HistoricalVo2Reader.replay(raw - "vo2_evidence")).message.contains("missing or inconsistent"))
        assertTrue(requireNotNull(HistoricalVo2Reader.replay(raw + ("vo2_assessment" to
            ((raw["vo2_assessment"] as Map<*, *>) + ("estimator_version" to 1L))))).message.contains("unsupported"))
        assertTrue(requireNotNull(HistoricalVo2Reader.replay(raw + ("vo2_assessment" to
            ((raw["vo2_assessment"] as Map<*, *>) + ("estimate_ml_kg_min" to 90.0))))).message.contains("differs"))
    }

    @Test
    fun projectionPreservesReportAndRejectsForeignIdentity() {
        val raw = summary() + mapOf("athlete_id" to "owner", "external_session_id" to "session")
        val observation = requireNotNull(HistoricalVo2Projection.observation(raw, "owner", "session", 1000))
        assertEquals(40.75, observation.reportedEstimate)
        assertEquals(3, observation.protocolVersion)
        assertEquals(Vo2ReplayStatus.AGREES, observation.replay)
        assertNull(HistoricalVo2Projection.observation(raw, "other", "session", 1000))
        assertNull(HistoricalVo2Projection.observation(raw, "owner", "other", 1000))
        assertNull(HistoricalVo2Projection.observation(raw, null, "session", 1000))
        val mismatch = raw + ("vo2_assessment" to ((raw["vo2_assessment"] as Map<*, *>) + ("estimate_ml_kg_min" to 90.0)))
        val report = requireNotNull(HistoricalVo2Projection.observation(mismatch, "owner", "session", 1000))
        assertEquals(90.0, report.reportedEstimate)
        assertEquals(Vo2ReplayStatus.DIFFERS, report.replay)
    }

}
