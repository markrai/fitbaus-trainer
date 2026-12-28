// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AdaptiveWorkoutPrescriptionTest {
    private val catalog = NativeWorkoutCatalog.loadBundled()
    private val base = catalog.freeze("Tuesday:bike-aerobic-base-v1")

    private fun evidence(hr: Double, level: Int = 8, origin: AdaptiveEvidenceOrigin = AdaptiveEvidenceOrigin.NATIVE,
        intensity: String = "aerobic_base", ended: Long = 1000): AdaptiveResponseEvidence =
        AdaptiveResponseEvidence("ride-$ended", ended, intensity, origin, hr, level, 105.0)

    @Test
    fun frozenPlanAppliesBoundedTargetsAndRoundTripsWithReceipt() {
        val adapted = AdaptiveWorkoutPrescription.freeze(base, listOf(evidence(110.0, 6)))
        val receipt = requireNotNull(adapted.adaptiveReceipt)
        assertEquals(-5, receipt.targetShift)
        assertEquals(7, receipt.initialResistance)
        assertEquals(110, receipt.min)
        assertEquals(125, receipt.max)
        assertEquals(base.plan.totalSec, adapted.plan.totalSec)
        assertEquals(base.sourceSha256, adapted.sourceSha256)
        assertEquals(base.plan.phases.filter { it.phaseId != "sustain" },
            adapted.plan.phases.filter { it.phaseId != "sustain" })
        assertEquals(110, adapted.phaseAt(base.plan.warmSec * 1000L, null)?.phase?.heartRate?.min)
        assertEquals(adapted, FrozenWorkoutPlan(adapted.payload))
        assertEquals(receipt, FrozenWorkoutPlan(adapted.payload).adaptiveReceipt)
        assertTrue(receipt.explanation.contains("reported W"))
        assertThrows(IllegalArgumentException::class.java) {
            FrozenWorkoutPlan(adapted.payload.replace("110–125\t110\t125", "111–126\t111\t126"))
        }
    }

    @Test
    fun unsupportedPhasesMissingEvidenceAndUnchangedTargetsUseStandardPlan() {
        assertEquals(base, AdaptiveWorkoutPrescription.freeze(base, emptyList()))
        assertEquals(base, AdaptiveWorkoutPrescription.freeze(base, listOf(evidence(123.0))))
        assertEquals(base, AdaptiveWorkoutPrescription.freeze(base, listOf(evidence(150.0, intensity = "threshold"))))
        for (id in listOf("Monday", "Friday:A", "Friday:B", "Sunday")) {
            val plan = catalog.freeze(id)
            assertEquals(plan, AdaptiveWorkoutPrescription.freeze(plan, listOf(evidence(100.0, 5))))
        }
        assertNull(base.adaptiveReceipt)
    }

    @Test
    fun nativeStartingIncreaseRequiresFreshHeartRateAndIsLimitedToOneLevel() {
        val adapted = AdaptiveWorkoutPrescription.freeze(base, listOf(evidence(122.0, 12)))
        val phase = requireNotNull(AdaptiveWorkoutPrescription.phase(adapted.plan))
        val receipt = requireNotNull(adapted.adaptiveReceipt)
        assertEquals(9, receipt.initialResistance)
        assertEquals(9, AdaptiveWorkoutPrescription.initialResistance(receipt, phase, 120))
        assertEquals(8, AdaptiveWorkoutPrescription.initialResistance(receipt, phase, null))
        assertEquals(8, AdaptiveWorkoutPrescription.initialResistance(receipt, phase, 160))
        assertNull(AdaptiveWorkoutPrescription.initialResistance(receipt, adapted.plan.phases.first(), 120))
        val historical = AdaptiveWorkoutPrescription.freeze(base,
            listOf(evidence(119.0, 12, AdaptiveEvidenceOrigin.HISTORICAL_REPORTED)))
        assertEquals(8, historical.adaptiveReceipt?.initialResistance)
        assertTrue(requireNotNull(historical.adaptiveReceipt).max <= 130)
    }

    @Test
    fun nativeResponseTakesPrecedenceAndHigherRecordedHrDoesNotRaiseTarget() {
        val high = evidence(140.0, 10)
        val older = evidence(112.0, 6, ended = 500)
        val newerHistorical = evidence(105.0, 5, AdaptiveEvidenceOrigin.HISTORICAL_REPORTED, ended = 2000)
        val result = AdaptiveWorkoutPrescription.freeze(base, listOf(older, newerHistorical, high))
        val receipt = requireNotNull(result.adaptiveReceipt)
        assertEquals(high, receipt.evidence)
        assertEquals(0, receipt.targetShift)
        assertEquals(7, receipt.initialResistance)
        assertEquals(130, receipt.max)
        assertEquals(result, AdaptiveWorkoutPrescription.freeze(base, listOf(high, newerHistorical, older)))
    }

    @Test
    fun seedChangesOnlyInitialWorkLoadAndPreservesExistingActuationBounds() {
        val input = BaselineGuidanceInput("sustain", NativePhaseKind.WORK, 0, 600, "aerobic_base",
            115, 130, emptyList(), initialWorkResistance = 7)
        val standard = ProFormBaselineGuidance.recommend(input.copy(initialWorkResistance = null), BaselineGuidanceState())
        val personalized = ProFormBaselineGuidance.recommend(input, BaselineGuidanceState())
        assertEquals(8, standard.resistance)
        assertEquals(7, personalized.resistance)
        val held = ProFormBaselineGuidance.recommend(input.copy(elapsedSeconds = 1, initialWorkResistance = 9),
            personalized.state)
        assertEquals(7, held.resistance)
        assertThrows(IllegalArgumentException::class.java) { input.copy(initialWorkResistance = 16) }
        assertThrows(IllegalArgumentException::class.java) { input.copy(kind = NativePhaseKind.COOLDOWN) }
    }
}
