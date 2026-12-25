// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host.books

import java.io.EOFException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal class BooksAudioRecovery {
    var positionMs: Long? = null
        private set
    var waiting = false
        private set
    private var attempts = 0

    val active: Boolean get() = positionMs != null

    fun failedAt(position: Long) {
        positionMs = position
        waiting = true
    }

    fun moveTo(position: Long) {
        if (active) positionMs = position
    }

    fun nextDelayMs(): Long? = if (waiting) DELAYS.getOrNull(attempts) else null

    fun beginAttempt(): Long? {
        if (nextDelayMs() == null) return null
        attempts++
        waiting = false
        return positionMs
    }

    fun allowManualAttempt() {
        if (waiting && attempts >= DELAYS.size) attempts = 0
    }

    fun reset() {
        positionMs = null
        waiting = false
        attempts = 0
    }

    fun status(wantsPlay: Boolean): String = when {
        !wantsPlay -> "Audio interrupted. Press Play to retry."
        waiting -> "Connection interrupted. Retrying audio…"
        else -> "Reconnecting audio…"
    }

    companion object {
        private val DELAYS = longArrayOf(2_000, 5_000, 10_000, 20_000, 30_000, 30_000)

        fun retryable(error: Throwable, networkCode: Boolean = false): Boolean {
            var cause: Throwable? = error
            var transient = networkCode
            repeat(16) {
                val current = cause ?: return transient
                when (current) {
                    is SSLException, is ProtocolException, is SecurityException, is IllegalArgumentException -> return false
                    is BooksHttpFailure -> return current.status in setOf(408, 429, 500, 502, 503, 504)
                    is SocketException, is SocketTimeoutException, is UnknownHostException, is EOFException -> transient = true
                }
                val next = current.cause
                if (next === current) return false
                cause = next
            }
            return false
        }
    }
}
