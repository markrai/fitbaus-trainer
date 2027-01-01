// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.bikebridge.protocol.WorkoutMode
import com.fitbaus.workout.NativeWorkoutCatalog
import com.fitbaus.workout.WorkoutClock
import com.fitbaus.workout.WorkoutCoordinator
import com.fitbaus.workout.WorkoutRepository
import com.fitbaus.workout.WorkoutResult
import com.fitbaus.workout.WorkoutSession
import com.fitbaus.workout.WorkoutStatus
import com.fitbaus.workout.WorkoutSummary
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class ControllerWorkoutLifecycleTest {
    private fun evidence(mode: WorkoutMode?, rpm: Long? = 0L, watts: Long? = 0L,
        zero: Boolean? = true, lockout: Boolean? = false, pause: Long? = 120L) =
        ControllerWorkoutEvidence(mode, rpm, watts, zero, lockout, pause)

    @Test
    fun startsWithRunningOnlyAndConfirmsIndependentReadback() {
        val observations = ArrayDeque(listOf(evidence(WorkoutMode.IDLE), evidence(WorkoutMode.RUNNING)))
        val writes = mutableListOf<WorkoutMode>()
        val result = ControllerWorkoutTransition.execute(
            ControllerWorkoutIntent.Start, false, { observations.removeFirst() },
            { writes.add(it); true }, {}, { true },
        )
        assertEquals(listOf(WorkoutMode.RUNNING), writes)
        assertTrue(result.confirmed)
        assertTrue(result.owned)
        assertEquals(WorkoutMode.RUNNING, result.mode)
    }

    @Test
    fun refusesEntryOnUnqualifiedFreshEvidence() {
        for (before in listOf(
            evidence(WorkoutMode.PAUSE), evidence(null), evidence(WorkoutMode.IDLE, rpm = null),
            evidence(WorkoutMode.IDLE, rpm = -1), evidence(WorkoutMode.IDLE, watts = -1),
            evidence(WorkoutMode.IDLE, watts = null), evidence(WorkoutMode.IDLE, zero = false),
            evidence(WorkoutMode.IDLE, lockout = true), evidence(WorkoutMode.IDLE, pause = 600),
        )) {
            val result = ControllerWorkoutTransition.execute(
                ControllerWorkoutIntent.Start, false, { before },
                { error("Unexpected write") }, {}, { true },
            )
            assertFalse(result.confirmed)
        }
    }

    @Test
    fun movingStartConfirmsRunningWithoutChangingStationaryEnd() {
        val before = evidence(WorkoutMode.IDLE, rpm = 65, watts = 12)
        val after = evidence(WorkoutMode.RUNNING, rpm = 66, watts = 13)
        val reads = ArrayDeque(listOf(before, after))
        val writes = mutableListOf<WorkoutMode>()
        val start = ControllerWorkoutTransition.execute(ControllerWorkoutIntent.Start, false,
            { reads.removeFirst() }, { writes.add(it); true }, {}, { true })
        assertTrue(start.confirmed)
        assertTrue(start.owned)
        assertEquals(listOf(WorkoutMode.RUNNING), writes)
        val end = ControllerWorkoutTransition.execute(ControllerWorkoutIntent.End, true,
            { after }, { error("Unexpected moving end write") }, {}, { true })
        assertFalse(end.confirmed)
    }

    @Test
    fun noRetryAfterRejectedOrUnconfirmedRunning() {
        for (ack in listOf(false, true)) {
            val writes = mutableListOf<WorkoutMode>()
            val result = ControllerWorkoutTransition.execute(
                ControllerWorkoutIntent.Start, false, { evidence(WorkoutMode.IDLE) },
                { writes.add(it); ack }, {}, { true },
            )
            assertEquals(listOf(WorkoutMode.RUNNING), writes)
            assertFalse(result.confirmed)
            assertFalse(result.owned)
            assertNull(result.mode)
        }
    }

    @Test
    fun closesOnlyInResultsThenIdleOrderWithIndependentReads() {
        val observations = ArrayDeque(listOf(evidence(WorkoutMode.PAUSE, zero = false),
            evidence(WorkoutMode.RESULTS, zero = false), evidence(WorkoutMode.RESULTS, zero = false),
            evidence(WorkoutMode.IDLE)))
        val writes = mutableListOf<WorkoutMode>()
        var settled = false
        val result = ControllerWorkoutTransition.execute(
            ControllerWorkoutIntent.End, true, { observations.removeFirst() },
            { if (it == WorkoutMode.IDLE) assertTrue(settled); writes.add(it); true },
            { settled = true }, { true },
        )
        assertEquals(listOf(WorkoutMode.RESULTS, WorkoutMode.IDLE), writes)
        assertTrue(result.confirmed)
        assertFalse(result.owned)
    }

    @Test
    fun doesNotSendIdleWhenResultsIsUnconfirmedOrMoving() {
        for (readback in listOf(evidence(WorkoutMode.PAUSE), evidence(WorkoutMode.RESULTS, rpm = 5))) {
            val observations = ArrayDeque(listOf(evidence(WorkoutMode.PAUSE), readback, readback))
            val writes = mutableListOf<WorkoutMode>()
            val result = ControllerWorkoutTransition.execute(
                ControllerWorkoutIntent.End, true, { observations.removeFirst() },
                { writes.add(it); true }, {}, { true },
            )
            assertEquals(listOf(WorkoutMode.RESULTS), writes)
            assertFalse(result.confirmed)
        }
    }

    @Test
    fun idleDoesNotWriteAndResultsDoesNotRepeatResults() {
        val alreadyIdle = ControllerWorkoutTransition.execute(
            ControllerWorkoutIntent.End, false, { evidence(WorkoutMode.IDLE) },
            { error("Unexpected write") }, {}, { true },
        )
        assertTrue(alreadyIdle.confirmed)
        val observations = ArrayDeque(listOf(evidence(WorkoutMode.RESULTS), evidence(WorkoutMode.RESULTS),
            evidence(WorkoutMode.IDLE)))
        val writes = mutableListOf<WorkoutMode>()
        val result = ControllerWorkoutTransition.execute(
            ControllerWorkoutIntent.End, false, { observations.removeFirst() },
            { writes.add(it); true }, {}, { true },
        )
        assertTrue(result.confirmed)
        assertEquals(listOf(WorkoutMode.IDLE), writes)
    }

    @Test
    fun disconnectCancelsQueuedIntentAndReconnectionCannotReplayIt() {
        val lifecycle = ControllerWorkoutLifecycle(waitMs = 2000L)
        lifecycle.connect()
        lifecycle.observe(WorkoutMode.IDLE)
        val result = AtomicBoolean(true)
        val caller = thread { result.set(lifecycle.start()) }
        awaitBusy(lifecycle)
        lifecycle.disconnect()
        caller.join(2500)
        assertFalse(caller.isAlive)
        assertFalse(result.get())
        lifecycle.connect()
        lifecycle.observe(WorkoutMode.RUNNING)
        lifecycle.process(true, { error("Unexpected read") }, { _, _ -> error("Unexpected write") }, {})
        assertFalse(lifecycle.view().owned)
        assertTrue(lifecycle.view().canEnd)
        assertFalse(lifecycle.view().canResumeRecording)
    }

    @Test
    fun modeMustBeFreshAndDeferredEndDoesNotTransmitWhileMoving() {
        var now = 0L
        val lifecycle = ControllerWorkoutLifecycle(nowMs = { now }, waitMs = 2000L)
        lifecycle.connect()
        lifecycle.observe(WorkoutMode.IDLE)
        now = 3000L
        assertFalse(lifecycle.start())
        lifecycle.observe(WorkoutMode.IDLE)
        val started = AtomicBoolean(false)
        val caller = thread { started.set(lifecycle.start()) }
        awaitBusy(lifecycle)
        val observations = ArrayDeque(listOf(evidence(WorkoutMode.IDLE), evidence(WorkoutMode.RUNNING)))
        lifecycle.process(true, { observations.removeFirst() }, { mode, valid ->
            assertEquals(WorkoutMode.RUNNING, mode)
            assertTrue(valid())
            true
        }, {})
        caller.join(2500)
        assertFalse(caller.isAlive)
        assertTrue(started.get())
        lifecycle.observe(WorkoutMode.PAUSE)
        lifecycle.endWhenStationary()
        lifecycle.process(false, { error("Unexpected read") }, { _, _ -> error("Unexpected write") }, {})
        assertTrue(lifecycle.view().busy)
        lifecycle.disconnect()
        lifecycle.connect()
        lifecycle.observe(WorkoutMode.PAUSE)
        lifecycle.process(true, { error("Unexpected read") }, { _, _ -> error("Unexpected write") }, {})
        assertFalse(lifecycle.view().busy)
        assertFalse(lifecycle.view().owned)
    }

    @Test
    fun recordingCanFinishOrDiscardBeforeStationaryControllerCleanup() {
        for (discard in listOf(false, true)) {
            var now = 0L
            var saved: WorkoutSession? = null
            val summaries = mutableListOf<WorkoutSummary>()
            val repository = object : WorkoutRepository {
                override fun athleteId(): String = "athlete"
                override fun current(): WorkoutSession? = saved
                override fun commit(expected: WorkoutSession?, next: WorkoutSession, summary: WorkoutSummary?) {
                    assertEquals(saved, expected)
                    saved = next
                    if (summary != null) summaries.add(summary)
                }
            }
            val coordinator = WorkoutCoordinator(repository, { "ride" },
                { WorkoutClock(now, 1_000L + now) }, { true })
            val lifecycle = ControllerWorkoutLifecycle(nowMs = { now }, waitMs = 2000L)
            lifecycle.connect()
            lifecycle.observe(WorkoutMode.IDLE)
            val started = AtomicBoolean(false)
            val caller = thread { started.set(lifecycle.start()) }
            awaitBusy(lifecycle)
            val startReads = ArrayDeque(listOf(evidence(WorkoutMode.IDLE), evidence(WorkoutMode.RUNNING)))
            lifecycle.process(true, { startReads.removeFirst() }, { _, valid -> valid() }, {})
            caller.join(2500)
            assertTrue(started.get())
            assertEquals(WorkoutResult.APPLIED, coordinator.restore())
            assertEquals(WorkoutResult.APPLIED,
                coordinator.start(NativeWorkoutCatalog.loadBundled().freeze("Thursday")))

            now = 60_000L
            lifecycle.observe(WorkoutMode.RUNNING)
            assertEquals(WorkoutResult.APPLIED,
                if (discard) coordinator.discard("ride") else coordinator.finish("ride"))
            lifecycle.endWhenStationary()
            val terminal = requireNotNull(coordinator.view().session)
            assertEquals(if (discard) WorkoutStatus.DISCARDED else WorkoutStatus.COMPLETED, terminal.status)
            assertEquals(60_000L, terminal.activeMs)
            assertEquals(if (discard) 0 else 1, summaries.size)
            assertEquals(WorkoutMode.RUNNING, lifecycle.view().mode)
            assertFalse(lifecycle.view().canStart)
            lifecycle.process(false, { error("Unexpected preflight while moving") },
                { _, _ -> error("Unexpected write while moving") }, {})
            assertTrue(lifecycle.view().busy)

            now += 30_000L
            lifecycle.observe(WorkoutMode.RUNNING)
            val endReads = ArrayDeque(listOf(evidence(WorkoutMode.RUNNING),
                evidence(WorkoutMode.RESULTS), evidence(WorkoutMode.RESULTS), evidence(WorkoutMode.IDLE)))
            val writes = mutableListOf<WorkoutMode>()
            lifecycle.process(true, { endReads.removeFirst() }, { mode, valid ->
                assertTrue(valid())
                writes.add(mode)
                true
            }, {})
            assertEquals(listOf(WorkoutMode.RESULTS, WorkoutMode.IDLE), writes)
            assertTrue(lifecycle.view().canStart)
            assertEquals(terminal, coordinator.view().session)
            assertEquals(if (discard) 0 else 1, summaries.size)
            if (!discard) assertEquals(60_000L, summaries.single().activeMs)
        }
    }

    @Test
    fun cancelledStartBeforeWorkerProcessingCannotTransmitLater() {
        val lifecycle = ControllerWorkoutLifecycle(waitMs = 50L)
        lifecycle.connect()
        lifecycle.observe(WorkoutMode.IDLE)
        assertFalse(lifecycle.start())
        assertNull(lifecycle.view().mode)
        lifecycle.process(true, { error("Cancelled request read") }, { _, _ -> error("Cancelled write") }, {})
        lifecycle.observe(WorkoutMode.RUNNING)
        assertFalse(lifecycle.view().owned)
        assertFalse(lifecycle.view().canResumeRecording)
        assertTrue(lifecycle.view().canEnd)
    }

    @Test
    fun cancellationAfterResultsNeverSendsIdle() {
        val observations = ArrayDeque(listOf(evidence(WorkoutMode.PAUSE), evidence(WorkoutMode.RESULTS)))
        val writes = mutableListOf<WorkoutMode>()
        var valid = true
        val outcome = ControllerWorkoutTransition.execute(
            ControllerWorkoutIntent.End, true, { observations.removeFirst() },
            { writes.add(it); true }, { valid = false }, { valid },
        )
        assertEquals(listOf(WorkoutMode.RESULTS), writes)
        assertFalse(outcome.confirmed)
        assertNull(outcome.mode)
    }

    @Test
    fun stationaryEndIsNotConfirmedAsUnloadedFromModeAlone() {
        val outcome = ControllerWorkoutTransition.execute(
            ControllerWorkoutIntent.End, false, { evidence(WorkoutMode.IDLE, zero = false) },
            { error("Unexpected write") }, {}, { true },
        )
        assertTrue(outcome.confirmed)
        assertTrue(outcome.detail.contains("requested level 0 not confirmed"))
    }

    private fun awaitBusy(lifecycle: ControllerWorkoutLifecycle) {
        val deadline = System.nanoTime() + 1_000_000_000L
        while (!lifecycle.view().busy && System.nanoTime() < deadline) Thread.yield()
        assertTrue(lifecycle.view().busy)
    }
}
