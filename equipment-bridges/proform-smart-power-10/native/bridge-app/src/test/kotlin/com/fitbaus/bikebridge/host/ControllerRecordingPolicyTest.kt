// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.bikebridge.protocol.WorkoutMode
import com.fitbaus.workout.WorkoutStatus
import com.fitbaus.workout.WorkoutClock
import com.fitbaus.workout.WorkoutCoordinator
import com.fitbaus.workout.WorkoutRepository
import com.fitbaus.workout.WorkoutResult
import com.fitbaus.workout.WorkoutSession
import com.fitbaus.workout.WorkoutSummary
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

    @Test
    fun controllerPauseTimeIsExcludedFromPersistedWorkoutDuration() {
        var now = 0L
        var saved: WorkoutSession? = null
        var summary: WorkoutSummary? = null
        val repository = object : WorkoutRepository {
            override fun athleteId(): String = "athlete"
            override fun current(): WorkoutSession? = saved
            override fun commit(expected: WorkoutSession?, next: WorkoutSession, summary: WorkoutSummary?) {
                assertEquals(saved, expected)
                saved = next
                if (summary != null) recordSummary(summary)
            }

            private fun recordSummary(value: WorkoutSummary) {
                summary = value
            }
        }
        val coordinator = WorkoutCoordinator(repository, { "ride" },
            { WorkoutClock(now, 1_000_000L + now) }, { true })
        fun observe(controller: ControllerWorkoutView) {
            val session = requireNotNull(coordinator.view().session)
            val result = when (policy.reconcile(session.id, session.status, controller)) {
                RecordingAdjustment.None -> return
                RecordingAdjustment.Pause -> coordinator.pause(session.id)
                RecordingAdjustment.Resume -> coordinator.resume(session.id)
            }
            assertEquals(WorkoutResult.APPLIED, result)
        }
        assertEquals(WorkoutResult.APPLIED, coordinator.restore())
        assertEquals(WorkoutResult.APPLIED, coordinator.start())
        now = 58_000L
        observe(paused)
        now = 178_000L
        assertEquals(58_000L, requireNotNull(coordinator.view().session).activeAt(now))
        observe(running)
        now = 188_000L
        observe(paused)
        now = 308_000L
        observe(ControllerWorkoutView(WorkoutMode.IDLE, false, false, ""))
        assertFalse(policy.isAutomaticPause("ride"))
        assertEquals(WorkoutResult.APPLIED, coordinator.finish("ride"))
        assertEquals(68_000L, requireNotNull(summary).activeMs)
        assertEquals(240_000L, requireNotNull(summary).pausedMs)
    }

}
