// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PassiveFitnessTest {
    private fun scalar(value: Double, coverage: Double = 1.0, spread: Double = 4.0): ResponseScalar =
        ResponseScalar((600 * coverage).toInt(), coverage, value, value, value - spread, value + spread, value)

    private fun phase(watts: Double = 200.0, hr: Double = 150.0, source: String = "measured_watts") =
        PassivePhase("work", "threshold", 600, 600, scalar(hr), scalar(watts), scalar(72.0), source)

    private fun trajectory(watts: List<Double>, source: String = "measured_watts", hr: Double = 150.0) =
        watts.flatMapIndexed { index, value ->
            PassiveFitness.qualify("session-${index + 1}", "2026-01-${(index + 1).toString().padStart(2, '0')}T12:10:00.000Z",
                false, 1.0, 1.0, 1.0, listOf(phase(value, hr, source))).observations
        }

    @Test
    fun sharedPhoneFixtureMatchesGuardedTrendAndEvidenceDigest() {
        val rows = requireNotNull(javaClass.getResourceAsStream("/v2/replay.tsv"))
            .bufferedReader().use { it.readLines().drop(1) }
        for (row in rows) {
            val fields = row.split('\t')
            val (name, watts, source, baseline, guarded) = fields
            val result = PassiveFitness.rebuild(trajectory(watts.split(',').map { it.toDouble() }, source))
            if (baseline == "-") {
                assertNull(result, name)
                continue
            }
            val trend = requireNotNull(result) { name }
            assertEquals(baseline.toDouble(), trend.baselineWatts, name)
            assertEquals(guarded.toDouble(), trend.guardedWatts, name)
            assertEquals(fields[5].toDouble(), trend.changePercent, name)
            assertEquals(fields[6], trend.quality, name)
            assertEquals(fields[7], trend.digest, name)
            assertFalse(trend.eligibleForPrescription)
        }
    }

    @Test
    fun qualificationRetainsOriginalCoverageAndStabilityGates() {
        val valid = phase()
        assertNull(PassiveFitness.phaseReason(valid))
        assertEquals("phase_too_short", PassiveFitness.phaseReason(valid.copy(completedSec = 479)))
        assertEquals("low_phase_completion", PassiveFitness.phaseReason(valid.copy(completedSec = 500)))
        assertEquals("low_phase_hr_coverage", PassiveFitness.phaseReason(valid.copy(hr = scalar(150.0, 0.79))))
        assertEquals("unsupported_workload_provenance", PassiveFitness.phaseReason(valid.copy(workloadSource = "controller_reported")))
        assertEquals("low_phase_workload_coverage", PassiveFitness.phaseReason(valid.copy(
            workloadSource = "calibrated_watts", watts = scalar(200.0, 0.89))))
        assertEquals("unstable_hr", PassiveFitness.phaseReason(valid.copy(hr = scalar(150.0, spread = 25.0))))
        assertEquals("unstable_workload", PassiveFitness.phaseReason(valid.copy(watts = scalar(200.0, spread = 40.0))))
        assertEquals("missing_or_unstable_cadence", PassiveFitness.phaseReason(valid.copy(cadence = null)))
        assertEquals(setOf("low_session_hr_coverage"), PassiveFitness.qualify("s", "2026-01-01T12:10:00.000Z",
            false, 1.0, 0.74, 1.0, listOf(valid)).reasons)
    }

    @Test
    fun datesBinsOwnershipOfEvidenceAndDeletionDoNotCreateAnUnsupportedTrend() {
        val rows = trajectory(listOf(200.0, 201.0, 202.0, 203.0))
        val trend = requireNotNull(PassiveFitness.rebuild(rows))
        assertEquals(trend, PassiveFitness.rebuild((rows + rows).reversed()))
        assertNull(PassiveFitness.rebuild(rows.dropLast(1)))
        assertNull(PassiveFitness.rebuild(rows, rows.first().observedAt))
        assertNull(PassiveFitness.rebuild(rows.map { it.copy(observedAt = rows.first().observedAt) }))
        assertNull(PassiveFitness.rebuild(rows.mapIndexed { index, row ->
            row.copy(hr = if (index < 2) 151.0 else 152.0)
        }))
        assertTrue(trend.recentSessionIds.size <= 16)
    }
}
