// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WorkoutCoordinatorTest {
    private class Store : WorkoutRepository {
        var row: WorkoutSession? = null
        val summaries = linkedMapOf<String, WorkoutSummary>()
        var fail = false
        var failSummary = false

        override fun athleteId(): String = "athlete"
        override fun current(): WorkoutSession? {
            check(!fail)
            return row
        }
        override fun commit(expected: WorkoutSession?, next: WorkoutSession, summary: WorkoutSummary?) {
            check(!fail && !(failSummary && summary != null))
            check(expected == row)
            if (summary != null) check(summaries.putIfAbsent(summary.sessionId, summary) == null)
            row = next
        }
    }

    private val store = Store()
    private var now = WorkoutClock(1000, 10_000)
    private var capacity = true
    private var ids = 0
    private fun coordinator() = WorkoutCoordinator(store, { "session-${++ids}" }, { now }, { capacity })
    private fun start(): WorkoutCoordinator = coordinator().also {
        assertEquals(WorkoutResult.APPLIED, it.restore())
        assertEquals(WorkoutResult.APPLIED, it.start())
    }
    private fun time(elapsed: Long, wall: Long = elapsed + 9000) { now = WorkoutClock(elapsed, wall) }

    @Test
    fun pauseResumeUsesMonotonicTimeDespiteWallClockChanges() {
        val c = start()
        time(6000, 100)
        assertEquals(WorkoutResult.APPLIED, c.pause("session-1"))
        time(9000, 100_000)
        assertEquals(WorkoutResult.APPLIED, c.resume("session-1"))
        time(11_000, 500)
        assertEquals(WorkoutResult.APPLIED, c.finish("session-1"))
        val summary = store.summaries.getValue("session-1")
        assertEquals(7000L, summary.activeMs)
        assertEquals(3000L, summary.pausedMs)
        assertFalse(summary.unknownGap)
    }

    @Test
    fun restoreRunningSessionDoesNotCountDowntimeAndRequiresExplicitResume() {
        val c = start()
        time(6000)
        c.checkpoint("session-1")
        time(100, 200_000)
        val recovered = coordinator()
        assertEquals(WorkoutResult.APPLIED, recovered.restore())
        assertEquals(WorkoutStatus.INTERRUPTED, recovered.view().session?.status)
        assertEquals(5000L, recovered.view().session?.activeMs)
        assertTrue(recovered.view().session!!.unknownGap)
        assertEquals(WorkoutResult.REJECTED, recovered.checkpoint("session-1"))
        recovered.resume("session-1")
        time(2100, 202_000)
        recovered.finish("session-1")
        assertEquals(7000L, store.summaries.getValue("session-1").activeMs)
    }

    @Test
    fun pausedRecoveryPreservesOnlyDurablePausedTime() {
        val c = start()
        time(2000)
        c.pause("session-1")
        time(5000)
        c.checkpoint("session-1")
        time(60_000)
        val recovered = coordinator()
        recovered.restore()
        assertEquals(WorkoutStatus.INTERRUPTED, recovered.view().session?.status)
        recovered.finish("session-1")
        val summary = store.summaries.getValue("session-1")
        assertEquals(1000L, summary.activeMs)
        assertEquals(3000L, summary.pausedMs)
        assertEquals(FinishReason.INTERRUPTED_FINISHED, summary.finishReason)
    }

    @Test
    fun duplicateStartFinishAndStaleIdsNeverCreateDuplicateSummary() {
        val c = start()
        assertEquals(WorkoutResult.REJECTED, c.start())
        assertEquals(WorkoutResult.REJECTED, c.finish("other"))
        time(2000)
        assertEquals(WorkoutResult.APPLIED, c.finish("session-1"))
        assertEquals(WorkoutResult.NO_OP, c.finish("session-1"))
        assertEquals(WorkoutResult.APPLIED, c.start())
        assertEquals(WorkoutResult.REJECTED, c.pause("session-1"))
        assertEquals(1, store.summaries.size)
        assertEquals("session-2", c.view().session?.id)
    }

    @Test
    fun failedSummaryRetainsFrozenEndAndRetriesAfterRestart() {
        val c = start()
        time(3000)
        store.failSummary = true
        assertEquals(WorkoutResult.SAVE_FAILED, c.finish("session-1"))
        assertEquals(WorkoutStatus.SAVE_FAILED, store.row?.status)
        assertEquals(2000L, store.row?.activeMs)
        assertTrue(store.summaries.isEmpty())
        time(20_000)
        val recovered = coordinator()
        recovered.restore()
        assertEquals(WorkoutStatus.SAVE_FAILED, recovered.view().session?.status)
        store.failSummary = false
        assertEquals(WorkoutResult.APPLIED, recovered.retrySave("session-1"))
        assertEquals(2000L, store.summaries.getValue("session-1").activeMs)
        assertEquals(12_000L, store.summaries.getValue("session-1").endedWallMs)
    }

    @Test
    fun failedCheckpointDisarmsUntilRestoreAndDoesNotAdvanceDurableTime() {
        val c = start()
        time(6000)
        store.fail = true
        assertEquals(WorkoutResult.STORAGE_FAILED, c.checkpoint("session-1"))
        assertTrue(c.view().storageError)
        assertEquals(0L, store.row?.activeMs)
        assertEquals(WorkoutResult.STORAGE_FAILED, c.finish("session-1"))
        store.fail = false
        c.restore()
        assertEquals(WorkoutStatus.INTERRUPTED, c.view().session?.status)
        assertEquals(0L, c.view().session?.activeMs)
    }

    @Test
    fun failedStartIsNotAcknowledgedAndCapacityGateLeavesStoreUntouched() {
        val c = coordinator()
        c.restore()
        capacity = false
        assertEquals(WorkoutResult.REJECTED, c.start())
        assertNull(store.row)
        capacity = true
        store.fail = true
        assertEquals(WorkoutResult.STORAGE_FAILED, c.start())
        assertNull(c.view().session)
        assertNull(store.row)
    }

    @Test
    fun discardDoesNotCreateHistoryAndAllowsNewSession() {
        val c = start()
        time(2500)
        assertEquals(WorkoutResult.APPLIED, c.discard("session-1"))
        assertEquals(WorkoutStatus.DISCARDED, c.view().session?.status)
        assertTrue(store.summaries.isEmpty())
        assertEquals(WorkoutResult.APPLIED, c.start())
    }

    @Test
    fun deletingLatestCompletedHistoryClearsCurrentAndAllowsNextStart() {
        val c = start()
        time(2500)
        assertEquals(WorkoutResult.APPLIED, c.finish("session-1"))
        assertEquals(WorkoutResult.APPLIED, c.deleteCompletedHistory("session-1") {
            check(store.summaries.remove("session-1") != null)
            store.row = null
            true
        })
        assertNull(c.view().session)
        assertTrue(store.summaries.isEmpty())
        assertEquals(WorkoutResult.APPLIED, c.start())
        assertEquals("session-2", store.row?.id)
    }

    @Test
    fun deletingHistoryNeverRemovesActiveSessionOrClearsUnrelatedCurrent() {
        val c = start()
        assertEquals(WorkoutResult.REJECTED, c.deleteCompletedHistory("session-1") {
            error("Active workout must not be deleted")
        })
        time(2500)
        c.finish("session-1")
        val current = c.view().session
        assertEquals(WorkoutResult.NO_OP, c.deleteCompletedHistory("absent") { false })
        assertEquals(WorkoutResult.APPLIED, c.deleteCompletedHistory("older") { true })
        assertEquals(current, c.view().session)
        assertEquals(current, store.row)
    }

    @Test
    fun monotonicReversalFailsClosedAtDurableCheckpoint() {
        val c = start()
        time(999)
        assertEquals(WorkoutResult.STORAGE_FAILED, c.pause("session-1"))
        assertTrue(c.view().storageError)
        assertEquals(WorkoutStatus.RUNNING, store.row?.status)
        c.restore()
        assertEquals(WorkoutStatus.INTERRUPTED, c.view().session?.status)
    }

    @Test
    fun restorationFailureIsNotAnIdleReadyState() {
        val c = coordinator()
        assertFalse(c.view().ready)
        store.fail = true
        assertEquals(WorkoutResult.STORAGE_FAILED, c.restore())
        assertFalse(c.view().ready)
        assertTrue(c.view().storageError)
        assertEquals(WorkoutResult.STORAGE_FAILED, c.start())
        store.fail = false
        assertEquals(WorkoutResult.APPLIED, c.restore())
        assertTrue(c.view().ready)
        assertFalse(c.view().storageError)
    }

    @Test
    fun competingStaleCoordinatorCannotOverwriteDurableRevision() {
        val first = start()
        time(2000)
        val second = coordinator()
        second.restore()
        assertEquals(WorkoutStatus.INTERRUPTED, store.row?.status)
        assertEquals(WorkoutResult.STORAGE_FAILED, first.pause("session-1"))
        assertEquals(WorkoutStatus.INTERRUPTED, store.row?.status)
        assertEquals(WorkoutResult.APPLIED, second.resume("session-1"))
        assertEquals(WorkoutStatus.RUNNING, store.row?.status)
    }

    @Test
    fun finalizingSessionRequiresExplicitRetryAfterRestart() {
        val c = start()
        val current = requireNotNull(store.row)
        time(3000)
        store.commit(current, WorkoutTransitions.finish(current, now))
        val recovered = coordinator()
        recovered.restore()
        assertEquals(WorkoutStatus.FINALIZING, recovered.view().session?.status)
        assertEquals(WorkoutResult.REJECTED, recovered.start())
        assertEquals(WorkoutResult.APPLIED, recovered.retrySave("session-1"))
        assertEquals(WorkoutResult.NO_OP, recovered.retrySave("session-1"))
        assertEquals(WorkoutStatus.COMPLETED, store.row?.status)
        assertEquals(WorkoutStatus.RUNNING, c.view().session?.status)
    }
}
