// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AdaptivePerformanceProgressionTest {
    private val catalog = NativeWorkoutCatalog.loadBundled()
    private val base = catalog.freeze("Tuesday:bike-aerobic-base-v1")

    private fun attempt(id: String, ended: Long, planned: Int = 3600, completed: Long = planned.toLong(),
        hr: Double = 123.0, resistance: Int = 8, min: Int = 115, max: Int = 130,
        seed: Int = 8, valid: Boolean = true, planId: String = base.plan.id): AdaptiveTrainingAttempt =
        AdaptiveTrainingAttempt(planId, id, ended, planned, completed, min, max, seed,
            if (valid) AdaptiveResponseEvidence(id, ended, "aerobic_base", AdaptiveEvidenceOrigin.NATIVE,
                hr, resistance, 105.0) else null)

    private fun freeze(vararg attempts: AdaptiveTrainingAttempt): FrozenWorkoutPlan =
        AdaptiveWorkoutPrescription.freeze(base, attempts.mapNotNull { it.response }, attempts.toList())

    @Test
    fun twoComparableResponsesExtendWorkWithoutChangingIntensityAndRoundTrip() {
        val older = attempt("first", 1000)
        val recent = attempt("second", 2000)
        val adapted = freeze(recent, older)
        val receipt = requireNotNull(adapted.adaptiveReceipt)
        val decision = requireNotNull(receipt.progression)
        assertEquals("adaptive-performance-v2", receipt.algorithm)
        assertEquals(AdaptiveDurationDecision.EXTEND, decision.decision)
        assertEquals("first", decision.corroboratingSessionId)
        assertEquals(3780, adapted.plan.sustainSec)
        assertEquals(base.plan.totalSec + 180, adapted.plan.totalSec)
        assertEquals(base.plan.warmSec, adapted.plan.warmSec)
        assertEquals(base.plan.coolSec, adapted.plan.coolSec)
        assertEquals(base.plan.phases, adapted.plan.phases)
        assertEquals(8, receipt.initialResistance)
        assertEquals(0, receipt.targetShift)
        assertEquals(adapted, FrozenWorkoutPlan(adapted.payload))
        assertEquals(receipt, FrozenWorkoutPlan(adapted.payload).adaptiveReceipt)
        assertEquals(adapted, freeze(older, recent))
        assertEquals(NativePhaseKind.WORK, adapted.phaseAt(base.scheduledCooldownMs, null)?.phase?.kind)
        assertEquals(NativePhaseKind.COOLDOWN, adapted.phaseAt(adapted.scheduledCooldownMs, null)?.phase?.kind)
        assertThrows(IllegalArgumentException::class.java) {
            FrozenWorkoutPlan(adapted.payload.replace("\t3780\t300\n", "\t3840\t300\n"))
        }
    }

    @Test
    fun newDurationNeedsItsOwnComparableResponseAndStopsAtCatalogCeiling() {
        val old = attempt("first", 1000)
        val firstExtended = attempt("extended", 2000, planned = 3780)
        assertEquals(3780, freeze(old, firstExtended).plan.sustainSec)
        val secondExtended = attempt("extended2", 3000, planned = 3780)
        assertEquals(3960, freeze(firstExtended, secondExtended).plan.sustainSec)
        val cap1 = attempt("cap1", 4000, planned = 3960)
        val cap2 = attempt("cap2", 5000, planned = 3960)
        val capped = freeze(cap1, cap2)
        assertEquals(3960, capped.plan.sustainSec)
        assertEquals(AdaptiveDurationDecision.HOLD, capped.adaptiveReceipt?.progression?.decision)
    }

    @Test
    fun earlyFinishWithElevatedHrShortensButUnexplainedEarlyFinishOnlyHolds() {
        val high = attempt("high", 2000, completed = 1800, hr = 137.0, min = 110, max = 125, seed = 9, resistance = 9)
        val shorter = freeze(high)
        assertEquals(3420, shorter.plan.sustainSec)
        assertEquals(AdaptiveDurationDecision.SHORTEN, shorter.adaptiveReceipt?.progression?.decision)
        assertEquals(-5, shorter.adaptiveReceipt?.targetShift)
        assertEquals(8, shorter.adaptiveReceipt?.initialResistance)
        val early = attempt("early", 3000, completed = 1800)
        assertEquals(3600, freeze(early).plan.sustainSec)
        assertEquals(AdaptiveDurationDecision.HOLD, freeze(early).adaptiveReceipt?.progression?.decision)
        val floor = attempt("floor", 4000, planned = 2880, completed = 1000, hr = 140.0)
        assertEquals(2880, freeze(floor).plan.sustainSec)
    }

    @Test
    fun mismatchedPlanTargetsLoadAndMissingRecentEvidenceDoNotExtend() {
        val old = attempt("old", 1000)
        val recent = attempt("recent", 2000)
        for (other in listOf(
            recent.copy(planId = "Saturday:bike-aerobic-volume-v1"),
            attempt("different-hr", 2000, min = 110, max = 125),
            attempt("different-level", 2000, resistance = 9),
            attempt("partial", 2000, completed = 3000),
            attempt("late", 29L * 86_400_000),
        )) {
            assertEquals(3600, freeze(old, other).plan.sustainSec)
        }
        val missing = attempt("missing", 3000, valid = false)
        assertEquals(freeze(old, recent), freeze(old, recent, missing))
        assertEquals(AdaptivePerformanceProgression.decide(base.plan, listOf(old, recent)),
            AdaptivePerformanceProgression.decide(base.plan, listOf(old, recent, missing)))
        assertEquals(3600, freeze(old, missing, recent.copy(endedMs = 4000,
            response = requireNotNull(recent.response).copy(endedMs = 4000))).plan.sustainSec)
        assertEquals(3600, freeze(old, old).plan.sustainSec)
    }

    @Test
    fun inconclusiveAttemptsRetainLastSupportedAdjustmentWithoutCompoundingIt() {
        val high = attempt("aerobic", 1000, completed = 928, hr = 135.18, resistance = 3)
        val learned = high.copy(response = requireNotNull(high.response).copy(
            kind = AdaptiveResponseKind.REQUESTED_LEVEL_PHASE))
        val original = freeze(learned)
        assertEquals(3420, original.plan.sustainSec)
        assertEquals(3, original.adaptiveReceipt?.initialResistance)
        val short = attempt("short", 2000, planned = 3420, completed = 100, seed = 3, valid = false)
        val wrongTarget = attempt("wrong-target", 3000, min = 110, max = 130)
        val actualOnly = attempt("actual-only", 4000).let {
            it.copy(response = requireNotNull(it.response).copy(kind = AdaptiveResponseKind.ACTUAL_LEVEL_PHASE))
        }
        val noElevatedHr = attempt("no-elevated-hr", 5000).let {
            it.copy(response = requireNotNull(it.response).copy(kind = AdaptiveResponseKind.REQUESTED_LEVEL_PHASE))
        }
        val later = listOf(short, wrongTarget, actualOnly, noElevatedHr)
        assertEquals(original, freeze(learned, *later.toTypedArray()))
        assertEquals(original, freeze(*later.reversed().toTypedArray(), learned))
        assertEquals(base, freeze(*later.toTypedArray()))
        val manyShort = (1..20).map { attempt("short-$it", 6000L + it, completed = 100, valid = false) }
        assertEquals(original, freeze(learned, *manyShort.toTypedArray()))
        assertEquals(original, FrozenWorkoutPlan(original.payload))
        val newer = attempt("newer", 9000, planned = 3420, completed = 3420, hr = 124.0, resistance = 3, seed = 3)
        val next = freeze(learned, short, newer)
        assertEquals(3420, next.plan.sustainSec)
        assertEquals(3, next.adaptiveReceipt?.initialResistance)
        assertEquals("newer", next.adaptiveReceipt?.evidence?.sessionId)
        assertEquals(AdaptiveDurationDecision.HOLD, next.adaptiveReceipt?.progression?.decision)
    }

    @Test
    fun inconclusiveAttemptCannotBridgeTwoSuccessfulRidesOrCauseNewExtension() {
        val first = attempt("first", 1000)
        val second = attempt("second", 2000)
        val gap = attempt("gap", 3000, completed = 100, valid = false)
        val third = attempt("third", 4000, planned = 3780)
        val fourth = attempt("fourth", 5000, planned = 3780)
        val earned = freeze(first, second)
        assertEquals(3780, earned.plan.sustainSec)
        assertEquals(earned, freeze(first, second, gap))
        assertEquals(3780, freeze(first, second, gap, third).plan.sustainSec)
        assertEquals(3960, freeze(first, second, gap, third, fourth).plan.sustainSec)
    }

    @Test
    fun firstNativeResponseStillBootstrapsTargetsAndLoadWithoutExtending() {
        val adapted = freeze(attempt("first", 1000, hr = 111.0, resistance = 6))
        assertEquals(3600, adapted.plan.sustainSec)
        assertEquals(-5, adapted.adaptiveReceipt?.targetShift)
        assertEquals(7, adapted.adaptiveReceipt?.initialResistance)
        val partial = freeze(attempt("partial", 2000, completed = 1800, hr = 122.0, resistance = 9))
        assertEquals(8, partial.adaptiveReceipt?.initialResistance)
    }

    @Test
    fun variableLoadEvidenceCannotExtendOrRaiseIntensityAndLowerSeedSurvivesRestore() {
        val first = attempt("first", 1000, hr = 136.0, resistance = 4)
        val variable = first.copy(response = requireNotNull(first.response).copy(kind = AdaptiveResponseKind.REQUESTED_LEVEL_PHASE))
        val second = attempt("second", 2000, hr = 135.0, resistance = 4)
        val next = second.copy(response = requireNotNull(second.response).copy(kind = AdaptiveResponseKind.REQUESTED_LEVEL_PHASE))
        val plan = freeze(variable, next)
        val receipt = requireNotNull(plan.adaptiveReceipt)
        assertEquals(3600, plan.plan.sustainSec)
        assertEquals(AdaptiveDurationDecision.HOLD, receipt.progression?.decision)
        assertEquals(4, receipt.initialResistance)
        assertEquals(0, receipt.targetShift)
        assertEquals(plan, FrozenWorkoutPlan(plan.payload))
        val oldPayload = plan.payload.replace("REQUESTED_LEVEL_PHASE", "ACTUAL_LEVEL_PHASE")
        val legacy = FrozenWorkoutPlan(oldPayload)
        assertEquals(AdaptiveResponseKind.ACTUAL_LEVEL_PHASE, legacy.adaptiveReceipt?.evidence?.kind)
        assertEquals(oldPayload, legacy.payload)
        val actualOnly = next.copy(response = requireNotNull(next.response).copy(kind = AdaptiveResponseKind.ACTUAL_LEVEL_PHASE))
        assertEquals(base, freeze(actualOnly))
        val target = requireNotNull(AdaptiveWorkoutPrescription.phase(plan.plan))
        assertEquals(4, AdaptiveWorkoutPrescription.initialResistance(receipt, target, null))
        val input = BaselineGuidanceInput("sustain", NativePhaseKind.WORK, 0, 3600, "aerobic_base",
            115, 130, emptyList(), initialWorkResistance = 4)
        val warm = ProFormBaselineGuidance.recommend(input.copy(phaseId = "warmup", kind = NativePhaseKind.WARMUP,
            durationSeconds = 480, elapsedSeconds = 479, initialWorkResistance = null), BaselineGuidanceState())
        val work = ProFormBaselineGuidance.recommend(input, warm.state)
        assertEquals(4, work.resistance)
        val noHighHr = next.copy(response = requireNotNull(next.response).copy(hr = 125.0))
        assertEquals(base, freeze(noHighHr))
        val subsequent = attempt("lower-seed", 3000, hr = 136.0, resistance = 4, seed = 4)
        assertEquals(3, freeze(subsequent).adaptiveReceipt?.initialResistance)
    }

    @Test
    fun historicalBootstrapAndV1ReceiptsRemainCompatible() {
        val prior = AdaptiveResponseEvidence("historical", 1000, "aerobic_base",
            AdaptiveEvidenceOrigin.HISTORICAL_REPORTED, 110.0, 6, 80.0)
        val legacy = AdaptiveWorkoutPrescription.freeze(base, listOf(prior))
        assertEquals("adaptive-response-v1", legacy.adaptiveReceipt?.algorithm)
        assertEquals(legacy, FrozenWorkoutPlan(legacy.payload))
        assertEquals(3600, legacy.plan.sustainSec)
        assertTrue(requireNotNull(legacy.adaptiveReceipt).progression == null)
        val intervals = catalog.freeze("Monday")
        assertEquals(intervals, AdaptiveWorkoutPrescription.freeze(intervals, listOf(prior), listOf(attempt("ride", 2000))))
    }
}
