// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.protocol

public class WriteWorkoutModeRequest private constructor(
    device: EquipmentDevice,
    public val mode: WorkoutMode,
) : EquipmentRequest(device, EquipmentCommand.READ_WRITE_DATA) {
    override fun content(): ByteArray = ReadWriteDataCodec.content(
        listOf(RawFieldWrite(BikeField.WORKOUT_MODE.id, byteArrayOf(mode.code.toByte()))),
        emptyList(),
    )

    public fun decode(raw: ByteArray): WorkoutModeWriteResult {
        val frame = when (val parsed = EquipmentFrameCodec.parseResponse(raw, device, command)) {
            is FrameParseResult.Rejected ->
                return WorkoutModeWriteResult.Malformed(parsed.rejection, parsed.detail)
            is FrameParseResult.Accepted -> parsed.frame
        }
        return when (frame.status) {
            EquipmentStatus.DONE -> WorkoutModeWriteResult.Accepted
            EquipmentStatus.SECURITY_BLOCK -> WorkoutModeWriteResult.SecurityBlocked
            else -> WorkoutModeWriteResult.StatusRejected(frame.status, frame.statusCode)
        }
    }

    internal companion object {
        fun create(device: EquipmentDevice, mode: WorkoutMode): WriteWorkoutModeRequest {
            require(device == EquipmentDevice.FITNESS_BIKE)
            require(mode in setOf(WorkoutMode.RUNNING, WorkoutMode.RESULTS, WorkoutMode.IDLE))
            return WriteWorkoutModeRequest(device, mode).also { it.encode() }
        }
    }
}

public sealed class WorkoutModeWriteResult {
    public object Accepted : WorkoutModeWriteResult()
    public object SecurityBlocked : WorkoutModeWriteResult()
    public data class StatusRejected(
        public val status: EquipmentStatus,
        public val statusCode: Int,
    ) : WorkoutModeWriteResult()
    public data class Malformed(
        public val rejection: FrameRejection,
        public val detail: String,
    ) : WorkoutModeWriteResult()
}
