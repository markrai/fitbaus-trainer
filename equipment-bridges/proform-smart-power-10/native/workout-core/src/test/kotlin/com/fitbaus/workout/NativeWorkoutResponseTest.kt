// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NativeWorkoutResponseTest {
    private val catalog = NativeWorkoutCatalog.loadBundled()
    private fun summary(plan: FrozenWorkoutPlan?, activeMs: Long, early: Long? = null,
        gap: Boolean = false): WorkoutSummary = WorkoutSummary("session", "athlete", 1000,
        1000 + activeMs, activeMs, 0, gap, FinishReason.USER_FINISHED, plan, early)

    @Test
    fun windowsMatchFrozenCatalogIncludingWarmupDetailsAndIntervals() {
        for (plan in catalog.plans) {
            val frozen = catalog.freeze(plan.id)
            val response = requireNotNull(NativeWorkoutResponseDeriver.derive(
                summary(frozen, plan.totalSec * 1000L), emptySequence()))
            assertEquals(plan.totalSec.toLong(), response.phases.sumOf { it.completedDurationSec })
            assertEquals(1.0, response.completionFraction)
            for (phase in response.phases) {
                for (second in phase.activeStartSec until phase.activeEndSec) {
                    assertEquals(plan.phaseAt(second * 1000L)?.phase, phase.phase)
                }
            }
            assertTrue(response.phases.all { it.metrics.isEmpty() })
            assertFalse(response.eligibleForPrescription)
        }
    }

    @Test
    fun responseScalarMatchesPhoneMedianMeanCoverageAndEndSemantics() {
        val scalar = requireNotNull(NativeWorkoutResponseDeriver.summarize(listOf(120.0, 100.0, 140.0, 110.0), 10))
        assertEquals(ResponseScalar(4, 0.4, 117.5, 115.0, 100.0, 140.0, 110.0), scalar)
        assertNull(NativeWorkoutResponseDeriver.summarize(emptyList(), 10))
    }

    @Test
    fun earlyCooldownAndMissingObservationsDoNotInventPowerOrTime() {
        val plan = catalog.freeze("Tuesday:bike-aerobic-base-v1")
        val start = plan.plan.warmSec.toLong()
        val early = (start + 20) * 1000 + 500
        val active = early + 5000
        val result = requireNotNull(NativeWorkoutResponseDeriver.derive(summary(plan, active, early, true), sequenceOf(
            ResponseObservation(start, WorkoutMetric.HR, 125.0, WorkoutEvidenceSource.DIRECT_HR),
            ResponseObservation(start, WorkoutMetric.WATTS, 100.0, WorkoutEvidenceSource.CONTROLLER_REPORTED_WATTS),
            ResponseObservation(start, WorkoutMetric.WATTS, 200.0),
            ResponseObservation(start + 1, WorkoutMetric.HR, 0.0),
            ResponseObservation(start + 2, WorkoutMetric.RESISTANCE, 7.0, WorkoutEvidenceSource.CONTROLLER_REQUESTED_LEVEL_READBACK),
            ResponseObservation(start + 20, WorkoutMetric.HR, 160.0),
            ResponseObservation(start + 21, WorkoutMetric.HR, 120.0),
            ResponseObservation(active / 1000, WorkoutMetric.HR, 190.0),
        )))
        val work = result.phases.single { it.phase.kind == NativePhaseKind.WORK }
        val cooldown = result.phases.last()
        assertEquals(start + 21, cooldown.activeStartSec)
        assertEquals(4L, cooldown.completedDurationSec)
        assertEquals(125.0, work.metrics[WorkoutMetric.HR]?.mean)
        assertEquals(100.0, work.metrics[WorkoutMetric.WATTS]?.mean)
        assertEquals(setOf(WorkoutEvidenceSource.CONTROLLER_REPORTED_WATTS), work.sources[WorkoutMetric.WATTS])
        assertEquals(setOf(WorkoutEvidenceSource.CONTROLLER_REQUESTED_LEVEL_READBACK), work.sources[WorkoutMetric.RESISTANCE])
        assertEquals(120.0, cooldown.metrics[WorkoutMetric.HR]?.mean)
        assertNull(cooldown.metrics[WorkoutMetric.WATTS])
        assertTrue(result.earlyCooldown)
        assertTrue(result.unknownGap)
        assertFalse(result.eligibleForPrescription)
    }

    @Test
    fun freestyleHasNoFabricatedStructuredPhasePlan() {
        assertNull(NativeWorkoutResponseDeriver.derive(summary(null, 60000), emptySequence()))
    }
}
