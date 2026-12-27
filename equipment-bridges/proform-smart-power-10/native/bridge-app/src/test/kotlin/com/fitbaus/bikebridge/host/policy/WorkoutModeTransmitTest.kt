// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host.policy

import com.fitbaus.bikebridge.protocol.BikeField
import com.fitbaus.bikebridge.protocol.EquipmentDevice
import com.fitbaus.bikebridge.protocol.EquipmentFrameCodec
import com.fitbaus.bikebridge.protocol.EquipmentRequests
import com.fitbaus.bikebridge.protocol.WorkoutMode
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WorkoutModeTransmitTest {
    private val bike = EquipmentDevice.FITNESS_BIKE
    private val modes = listOf(WorkoutMode.RUNNING, WorkoutMode.RESULTS, WorkoutMode.IDLE)

    private fun confirmed(): TransmitAllowlist = TransmitAllowlist().apply {
        beginAwaitingConfirmation(bike.id)
        confirmSessionPrimary(bike.id)
    }

    @Test
    fun defaultAndOtherWritePermissionsRejectEveryMode() {
        for (mode in modes) {
            val packet = EquipmentRequests.writeWorkoutMode(bike, mode).encode()
            for (auth in listOf(
                SessionTransmitAuthorization.MainOnly,
                SessionTransmitAuthorization.AwaitingConfirmation(bike.id),
                SessionTransmitAuthorization.Confirmed(bike.id),
                SessionTransmitAuthorization.Confirmed(bike.id, allowResistanceWrite = true),
                SessionTransmitAuthorization.Confirmed(bike.id, allowIdleModeLockout = true),
            )) {
                assertTrue(ReadOnlyTransmitGate.validateOutgoing(packet, auth) is TransmitDecision.Reject)
            }
        }
    }

    @Test
    fun exactPermitIsConsumedAndCannotBeReused() {
        val allowlist = confirmed()
        for (mode in modes) {
            allowlist.permitWorkoutModeWrite(mode)
            val auth = allowlist.state() as SessionTransmitAuthorization.Confirmed
            for (candidate in modes) {
                val decision = ReadOnlyTransmitGate.validateOutgoing(
                    EquipmentRequests.writeWorkoutMode(bike, candidate).encode(), auth,
                )
                assertTrue((decision is TransmitDecision.Allow) == (candidate == mode))
            }
            val packet = EquipmentRequests.writeWorkoutMode(bike, mode).encode()
            val extraField = packet.copyOf()
            extraField[4] = 4
            extraField[extraField.lastIndex] = EquipmentFrameCodec.checksum(extraField, extraField.size).toByte()
            assertTrue(ReadOnlyTransmitGate.validateOutgoing(extraField, auth) is TransmitDecision.Reject)
            assertTrue(ReadOnlyTransmitGate.validateOutgoing(
                EquipmentRequests.read(bike, listOf(BikeField.WORKOUT_MODE)).encode(), auth,
            ) is TransmitDecision.Reject)
            assertTrue(allowlist.consumeWorkoutModeWrite(auth))
            assertFalse(allowlist.consumeWorkoutModeWrite(auth))
            assertTrue(ReadOnlyTransmitGate.validateOutgoing(packet, allowlist.state()) is TransmitDecision.Reject)
        }
    }

    @Test
    fun resetAndRevocationInvalidatePermissions() {
        val allowlist = confirmed()
        allowlist.permitWorkoutModeWrite(WorkoutMode.RUNNING)
        val old = allowlist.state() as SessionTransmitAuthorization.Confirmed
        assertThrows(IllegalArgumentException::class.java) { allowlist.permitResistanceWrite() }
        allowlist.revokeWorkoutModeWrite()
        assertFalse(allowlist.consumeWorkoutModeWrite(old))
        allowlist.permitWorkoutModeWrite(WorkoutMode.RESULTS)
        val next = allowlist.state() as SessionTransmitAuthorization.Confirmed
        allowlist.resetToMainOnly()
        assertFalse(allowlist.consumeWorkoutModeWrite(next))
        assertThrows(IllegalArgumentException::class.java) { allowlist.permitWorkoutModeWrite(WorkoutMode.IDLE) }
    }
}
