// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ManualResistanceHoldTest {
    private val hold = ManualResistanceHold()

    private fun poll(at: Long, level: Int?, rpm: Int? = 70, ready: Boolean = true,
        polled: Boolean = true, id: String = "ride"): ManualHoldDecision? =
        hold.observe(id, ready, rpm, polled, level, at)

    private fun learn(level: Int = 8): ManualHoldDecision {
        hold.arm("ride")
        assertNull(poll(0, 0))
        assertNull(poll(500, level))
        assertNull(poll(1500, level))
        val decision = requireNotNull(poll(2500, level))
        assertEquals(ManualHoldTrigger.LATCH, decision.trigger)
        return decision
    }

    private fun confirmed(level: Int = 8) {
        val command = learn(level)
        hold.complete(command, true, 2600)
        assertEquals(ManualHoldStatus.LEARNING, hold.view().status)
        assertNull(poll(3000, level))
        assertEquals(ManualHoldStatus.HOLDING, hold.view().status)
    }

    @Test
    fun enabledBeforePedalingWaitsWithoutWritingOrDisarming() {
        hold.arm("ride")
        assertEquals(ManualHoldStatus.WAITING, hold.view().status)
        assertTrue(hold.view().armed)
        assertNull(poll(0, null, rpm = 0, ready = false))
        assertNull(poll(500, 0, rpm = 0))
        assertNull(poll(10_000, 0, rpm = 0))
        assertEquals(ManualHoldStatus.WAITING, hold.view().status)
        assertNull(poll(11_000, 0, rpm = 60))
        assertEquals(ManualHoldStatus.LEARNING, hold.view().status)
        assertNull(poll(11_500, 4))
        assertNull(poll(12_500, 4))
        assertEquals(4, poll(13_500, 4)?.level)
    }

    @Test
    fun waitingLearnsOnlyFreshPedalingEvidenceAndDoesNotSurviveInterruption() {
        hold.arm("ride")
        assertNull(poll(0, 8, rpm = 0))
        assertNull(hold.view().candidate)
        assertNull(poll(500, 8, ready = false))
        assertNull(poll(1000, 8))
        assertEquals(8, hold.view().candidate)
        assertNull(poll(2000, 8))
        assertNull(hold.view().target)
        hold.suspend("Bike continuity lost")
        assertFalse(hold.view().armed)
        assertNull(poll(3000, 8))
        hold.arm("ride")
        assertNull(poll(5000, 0, id = "other"))
        assertEquals(ManualHoldStatus.SUSPENDED, hold.view().status)
    }

    @Test
    fun firstFreshNonzeroLevelIsCandidateNotIgnoredBaseline() {
        for (level in listOf(5, 4, 1)) {
            hold.release()
            assertNull(poll(0, level))
            hold.arm("ride")
            assertNull(poll(100, level))
            assertEquals(level, hold.view().candidate)
            assertNull(hold.view().target)
            assertNull(poll(100, level))
            assertNull(poll(1100, level))
            assertNull(poll(2099, level))
            val command = requireNotNull(poll(2100, level))
            assertEquals(level, command.level)
            assertEquals(ManualHoldTrigger.LATCH, command.trigger)
            hold.complete(command, true, 2200)
            assertEquals(ManualHoldStatus.LEARNING, hold.view().status)
            assertNull(poll(2400, level))
            assertEquals(ManualHoldStatus.HOLDING, hold.view().status)
        }
    }

    @Test
    fun initialCandidateResetDoesNotGuessOrRestoreUnconfirmedLoad() {
        hold.arm("ride")
        assertNull(poll(0, 5))
        assertEquals(5, hold.view().candidate)
        assertNull(poll(600, 5))
        assertNull(poll(1100, 0))
        assertNull(hold.view().candidate)
        assertNull(hold.view().target)
        assertTrue(hold.view().reason.orEmpty().contains("before latch"))
        assertNull(poll(2100, 0))
        assertNull(poll(3100, 0))
        assertNull(poll(3200, 4))
        assertNull(hold.view().reason)
        assertNull(poll(4200, 4))
        assertEquals(4, poll(5200, 4)?.level)
    }

    @Test
    fun initialCandidateStopsBeforeLatchAndCannotRestoreOnRestart() {
        hold.arm("ride")
        assertNull(poll(0, 5))
        assertNull(poll(1000, 5))
        assertNull(poll(1500, 5, rpm = 0))
        assertEquals(ManualHoldStatus.SUSPENDED, hold.view().status)
        assertNull(poll(2100, 5))
        assertNull(poll(3100, 0))
    }

    @Test
    fun newSelectionReplacesInitialCandidateAndRestartsDebounce() {
        hold.arm("ride")
        assertNull(poll(100, 8))
        assertNull(poll(1100, 8))
        assertNull(poll(1600, 7))
        assertEquals(7, hold.view().candidate)
        assertNull(poll(1600, 7))
        assertNull(poll(2600, 7))
        assertEquals(7, poll(3600, 7)?.level)
    }

    @Test
    fun zeroResetRestoresOnlyConfirmedRiderLevelAndDistinctPolls() {
        confirmed()
        assertNull(poll(4000, 8))
        assertNull(poll(5000, 0))
        assertNull(poll(5000, 0))
        assertNull(poll(6000, 0))
        assertNull(poll(7000, 0))
        val command = requireNotNull(poll(7500, 0))
        assertEquals(8, command.level)
        assertEquals(ManualHoldTrigger.ZERO_RESTORE, command.trigger)
        assertTrue(hold.authorized(command))
        hold.complete(command, true, 7600)
        assertNull(poll(8000, 8))
        assertEquals(ManualHoldStatus.HOLDING, hold.view().status)
    }

    @Test
    fun riderCanSelectOneAndOldLevelIsNeverRestoredWhileLearningNewLevel() {
        confirmed()
        assertNull(poll(4000, 1))
        assertNull(poll(5000, 0))
        assertNull(poll(6000, 0))
        assertNull(hold.view().target)
        assertNull(poll(7000, 1))
        assertNull(poll(8000, 1))
        assertEquals(1, poll(9000, 1)?.level)
    }

    @Test
    fun stopPauseReleaseAndConnectionLossInvalidateOutstandingDecision() {
        val command = learn()
        hold.release()
        assertFalse(hold.authorized(command))
        hold.complete(command, true, 2600)
        assertNull(hold.view().target)
        confirmed()
        assertNull(poll(3500, 0, rpm = 0))
        assertEquals(ManualHoldStatus.SUSPENDED, hold.view().status)
        assertNull(poll(4500, 0))
        confirmed()
        assertNull(poll(3500, 0, ready = false))
        assertFalse(hold.view().armed)
        confirmed()
        assertNull(poll(3500, 0, id = "different"))
        assertFalse(hold.view().armed)
    }

    @Test
    fun staleObservationAndUnknownResistanceFailClosed() {
        confirmed()
        assertNull(poll(3500, null, polled = false))
        assertNull(poll(4500, null, polled = false))
        assertNull(poll(5600, 0))
        assertEquals(ManualHoldStatus.SUSPENDED, hold.view().status)
        confirmed()
        assertNull(poll(3500, 16))
        assertFalse(hold.view().armed)
        confirmed()
        assertNull(poll(3500, null))
        assertFalse(hold.view().armed)
    }

    @Test
    fun failedOrUnconfirmedWriteDoesNotRetry() {
        val failed = learn()
        hold.complete(failed, false, 2600)
        assertFalse(hold.view().armed)
        assertNull(poll(3000, 0))
        val accepted = learn()
        hold.complete(accepted, true, 2600)
        for (at in listOf(3000L, 4000L, 5000L, 5600L)) assertNull(poll(at, 0))
        assertEquals(ManualHoldStatus.SUSPENDED, hold.view().status)
    }

    @Test
    fun correctionBudgetIsBoundedPerArm() {
        confirmed()
        var at = 3000L
        repeat(3) {
            val due = if (it == 0) 7500L else at + 5000L
            while (at + 1000L < due - 500L) {
                at += 1000L
                assertNull(poll(at, 8))
            }
            assertNull(poll(due - 500L, 0))
            val command = requireNotNull(poll(due, 0))
            assertEquals(ManualHoldTrigger.ZERO_RESTORE, command.trigger)
            hold.complete(command, true, due + 100)
            at = due + 500
            assertNull(poll(at, 8))
        }
        for (i in 1..4) assertNull(poll(at + i * 1000L, 8))
        assertNull(poll(at + 4500L, 0))
        assertNull(poll(at + 5000L, 0))
        assertEquals(ManualHoldStatus.SUSPENDED, hold.view().status)
    }
}
