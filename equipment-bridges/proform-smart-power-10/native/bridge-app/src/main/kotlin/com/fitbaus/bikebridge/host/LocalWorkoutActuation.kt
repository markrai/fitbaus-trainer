// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.bikebridge.host.policy.SessionTransmitAuthorization
import com.fitbaus.bikebridge.protocol.EquipmentDevice
import com.fitbaus.bikebridge.protocol.EquipmentRequests
import com.fitbaus.bikebridge.protocol.WorkoutMode

internal enum class LocalActuationEnvironment { PRODUCTION, STAGING, OFFLINE_FIXTURE, STAGING_QUALIFICATION }
internal enum class LocalActuationStatus {
    DISABLED, MANUAL, ARMED, QUEUED, TRANSMITTING, AWAITING_READBACK, CONFIRMED, UNAVAILABLE
}
internal enum class LocalTargetKind { BASELINE, HR_ADJUSTMENT, PRESCRIPTION }
internal enum class LocalExchangeResult { NOT_SENT, ACCEPTED, REJECTED, SECURITY_BLOCKED, UNCERTAIN }

internal data class LocalActuationScope(
    val sessionId: String,
    val phaseId: String,
    val phaseStartMs: Long,
    val usbGeneration: Long,
    val ownershipGeneration: Long,
    val strapGeneration: String,
)

internal data class LocalActuationReading(val value: Int, val id: String, val receivedMs: Long) {
    fun fresh(now: Long): Boolean = id.isNotBlank() && receivedMs >= 0 &&
        now >= receivedMs && now - receivedMs <= 2500L

    fun follows(previous: LocalActuationReading): Boolean =
        if (id == previous.id) this == previous else receivedMs > previous.receivedMs
}

internal data class LocalActuationEvidence(
    val scope: LocalActuationScope,
    val structured: Boolean,
    val durableRunning: Boolean,
    val owned: Boolean,
    val mode: WorkoutMode?,
    val busy: Boolean,
    val authenticated: Boolean,
    val firmware: Int,
    val maxResistance: Int,
    val authorization: SessionTransmitAuthorization,
    val requestedLevel: LocalActuationReading?,
    val cadence: LocalActuationReading?,
    val heartRate: LocalActuationReading?,
    val hrResponseQualified: Boolean = false,
    val actualResistance: LocalActuationReading? = null,
    val prescribedTarget: Int? = null,
    val requiresFreshHeartRate: Boolean = true,
) {
    fun ready(now: Long): Boolean {
        val auth = authorization as? SessionTransmitAuthorization.Confirmed ?: return false
        return scope.sessionId.isNotBlank() && scope.phaseId.isNotBlank() &&
            scope.phaseStartMs >= 0 && scope.usbGeneration >= 0 && scope.ownershipGeneration >= 0 &&
            scope.strapGeneration.isNotBlank() && structured && durableRunning && owned &&
            mode == WorkoutMode.RUNNING && !busy && authenticated && firmware == 83 &&
            maxResistance == 22 && auth.primaryDeviceId == EquipmentDevice.FITNESS_BIKE.id &&
            !auth.allowVerifySecurity && !auth.allowResistanceWrite && !auth.allowIdleModeLockout &&
            auth.workoutModeWrite == null && auth.localResistanceWrite == null &&
            requestedLevel?.let { it.fresh(now) && it.value in 0..15 } == true &&
            cadence?.let { it.fresh(now) && it.value in 5..250 } == true &&
            (!requiresFreshHeartRate || freshHeartRate(now))
    }

    fun freshHeartRate(now: Long): Boolean = heartRate?.let { it.fresh(now) && it.value in 30..250 } == true
}

internal class LocalActuationTicket internal constructor(
    val target: Int,
    val kind: LocalTargetKind,
    internal val evidence: LocalActuationEvidence,
    internal val issuedMs: Long,
)

internal data class LocalActuationView(
    val status: LocalActuationStatus,
    val reason: String,
    val target: Int? = null,
    val exchange: LocalExchangeResult? = null,
    val requestedReadback: LocalActuationReading? = null,
    val actualReadback: LocalActuationReading? = null,
)

internal fun interface OfflineLocalResistanceTransport {
    fun exchange(packet: ByteArray, authorize: (ByteArray) -> Boolean): LocalExchangeResult
}

