// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NativeWorkoutAdvisoryTest {
    private val plan = NativeWorkoutCatalog.loadBundled().freeze("Thursday")
    private val start = WorkoutTransitions.start("ride", "athlete", WorkoutClock(1000, 10_000), plan)
    private val tracker = NativeWorkoutAdvisory()
    private val workStart = 601_000L

    private fun update(now: Long, r: Int = 8, session: WorkoutSession = start, ready: Boolean = true,
        generation: Long = 0, strap: String = "strap-1", hrAt: Long = now, bpm: Int = 145,
        bikeReady: Boolean = true, rpm: Int = 70): WorkoutAdvisory =
        tracker.update(WorkoutView(session, !ready, ready),
            AdvisoryBikeEvidence(bikeReady, generation, WorkoutMetricReading(r, "r-$now", now),
                WorkoutMetricReading(rpm, "rpm-$now", now)),
            NativeHeartRateObservation(bpm, "$strap-$hrAt", hrAt), now)

    @Test
    fun thresholdScriptedTargetsDoNotRequireHeartRate() {
        val tracker = NativeWorkoutAdvisory()
        val checkpoints = listOf(0L to 3, 200_000L to 5, 400_000L to 6, 600_000L to 8, 1_800_000L to 2)
        var observed = 0
        for ((active, expected) in checkpoints) {
            val now = 1000L + active
            val result = tracker.update(WorkoutView(start, false, true),
                AdvisoryBikeEvidence(true, 0, WorkoutMetricReading(observed, "r-$now", now),
                    WorkoutMetricReading(65, "rpm-$now", now)), null, now,
                allowZeroBootstrap = true, allowBaselineWithoutHr = true)
            assertEquals(expected, result.referenceResistance)
            assertEquals(false, result.requiresFreshHeartRate)
            assertNull(result.evaluation)
            observed = expected
        }
    }

    @Test
    fun lossOfHrDoesNotSendPreviouslyUnconfirmedAdaptiveIncrease() {
        fun step(now: Long, hr: NativeHeartRateObservation?): WorkoutAdvisory =
            tracker.update(WorkoutView(start, false, true),
                AdvisoryBikeEvidence(true, 0, WorkoutMetricReading(8, "r-$now", now),
                    WorkoutMetricReading(70, "rpm-$now", now)), hr, now,
                allowZeroBootstrap = true, allowBaselineWithoutHr = true)
        var result = step(workStart, NativeHeartRateObservation(145, "strap-$workStart", workStart))
        for (i in 1..90) {
            val now = workStart + i * 1000L
            result = step(now, NativeHeartRateObservation(145, "strap-$now", now))
        }
        assertEquals(9, result.referenceResistance)
        assertTrue(result.requiresFreshHeartRate)
        val withoutHr = step(workStart + 91_000L, null)
        assertEquals(8, withoutHr.referenceResistance)
        assertEquals(false, withoutHr.requiresFreshHeartRate)
        assertNull(withoutHr.evaluation)
    }

    @Test
    fun matchingLoadAndContinuousDistinctEvidencePermitReferenceEvaluation() {
        var result = update(workStart)
        assertEquals(8, result.referenceResistance)
        for (i in 1..90) result = update(workStart + i * 1000L)
        assertEquals(AdvisoryStatus.SHADOW_READY, result.status)
        assertEquals(8, result.observedResistance)
        assertEquals(9, result.referenceResistance)
        assertEquals(GuidanceAction.INCREASE, result.evaluation?.classification?.decision)
        val divergence = update(workStart + 91_000L)
        assertEquals(AdvisoryStatus.LOAD_DIFFERS, divergence.status)
        assertEquals(8, divergence.observedResistance)
        assertEquals(9, divergence.referenceResistance)
        assertNull(divergence.evaluation)
    }

    @Test
    fun unperformedReferenceLoadDoesNotAdaptEvenWithLowHr() {
        var result = update(workStart, r = 5)
        for (i in 1..120) result = update(workStart + i * 1000L, r = 5)
        assertEquals(AdvisoryStatus.LOAD_DIFFERS, result.status)
        assertEquals(5, result.observedResistance)
        assertEquals(8, result.referenceResistance)
        assertNull(result.evaluation)
    }

    @Test
    fun sameSourceDoesNotAccumulateAndStaleHeartRateClearsState() {
        update(workStart)
        assertEquals(AdvisoryStatus.WAITING_FOR_EVIDENCE, update(workStart + 3000L, hrAt = workStart).status)
        assertEquals(AdvisoryStatus.OBSERVING_RESPONSE, update(workStart + 4000L).status)
        assertNull(update(workStart + 5000L, hrAt = workStart + 4000L).evaluation)
    }

    @Test
    fun lossOfReadinessPauseAndContinuityChangesWithholdAdaptation() {
        for (i in 0..89) update(workStart + i * 1000L)
        val changed = update(workStart + 90_000L, generation = 1)
        assertEquals(AdvisoryStatus.OBSERVING_RESPONSE, changed.status)
        assertNull(changed.evaluation?.classification)
        assertEquals(AdvisoryStatus.WAITING_FOR_EVIDENCE, update(workStart + 91_000L, bikeReady = false).status)
        val paused = WorkoutTransitions.pause(start, WorkoutClock(workStart + 92_000L, 800_000L))
        assertEquals(AdvisoryStatus.UNAVAILABLE, update(workStart + 92_000L, session = paused).status)
        val resumed = WorkoutTransitions.resume(paused, WorkoutClock(workStart + 100_000L, 810_000L))
        assertEquals(AdvisoryStatus.OBSERVING_RESPONSE, update(workStart + 100_000L, session = resumed).status)
        assertEquals(AdvisoryStatus.UNAVAILABLE, update(workStart + 101_000L, session = resumed, ready = false).status)
    }

    @Test
    fun receiptGapResetsResponseEvenWhenNextPacketIsFresh() {
        for (i in 0..87) update(workStart + i * 1000L)
        update(workStart + 88_000L, hrAt = workStart + 87_000L)
        update(workStart + 89_000L, hrAt = workStart + 87_000L)
        val result = update(workStart + 90_000L)
        assertEquals(AdvisoryStatus.OBSERVING_RESPONSE, result.status)
        assertNull(result.evaluation?.classification)
        assertEquals(8, result.referenceResistance)
    }

    @Test
    fun stoppedPedalingAndOutOfRangeResistanceAreNotAdmitted() {
        assertEquals(AdvisoryStatus.WAITING_FOR_EVIDENCE, update(workStart, rpm = 0).status)
        assertEquals(AdvisoryStatus.WAITING_FOR_EVIDENCE, update(workStart, r = 16).status)
    }

    @Test
    fun earlyCooldownAndStrapGenerationCannotReusePriorPhaseEvidence() {
        for (i in 0..89) update(workStart + i * 1000L)
        assertNull(update(workStart + 90_000L, strap = "strap-2").evaluation?.classification)
        val cool = requireNotNull(WorkoutTransitions.earlyCooldown(start, WorkoutClock(workStart + 91_000L, 800_000L)))
        val value = update(workStart + 91_000L, r = 2, session = cool, strap = "strap-2")
        assertEquals(2, value.referenceResistance)
        assertEquals("cooldown", value.key?.phaseId)
        assertTrue(value.visibleFor(requireNotNull(value.key), workStart + 92_000L))
        assertTrue(!value.visibleFor(requireNotNull(value.key), workStart + 93_000L))
    }
}
