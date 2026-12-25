// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class HidRequestPumpTest {
    private fun await(latch: CountDownLatch) = assertTrue(latch.await(5, TimeUnit.SECONDS))

    @Test
    fun stopCancelsWithoutClosingWhileNativeWaitIsBlocked() {
        val gate = HidClaimGate()
        assertTrue(gate.tryAcquire())
        val request = Any()
        val waiting = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val allowCompletion = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val released = AtomicBoolean(false)
        val outstanding = AtomicReference<Boolean>()
        val submitted = AtomicInteger()
        val consumed = AtomicInteger()
        val cancellations = AtomicInteger()
        val pump = HidRequestPump(
            requests = listOf(request),
            submit = { submitted.incrementAndGet(); true },
            awaitCompletion = { waiting.countDown(); await(allowCompletion); request },
            cancel = { cancellations.incrementAndGet(); cancelled.countDown() },
            consume = { consumed.incrementAndGet() },
            release = { outstanding.set(it); released.set(true); true },
            finished = {
                if (it) {
                    gate.release()
                    finished.countDown()
                }
            },
        )
        val worker = Thread { pump.run() }.apply { isDaemon = true; start() }
        try {
            await(waiting)
            pump.requestStop()
            pump.requestStop()
            await(cancelled)
            assertFalse(released.get())
            assertTrue(gate.isHeld())
            assertFalse(gate.tryAcquire())
            assertTrue(worker.isAlive)
        } finally {
            allowCompletion.countDown()
        }
        await(finished)
        worker.join(5000)
        assertFalse(worker.isAlive)
        assertTrue(released.get())
        assertFalse(outstanding.get())
        assertFalse(gate.isHeld())
        assertTrue(gate.tryAcquire())
        gate.release()
        assertEquals(1, submitted.get())
        assertEquals(1, cancellations.get())
        assertEquals(0, consumed.get())
    }

    @Test
    fun stopBeforeWorkerStartsNeverQueuesOrWaits() {
        val released = AtomicBoolean(false)
        val pump = HidRequestPump(
            requests = listOf(Any()),
            submit = { error("queued after stop") },
            awaitCompletion = { error("waited without a request") },
            cancel = { error("cancelled an unqueued request") },
            consume = { error("published after stop") },
            release = { assertFalse(it); true },
            finished = { released.set(it) },
        )
        pump.requestStop()
        pump.run()
        assertTrue(released.get())
    }

    @Test
    fun partialQueueFailureCancelsAndDrainsOnlySubmittedRequests() {
        val first = Any()
        val second = Any()
        val cancelled = mutableListOf<Any>()
        val released = AtomicBoolean(false)
        val pump = HidRequestPump(
            requests = listOf(first, second),
            submit = { it === first },
            awaitCompletion = { first },
            cancel = { cancelled.add(it) },
            consume = { error("published after queue failure") },
            release = { assertFalse(it); true },
            finished = { released.set(it) },
        )
        pump.run()
        assertEquals(listOf(first), cancelled)
        assertTrue(released.get())
    }

    @Test
    fun nativeWaitFailureRequiresConnectionFirstCleanup() {
        val request = Any()
        val cancelled = mutableListOf<Any>()
        val released = AtomicBoolean(false)
        val pump = HidRequestPump(
            requests = listOf(request),
            submit = { true },
            awaitCompletion = { null },
            cancel = { cancelled.add(it) },
            consume = { error("no completed request") },
            release = { assertTrue(it); true },
            finished = { released.set(it) },
        )
        pump.run()
        assertEquals(listOf(request), cancelled)
        assertTrue(released.get())
    }

    @Test
    fun cleanupFailureDoesNotReleaseClaimGate() {
        val gate = HidClaimGate()
        assertTrue(gate.tryAcquire())
        val released = AtomicReference<Boolean>()
        val pump = HidRequestPump(
            requests = listOf(Any()),
            submit = { true },
            awaitCompletion = { null },
            cancel = {},
            consume = { error("no completed request") },
            release = { false },
            finished = {
                released.set(it)
                if (it) gate.release()
            },
        )
        pump.run()
        assertFalse(released.get())
        assertTrue(gate.isHeld())
        assertFalse(gate.tryAcquire())
    }

    @Test
    fun normalCompletionPublishesAndRequeuesUntilWaitEnds() {
        val request = Any()
        var submissions = 0
        var waits = 0
        var consumed = 0
        var released = false
        val pump = HidRequestPump(
            requests = listOf(request),
            submit = { submissions++; true },
            awaitCompletion = { if (waits++ == 0) request else null },
            cancel = {},
            consume = { consumed++ },
            release = { assertTrue(it); true },
            finished = { released = it },
        )
        pump.run()
        assertEquals(2, submissions)
        assertEquals(1, consumed)
        assertTrue(released)
    }
}
