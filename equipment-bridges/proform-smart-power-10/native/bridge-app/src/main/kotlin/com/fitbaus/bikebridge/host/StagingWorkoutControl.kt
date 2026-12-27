// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.bikebridge.host.policy.TransmitAllowlist
import com.fitbaus.bikebridge.host.usb.ProbeTransport
import com.fitbaus.bikebridge.protocol.WorkoutMode
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal object NativeLocalResistancePolicy {
    fun enabled(
        production: Boolean = BuildConfig.PRODUCTION_IDENTITY,
        lifecycle: Boolean = BuildConfig.WORKOUT_LIFECYCLE_QUALIFICATION,
        unlock: String = BuildConfig.UNLOCK_QUALIFICATION,
        local: Boolean = BuildConfig.LOCAL_RESISTANCE_QUALIFICATION,
    ): Boolean = production || (lifecycle && unlock == "auth" && local)
}

internal data class StagingWorkoutContext(
    val sessionId: String,
    val phaseId: String,
    val phaseStartMs: Long,
    val controller: ControllerWorkoutView,
    val strapGeneration: String,
    val heartRate: LocalActuationReading?,
    val referenceResistance: Int? = null,
    val referenceObserved: Int? = null,
    val referenceIssuedMs: Long? = null,
    val referenceRequiresHr: Boolean = true,
)

internal data class StagingResistanceOffer(
    val scope: LocalActuationScope,
    val observed: Int,
    val target: Int,
)

