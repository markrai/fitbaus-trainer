// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.bikebridge.protocol.WorkoutMode
import com.fitbaus.workout.WorkoutStatus
import com.fitbaus.workout.NativeWorkoutCatalog
import com.fitbaus.workout.WorkoutPhaseProjection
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
    fun expiredControllerAllowsExplicitResumeOfTheSameWorkout() {
        val idle = ControllerWorkoutView(WorkoutMode.IDLE, false, false, "")
        for (plan in listOf(null, NativeWorkoutCatalog.loadBundled().freeze("Thursday"))) {
            var now = 0L
            var saved: WorkoutSession? = null
            var summaries = 0
            var starts = 0
            val repository = object : WorkoutRepository {
                override fun athleteId(): String = "athlete"
                override fun current(): WorkoutSession? = saved
                override fun commit(expected: WorkoutSession?, next: WorkoutSession, summary: WorkoutSummary?) {
                    assertEquals(saved, expected)
                    saved = next
                    if (summary != null) summaries++
                }
            }
            val coordinator = WorkoutCoordinator(repository, { "original-ride" },
                { WorkoutClock(now, 1_000_000L + now) }, { true })
            val recording = ControllerRecordingPolicy()
            assertEquals(WorkoutResult.APPLIED, coordinator.restore())
            assertEquals(WorkoutResult.APPLIED, coordinator.start(plan))
            now = 240_000L
            assertEquals(RecordingAdjustment.Pause, recording.reconcile("original-ride", WorkoutStatus.RUNNING, paused))
            assertEquals(WorkoutResult.APPLIED, coordinator.pause("original-ride"))
            val before = requireNotNull(coordinator.view().session)
            val phaseBefore = WorkoutPhaseProjection.project(before, before.activeAt(now))?.key
            now += 3_600_000L
            assertEquals(RecordingAdjustment.None,
                recording.reconcile("original-ride", WorkoutStatus.PAUSED, idle))
            assertFalse(recording.isAutomaticPause("original-ride"))
            assertFalse(idle.canResumeRecording)
            assertTrue(idle.canResumeWorkout)
            assertEquals(0, starts)
            assertEquals(WorkoutResult.REJECTED, recording.resume(coordinator, "wrong-id", idle,
                { starts++; true }, { error("Unexpected cleanup") }, { false }))
            assertEquals(0, starts)
            assertEquals(WorkoutResult.REJECTED, recording.resume(coordinator, "original-ride", idle,
                { starts++; false }, { error("Unexpected cleanup") }, { false }))
            assertEquals(before, coordinator.view().session)
            assertEquals(WorkoutResult.APPLIED, recording.resume(coordinator, "original-ride", idle,
                { starts++; true }, { error("Unexpected cleanup") }, { false }))
            val resumed = requireNotNull(coordinator.view().session)
            assertEquals(2, starts)
            assertEquals(before.id, resumed.id)
            assertEquals(before.frozenPlan, resumed.frozenPlan)
            assertEquals(WorkoutStatus.RUNNING, resumed.status)
            assertEquals(240_000L, resumed.activeAt(now))
            assertEquals(phaseBefore, WorkoutPhaseProjection.project(resumed, resumed.activeAt(now))?.key)
            assertEquals(0, summaries)
            now += 10_000L
            assertEquals(250_000L, requireNotNull(coordinator.view().session).activeAt(now))
            assertEquals(WorkoutResult.APPLIED, coordinator.finish("original-ride"))
            assertEquals(1, summaries)
        }
    }

    @Test
    fun resumeAvailabilityDoesNotGrantUnownedOrBusyControllerAuthority() {
        for (blocked in listOf(
            ControllerWorkoutView(null, false, false, ""),
            ControllerWorkoutView(WorkoutMode.IDLE, false, true, ""),
            ControllerWorkoutView(WorkoutMode.RUNNING, false, false, ""),
            ControllerWorkoutView(WorkoutMode.PAUSE, false, false, ""),
            ControllerWorkoutView(WorkoutMode.RESULTS, true, true, ""),
        )) {
            assertFalse(blocked.canResumeWorkout)
        }
        assertTrue(running.canResumeWorkout)
        assertTrue(paused.canResumeWorkout)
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
