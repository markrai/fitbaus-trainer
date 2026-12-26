// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StructuredWorkoutTest {
    private val catalog = NativeWorkoutCatalog.loadBundled()
    private val recovery = catalog.freeze("Sunday")
    private val threshold = catalog.freeze("Thursday")

    private class Store : WorkoutRepository {
        var row: WorkoutSession? = null
        var summary: WorkoutSummary? = null
        var rejectSummary = false
        var rejectWrite = false

        override fun athleteId(): String = "athlete"
        override fun current(): WorkoutSession? = row
        override fun commit(expected: WorkoutSession?, next: WorkoutSession, summary: WorkoutSummary?) {
            check(!rejectWrite && expected == row)
            if (summary != null) {
                check(!rejectSummary)
                check(this.summary == null)
                this.summary = summary
            }
            row = next
        }
    }

    private val store = Store()
    private var clock = WorkoutClock(1000, 10_000)
    private fun setTime(elapsed: Long, wall: Long = 10_000 + elapsed - 1000) {
        clock = WorkoutClock(elapsed, wall)
    }
    private fun engine(): WorkoutCoordinator = WorkoutCoordinator(store, { "ride" }, { clock }, { true })
    private fun start(plan: FrozenWorkoutPlan = recovery): WorkoutCoordinator = engine().also {
        assertEquals(WorkoutResult.APPLIED, it.restore())
        assertEquals(WorkoutResult.APPLIED, it.start(plan))
    }

    @Test
    fun everyPlanRoundTripsWithExactSourceTargetsAndTimeline() {
        for (p in catalog.plans) {
            val frozen = catalog.freeze(p.id)
            val decoded = FrozenWorkoutPlan(frozen.payload)
            assertEquals(frozen, decoded)
            assertEquals(catalog.sourceSha256, decoded.sourceSha256)
            assertEquals(p.name, decoded.plan.name)
            assertEquals(p.phases, decoded.plan.phases)
            assertEquals(p.totalSec * 1000L, decoded.endMs(null))
            for (sec in 0..p.totalSec) {
                assertEquals(p.phaseAt(sec * 1000L), decoded.phaseAt(sec * 1000L, null))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            FrozenWorkoutPlan(recovery.payload.replaceFirst("FITBAUS_NATIVE_CATALOG\t1", "FITBAUS_NATIVE_CATALOG\t2"))
        }
    }

    @Test
    fun naturalCompletionCapsLateWorkerAndSavesExactlyOnce() {
        val c = start()
        setTime(1000 + recovery.endMs(null) - 1)
        assertEquals(WorkoutResult.NO_OP, c.completeIfDue("ride"))
        assertEquals(0L, store.row?.revision)
        setTime(1000 + recovery.endMs(null) + 4000)
        assertEquals(WorkoutResult.APPLIED, c.completeIfDue("ride"))
        assertEquals(WorkoutStatus.COMPLETED, store.row?.status)
        assertEquals(recovery.endMs(null), store.summary?.activeMs)
        assertEquals(FinishReason.PLAN_COMPLETED, store.summary?.finishReason)
        assertEquals(recovery, store.summary?.frozenPlan)
        assertEquals(WorkoutResult.NO_OP, c.completeIfDue("ride"))
        assertEquals(WorkoutResult.NO_OP, c.finish("ride"))
    }

    @Test
    fun checkpointAndPauseAtEndFinalizeInsteadOfOverrunning() {
        val started = WorkoutTransitions.start("ride", "athlete", clock, recovery)
        val late = WorkoutClock(clock.elapsedMs + recovery.endMs(null) + 1, 50_000)
        for (next in listOf(WorkoutTransitions.checkpoint(started, late), WorkoutTransitions.pause(started, late),
            WorkoutTransitions.finish(started, late))) {
            assertEquals(WorkoutStatus.FINALIZING, next.status)
            assertEquals(recovery.endMs(null), next.activeMs)
            assertEquals(FinishReason.PLAN_COMPLETED, next.finishReason)
        }
    }

    @Test
    fun pausedEarlyCooldownResumesAndRetainsOriginalPlan() {
        val c = start(threshold)
        setTime(61_123)
        assertEquals(WorkoutResult.APPLIED, c.pause("ride"))
        setTime(91_123)
        assertEquals(WorkoutResult.APPLIED, c.earlyCooldown("ride"))
        val row = requireNotNull(store.row)
        assertEquals(WorkoutStatus.RUNNING, row.status)
        assertEquals(60_123L, row.earlyCooldownMs)
        assertEquals(30_000L, row.pausedMs)
        assertEquals(threshold, row.frozenPlan)
        assertEquals(NativePhaseKind.COOLDOWN, row.phaseAt(row.activeMs)?.phase?.kind)
        assertEquals(300_000L, row.phaseAt(row.activeMs)?.remainingMs)
        assertEquals(WorkoutResult.NO_OP, c.earlyCooldown("ride"))
        setTime(391_123)
        assertEquals(WorkoutResult.APPLIED, c.completeIfDue("ride"))
        assertEquals(360_123L, store.summary?.activeMs)
        assertEquals(FinishReason.EARLY_COOLDOWN_COMPLETED, store.summary?.finishReason)
        assertEquals(60_123L, store.summary?.earlyCooldownMs)
    }

    @Test
    fun scheduledCooldownDoesNotResetItsCountdown() {
        val c = start()
        setTime(1000 + recovery.scheduledCooldownMs + 30_000)
        assertEquals(WorkoutResult.NO_OP, c.earlyCooldown("ride"))
        assertNull(store.row?.earlyCooldownMs)
        assertEquals(WorkoutResult.APPLIED, c.pause("ride"))
        setTime(clock.elapsedMs + 20_000)
        assertEquals(WorkoutResult.APPLIED, c.earlyCooldown("ride"))
        assertNull(store.row?.earlyCooldownMs)
        val row = requireNotNull(store.row)
        assertEquals(150_000L, row.phaseAt(row.activeMs)?.remainingMs)
    }

    @Test
    fun restartRetainsFrozenPlanAndEarlyCooldownWithoutCountingDowntime() {
        val first = start(threshold)
        setTime(61_000)
        first.earlyCooldown("ride")
        setTime(71_000)
        first.checkpoint("ride")
        setTime(500, 200_000)
        val recovered = engine()
        assertEquals(WorkoutResult.APPLIED, recovered.restore())
        val row = requireNotNull(store.row)
        assertEquals(WorkoutStatus.INTERRUPTED, row.status)
        assertTrue(row.unknownGap)
        assertEquals(threshold, row.frozenPlan)
        assertEquals(60_000L, row.earlyCooldownMs)
        assertEquals(70_000L, row.activeMs)
        assertEquals(290_000L, row.phaseAt(row.activeMs)?.remainingMs)
        assertEquals(WorkoutResult.NO_OP, recovered.completeIfDue("ride"))
        assertEquals(WorkoutResult.APPLIED, recovered.resume("ride"))
        setTime(290_500, 490_000)
        assertEquals(WorkoutResult.APPLIED, recovered.completeIfDue("ride"))
        assertEquals(360_000L, store.summary?.activeMs)
        assertTrue(requireNotNull(store.summary).unknownGap)
    }

    @Test
    fun failedAutomaticSaveRetainsReasonAndFrozenEnd() {
        val c = start()
        store.rejectSummary = true
        setTime(1000 + recovery.endMs(null) + 500)
        assertEquals(WorkoutResult.SAVE_FAILED, c.completeIfDue("ride"))
        val pending = requireNotNull(store.row)
        assertEquals(WorkoutStatus.SAVE_FAILED, pending.status)
        assertEquals(FinishReason.PLAN_COMPLETED, pending.finishReason)
        assertEquals(recovery, pending.frozenPlan)
        assertNull(store.summary)
        setTime(500, 300_000)
        val restored = engine()
        restored.restore()
        store.rejectSummary = false
        assertEquals(WorkoutResult.APPLIED, restored.retrySave("ride"))
        assertEquals(pending.endedWallMs, store.summary?.endedWallMs)
        assertEquals(pending.activeMs, store.summary?.activeMs)
        assertEquals(pending.finishReason, store.summary?.finishReason)
    }

    @Test
    fun pausedAndFreestyleNeverAutoCompleteAndManualFinishIsDistinct() {
        val c = start()
        setTime(2000)
        c.pause("ride")
        setTime(10_000_000)
        assertEquals(WorkoutResult.NO_OP, c.completeIfDue("ride"))
        assertEquals(WorkoutResult.APPLIED, c.finish("ride"))
        assertEquals(FinishReason.USER_FINISHED, store.summary?.finishReason)
        assertEquals(1000L, store.summary?.activeMs)
        val free = WorkoutTransitions.start("free", "athlete", clock)
        assertNull(WorkoutTransitions.completeIfDue(free, WorkoutClock(clock.elapsedMs + 1000, clock.wallMs + 1000)))
        assertNull(WorkoutTransitions.earlyCooldown(free, clock))
        assertFalse(free.terminal)
    }

    @Test
    fun storageFailureAndStaleSessionCannotChangePlan() {
        val c = start()
        setTime(2000)
        assertEquals(WorkoutResult.REJECTED, c.earlyCooldown("wrong"))
        assertEquals(WorkoutResult.REJECTED, c.start(threshold))
        store.rejectWrite = true
        assertEquals(WorkoutResult.STORAGE_FAILED, c.earlyCooldown("ride"))
        assertNull(store.row?.earlyCooldownMs)
        assertEquals(recovery, store.row?.frozenPlan)
        assertTrue(c.view().storageError)
    }
}