internal class LocalWorkoutActuation(
    environment: LocalActuationEnvironment = LocalActuationEnvironment.PRODUCTION,
) {
    private val enabled = environment == LocalActuationEnvironment.OFFLINE_FIXTURE ||
        (environment == LocalActuationEnvironment.STAGING_QUALIFICATION && NativeLocalResistancePolicy.enabled())
    private var state = LocalActuationView(
        if (enabled) LocalActuationStatus.MANUAL else LocalActuationStatus.DISABLED,
        if (enabled) "Explicit arm required" else "Local qualification disabled",
    )
    private var armed: LocalActuationEvidence? = null
    private var pending: LocalActuationTicket? = null
    private var exchanging = false
    private var lastSend: Send? = null
    private var securityBlockedGeneration: Long? = null

    private data class Send(
        val ticket: LocalActuationTicket,
        val atMs: Long,
        val before: LocalActuationReading,
    )

    @Synchronized
    fun view(): LocalActuationView = state

    @Synchronized
    fun arm(evidence: LocalActuationEvidence, now: Long): Boolean {
        if (!enabled || exchanging || pending != null || state.status == LocalActuationStatus.ARMED) return false
        if (!evidence.ready(now) || evidence.scope.usbGeneration == securityBlockedGeneration) {
            unavailable("Fresh qualified manual baseline required")
            return false
        }
        val level = requireNotNull(evidence.requestedLevel)
        val previous = lastSend
        if (previous != null && previous.ticket.evidence.scope.usbGeneration == evidence.scope.usbGeneration &&
            (level.id == previous.before.id || level.receivedMs <= previous.atMs)) {
            unavailable("Independent post-dispatch readback required")
            return false
        }
        armed = evidence
        state = LocalActuationView(LocalActuationStatus.ARMED, "One request authorized")
        return true
    }

    @Synchronized
    fun release() {
        if (!enabled) return
        armed = null
        pending = null
        state = LocalActuationView(LocalActuationStatus.MANUAL, "Released; explicit arm required")
    }

    @Synchronized
    fun request(target: Int, kind: LocalTargetKind, evidence: LocalActuationEvidence, now: Long): LocalActuationTicket? {
        val baseline = armed ?: return null
        if (!enabled || exchanging || pending != null || state.status != LocalActuationStatus.ARMED) return null
        if (!baseline.ready(now) || !consistent(baseline, evidence, now)) {
            unavailable("Authority or observed load changed")
            return null
        }
        val observed = requireNotNull(evidence.requestedLevel).value
        if (target !in 1..15 || target == observed) return null
        if (observed == 0 && (kind == LocalTargetKind.HR_ADJUSTMENT || target !in 1..3)) return null
        if (kind == LocalTargetKind.PRESCRIPTION && evidence.prescribedTarget != target) return null
        if (kind == LocalTargetKind.HR_ADJUSTMENT && (!evidence.hrResponseQualified || !evidence.freshHeartRate(now))) return null
        return LocalActuationTicket(target, kind, evidence, now).also {
            pending = it
            state = LocalActuationView(LocalActuationStatus.QUEUED, "Waiting for dispatch", target)
        }
    }

    fun dispatch(
        ticket: LocalActuationTicket,
        current: () -> LocalActuationEvidence,
        clock: () -> Long,
        transport: OfflineLocalResistanceTransport,
    ): LocalActuationView {
        val started = try {
            begin(ticket, current(), clock())
        } catch (_: Exception) {
            cancelQueued(ticket, "Preflight unavailable")
            false
        }
        if (!started) return view()
        val result = try {
            val packet = packet(ticket)
            transport.exchange(packet) { outgoing ->
                consume(ticket, outgoing, current(), clock())
            }
        } catch (_: Exception) {
            LocalExchangeResult.UNCERTAIN
        }
        return completeExchange(ticket, result)
    }

    @Synchronized
    fun observe(evidence: LocalActuationEvidence, now: Long): LocalActuationView {
        val ticket = pending
        if (state.status == LocalActuationStatus.AWAITING_READBACK && ticket != null) {
            val send = lastSend
            if (send == null || send.ticket !== ticket || now < send.atMs || now - send.atMs > 3000L ||
                !evidence.ready(now) || evidence.scope != ticket.evidence.scope) {
                unavailable("Readback expired or authority lost", ticket.target, LocalExchangeResult.ACCEPTED)
                return state
            }
            val reading = requireNotNull(evidence.requestedLevel)
            if (reading.id == send.before.id || reading.receivedMs <= send.atMs) return state
            when (reading.value) {
                ticket.target -> {
                    pending = null
                    armed = null
                    state = LocalActuationView(LocalActuationStatus.CONFIRMED,
                        "Requested level independently observed; physical load not established",
                        ticket.target, LocalExchangeResult.ACCEPTED, reading,
                        evidence.actualResistance?.takeIf { it.fresh(now) && it.receivedMs > send.atMs })
                }
                send.before.value -> Unit
                else -> unavailable("Unexpected requested level; manual control", ticket.target, LocalExchangeResult.ACCEPTED)
            }
        } else if (state.status in setOf(LocalActuationStatus.ARMED, LocalActuationStatus.QUEUED)) {
            val baseline = armed
            if (baseline == null || !baseline.ready(now) || !consistent(baseline, evidence, now) ||
                (ticket != null && !dispatchReady(ticket, evidence, now))) {
                unavailable("Authority or observed load changed")
            }
        } else if (state.status == LocalActuationStatus.TRANSMITTING && ticket != null &&
            (!evidence.ready(now) || evidence.scope != ticket.evidence.scope ||
                evidence.requestedLevel?.value !in setOf(ticket.target, lastSend?.before?.value))) {
            unavailable("Authority lost during exchange", ticket.target, LocalExchangeResult.UNCERTAIN)
        }
        return state
    }

    @Synchronized
    private fun begin(ticket: LocalActuationTicket, evidence: LocalActuationEvidence, now: Long): Boolean {
        if (!enabled || exchanging || pending !== ticket || state.status != LocalActuationStatus.QUEUED) return false
        if (!dispatchReady(ticket, evidence, now)) {
            unavailable("Stale or invalid dispatch preflight")
            return false
        }
        exchanging = true
        return true
    }

    @Synchronized
    private fun consume(ticket: LocalActuationTicket, outgoing: ByteArray, evidence: LocalActuationEvidence, now: Long): Boolean {
        if (!enabled || !exchanging || pending !== ticket || state.status != LocalActuationStatus.QUEUED) return false
        if (!dispatchReady(ticket, evidence, now) || !outgoing.contentEquals(packet(ticket))) {
            unavailable("Exact local permit rejected")
            return false
        }
        lastSend = Send(ticket, now, requireNotNull(evidence.requestedLevel))
        state = LocalActuationView(LocalActuationStatus.TRANSMITTING, "Permit consumed", ticket.target)
        return true
    }

    @Synchronized
    private fun completeExchange(ticket: LocalActuationTicket, result: LocalExchangeResult): LocalActuationView {
        exchanging = false
        val sent = lastSend?.ticket === ticket
        if (sent && result == LocalExchangeResult.SECURITY_BLOCKED) {
            securityBlockedGeneration = ticket.evidence.scope.usbGeneration
        }
        if (pending !== ticket) {
            if (sent) {
                state = LocalActuationView(LocalActuationStatus.UNAVAILABLE,
                    "Released during exchange; reconcile independently before re-arm",
                    ticket.target, if (result == LocalExchangeResult.NOT_SENT) LocalExchangeResult.UNCERTAIN else result)
            }
            return state
        }
        if (sent && result == LocalExchangeResult.ACCEPTED && state.status == LocalActuationStatus.TRANSMITTING) {
            state = LocalActuationView(LocalActuationStatus.AWAITING_READBACK,
                "Accepted; independent requested-level readback required", ticket.target, result)
        } else {
            val outcome = when {
                !sent && result == LocalExchangeResult.NOT_SENT -> LocalExchangeResult.NOT_SENT
                !sent || result == LocalExchangeResult.NOT_SENT -> LocalExchangeResult.UNCERTAIN
                else -> result
            }
            unavailable("Exchange not confirmed; no retry", ticket.target, outcome)
        }
        return state
    }

    @Synchronized
    private fun cancelQueued(ticket: LocalActuationTicket, reason: String) {
        if (pending === ticket && !exchanging) unavailable(reason)
    }

    private fun dispatchReady(ticket: LocalActuationTicket, evidence: LocalActuationEvidence, now: Long): Boolean =
        now >= ticket.issuedMs && now - ticket.issuedMs <= 1000L &&
            ticket.evidence.ready(now) && consistent(ticket.evidence, evidence, now) &&
            (ticket.kind != LocalTargetKind.HR_ADJUSTMENT || (evidence.hrResponseQualified && evidence.freshHeartRate(now))) &&
            (!ticket.evidence.requiresFreshHeartRate || evidence.freshHeartRate(now)) &&
            (ticket.kind != LocalTargetKind.PRESCRIPTION || evidence.prescribedTarget == ticket.target)

    private fun consistent(before: LocalActuationEvidence, after: LocalActuationEvidence, now: Long): Boolean {
        if (before.scope != after.scope || !after.ready(now)) return false
        val old = before.requestedLevel ?: return false
        val level = after.requestedLevel ?: return false
        val oldHr = before.heartRate
        val newHr = after.heartRate
        val hrConsistent = if (before.requiresFreshHeartRate || after.requiresFreshHeartRate)
            oldHr != null && newHr != null && newHr.follows(oldHr) && after.freshHeartRate(now)
        else true
        return level.value == old.value && level.follows(old) &&
            requireNotNull(after.cadence).follows(requireNotNull(before.cadence)) && hrConsistent
    }

    private fun packet(ticket: LocalActuationTicket): ByteArray =
        EquipmentRequests.writeResistance(EquipmentDevice.FITNESS_BIKE, ticket.target, 22).encode()

    private fun unavailable(reason: String, target: Int? = null, result: LocalExchangeResult? = null) {
        pending = null
        armed = null
        state = LocalActuationView(LocalActuationStatus.UNAVAILABLE, reason, target, result)
    }
}
