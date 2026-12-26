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

    private fun learn(level: Int = 5): ManualHoldDecision {
        hold.arm("ride")
        assertNull(poll(0, level))
        assertEquals(level, hold.view().candidate)
        assertNull(poll(499, level))
        val decision = requireNotNull(poll(500, level))
        assertEquals(ManualHoldTrigger.LATCH, decision.trigger)
        assertEquals(level, decision.level)
        return decision
    }

    private fun confirmed(level: Int = 5): ManualHoldDecision {
        val command = learn(level)
        hold.complete(command, true, 600)
        assertEquals(ManualHoldStatus.LEARNING, hold.view().status)
        assertNull(poll(800, level))
        assertEquals(ManualHoldStatus.HOLDING, hold.view().status)
        return command
    }

    @Test
    fun explicitArmAtRestWaitsForFreshPedalingAndNeverWritesZero() {
        assertNull(poll(0, 5))
        hold.arm("ride")
        assertEquals(ManualHoldStatus.WAITING, hold.view().status)
        assertNull(poll(0, 5, rpm = 0))
        assertNull(poll(10_000, 5, ready = false))
        assertNull(poll(11_000, null, polled = false))
        assertNull(poll(11_500, 0))
        assertNull(poll(12_000, 0))
        assertNull(hold.view().candidate)
        assertNull(poll(12_500, 4))
        assertEquals(4, poll(13_000, 4)?.level)
    }

    @Test
    fun firstNonzeroLevelUsesTwoDistinctFreshObservationsAndHalfSecondDebounce() {
        for (level in listOf(5, 4, 1, 15)) {
            hold.release()
            hold.arm("ride")
            assertNull(poll(100, level))
            assertNull(poll(100, level))
            assertNull(poll(599, level))
            assertNull(poll(600, null, polled = false))
            val command = requireNotNull(poll(601, level))
            assertEquals(level, command.level)
            assertTrue(hold.authorized(command))
            hold.complete(command, true, 650)
            assertNull(poll(800, level))
            assertEquals(ManualHoldStatus.HOLDING, hold.view().status)
        }
    }

    @Test
    fun confirmedLevelDoesNotGeneratePeriodicWritesEvenBeyondResetInterval() {
        val command = confirmed()
        assertFalse(hold.authorized(command))
        for (i in 1..90) assertNull(poll(800L + i * 1000L, 5))
        assertEquals(ManualHoldStatus.HOLDING, hold.view().status)
        assertEquals(5, hold.view().target)
    }

    @Test
    fun observedZeroAfterConfirmedWriteDisarmsInsteadOfRestoringLoad() {
        confirmed()
        assertNull(poll(1200, 0))
        assertEquals(ManualHoldStatus.SUSPENDED, hold.view().status)
        assertTrue(hold.view().reason.orEmpty().contains("reset after latch"))
        assertNull(hold.view().target)
        assertNull(poll(1700, 0))
        assertNull(poll(2200, 5))
        assertNull(poll(3200, 5))
    }

    @Test
    fun unconfirmedCandidateResetIsNotRestored() {
        hold.arm("ride")
        assertNull(poll(0, 5))
        assertNull(poll(300, 0))
        assertNull(hold.view().candidate)
        assertTrue(hold.view().reason.orEmpty().contains("before latch"))
        assertNull(poll(800, 0))
        assertNull(poll(1000, 4))
        assertEquals(4, poll(1500, 4)?.level)
    }

    @Test
    fun preWriteCadenceDropoutDiscardsCandidateAndRequiresFreshNonzeroDebounce() {
        hold.arm("ride")
        assertNull(poll(0, 5))
        assertNull(poll(300, null, rpm = 0, polled = false))
        assertTrue(hold.view().armed)
        assertNull(hold.view().candidate)
        assertNull(poll(400, 5, rpm = 0))
        assertNull(poll(600, null, rpm = 46, polled = false))
        assertNull(poll(800, 4, rpm = 46))
        assertEquals(4, hold.view().candidate)
        assertNull(poll(1299, 4))
        assertEquals(4, poll(1300, 4)?.level)
    }

    @Test
    fun preWriteCadenceDropoutRecoveryAtZeroCannotRestoreOldCandidate() {
        hold.arm("ride")
        assertNull(poll(0, 5))
        assertNull(poll(200, 5, rpm = 0))
        assertNull(poll(600, 0))
        assertNull(hold.view().candidate)
        assertNull(poll(1100, 0))
        assertNull(poll(1600, 0))
    }

    @Test
    fun sustainedLowCadenceOrUnavailableReadRequiresExplicitRearm() {
        hold.arm("ride")
        assertNull(poll(0, 5))
        assertNull(poll(300, 5, rpm = 0))
        assertNull(poll(1299, 5, rpm = 0))
        assertNull(poll(1300, 5))
        assertFalse(hold.view().armed)
        assertNull(poll(1800, 5))
        hold.arm("ride")
        assertNull(poll(2000, 5))
        assertNull(poll(2200, null, rpm = null, polled = false))
        assertFalse(hold.view().armed)
    }

    @Test
    fun cadenceDropoutAfterAnyWriteNeverAutomaticallyRearms() {
        confirmed()
        assertNull(poll(1000, 5, rpm = 0))
        assertFalse(hold.view().armed)
        assertNull(poll(1200, 5))
        assertNull(poll(1800, 5))
        assertNull(poll(2400, 0))
    }

    @Test
    fun changedSelectionRestartsDebounceAndPreservesThreeSecondWriteSpacing() {
        val old = confirmed(5)
        assertNull(poll(1000, 4))
        assertNull(poll(1200, 3))
        assertNull(poll(1700, 3))
        assertNull(poll(2700, 3))
        assertNull(poll(3499, 3))
        val next = requireNotNull(poll(3500, 3))
        assertEquals(3, next.level)
        assertFalse(hold.authorized(old))
        hold.complete(next, true, 3600)
        assertNull(poll(3800, 3))
        assertEquals(3, hold.view().target)
    }

    @Test
    fun releaseDisconnectAndSessionReplacementInvalidateAuthorization() {
        val decision = learn()
        hold.release()
        assertFalse(hold.authorized(decision))
        hold.complete(decision, true, 600)
        assertNull(hold.view().target)
        confirmed()
        assertNull(poll(1000, 5, ready = false))
        assertFalse(hold.view().armed)
        confirmed()
        assertNull(poll(1000, 5, id = "other"))
        assertFalse(hold.view().armed)
    }

    @Test
    fun staleAndOutOfRangeResistanceFailClosed() {
        confirmed()
        assertNull(poll(1800, null, polled = false))
        assertNull(poll(2800, null, polled = false))
        assertNull(poll(3301, 5))
        assertFalse(hold.view().armed)
        confirmed()
        assertNull(poll(1000, 16))
        assertFalse(hold.view().armed)
        confirmed()
        assertNull(poll(1000, null))
        assertFalse(hold.view().armed)
    }

    @Test
    fun failedAndUnconfirmedWritesDoNotRetry() {
        val failed = learn()
        hold.complete(failed, false, 600)
        assertFalse(hold.view().armed)
        assertNull(poll(800, 5))
        val accepted = learn()
        hold.complete(accepted, true, 600)
        for (at in listOf(800L, 1800L, 2800L, 3600L)) assertNull(poll(at, 0))
        assertFalse(hold.view().armed)
        assertNull(poll(4000, 5))
    }

    @Test
    fun confirmationAfterDeadlineCannotQualifyLatch() {
        val command = learn()
        hold.complete(command, true, 600)
        assertNull(poll(800, 0))
        assertNull(poll(1800, 0))
        assertNull(poll(2800, 0))
        assertNull(poll(3600, 5))
        assertFalse(hold.view().armed)
    }
}
