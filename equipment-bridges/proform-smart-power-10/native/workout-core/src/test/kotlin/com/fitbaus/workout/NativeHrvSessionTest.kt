// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NativeHrvSessionTest {
    private fun packet(vararg rr: Double, flags: Int = 16) = HeartRateMeasurement(75, flags, rr.toList())

    private fun alternating(session: NativeHrvSession, token: Long = 1, count: Int = 80): Long {
        var now = 1000L
        repeat(count) { i ->
            val rr = if (i % 2 == 0) 780.0 else 820.0
            now += rr.toLong()
            session.receive(token, packet(rr), now)
        }
        return now
    }

    @Test
    fun cleanRrMatchesKnownRmssdAndReachesStable() {
        val session = NativeHrvSession()
        session.connect(1, 1000)
        val now = alternating(session)
        val snapshot = session.snapshot(now)
        assertEquals(NativeHrvState.STABLE, snapshot.state)
        assertEquals(40.0, requireNotNull(snapshot.rmssdMs), 0.000001)
        assertEquals(40, snapshot.displayValue)
        assertTrue(snapshot.physiologicalDurationMs in 59_000.0..62_000.0)
        assertTrue(snapshot.successivePairs >= 70)
        assertEquals(0, snapshot.continuityBreaks)
    }

    @Test
    fun realisticJitterAndBatchedIntervalsStillReachStable() {
        val session = NativeHrvSession()
        session.connect(1, 1000)
        repeat(40) { i ->
            val now = 2600L + i * 1600L + if (i % 2 == 0) 75 else -75
            session.receive(1, packet(780.0, 820.0), now)
        }
        val snapshot = session.snapshot(65_000)
        assertEquals(NativeHrvState.STABLE, snapshot.state)
        assertEquals(40.0, requireNotNull(snapshot.rmssdMs), 0.000001)
        assertEquals(0, snapshot.continuityBreaks)
    }

    @Test
    fun duplicateBatchesDoNotCreateBeatsOrRefreshRr() {
        val session = NativeHrvSession()
        session.connect(1, 1000)
        session.receive(1, packet(780.0, 820.0), 2600)
        session.receive(1, packet(780.0, 820.0), 2700)
        val snapshot = session.snapshot(2700)
        assertEquals(2, snapshot.acceptedIntervals)
        assertEquals(1, snapshot.successivePairs)
        assertEquals(2, snapshot.retransmittedIntervals)
        session.receive(1, packet(780.0, 820.0), 4200)
        assertEquals(4, session.snapshot(4200).acceptedIntervals)
        assertEquals(3, session.snapshot(4200).successivePairs)
    }

    @Test
    fun equalIntervalsAtRealBeatSpacingRemainValid() {
        val session = NativeHrvSession()
        session.connect(1, 1000)
        repeat(25) { i -> session.receive(1, packet(800.0), 1800L + 800L * i) }
        val result = session.snapshot(21_000)
        assertEquals(NativeHrvState.LIVE, result.state)
        assertEquals(0, result.displayValue)
        assertEquals(24, result.successivePairs)
    }

    @Test
    fun malformedMissingContactAndBpmOnlyPacketsBreakPairingWithoutChangingBpmParser() {
        val session = NativeHrvSession()
        session.connect(1, 1000)
        session.receive(1, packet(800.0), 1800)
        session.receive(1, HeartRateMeasurement(76, 16, emptyList(), optionalFieldError = "truncated"), 2000)
        session.receive(1, packet(900.0), 2700)
        session.receive(1, HeartRateMeasurement(76, 0, emptyList()), 2900)
        session.receive(1, packet(850.0), 3550)
        session.receive(1, packet(850.0, flags = 20), 4400)
        assertEquals(NativeHrvState.NOISY, session.snapshot(4400).state)
        session.receive(1, packet(850.0, flags = 22), 5250)
        val snapshot = session.snapshot(5250)
        assertEquals(4, snapshot.acceptedIntervals)
        assertEquals(0, snapshot.successivePairs)
        assertEquals(3, snapshot.continuityBreaks)
    }

    @Test
    fun cleanBpmOnlyIsUnavailableAndLateRrRecovers() {
        val session = NativeHrvSession()
        session.connect(1, 1000)
        repeat(21) { i ->
            session.receive(1, HeartRateMeasurement(75, 0, emptyList()), 1000L + 1000L * i)
        }
        assertEquals(NativeHrvState.UNAVAILABLE, session.snapshot(21_000).state)
        session.receive(1, packet(800.0), 21_800)
        assertEquals(NativeHrvState.COLLECTING, session.snapshot(21_800).state)
        assertTrue(session.snapshot(21_800).rrAdvertised)
    }

    @Test
    fun presentButInvalidRrIsNotAnUnsupportedStrap() {
        val session = NativeHrvSession()
        session.connect(1, 1000)
        repeat(22) { i -> session.receive(1, packet(100.0), 1000L + i * 1000L) }
        val result = session.snapshot(22_000)
        assertEquals(NativeHrvState.NOISY, result.state)
        assertTrue(result.rrAdvertised)
        assertNull(result.displayValue)
    }

    @Test
    fun staleRrWithFreshBpmAndOldGenerationNeverDisplays() {
        val session = NativeHrvSession()
        session.connect(1, 1000)
        val now = alternating(session, count = 25)
        assertEquals(40, session.snapshot(now).displayValue)
        repeat(4) { i -> session.receive(1, HeartRateMeasurement(75, 0, emptyList()), now + 1000L * (i + 1)) }
        assertEquals(NativeHrvState.STALE, session.snapshot(now + 4000).state)
        assertNull(session.snapshot(now + 4000).displayValue)
        session.disconnect()
        assertEquals(NativeHrvState.DISCONNECTED, session.snapshot(now + 4000).state)
        session.connect(2, now + 5000)
        session.receive(1, packet(800.0), now + 5800)
        assertEquals(0, session.snapshot(now + 5800).acceptedIntervals)
    }

    @Test
    fun backwardOrOverlappingBeatCannotJoinAnUncertainSequence() {
        val session = NativeHrvSession()
        session.connect(1, 1000)
        session.receive(1, packet(800.0), 1800)
        session.receive(1, packet(700.0, 900.0), 2300)
        session.receive(1, packet(800.0), 3100)
        session.receive(1, packet(850.0), 2900)
        val snapshot = session.snapshot(3100)
        assertEquals(3, snapshot.acceptedIntervals)
        assertEquals(1, snapshot.successivePairs)
        assertEquals(1, snapshot.rejectedIntervals)
    }

    @Test
    fun unknownGapAndInvalidRrNeverContributeCrossGapDifference() {
        val session = NativeHrvSession()
        session.connect(1, 1000)
        session.receive(1, packet(800.0), 1800)
        session.receive(1, packet(800.0), 2600)
        session.receive(1, packet(1200.0), 6100)
        session.receive(1, packet(100.0, 900.0), 7100)
        val snapshot = session.snapshot(7100)
        assertEquals(4, snapshot.acceptedIntervals)
        assertEquals(1, snapshot.successivePairs)
        assertEquals(1, snapshot.rejectedIntervals)
        assertEquals(2, snapshot.continuityBreaks)
        assertNull(snapshot.displayValue)
        assertEquals(0, session.snapshot(70_000).acceptedIntervals)
    }
}
