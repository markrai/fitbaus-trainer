// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host.controller

import java.util.concurrent.atomic.AtomicBoolean

internal class HidClaimGate {
    private val held = AtomicBoolean(false)

    fun isHeld(): Boolean = held.get()
    fun tryAcquire(): Boolean = held.compareAndSet(false, true)
    fun release() = held.set(false)
}

internal class HidRequestPump<T : Any>(
    private val requests: List<T>,
    private val submit: (T) -> Boolean,
    private val awaitCompletion: () -> T?,
    private val cancel: (T) -> Unit,
    private val consume: (T) -> Unit,
    private val release: (Boolean) -> Boolean,
    private val finished: (Boolean) -> Unit,
) {
    private val stopRequested = AtomicBoolean(false)
    private val ioLock = Any()
    private val pending = ArrayList<T>()
    private var cancellationSent = false
    private var closed = false

    fun requestStop() {
        if (!stopRequested.compareAndSet(false, true)) return
        try {
            Thread({
                synchronized(ioLock) {
                    if (!closed) cancelPending()
                }
            }, "FitbausHidCancel").apply { isDaemon = true; start() }
        } catch (_: RuntimeException) {
            return
        }
    }

    fun abandonBeforeStart() {
        stopRequested.set(true)
        run()
    }

    fun run() {
        try {
            for (request in requests) {
                if (!enqueue(request)) {
                    stopRequested.set(true)
                    break
                }
            }
            while (true) {
                val outstanding = synchronized(ioLock) {
                    if (stopRequested.get()) cancelPending()
                    pending.isNotEmpty()
                }
                if (!outstanding) break
                val completed = awaitCompletion() ?: break
                val found = synchronized(ioLock) {
                    val index = pending.indexOfFirst { it === completed }
                    if (index < 0) false else {
                        pending.removeAt(index)
                        true
                    }
                }
                if (!found) break
                if (stopRequested.get()) continue
                consume(completed)
                if (!enqueue(completed)) stopRequested.set(true)
            }
        } catch (_: Exception) {
            stopRequested.set(true)
        } finally {
            stopRequested.set(true)
            val released = synchronized(ioLock) {
                closed = true
                cancelPending()
                try { release(pending.isNotEmpty()) } catch (_: Exception) { false }
            }
            finished(released)
        }
    }

    private fun enqueue(request: T): Boolean = synchronized(ioLock) {
        if (stopRequested.get() || !submit(request)) return@synchronized false
        pending.add(request)
        true
    }

    private fun cancelPending() {
        if (cancellationSent) return
        cancellationSent = true
        pending.forEach { try { cancel(it) } catch (_: Exception) {} }
    }
}
