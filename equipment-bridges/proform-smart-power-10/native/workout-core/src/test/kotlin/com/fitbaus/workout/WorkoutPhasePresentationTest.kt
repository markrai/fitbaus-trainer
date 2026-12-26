// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WorkoutPhasePresentationTest {
    private val catalog = NativeWorkoutCatalog.loadBundled()
    private fun ride(id: String = "Monday", sessionId: String = "ride"): WorkoutSession =
        WorkoutTransitions.start(sessionId, "athlete", WorkoutClock(1000, 10_000), catalog.freeze(id))

    private fun view(session: WorkoutSession?, ready: Boolean = true): WorkoutView =
        WorkoutView(session, !ready, ready)

    @Test
    fun warmupSubsectionPreviewDoesNotChangeOverallWarmupCountdown() {
        val session = ride("Friday:A")
        val before = requireNotNull(WorkoutPhaseProjection.project(session, 179_999))
        assertEquals("Very Easy", before.current.phase.detailName)
        assertEquals("Easy Steady", before.next?.phase?.detailName)
        assertEquals(1L, before.untilNextMs)
        assertEquals(540_001L, before.current.remainingMs)
        val after = requireNotNull(WorkoutPhaseProjection.project(session, 180_000))
        assertEquals("Easy Steady", after.current.phase.detailName)
        assertEquals("Moderate Build", after.next?.phase?.detailName)
        assertEquals(0, after.phaseProgressPermille)
        assertEquals(180_000L, after.key.startMs)
    }

    @Test
    fun intervalsAndCompletionPreviewFollowFrozenPlan() {
        val session = ride()
        val work = requireNotNull(WorkoutPhaseProjection.project(session, 720_000))
        assertEquals("cycle:0:0", work.current.phase.phaseId)
        assertEquals("cycle:0:1", work.next?.phase?.phaseId)
        assertEquals(60_000L, work.untilNextMs)
        val recovery = requireNotNull(WorkoutPhaseProjection.project(session, 780_000))
        assertEquals("cycle:1:0", recovery.next?.phase?.phaseId)
        val end = requireNotNull(session.plannedEndMs)
        val cooldown = requireNotNull(WorkoutPhaseProjection.project(session, end - 1))
        assertNull(cooldown.next)
        assertEquals(999, cooldown.progressPermille)
        assertNull(WorkoutPhaseProjection.project(session, end))
    }

    @Test
    fun earlyCooldownUsesEffectiveEndWithoutChangingFrozenPlan() {
        val started = ride("Thursday")
        val session = requireNotNull(WorkoutTransitions.earlyCooldown(started, WorkoutClock(61_123, 70_123)))
        val state = requireNotNull(WorkoutPhaseProjection.project(session, session.activeMs))
        assertEquals(NativePhaseKind.COOLDOWN, state.current.phase.kind)
        assertEquals(60_123L, state.key.startMs)
        assertEquals(360_123L, state.plannedEndMs)
        assertEquals(300_000L, state.untilNextMs)
        assertNull(state.next)
        assertEquals(0, state.phaseProgressPermille)
        assertEquals(started.frozenPlan, session.frozenPlan)
    }

    @Test
    fun transitionsAreDistinctAndCueExpiresWithoutReplay() {
        val tracker = WorkoutPhaseCueTracker()
        val session = ride()
        assertNull(tracker.update(view(session), 1000))
        assertNull(tracker.update(view(session), 720_999))
        val cue = requireNotNull(tracker.update(view(session), 721_000))
        assertEquals("cycle:0:0", cue.key.phaseId)
        assertTrue(cue.visibleFor(cue.key, 724_999))
        assertFalse(cue.visibleFor(cue.key, 725_000))
        assertEquals(cue, tracker.update(view(session), 723_000))
        assertNull(tracker.update(view(session), 725_000))
        assertNull(tracker.update(view(session), 726_000))
        val next = requireNotNull(tracker.update(view(session), 781_000))
        assertEquals("cycle:0:1", next.key.phaseId)
        assertFalse(cue.visibleFor(next.key, 781_000))
    }

    @Test
    fun pauseRecoveryStorageFailureAndReplacementClearCueBaseline() {
        val tracker = WorkoutPhaseCueTracker()
        val session = ride()
        tracker.update(view(session), 1000)
        assertTrue(tracker.update(view(session), 721_000) != null)
        val paused = WorkoutTransitions.pause(session, WorkoutClock(721_500, 730_500))
        assertNull(tracker.update(view(paused), 800_000))
        val resumed = WorkoutTransitions.resume(paused, WorkoutClock(800_000, 810_000))
        assertNull(tracker.update(view(resumed), 800_000))
        assertNull(tracker.update(view(resumed, ready = false), 800_500))
        assertNull(tracker.update(view(resumed), 801_000))
        val interrupted = WorkoutTransitions.recover(resumed)
        assertNull(tracker.update(view(interrupted), 900_000))
        assertNull(tracker.update(view(ride(sessionId = "other")), 900_000))
        val free = WorkoutTransitions.start("free", "athlete", WorkoutClock(1000, 10_000))
        assertNull(tracker.update(view(free), 2000))
        assertNull(WorkoutPhaseProjection.project(free, 1000))
    }

    @Test
    fun delayedTickShowsCurrentPhaseOnlyAndNotSkippedPhases() {
        val tracker = WorkoutPhaseCueTracker()
        val session = ride()
        tracker.update(view(session), 1000)
        val cue = requireNotNull(tracker.update(view(session), 901_000))
        assertEquals("cycle:1:1", cue.key.phaseId)
        assertNull(tracker.update(view(session), 1000 + requireNotNull(session.plannedEndMs)))
    }
}
