// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host.policy

import com.fitbaus.bikebridge.protocol.EquipmentDeviceIds
import com.fitbaus.bikebridge.protocol.PrimaryDeviceBootstrap
import com.fitbaus.bikebridge.protocol.WorkoutMode

/**
 * Session-scoped TX authorization. Starts [SessionTransmitAuthorization.MainOnly];
 * may enter provisional awaiting-confirmation, then confirmed PrimaryDevice.
 * Never persists across probe sessions — [resetToMainOnly] on close/reject.
 */
internal class TransmitAllowlist(private val localResistanceQualification: Boolean = false) {
    @Volatile
    private var authorization: SessionTransmitAuthorization = SessionTransmitAuthorization.MainOnly

    fun state(): SessionTransmitAuthorization = authorization

    /** Device ids that may appear in TX under the current state (for diagnostics/tests). */
    fun snapshot(): Set<Int> = when (val current = authorization) {
        SessionTransmitAuthorization.MainOnly -> setOf(EquipmentDeviceIds.MAIN)
        is SessionTransmitAuthorization.AwaitingConfirmation -> setOf(current.candidateDeviceId)
        is SessionTransmitAuthorization.Confirmed -> setOf(current.primaryDeviceId)
    }

    @Synchronized
    fun resetToMainOnly() {
        authorization = SessionTransmitAuthorization.MainOnly
    }

    /**
     * After a valid MAIN DeviceInfo bootstrap observation, permit only
     * DeviceInfo to [candidateDeviceId] until [confirmSessionPrimary].
     */
    @Synchronized
    fun beginAwaitingConfirmation(candidateDeviceId: Int) {
        require(
            candidateDeviceId == EquipmentDeviceIds.MAIN ||
                candidateDeviceId in PrimaryDeviceBootstrap.ADOPTABLE_FROM_MAIN,
        ) {
            "device $candidateDeviceId is not permitted as PrimaryDevice candidate"
        }
        authorization = SessionTransmitAuthorization.AwaitingConfirmation(candidateDeviceId)
    }

    /**
     * Widen to the full approved read-only command set for the confirmed
     * PrimaryDevice. Requires a matching provisional candidate.
     */
    @Synchronized
    fun confirmSessionPrimary(deviceId: Int) {
        val current = authorization
        require(current is SessionTransmitAuthorization.AwaitingConfirmation) {
            "confirmSessionPrimary requires AWAITING_CONFIRMATION; was $current"
        }
        require(current.candidateDeviceId == deviceId) {
            "confirm device $deviceId does not match awaiting candidate ${current.candidateDeviceId}"
        }
        authorization = SessionTransmitAuthorization.Confirmed(deviceId)
    }

    @Synchronized
    fun permitVerifySecurity() {
        val current = authorization
        require(current is SessionTransmitAuthorization.Confirmed) {
            "permitVerifySecurity requires CONFIRMED; was $current"
        }
        require(current.workoutModeWrite == null && current.localResistanceWrite == null)
        authorization = current.copy(allowVerifySecurity = true)
    }

    @Synchronized
    fun revokeVerifySecurity() {
        val current = authorization
        if (current is SessionTransmitAuthorization.Confirmed) {
            authorization = current.copy(allowVerifySecurity = false)
        }
    }

    @Synchronized
    fun permitResistanceWrite() {
        val current = authorization
        require(current is SessionTransmitAuthorization.Confirmed) {
            "permitResistanceWrite requires CONFIRMED; was $current"
        }
        require(current.workoutModeWrite == null && current.localResistanceWrite == null)
        authorization = current.copy(allowResistanceWrite = true)
    }

    @Synchronized
    fun revokeResistanceWrite() {
        val current = authorization
        if (current is SessionTransmitAuthorization.Confirmed) {
            authorization = current.copy(allowResistanceWrite = false)
        }
    }

    @Synchronized
    fun permitIdleModeLockout() {
        val current = authorization
        require(current is SessionTransmitAuthorization.Confirmed) {
            "permitIdleModeLockout requires CONFIRMED; was $current"
        }
        require(current.workoutModeWrite == null && current.localResistanceWrite == null)
        authorization = current.copy(allowIdleModeLockout = true)
    }

    @Synchronized
    fun permitWorkoutModeWrite(mode: WorkoutMode) {
        val current = authorization
        require(current is SessionTransmitAuthorization.Confirmed)
        require(current.primaryDeviceId == EquipmentDeviceIds.FITNESS_BIKE)
        require(mode in setOf(WorkoutMode.RUNNING, WorkoutMode.RESULTS, WorkoutMode.IDLE))
        require(!current.allowVerifySecurity && !current.allowResistanceWrite && !current.allowIdleModeLockout)
        require(current.workoutModeWrite == null && current.localResistanceWrite == null)
        authorization = current.copy(workoutModeWrite = mode)
    }

    @Synchronized
    fun consumeWorkoutModeWrite(expected: SessionTransmitAuthorization.Confirmed): Boolean {
        if (authorization !== expected || expected.workoutModeWrite == null) return false
        authorization = expected.copy(workoutModeWrite = null)
        return true
    }

    @Synchronized
    fun revokeWorkoutModeWrite() {
        val current = authorization
        if (current is SessionTransmitAuthorization.Confirmed) {
            authorization = current.copy(workoutModeWrite = null)
        }
    }

    @Synchronized
    fun permitLocalResistanceWrite(level: Int, authorize: (ByteArray) -> Boolean): SessionTransmitAuthorization.Confirmed {
        val current = authorization
        require(localResistanceQualification && current is SessionTransmitAuthorization.Confirmed)
        require(current.primaryDeviceId == EquipmentDeviceIds.FITNESS_BIKE && level in 1..15)
        require(!current.allowVerifySecurity && !current.allowResistanceWrite && !current.allowIdleModeLockout)
        require(current.workoutModeWrite == null && current.localResistanceWrite == null)
        return current.copy(localResistanceWrite = LocalResistancePermit(level, authorize)).also { authorization = it }
    }

    @Synchronized
    fun consumeLocalResistanceWrite(expected: SessionTransmitAuthorization.Confirmed, packet: ByteArray): Boolean {
        val permit = expected.localResistanceWrite ?: return false
        if (!localResistanceQualification || authorization !== expected ||
            ReadOnlyTransmitGate.validateOutgoing(packet, expected) !is TransmitDecision.Allow) return false
        val cleared = expected.copy(localResistanceWrite = null)
        authorization = cleared
        val accepted = try {
            permit.authorize(packet.copyOf())
        } catch (_: Exception) {
            false
        }
        return accepted && authorization === cleared &&
            ReadOnlyTransmitGate.validateOutgoing(packet, expected) is TransmitDecision.Allow
    }

    @Synchronized
    fun revokeLocalResistanceWrite(expected: SessionTransmitAuthorization.Confirmed) {
        val current = authorization
        if (current is SessionTransmitAuthorization.Confirmed && expected.localResistanceWrite != null &&
            current.localResistanceWrite === expected.localResistanceWrite) {
            authorization = current.copy(localResistanceWrite = null)
        }
    }

    @Synchronized
    fun revokeIdleModeLockout() {
        val current = authorization
        if (current is SessionTransmitAuthorization.Confirmed) {
            authorization = current.copy(allowIdleModeLockout = false)
        }
    }
}
