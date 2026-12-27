// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.bikebridge.host.policy.ReadOnlyTransmitGate
import com.fitbaus.bikebridge.host.policy.SessionTransmitAuthorization
import com.fitbaus.bikebridge.host.policy.TransmitAllowlist
import com.fitbaus.bikebridge.host.policy.TransmitDecision
import com.fitbaus.bikebridge.host.usb.ProbeTransport
import com.fitbaus.bikebridge.host.usb.TransportFailureClass
import com.fitbaus.bikebridge.host.usb.TransportResult
import com.fitbaus.bikebridge.host.usb.ValidatedProbeTransport
import com.fitbaus.bikebridge.protocol.BikeField
import com.fitbaus.bikebridge.protocol.EquipmentCommand
import com.fitbaus.bikebridge.protocol.EquipmentDevice
import com.fitbaus.bikebridge.protocol.EquipmentFrameCodec
import com.fitbaus.bikebridge.protocol.EquipmentRequests
import com.fitbaus.bikebridge.protocol.EquipmentStatus
import com.fitbaus.bikebridge.protocol.WorkoutMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StagingLocalResistanceExchangeTest {
    private val bike = EquipmentDevice.FITNESS_BIKE

    private fun frame(level: Int = 3) = EquipmentRequests.writeResistance(bike, level, 22).encode()

    private fun confirmed(enabled: Boolean = true) = TransmitAllowlist(enabled).apply {
        beginAwaitingConfirmation(bike.id)
        confirmSessionPrimary(bike.id)
    }

    private fun statusFrame(status: EquipmentStatus): ByteArray {
        val length = EquipmentFrameCodec.RESPONSE_HEADER_LENGTH + 1
        val frame = ByteArray(length)
        frame[0] = bike.id.toByte()
        frame[1] = length.toByte()
        frame[2] = EquipmentCommand.READ_WRITE_DATA.id.toByte()
        frame[3] = requireNotNull(status.code).toByte()
        frame[length - 1] = EquipmentFrameCodec.checksum(frame, length).toByte()
        return frame
    }

    private inner class FakeBoundary(
        private val allowlist: TransmitAllowlist = confirmed(),
    ) : ProbeTransport {
        var attached = true
        var out = 0
        var beforeOut: () -> Unit = {}
        var result: TransportResult = TransportResult.Ok(statusFrame(EquipmentStatus.DONE))

        override fun transmitAllowlist(): TransmitAllowlist = allowlist
        override fun isAttached(): Boolean = attached
        override fun close() {
            attached = false
            allowlist.resetToMainOnly()
        }

        override fun exchange(request: ByteArray): TransportResult {
            beforeOut()
            if (!attached) return TransportResult.Failed(TransportFailureClass.DETACHED_BEFORE_OUT)
            val auth = allowlist.state() as? SessionTransmitAuthorization.Confirmed
                ?: return TransportResult.Failed(TransportFailureClass.POLICY_REJECTED)
            if (ReadOnlyTransmitGate.validateOutgoing(request, auth) !is TransmitDecision.Allow ||
                !allowlist.consumeLocalResistanceWrite(auth, request)) {
                return TransportResult.Failed(TransportFailureClass.POLICY_REJECTED)
            }
            out++
            return result
        }
    }

    @Test
    fun defaultAllowlistCannotGrantLocalPermission() {
        val allowlist = confirmed(false)
        assertThrows(IllegalArgumentException::class.java) { allowlist.permitLocalResistanceWrite(3) { true } }
        val raw = FakeBoundary(allowlist)
        val exchange = StagingLocalResistanceExchange(ValidatedProbeTransport(raw), { true })
        assertEquals(LocalExchangeResult.NOT_SENT, exchange.exchange(3, frame()) { true })
        assertEquals(0, raw.out)
    }

    @Test
    fun exactFrameOnlyAndSingleConsumption() {
        val allowlist = confirmed()
        var calls = 0
        val permit = allowlist.permitLocalResistanceWrite(3) { calls++; true }
        val alternatives = listOf(frame(2), frame(4),
            EquipmentRequests.writeWorkoutMode(bike, WorkoutMode.RESULTS).encode(),
            EquipmentRequests.read(bike, listOf(BikeField.RESISTANCE)).encode(),
            byteArrayOf(1, 2, 3))
        for (other in alternatives) {
            assertTrue(ReadOnlyTransmitGate.validateOutgoing(other, permit) is TransmitDecision.Reject)
            assertFalse(allowlist.consumeLocalResistanceWrite(permit, other))
        }
        assertEquals(0, calls)
        assertTrue(ReadOnlyTransmitGate.validateOutgoing(frame(), permit) is TransmitDecision.Allow)
        assertTrue(allowlist.consumeLocalResistanceWrite(permit, frame()))
        assertFalse(allowlist.consumeLocalResistanceWrite(permit, frame()))
        assertEquals(1, calls)
        assertTrue(ReadOnlyTransmitGate.validateOutgoing(frame(), allowlist.state()) is TransmitDecision.Reject)
    }

    @Test
    fun permitsAreMutuallyExclusive() {
        val allowlist = confirmed()
        for (level in listOf(0, 16, 22)) {
            assertThrows(IllegalArgumentException::class.java) { allowlist.permitLocalResistanceWrite(level) { true } }
        }
        allowlist.permitWorkoutModeWrite(WorkoutMode.RESULTS)
        assertThrows(IllegalArgumentException::class.java) { allowlist.permitLocalResistanceWrite(3) { true } }
        allowlist.revokeWorkoutModeWrite()
        allowlist.permitVerifySecurity()
        assertThrows(IllegalArgumentException::class.java) { allowlist.permitLocalResistanceWrite(3) { true } }
        allowlist.revokeVerifySecurity()
        allowlist.permitIdleModeLockout()
        assertThrows(IllegalArgumentException::class.java) { allowlist.permitLocalResistanceWrite(3) { true } }
        allowlist.revokeIdleModeLockout()
        allowlist.permitResistanceWrite()
        assertThrows(IllegalArgumentException::class.java) { allowlist.permitLocalResistanceWrite(3) { true } }
        allowlist.revokeResistanceWrite()
        val permit = allowlist.permitLocalResistanceWrite(3) { true }
        assertThrows(IllegalArgumentException::class.java) { allowlist.permitLocalResistanceWrite(4) { true } }
        assertThrows(IllegalArgumentException::class.java) { allowlist.permitWorkoutModeWrite(WorkoutMode.RESULTS) }
        assertThrows(IllegalArgumentException::class.java) { allowlist.permitVerifySecurity() }
        assertThrows(IllegalArgumentException::class.java) { allowlist.permitResistanceWrite() }
        assertThrows(IllegalArgumentException::class.java) { allowlist.permitIdleModeLockout() }
        allowlist.revokeLocalResistanceWrite(permit)
        assertFalse(allowlist.consumeLocalResistanceWrite(permit, frame()))
    }

    @Test
    fun resetAndCallbackCancellationInvalidatePermit() {
        val allowlist = confirmed()
        val old = allowlist.permitLocalResistanceWrite(3) { true }
        allowlist.resetToMainOnly()
        assertFalse(allowlist.consumeLocalResistanceWrite(old, frame()))
        allowlist.beginAwaitingConfirmation(bike.id)
        allowlist.confirmSessionPrimary(bike.id)
        val denied = allowlist.permitLocalResistanceWrite(3) { false }
        assertFalse(allowlist.consumeLocalResistanceWrite(denied, frame()))
        assertFalse(allowlist.consumeLocalResistanceWrite(denied, frame()))
        val reset = allowlist.permitLocalResistanceWrite(3) {
            allowlist.resetToMainOnly()
            true
        }
        assertFalse(allowlist.consumeLocalResistanceWrite(reset, frame()))
    }

    @Test
    fun revocationClearsOnlyItsOwnPermitAfterStateCopy() {
        val allowlist = confirmed()
        val old = allowlist.permitLocalResistanceWrite(3) { true }
        allowlist.revokeWorkoutModeWrite()
        assertFalse(allowlist.consumeLocalResistanceWrite(old, frame()))
        allowlist.revokeLocalResistanceWrite(old)
        val next = allowlist.permitLocalResistanceWrite(4) { true }
        allowlist.revokeLocalResistanceWrite(old)
        assertTrue(allowlist.consumeLocalResistanceWrite(next, frame(4)))
    }

    @Test
    fun wrapperAndFinalBoundaryBothValidate() {
        val raw = FakeBoundary()
        val transport = ValidatedProbeTransport(raw)
        val adapter = StagingLocalResistanceExchange(transport, { true })
        var callbacks = 0
        assertEquals(LocalExchangeResult.ACCEPTED, adapter.exchange(3, frame()) { callbacks++; true })
        assertEquals(1, callbacks)
        assertEquals(1, raw.out)
        assertNull((raw.transmitAllowlist().state() as SessionTransmitAuthorization.Confirmed).localResistanceWrite)
        assertTrue(transport.exchange(frame()) is TransportResult.Failed)
        assertEquals(1, raw.out)
    }

    @Test
    fun delayedCancellationAndWorkerLossCannotReachOut() {
        val raw = FakeBoundary()
        var ready = true
        var worker = true
        val adapter = StagingLocalResistanceExchange(ValidatedProbeTransport(raw), { worker })
        raw.beforeOut = { ready = false }
        assertEquals(LocalExchangeResult.NOT_SENT, adapter.exchange(3, frame()) { ready })
        assertEquals(0, raw.out)
        raw.beforeOut = { worker = false }
        assertEquals(LocalExchangeResult.NOT_SENT, adapter.exchange(3, frame()) { true })
        assertEquals(0, raw.out)
    }

    @Test
    fun invalidPacketAndOffWorkerDoNotReservePermit() {
        val raw = FakeBoundary()
        val adapter = StagingLocalResistanceExchange(ValidatedProbeTransport(raw), { true })
        assertEquals(LocalExchangeResult.NOT_SENT, adapter.exchange(3, frame(4)) { true })
        assertEquals(LocalExchangeResult.NOT_SENT, adapter.exchange(0, frame()) { true })
        assertEquals(LocalExchangeResult.NOT_SENT,
            StagingLocalResistanceExchange(raw, { false }).exchange(3, frame()) { true })
        assertEquals(0, raw.out)
        assertNull((raw.transmitAllowlist().state() as SessionTransmitAuthorization.Confirmed).localResistanceWrite)
    }

    @Test
    fun repliesAreTypedAndPermitsRevokedWithoutRetry() {
        val outcomes = listOf(
            TransportResult.Ok(statusFrame(EquipmentStatus.SECURITY_BLOCK)) to LocalExchangeResult.SECURITY_BLOCKED,
            TransportResult.Ok(null) to LocalExchangeResult.UNCERTAIN,
            TransportResult.Ok(byteArrayOf(0)) to LocalExchangeResult.UNCERTAIN,
            TransportResult.Failed(TransportFailureClass.IN_TIMEOUT_OR_FAILURE) to LocalExchangeResult.UNCERTAIN,
            TransportResult.Failed(TransportFailureClass.PARTIAL_OUT_WRITE) to LocalExchangeResult.UNCERTAIN,
        )
        for ((reply, expected) in outcomes) {
            val raw = FakeBoundary()
            raw.result = reply
            val adapter = StagingLocalResistanceExchange(ValidatedProbeTransport(raw), { true })
            assertEquals(expected, adapter.exchange(3, frame()) { true })
            assertEquals(1, raw.out)
            assertNull((raw.transmitAllowlist().state() as SessionTransmitAuthorization.Confirmed).localResistanceWrite)
        }
    }

    @Test
    fun offlineAuthorityComposesWithExactTransportAndIndependentReadback() {
        val raw = FakeBoundary()
        val adapter = StagingLocalResistanceExchange(ValidatedProbeTransport(raw), { true })
        val scope = LocalActuationScope("ride", "warmup", 0, 1, 1, "strap")
        val authority = LocalWorkoutActuation(LocalActuationEnvironment.OFFLINE_FIXTURE)
        val now = 10_000L
        fun evidence(level: Int, at: Long) = LocalActuationEvidence(
            scope, true, true, true, WorkoutMode.RUNNING, false, true, 83, 22,
            raw.transmitAllowlist().state(),
            LocalActuationReading(level, "r-$at", at),
            LocalActuationReading(65, "c-$at", at),
            LocalActuationReading(120, "h-$at", at),
        )
        assertTrue(authority.arm(evidence(0, now), now))
        val ticket = requireNotNull(authority.request(3, LocalTargetKind.BASELINE, evidence(0, now), now))
        val result = authority.dispatch(ticket, { evidence(0, now) }, { now },
            OfflineLocalResistanceTransport { packet, permit -> adapter.exchange(ticket.target, packet, permit) })
        assertEquals(LocalActuationStatus.AWAITING_READBACK, result.status)
        assertEquals(1, raw.out)
        assertEquals(LocalActuationStatus.AWAITING_READBACK, authority.observe(evidence(0, now), now).status)
        assertEquals(LocalActuationStatus.CONFIRMED, authority.observe(evidence(3, now + 200), now + 200).status)
    }

    @Test
    fun phaseChangeAtFinalBoundaryCancelsAuthorityAndUsbOut() {
        val raw = FakeBoundary()
        val adapter = StagingLocalResistanceExchange(ValidatedProbeTransport(raw), { true })
        val scope = LocalActuationScope("ride", "warmup", 0, 1, 1, "strap")
        val authority = LocalWorkoutActuation(LocalActuationEnvironment.OFFLINE_FIXTURE)
        val now = 10_000L
        var currentScope = scope
        fun evidence() = LocalActuationEvidence(
            currentScope, true, true, true, WorkoutMode.RUNNING, false, true, 83, 22,
            raw.transmitAllowlist().state(),
            LocalActuationReading(0, "r", now),
            LocalActuationReading(65, "c", now),
            LocalActuationReading(120, "h", now),
        )
        assertTrue(authority.arm(evidence(), now))
        val ticket = requireNotNull(authority.request(3, LocalTargetKind.BASELINE, evidence(), now))
        raw.beforeOut = { currentScope = scope.copy(phaseId = "work", phaseStartMs = 1) }
        val result = authority.dispatch(ticket, ::evidence, { now },
            OfflineLocalResistanceTransport { packet, permit -> adapter.exchange(ticket.target, packet, permit) })
        assertEquals(LocalActuationStatus.UNAVAILABLE, result.status)
        assertEquals(0, raw.out)
    }

    @Test
    fun forgedAcceptanceWithoutFinalPermitIsUncertain() {
        val allowlist = confirmed()
        val raw = object : ProbeTransport {
            override fun transmitAllowlist() = allowlist
            override fun isAttached() = true
            override fun close() = Unit
            override fun exchange(request: ByteArray) = TransportResult.Ok(statusFrame(EquipmentStatus.DONE))
        }
        assertEquals(LocalExchangeResult.UNCERTAIN,
            StagingLocalResistanceExchange(ValidatedProbeTransport(raw), { true }).exchange(3, frame()) { true })
        assertNull((allowlist.state() as SessionTransmitAuthorization.Confirmed).localResistanceWrite)
    }
}
