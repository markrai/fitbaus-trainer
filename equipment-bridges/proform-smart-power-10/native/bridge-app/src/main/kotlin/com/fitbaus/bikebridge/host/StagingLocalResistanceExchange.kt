// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.bikebridge.host.usb.ProbeTransport
import com.fitbaus.bikebridge.host.usb.TransportResult
import com.fitbaus.bikebridge.protocol.EquipmentDevice
import com.fitbaus.bikebridge.protocol.EquipmentRequests
import com.fitbaus.bikebridge.protocol.ResistanceWriteResult

internal class StagingLocalResistanceExchange(
    private val transport: ProbeTransport,
    private val onUsbWorker: () -> Boolean,
) {
    fun exchange(target: Int, packet: ByteArray, authorize: (ByteArray) -> Boolean): LocalExchangeResult {
        if (!onUsbWorker() || !transport.isAttached() || target !in 1..15) return LocalExchangeResult.NOT_SENT
        val request = EquipmentRequests.writeResistance(EquipmentDevice.FITNESS_BIKE, target, 22)
        val exact = request.encode()
        if (!packet.contentEquals(exact)) return LocalExchangeResult.NOT_SENT
        val allowlist = transport.transmitAllowlist() ?: return LocalExchangeResult.NOT_SENT
        var authorized = false
        val permit = try {
            allowlist.permitLocalResistanceWrite(target) { outgoing ->
                if (!onUsbWorker() || !transport.isAttached() || authorized) false
                else authorize(outgoing).also { authorized = it }
            }
        } catch (_: IllegalArgumentException) {
            return LocalExchangeResult.NOT_SENT
        }
        return try {
            when (val result = transport.exchange(exact)) {
                is TransportResult.Failed -> if (result.classification.definitelyNotTransmitted())
                    LocalExchangeResult.NOT_SENT else LocalExchangeResult.UNCERTAIN
                is TransportResult.Ok -> {
                    val raw = result.response
                    if (!authorized || raw == null) LocalExchangeResult.UNCERTAIN
                    else when (request.decode(raw)) {
                        is ResistanceWriteResult.Accepted -> LocalExchangeResult.ACCEPTED
                        ResistanceWriteResult.SecurityBlocked -> LocalExchangeResult.SECURITY_BLOCKED
                        is ResistanceWriteResult.StatusRejected -> LocalExchangeResult.REJECTED
                        is ResistanceWriteResult.Malformed -> LocalExchangeResult.UNCERTAIN
                    }
                }
            }
        } catch (_: Exception) {
            LocalExchangeResult.UNCERTAIN
        } finally {
            allowlist.revokeLocalResistanceWrite(permit)
        }
    }
}
