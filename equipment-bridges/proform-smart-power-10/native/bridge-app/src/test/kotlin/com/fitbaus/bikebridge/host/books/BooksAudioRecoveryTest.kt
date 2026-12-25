// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host.books

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.EOFException
import java.io.IOException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class BooksAudioRecoveryTest {
    @Test
    fun preservesLocalPositionAndUsesBoundedBackoff() {
        val recovery = BooksAudioRecovery()
        recovery.failedAt(75_500)
        for (delay in listOf(2_000L, 5_000L, 10_000L, 20_000L, 30_000L, 30_000L)) {
            assertEquals(delay, recovery.nextDelayMs())
            assertEquals(75_500L, recovery.beginAttempt())
            assertNull(recovery.nextDelayMs())
            assertFalse(recovery.waiting)
            recovery.failedAt(75_500)
        }
        assertNull(recovery.nextDelayMs())
        assertNull(recovery.beginAttempt())
        assertTrue(recovery.active)
        assertEquals(75_500L, recovery.positionMs)
    }

    @Test
    fun explicitPlayAfterExhaustionStartsFreshBudgetAtSamePosition() {
        val recovery = BooksAudioRecovery()
        repeat(6) {
            recovery.failedAt(123_456)
            recovery.beginAttempt()
        }
        recovery.failedAt(123_456)
        recovery.allowManualAttempt()
        assertEquals(2_000L, recovery.nextDelayMs())
        assertEquals(123_456L, recovery.beginAttempt())
    }

    @Test
    fun merelySchedulingOrPausingDoesNotSpendAnAttempt() {
        val recovery = BooksAudioRecovery()
        recovery.failedAt(100)
        repeat(20) { assertEquals(2_000L, recovery.nextDelayMs()) }
        assertTrue(recovery.status(false).contains("Press Play"))
        assertEquals(100L, recovery.beginAttempt())
        recovery.failedAt(100)
        assertEquals(5_000L, recovery.nextDelayMs())
    }

    @Test
    fun seekDuringInterruptionReplacesRecoveryPosition() {
        val recovery = BooksAudioRecovery()
        recovery.failedAt(59_000)
        recovery.moveTo(61_000)
        assertEquals(61_000L, recovery.beginAttempt())
        recovery.moveTo(90_000)
        assertEquals(90_000L, recovery.positionMs)
    }

    @Test
    fun readyStopOrReplacementCanResetAllRecoveryState() {
        val recovery = BooksAudioRecovery()
        recovery.failedAt(100)
        recovery.beginAttempt()
        recovery.reset()
        assertFalse(recovery.active)
        assertFalse(recovery.waiting)
        assertNull(recovery.positionMs)
        assertNull(recovery.beginAttempt())
        recovery.moveTo(999)
        assertNull(recovery.positionMs)
        recovery.failedAt(200)
        assertEquals(2_000L, recovery.nextDelayMs())
    }

    @Test
    fun classifiesTransportFailuresThroughWrappedCauses() {
        for (cause in listOf(SocketException("reset"), SocketTimeoutException(), UnknownHostException(), EOFException())) {
            assertTrue(BooksAudioRecovery.retryable(IOException("wrapped", cause)))
        }
        assertTrue(BooksAudioRecovery.retryable(IOException(), networkCode = true))
        assertFalse(BooksAudioRecovery.retryable(IOException("unclassified")))
    }

    @Test
    fun onlySelectedHttpStatusesAreTransient() {
        for (status in listOf(408, 429, 500, 502, 503, 504)) {
            assertTrue(BooksAudioRecovery.retryable(IOException(BooksHttpFailure(status))))
        }
        for (status in listOf(400, 401, 403, 404, 416, 501)) {
            assertFalse(BooksAudioRecovery.retryable(IOException(BooksHttpFailure(status)), networkCode = true))
        }
    }

    @Test
    fun protocolCertificateAndAuthorizationFailuresFailClosed() {
        for (cause in listOf(ProtocolException(), SSLHandshakeException("bad certificate"), SecurityException(), IllegalArgumentException())) {
            assertFalse(BooksAudioRecovery.retryable(IOException(cause), networkCode = true))
        }
    }
}
