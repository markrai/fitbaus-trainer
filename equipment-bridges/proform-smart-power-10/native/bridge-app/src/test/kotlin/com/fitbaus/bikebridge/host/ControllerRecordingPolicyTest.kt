// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.bikebridge.protocol.WorkoutMode
import com.fitbaus.workout.WorkoutStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ControllerRecordingPolicyTest {
    private val policy = ControllerRecordingPolicy()
    private val running = ControllerWorkoutView(WorkoutMode.RUNNING, true, false, "")
    private val paused = ControllerWorkoutView(WorkoutMode.PAUSE, true, false, "")

    @Test
    fun motionPauseAndResumeAdjustOnlyRecording() {
        assertEquals(RecordingAdjustment.None, policy.reconcile("ride", WorkoutStatus.RUNNING, running))
        assertEquals(RecordingAdjustment.Pause, policy.reconcile("ride", WorkoutStatus.RUNNING, paused))
        assertTrue(policy.isAutomaticPause("ride"))
        assertEquals(RecordingAdjustment.None, policy.reconcile("ride", WorkoutStatus.PAUSED, paused))
        assertEquals(RecordingAdjustment.Resume, policy.reconcile("ride", WorkoutStatus.PAUSED, running))
        assertFalse(policy.isAutomaticPause("ride"))
        assertEquals(RecordingAdjustment.None, policy.reconcile("ride", WorkoutStatus.RUNNING, running))
    }

    @Test
    fun explicitPauseIsNeverAutomaticallyResumed() {
        assertEquals(RecordingAdjustment.Pause, policy.reconcile("ride", WorkoutStatus.RUNNING, paused))
        policy.clear()
        assertEquals(RecordingAdjustment.None, policy.reconcile("ride", WorkoutStatus.PAUSED, running))
        policy.arm("ride")
        assertEquals(RecordingAdjustment.Resume, policy.reconcile("ride", WorkoutStatus.PAUSED, running))
    }

    @Test
    fun lossOfOwnershipOrFreshnessCancelsAutomaticResume() {
        for (lost in listOf(
            ControllerWorkoutView(null, false, false, ""),
            ControllerWorkoutView(WorkoutMode.RUNNING, false, false, ""),
            ControllerWorkoutView(WorkoutMode.RESULTS, true, true, ""),
            ControllerWorkoutView(WorkoutMode.IDLE, false, false, ""),
        )) {
            assertEquals(RecordingAdjustment.Pause, policy.reconcile("ride", WorkoutStatus.RUNNING, paused))
            assertEquals(RecordingAdjustment.None, policy.reconcile("ride", WorkoutStatus.PAUSED, lost))
            assertFalse(policy.isAutomaticPause("ride"))
            assertEquals(RecordingAdjustment.None, policy.reconcile("ride", WorkoutStatus.PAUSED, running))
        }
    }

    @Test
    fun unexpectedControllerLossPausesWithoutArmingResume() {
        assertEquals(RecordingAdjustment.Pause, policy.reconcile("ride", WorkoutStatus.RUNNING,
            ControllerWorkoutView(null, false, false, "")))
        assertFalse(policy.isAutomaticPause("ride"))
        assertEquals(RecordingAdjustment.None, policy.reconcile("ride", WorkoutStatus.PAUSED, running))
    }

    @Test
    fun newSessionAndInterruptedRecordingCannotInheritAutomaticPause() {
        policy.arm("old")
        assertEquals(RecordingAdjustment.None, policy.reconcile("new", WorkoutStatus.PAUSED, running))
        assertFalse(policy.isAutomaticPause("old"))
        policy.arm("new")
        assertEquals(RecordingAdjustment.None, policy.reconcile("new", WorkoutStatus.INTERRUPTED, running))
        assertFalse(policy.isAutomaticPause("new"))
    }
}
