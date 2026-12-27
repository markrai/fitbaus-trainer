// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.protocol

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WriteWorkoutModeTest {
    private val bike = EquipmentDevice.FITNESS_BIKE

    @Test
    fun encodesOnlyTheThreeCandidateFrames() {
        for ((mode, frame) in mapOf(
            WorkoutMode.RUNNING to byteArrayOf(7, 9, 2, 2, 0, 16, 2, 0, 38),
            WorkoutMode.RESULTS to byteArrayOf(7, 9, 2, 2, 0, 16, 4, 0, 40),
            WorkoutMode.IDLE to byteArrayOf(7, 9, 2, 2, 0, 16, 1, 0, 37),
        )) {
            assertArrayEquals(frame, EquipmentRequests.writeWorkoutMode(bike, mode).encode())
        }
    }

    @Test
    fun refusesAllOtherModesAndDevices() {
        for (mode in WorkoutMode.entries - setOf(WorkoutMode.RUNNING, WorkoutMode.RESULTS, WorkoutMode.IDLE)) {
            assertThrows(IllegalArgumentException::class.java) { EquipmentRequests.writeWorkoutMode(bike, mode) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            EquipmentRequests.writeWorkoutMode(EquipmentDevice.MAIN, WorkoutMode.RUNNING)
        }
    }

    @Test
    fun decodesAcknowledgementsWithoutClaimingReadback() {
        val request = EquipmentRequests.writeWorkoutMode(bike, WorkoutMode.RUNNING)
        fun response(status: Int): ByteArray {
            val bytes = byteArrayOf(7, 5, 2, status.toByte(), 0)
            bytes[4] = EquipmentFrameCodec.checksum(bytes, bytes.size).toByte()
            return bytes
        }
        assertTrue(request.decode(response(EquipmentStatus.DONE.code!!)) is WorkoutModeWriteResult.Accepted)
        assertTrue(request.decode(response(EquipmentStatus.SECURITY_BLOCK.code!!)) is WorkoutModeWriteResult.SecurityBlocked)
        assertTrue(request.decode(byteArrayOf(7)) is WorkoutModeWriteResult.Malformed)
    }
}