internal class StagingWorkoutControl(
    private val context: () -> StagingWorkoutContext?,
    private val clock: () -> Long,
    private val authority: LocalWorkoutActuation = LocalWorkoutActuation(LocalActuationEnvironment.STAGING_QUALIFICATION),
    private val suspended: () -> Boolean = { false },
) {
    private data class UsbEvidence(
        val generation: Long,
        val allowlist: TransmitAllowlist,
        val firmware: Int,
        val maxResistance: Int,
        val cadence: LocalActuationReading? = null,
        val requested: LocalActuationReading? = null,
        val actual: LocalActuationReading? = null,
    )

    private val generations = AtomicLong()
    private val sequence = AtomicLong()
    private val usb = AtomicReference<UsbEvidence?>(null)
    private val queued = AtomicReference<LocalActuationTicket?>(null)
    @Volatile private var attemptedSession: String? = null
    private data class AutomaticRide(val scope: LocalActuationScope, val expected: Int)
    @Volatile private var automatic: AutomaticRide? = null
    @Volatile private var pendingAutomaticSession: String? = null
    @Volatile private var automaticStopReason: String? = null
    @Volatile private var pausedForResume = false

    fun view(): LocalActuationView = authority.view()

    fun enabled(): Boolean = view().status != LocalActuationStatus.DISABLED

    fun now(): Long = clock()

    fun automaticEnabled(): Boolean = automatic != null || pendingAutomaticSession != null

    fun automaticReason(): String? = automaticStopReason

    fun isPausedForResume(): Boolean = pausedForResume

    fun canEnableAutomatic(): Boolean = !suspended() && !automaticEnabled() && queued.get() == null &&
        view().status in setOf(LocalActuationStatus.MANUAL, LocalActuationStatus.CONFIRMED, LocalActuationStatus.UNAVAILABLE) &&
        evidence()?.ready(clock()) == true

    @Synchronized
    fun beginUsb(allowlist: TransmitAllowlist, firmware: Int, maxResistance: Int): Long {
        disconnect()
        val generation = generations.incrementAndGet()
        if (firmware == 83 && maxResistance == 22) {
            usb.set(UsbEvidence(generation, allowlist, firmware, maxResistance))
        }
        return generation
    }

    @Synchronized
    fun disconnect() {
        usb.set(null)
        cancel("Bike connection lost")
    }

    fun sample(
        generation: Long,
        receivedMs: Long,
        rpm: Int?,
        resistancePolled: Boolean,
        resistance: Int?,
        actualPolled: Boolean,
        actual: Int?,
    ) {
        val old = usb.get() ?: return
        if (old.generation != generation) return
        val id = "$generation-${sequence.incrementAndGet()}"
        fun reading(value: Int?, field: String): LocalActuationReading? =
            value?.let { LocalActuationReading(it, "$id-$field", receivedMs) }
        usb.compareAndSet(old, old.copy(
            cadence = reading(rpm, "rpm"),
            requested = if (resistancePolled) reading(resistance, "field2") else old.requested,
            actual = if (actualPolled) reading(actual, "field18") else old.actual,
        ))
    }

    private fun evidence(): LocalActuationEvidence? {
        if (suspended()) return null
        val bike = usb.get() ?: return null
        val workout = try { context() } catch (_: Exception) { null } ?: return null
        val controller = workout.controller
        if (controller.ownershipGeneration <= 0L) return null
        return LocalActuationEvidence(
            LocalActuationScope(workout.sessionId, workout.phaseId, workout.phaseStartMs,
                bike.generation, controller.ownershipGeneration, workout.strapGeneration),
            structured = true,
            durableRunning = true,
            owned = controller.owned,
            mode = controller.mode,
            busy = controller.busy,
            authenticated = true,
            firmware = bike.firmware,
            maxResistance = bike.maxResistance,
            authorization = bike.allowlist.state(),
            requestedLevel = bike.requested,
            cadence = bike.cadence,
            heartRate = workout.heartRate,
            actualResistance = bike.actual,
            requiresFreshHeartRate = workout.referenceRequiresHr,
            prescribedTarget = workout.referenceResistance?.takeIf { it in 1..15 &&
                workout.referenceObserved == bike.requested?.value &&
                workout.referenceIssuedMs?.let { issued -> clock() - issued in 0L..1500L } == true
            }?.let { if (bike.requested?.value == 0) it.coerceAtMost(3) else it },
        )
    }

    private fun offerFor(evidence: LocalActuationEvidence, now: Long): StagingResistanceOffer? {
        if (automaticEnabled() || !evidence.ready(now) || attemptedSession == evidence.scope.sessionId ||
            view().status !in setOf(LocalActuationStatus.MANUAL, LocalActuationStatus.CONFIRMED,
                LocalActuationStatus.UNAVAILABLE)) return null
        val observed = evidence.requestedLevel?.value ?: return null
        val target = when (observed) {
            0 -> 1
            1 -> 2
            2, 3 -> observed - 1
            else -> return null
        }
        return StagingResistanceOffer(evidence.scope, observed, target)
    }

    fun offer(): StagingResistanceOffer? {
        val current = evidence() ?: return null
        return offerFor(current, clock())
    }

    @Synchronized
    fun queue(offer: StagingResistanceOffer): Boolean {
        val current = evidence() ?: return false
        val now = clock()
        if (offerFor(current, now) != offer || queued.get() != null) return false
        if (!authority.arm(current, now)) return false
        val ticket = authority.request(offer.target, LocalTargetKind.BASELINE, current, now)
        if (ticket == null) {
            authority.release()
            return false
        }
        attemptedSession = offer.scope.sessionId
        queued.set(ticket)
        return true
    }

    @Synchronized
    fun startAutomatic(sessionId: String) {
        if (!enabled()) return
        cancel()
        authority.release()
        pendingAutomaticSession = sessionId
        automaticStopReason = null
    }

    @Synchronized
    fun enableAutomatic(): Boolean {
        if (!canEnableAutomatic()) return false
        val current = evidence() ?: return false
        if (!current.ready(clock())) return false
        authority.release()
        automatic = AutomaticRide(current.scope, requireNotNull(current.requestedLevel).value)
        automaticStopReason = null
        return true
    }

    @Synchronized
    fun cancel(reason: String = "Automatic resistance stopped") {
        if (automaticEnabled()) automaticStopReason = reason
        pendingAutomaticSession = null
        automatic = null
        pausedForResume = false
        queued.set(null)
        if (view().status in setOf(LocalActuationStatus.ARMED, LocalActuationStatus.QUEUED,
                LocalActuationStatus.TRANSMITTING, LocalActuationStatus.AWAITING_READBACK)) {
            authority.release()
        }
    }

    @Synchronized
    fun pauseAutomatic() {
        if (!automaticEnabled()) {
            if (queued.get() != null) cancel()
            return
        }
        if (view().status !in setOf(LocalActuationStatus.MANUAL, LocalActuationStatus.CONFIRMED) ||
            queued.get() != null) {
            cancel("Resistance command not confirmed before pause")
            return
        }
        pausedForResume = true
    }

    @Synchronized
    fun phaseChange() {
        if (queued.get() != null ||
            view().status !in setOf(LocalActuationStatus.MANUAL, LocalActuationStatus.CONFIRMED)) {
            cancel("Resistance command not confirmed before phase change")
        }
    }

    private fun sameRide(a: LocalActuationScope, b: LocalActuationScope): Boolean =
        a.sessionId == b.sessionId && a.usbGeneration == b.usbGeneration &&
            a.ownershipGeneration == b.ownershipGeneration

    @Synchronized
    private fun prepareAutomatic(current: LocalActuationEvidence, freshFieldTwo: Boolean) {
        val now = clock()
        val starting = pendingAutomaticSession
        if (starting != null) {
            if (current.scope.sessionId != starting) {
                cancel("Workout changed before automatic resistance started")
                return
            }
            if (!freshFieldTwo || !current.ready(now) || current.prescribedTarget == null) return
            val observed = requireNotNull(current.requestedLevel).value
            if (observed != 0 && observed != current.prescribedTarget) {
                cancel("Resistance changed before automatic control started")
                return
            }
            automatic = AutomaticRide(current.scope, observed)
            pendingAutomaticSession = null
            pausedForResume = false
        }
        var ride = automatic ?: return
        if (pausedForResume) {
            if (ride.scope.sessionId != current.scope.sessionId ||
                ride.scope.usbGeneration != current.scope.usbGeneration) {
                cancel("Bike connection or workout changed during pause")
                return
            }
            if (!freshFieldTwo || !current.ready(now)) return
            val observed = requireNotNull(current.requestedLevel).value
            val sameOwner = ride.scope.ownershipGeneration == current.scope.ownershipGeneration
            val reopened = current.scope.ownershipGeneration > ride.scope.ownershipGeneration && observed == 0
            if ((!sameOwner || observed != ride.expected) && !reopened) {
                cancel("Resistance changed during pause")
                return
            }
            ride = AutomaticRide(current.scope, observed)
            automatic = ride
            pausedForResume = false
        }
        val status = view().status
        if (!sameRide(ride.scope, current.scope) || !current.ready(now) || status == LocalActuationStatus.UNAVAILABLE) {
            cancel("Automatic resistance stopped; check bike and strap evidence")
            return
        }
        if (status in setOf(LocalActuationStatus.ARMED, LocalActuationStatus.QUEUED,
                LocalActuationStatus.TRANSMITTING, LocalActuationStatus.AWAITING_READBACK)) return
        if (!freshFieldTwo) return
        val observed = requireNotNull(current.requestedLevel).value
        if (observed != ride.expected) {
            cancel("Resistance changed outside automatic control")
            return
        }
        val target = current.prescribedTarget ?: return
        if (target == observed) return
        if (!authority.arm(current, now)) {
            cancel("Automatic resistance could not arm")
            return
        }
        val ticket = authority.request(target, LocalTargetKind.PRESCRIPTION, current, now)
        if (ticket == null) {
            cancel("Automatic resistance request rejected")
            return
        }
        automatic = ride.copy(expected = target)
        queued.set(ticket)
    }

    fun advance(
        generation: Long,
        freshFieldTwo: Boolean,
        transport: ProbeTransport,
        onUsbWorker: () -> Boolean,
        valid: () -> Boolean,
        beforeExchange: () -> Unit,
        afterExchange: () -> Unit,
        controllerPaused: Boolean = false,
    ): LocalExchangeResult? {
        if (!onUsbWorker() || suspended()) return null
        if (controllerPaused) {
            pauseAutomatic()
            return null
        }
        fun current(): LocalActuationEvidence? =
            if (valid() && !suspended()) evidence()?.takeIf { it.scope.usbGeneration == generation } else null
        val observation = current()
        if (observation == null) {
            if (suspended() || ((pendingAutomaticSession != null || pausedForResume) && valid())) return null
            cancel("Automatic resistance stopped; workout or bike not ready")
            return null
        }
        if (automaticEnabled() && observation.cadence?.let { it.fresh(clock()) && it.value in 0..4 } == true) {
            pauseAutomatic()
            return null
        }
        val queuedBeforeObservation = queued.get()
        authority.observe(observation, clock())
        prepareAutomatic(observation, freshFieldTwo)
        val state = view().status
        if (state != LocalActuationStatus.QUEUED) {
            if (state != LocalActuationStatus.ARMED) queued.compareAndSet(queuedBeforeObservation, null)
            return null
        }
        if (!freshFieldTwo) return null
        val ticket = queued.getAndSet(null) ?: return null
        var outcome: LocalExchangeResult? = null
        val final = authority.dispatch(ticket, { requireNotNull(current()) }, clock,
            OfflineLocalResistanceTransport { packet, permit ->
                beforeExchange()
                if (!valid() || !onUsbWorker()) LocalExchangeResult.NOT_SENT
                else try {
                    StagingLocalResistanceExchange(transport, onUsbWorker).exchange(ticket.target, packet) { outgoing ->
                        valid() && permit(outgoing)
                    }.also { outcome = it }
                } finally {
                    afterExchange()
                }
            })
        if (final.status == LocalActuationStatus.UNAVAILABLE) {
            cancel("Automatic resistance stopped; ${final.reason}")
        }
        return if (outcome != null && outcome != LocalExchangeResult.SECURITY_BLOCKED &&
            final.exchange == LocalExchangeResult.UNCERTAIN) LocalExchangeResult.UNCERTAIN else outcome
    }
}
