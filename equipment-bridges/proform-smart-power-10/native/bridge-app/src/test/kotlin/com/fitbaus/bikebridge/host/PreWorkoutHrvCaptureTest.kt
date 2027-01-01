// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.NativeHrvSnapshot
import com.fitbaus.workout.NativeHrvState
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PreWorkoutHrvCaptureTest {
    private val owner = AthleteScope("athlete", "selection")
    private fun reading(now: Long, generation: Long = 1, rejects: Int = 0) =
        NativeHrvSnapshot(NativeHrvState.STABLE, 42.0, 60_000.0, 75, 74, rejects, 0,
            3, 0, true, 75.0, now, generation)

    private fun feed(capture: PreWorkoutHrvCapture, from: Long, through: Long,
        scope: AthleteScope = owner, generation: Long = 1, rejects: Int = 0) {
        for (now in from..through step 1000L) {
            capture.observe(scope, "strap-$generation", true, now, 1_000_000 + now,
                reading(now, generation, rejects))
        }
    }

    @Test
    fun capturesCleanWindowOnlyAfterStationaryStabilizationAndConsumesOnce() {
        val capture = PreWorkoutHrvCapture()
        feed(capture, 0, 150_000)
        val sample = requireNotNull(capture.take(owner, 150_500))
        assertEquals(42.0, sample.rmssdMs)
        assertEquals(75.0, sample.meanHrBpm)
        assertEquals(1_150_000L, sample.endedWallMs)
        assertNull(capture.take(owner, 150_500))
    }

    @Test
    fun shorterOrNoisyOrMissingWindowsNeverDelayWorkout() {
        val capture = PreWorkoutHrvCapture()
        feed(capture, 0, 149_000)
        assertNull(capture.take(owner, 149_000))
        feed(capture, 200_000, 350_000, rejects = 1)
        assertNull(capture.take(owner, 350_000))
        capture.observe(owner, "strap-1", true, 351_000, 1_351_000, null)
        assertNull(capture.take(owner, 351_000))
    }

    @Test
    fun motionPollGapAndNewStrapGenerationRestartStabilization() {
        val capture = PreWorkoutHrvCapture()
        feed(capture, 0, 150_000)
        capture.observe(owner, "strap-1", false, 151_000, 1_151_000, reading(151_000))
        feed(capture, 152_000, 200_000)
        assertNull(capture.take(owner, 200_000))
        feed(capture, 300_000, 450_000)
        feed(capture, 451_000, 451_000, generation = 2)
        assertNull(capture.take(owner, 451_000))
        feed(capture, 500_000, 650_000)
        feed(capture, 655_000, 655_000)
        assertNull(capture.take(owner, 655_000))
    }

    @Test
    fun oldAthleteAndStaleObservationCannotBeAttached() {
        val capture = PreWorkoutHrvCapture()
        feed(capture, 0, 150_000)
        assertNull(capture.take(AthleteScope("athlete", "different-selection"), 150_000))
        feed(capture, 200_000, 350_000)
        assertNull(capture.take(owner, 353_001))
    }
}
