// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.util.Log
import com.fitbaus.bikebridge.host.usb.OpenResult
import com.fitbaus.bikebridge.host.usb.ProbeTransport
import com.fitbaus.bikebridge.host.usb.TransportFailureClass
import com.fitbaus.bikebridge.host.usb.TransportResult
import com.fitbaus.bikebridge.host.usb.UsbHostGateway
import com.fitbaus.bikebridge.host.usb.UsbQualification
import com.fitbaus.bikebridge.host.usb.UsbQualificationResult
import com.fitbaus.bikebridge.host.policy.TransmitAllowlist
import com.fitbaus.bikebridge.protocol.AuthorizationOutcome
import com.fitbaus.bikebridge.protocol.BikeField
import com.fitbaus.bikebridge.protocol.BridgeHttpJson
import com.fitbaus.bikebridge.protocol.BridgeHttpResult
import com.fitbaus.bikebridge.protocol.BridgeMachineJson
import com.fitbaus.bikebridge.protocol.ContinuousReadPlan
import com.fitbaus.bikebridge.protocol.DeviceInfo
import com.fitbaus.bikebridge.protocol.EquipmentAuthorizationSequence
import com.fitbaus.bikebridge.protocol.EquipmentDevice
import com.fitbaus.bikebridge.protocol.EquipmentExchange
import com.fitbaus.bikebridge.protocol.EquipmentRequest
import com.fitbaus.bikebridge.protocol.EquipmentRequests
import com.fitbaus.bikebridge.protocol.FieldValue
import com.fitbaus.bikebridge.protocol.Hex
import com.fitbaus.bikebridge.protocol.IdentityCollectionResult
import com.fitbaus.bikebridge.protocol.IdleModeLockoutWriteResult
import com.fitbaus.bikebridge.protocol.NativeTelemetrySnapshot
import com.fitbaus.bikebridge.protocol.PrimaryDeviceBootstrap
import com.fitbaus.bikebridge.protocol.PrimaryDeviceBootstrapResult
import com.fitbaus.bikebridge.protocol.ReadWriteDataResult
import com.fitbaus.bikebridge.protocol.ResistanceLimits
import com.fitbaus.bikebridge.protocol.ResistanceWriteResult
import com.fitbaus.bikebridge.protocol.VerifySecurityOutcome
import com.fitbaus.bikebridge.protocol.WorkoutMode
import com.fitbaus.bikebridge.protocol.WorkoutModeWriteResult
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal enum class SessionStopResult {
    Released,
    TimedOut,
}

internal enum class UsbPhase {
    Starting,
    DeviceNotFound,
    PermissionRequired,
    UsbConnected,
    Initializing,
    InitializationFailed,
    Initialized,
    Streaming,
    Disconnected,
}

/**
 * Continuous USB session. Production identity authenticates once per USB
 * session when DeviceInfo requires unlock (the qualified AuthOnly sequence).
 * Staging WarmState still skips VerifySecurity. Write-time SECURITY_BLOCK
 * never retries unlock.
 */
internal class NativeUsbSession(
    private val gateway: UsbHostGateway,
    private val requestPermission: (deviceName: String) -> Boolean,
    private val sleeper: (Long) -> Unit = { ms ->
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    },
    private val nowIso: () -> String = { isoNow() },
    private val minRequestSpacingMs: Long = HostConstants.MIN_REQUEST_SPACING_MS,
    private val maxReconnectAttempts: Int = HostConstants.UNLIMITED_USB_RECONNECT,
    private val reconnectDelayMs: Long = 500L,
    private val stopJoinMs: Long = HostConstants.STOP_JOIN_MS,
    /**
     * Production construction must keep the default [SecurityHashCompatibility.Unresolved].
     * There is no HTTP, Intent, or preference path that can change this.
     * Offline tests may pass [SecurityHashCompatibility.IndependentlyEstablished].
     */
    private val securityHashCompatibility: SecurityHashCompatibility = SecurityHashCompatibility.Unresolved,
    /**
     * Production construction uses [UnlockQualification.plan] (AuthOnly on
     * production identity). Offline tests and staging qualification APKs may pass
     * WarmState / AuthOnly / AuthPlusIdleLockout without assigning
     * IndependentlyEstablished.
     */
    private val coldStartWritePlan: ColdStartWritePlan,
    private val maxConsecutiveExchangeFailures: Int = HostConstants.MAX_CONSECUTIVE_EXCHANGE_FAILURES,
    private val permissionPollMs: Long = HostConstants.PERMISSION_POLL_MS,
    private val resistanceQueueWaitMs: Long = HostConstants.RESISTANCE_QUEUE_WAIT_MS,
    private val resistanceTransmitWaitMs: Long = HostConstants.RESISTANCE_TRANSMIT_WAIT_MS,
    private val onCyclingReading: (Int?, Int?) -> Unit = { _, _ -> },
    private val workerOwnership: NativeUsbWorkerOwnership = NativeUsbWorkerOwnership.process,
    private val onWorkoutReading: (Int?, Int?, Int?, Boolean, Int?, Boolean) -> Unit = { _, _, _, _, _, _ -> },
    private val onManualHoldPoll: (Int?, Int?, Boolean) -> ManualHoldWrite? = { _, _, _ -> null },
    private val manualHoldPolling: () -> Boolean = { false },
    private val equipmentStateObservation: () -> Boolean = { false },
    private val controllerWorkout: ControllerWorkoutLifecycle? = null,
    private val externalResistanceEnabled: Boolean = true,
    private val stagingControl: StagingWorkoutControl? = null,
) {
    private val running = AtomicBoolean(false)
    private var equipmentStateTraceDisabled = false
    private var workoutExchangeUncertain = false
    private val workoutSecurityLatched = AtomicBoolean(false)
    private val snapshot = AtomicReference(BridgeHttpJson.emptySnapshot(nowIso()))
    private val diagnostic = AtomicReference("stopped")
    private val phase = AtomicReference(UsbPhase.Starting)
    private val lifecycle = AtomicReference(SessionLifecycle.Idle)
    private val terminalFailure = AtomicBoolean(false)
    private val verifySecurityAttempted = AtomicBoolean(false)
    private val idleLockoutQualificationAttempted = AtomicBoolean(false)
    private val controllerUnlocked = AtomicBoolean(false)
    private val permissionPromptAllowed = AtomicBoolean(true)
    private val pendingResistance = AtomicReference<PendingResistanceWrite?>(null)
    private val lastResistanceOutcome = AtomicReference<String?>(null)
    /**
     * Set when a field-2 write returns SECURITY_BLOCK. Readable max resistance alone does not
     * prove write authorization; this keeps [canSetResistance] false for the rest of the USB
     * session so HTTP readiness cannot overclaim after a rejected write.
     */
    private val writeSecurityBlocked = AtomicBoolean(false)
    private val workerLock = Any()
    private var worker: Thread? = null
    private var stopsInProgress = 0

    @Volatile
    private var lastExchangeAtMs: Long = 0L

    fun snapshot(): NativeTelemetrySnapshot = snapshot.get()

    fun phase(): UsbPhase = phase.get()

    fun lastResistanceOutcome(): String? = lastResistanceOutcome.get()

    fun statusLine(): String {
        val reason = diagnostic.get()
        return when (lifecycle.get()) {
            SessionLifecycle.StopTimedOut -> "stop timed out; USB may still be held ($reason)"
            SessionLifecycle.WaitingForOwnership -> "waiting for previous USB worker to release ownership"
            else -> reason
        }
    }

    fun usbWorkerAlive(): Boolean {
        val thread = synchronized(workerLock) { worker }
        return thread?.isAlive == true
    }

    fun requestPermissionAgain() {
        permissionPromptAllowed.set(true)
    }

    fun waitingForUsbOwner(): Boolean = lifecycle.get() == SessionLifecycle.WaitingForOwnership

    fun ensureRunning(): Boolean = start()

    /**
     * Queues a Legacy-equivalent field-2 write on the USB worker.
     * HTTP 200 only after the bike returns Done. Does not send VerifySecurity.
     */
    fun setResistance(level: Int): BridgeHttpResult {
        if (!externalResistanceEnabled || controllerWorkout != null) return unavailable("Resistance is controlled by the bike")
        ResistanceLimits.validate(level)?.let { error ->
            return BridgeHttpResult(400, "Bad Request", BridgeHttpJson.error(error))
        }
        if (!running.get() || lifecycle.get() != SessionLifecycle.Running) {
            return unavailable("usb session not running")
        }
        val snap = snapshot.get()
        if (!snap.connected || !snap.initialized || !snap.machine.canSetResistance) {
            return unavailable("resistance control unavailable")
        }
        val maxLevel = snap.machine.maxResistanceLevel.toInt()
        if (maxLevel <= 0) {
            return unavailable("max resistance unknown")
        }
        val pending = PendingResistanceWrite(level)
        if (!pendingResistance.compareAndSet(null, pending)) {
            return unavailable("resistance command in flight")
        }
        if (awaitDone(pending, resistanceQueueWaitMs)) {
            return pending.result.get() ?: uncertain()
        }
        if (pending.state.compareAndSet(WriteState.Queued, WriteState.Cancelled)) {
            pendingResistance.compareAndSet(pending, null)
            return unavailable("resistance command timed out before transmit")
        }
        if (awaitDone(pending, resistanceTransmitWaitMs)) {
            return pending.result.get() ?: uncertain()
        }
        pending.abandoned.set(true)
        if (pending.done.count == 0L) {
            return pending.result.get() ?: uncertain()
        }
        Log.w(HostConstants.LOG_TAG, "resistance command level=$level outcome uncertain at caller timeout")
        return uncertain()
    }

    fun start(): Boolean = synchronized(workerLock) {
        if (workoutSecurityLatched.get()) return@synchronized false
        if (stopsInProgress != 0 || worker?.isAlive == true || running.get()) return@synchronized false
        val thread = Thread({
            try {
                runLoop()
            } catch (ex: Exception) {
                terminal("failed: ${ex.message}")
                Log.e(HostConstants.LOG_TAG, "native session failed", ex)
                publishOffline()
            } finally {
                try {
                    controllerWorkout?.disconnect()
                    onCyclingReading(null, null)
                    failPendingResistance("usb session stopped")
                    if (!terminalFailure.get()) {
                        note("stopped")
                        phase.set(UsbPhase.Disconnected)
                    }
                } finally {
                    running.set(false)
                    lifecycle.set(SessionLifecycle.Stopped)
                }
            }
        }, "fitbaus-native-usb")
        val started = try {
            workerOwnership.tryStart(thread) {
                terminalFailure.set(false)
                lifecycle.set(SessionLifecycle.Running)
                phase.set(UsbPhase.Starting)
                note("starting")
                worker = thread
                running.set(true)
            }
        } catch (failure: Throwable) {
            running.set(false)
            lifecycle.set(SessionLifecycle.Stopped)
            worker = null
            throw failure
        }
        if (!started) {
            if (!waitingForUsbOwner()) Log.w(HostConstants.LOG_TAG, "USB start deferred; previous worker still alive")
            lifecycle.set(SessionLifecycle.WaitingForOwnership)
            phase.set(UsbPhase.Disconnected)
        }
        started
    }

    /**
     * Requests the worker to exit and waits up to [stopJoinMs].
     * A completed join is not treated as USB release unless the worker is dead.
     */
    fun stop(): SessionStopResult {
        val thread = synchronized(workerLock) {
            running.set(false)
            stagingControl?.disconnect()
            controllerWorkout?.disconnect()
            val current = worker
            if (current == null || !current.isAlive) {
                if (waitingForUsbOwner()) {
                    lifecycle.set(SessionLifecycle.Stopped)
                    note("stopped")
                }
                return SessionStopResult.Released
            }
            stopsInProgress++
            lifecycle.set(SessionLifecycle.Stopping)
            current.interrupt()
            current
        }
        try {
            if (thread !== Thread.currentThread()) thread.join(stopJoinMs)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return synchronized(workerLock) {
            stopsInProgress--
            if (thread.isAlive) {
                lifecycle.set(SessionLifecycle.StopTimedOut)
                Log.e(
                    HostConstants.LOG_TAG,
                    "USB worker still alive after stop join; do not assume USB released",
                )
                SessionStopResult.TimedOut
            } else {
                SessionStopResult.Released
            }
        }
    }

    private enum class SessionOutcome {
        Stopped,
        Reconnect,
    }

    private enum class SessionLifecycle {
        Idle,
        WaitingForOwnership,
        Running,
        Stopping,
        Stopped,
        StopTimedOut,
    }

    private enum class WriteState {
        Queued,
        Transmitting,
        Cancelled,
        Completed,
    }

    private fun note(reason: String) {
        val previous = diagnostic.getAndSet(reason)
        if (previous == reason) return
        if (
            reason.startsWith("n1:") ||
            reason.startsWith("polling ") ||
            reason.startsWith("usb ") ||
            reason.startsWith("cold-start:") ||
            reason.startsWith("bootstrap ")
        ) {
            Log.i(HostConstants.LOG_TAG, reason)
        }
    }

    private fun terminal(reason: String, terminalPhase: UsbPhase = UsbPhase.InitializationFailed) {
        terminalFailure.set(true)
        diagnostic.set(reason)
        phase.set(terminalPhase)
        Log.e(HostConstants.LOG_TAG, reason)
    }

    private fun reconnectBudgetExhausted(attempts: Int): Boolean =
        maxReconnectAttempts >= 0 && attempts > maxReconnectAttempts

    private fun publishOffline() {
        stagingControl?.disconnect()
        controllerWorkout?.disconnect()
        onCyclingReading(null, null)
        snapshot.set(ContinuousReadPlan.afterUnsuccessfulRead(snapshot.get(), connected = false))
    }

    private fun publishDisconnected(reason: String, newPhase: UsbPhase) {
        note(reason)
        phase.set(newPhase)
        publishOffline()
    }

    private fun clearRequested() {
        val current = snapshot.get()
        snapshot.set(current.copy(requestedResistance = null, requestedAt = null))
    }

    private fun runLoop() {
        var attempts = 0
        while (running.get()) {
            if (reconnectBudgetExhausted(attempts)) {
                terminal("usb reconnect exhausted", UsbPhase.Disconnected)
                publishOffline()
                return
            }
            note("qualifying USB")
            val devices = gateway.listDevices()
            val qualified = when (val q = UsbQualification.qualify(devices)) {
                is UsbQualificationResult.Rejected -> {
                    publishDisconnected("usb rejected: ${q.reason}", UsbPhase.DeviceNotFound)
                    attempts += 1
                    if (running.get()) sleeper(reconnectDelayMs)
                    continue
                }
                is UsbQualificationResult.Qualified -> q
            }
            if (!running.get()) return
            val deviceName = qualified.device.deviceName
            if (!gateway.hasPermission(deviceName)) {
                val prompted = permissionPromptAllowed.getAndSet(false)
                val granted = prompted && requestPermission(deviceName)
                if (!granted && !gateway.hasPermission(deviceName)) {
                    publishDisconnected("usb permission required", UsbPhase.PermissionRequired)
                    if (running.get()) sleeper(permissionPollMs)
                    continue
                }
            }
            if (!running.get()) return
            when (val opened = gateway.openQualified(qualified)) {
                is OpenResult.Failed -> {
                    if (!opened.retryable) {
                        terminal("usb open failed: ${opened.reason}")
                        publishOffline()
                        return
                    }
                    publishDisconnected("usb open failed: ${opened.reason}", UsbPhase.Disconnected)
                    attempts += 1
                    if (running.get()) sleeper(reconnectDelayMs)
                }
                is OpenResult.Opened -> {
                    lastExchangeAtMs = 0L
                    attempts = 0
                    phase.set(UsbPhase.UsbConnected)
                    try {
                        if (!running.get()) return
                        when (session(opened.transport)) {
                            SessionOutcome.Stopped -> {
                                failPendingResistance("usb session stopped")
                                publishOffline()
                                clearRequested()
                                return
                            }
                            SessionOutcome.Reconnect -> {
                                failPendingResistance("bike disconnected")
                                attempts += 1
                                phase.set(UsbPhase.Disconnected)
                                publishOffline()
                                clearRequested()
                                if (running.get()) sleeper(reconnectDelayMs)
                            }
                        }
                    } finally {
                        opened.transport.close()
                    }
                }
            }
        }
    }

    private fun session(transport: ProbeTransport): SessionOutcome {
        stagingControl?.disconnect()
        controllerWorkout?.disconnect()
        workoutExchangeUncertain = false
        note("bootstrap ${coldStartWritePlan.bootstrapLabel}")
        phase.set(UsbPhase.Initializing)
        val allowlist = transport.transmitAllowlist() ?: run {
            terminal("transport missing TX allowlist")
            return SessionOutcome.Stopped
        }
        val bootstrapRaw = exchange(transport, EquipmentRequests.deviceInfo(EquipmentDevice.MAIN))
            ?: run {
                if (!running.get()) return SessionOutcome.Stopped
                if (!transport.isAttached()) {
                    note("bootstrap DeviceInfo(MAIN) failed")
                    return SessionOutcome.Reconnect
                }
                terminal("bootstrap DeviceInfo(MAIN) failed")
                return SessionOutcome.Stopped
            }
        val adopted = when (val result = PrimaryDeviceBootstrap.evaluate(EquipmentDevice.MAIN, bootstrapRaw)) {
            is PrimaryDeviceBootstrapResult.Rejected -> {
                terminal("bootstrap rejected: ${result.reason} ${result.detail}")
                return SessionOutcome.Stopped
            }
            is PrimaryDeviceBootstrapResult.Adopted -> result
        }
        allowlist.beginAwaitingConfirmation(adopted.primaryDevice.id)
        val confirmRaw = exchange(transport, EquipmentRequests.deviceInfo(adopted.primaryDevice))
            ?: run {
                allowlist.resetToMainOnly()
                if (!running.get()) return SessionOutcome.Stopped
                if (!transport.isAttached()) {
                    note("confirm DeviceInfo failed")
                    return SessionOutcome.Reconnect
                }
                terminal("confirm DeviceInfo failed")
                return SessionOutcome.Stopped
            }
        when (val confirmed = PrimaryDeviceBootstrap.confirm(adopted.primaryDevice, adopted.deviceInfo, confirmRaw)) {
            is PrimaryDeviceBootstrapResult.Rejected -> {
                allowlist.resetToMainOnly()
                terminal("confirm rejected: ${confirmed.reason}")
                return SessionOutcome.Stopped
            }
            is PrimaryDeviceBootstrapResult.Adopted -> {
                allowlist.confirmSessionPrimary(adopted.primaryDevice.id)
            }
        }
        val primary = adopted.primaryDevice
        var maxLevel: Int? = null
        writeSecurityBlocked.set(false)
        controllerUnlocked.set(false)
        verifySecurityAttempted.set(false)
        val unlockRequired = adopted.deviceInfo.requiresUnlock
        if (coldStartWritePlan.writesIdleModeLockout &&
            (primary.id != EquipmentDevice.FITNESS_BIKE.id || adopted.deviceInfo.softwareVersion != 83 ||
                !unlockRequired || idleLockoutQualificationAttempted.get())) {
            terminal("cold-start: lockout qualification requires confirmed bike firmware 83 and a fresh attempt")
            return SessionOutcome.Stopped
        }
        if (coldStartWritePlan.allowsVerifySecurity && unlockRequired) {
            when (runColdStartAuthorization(transport, allowlist, primary, adopted.deviceInfo)) {
                N1Resume.Stop -> return SessionOutcome.Stopped
                N1Resume.Continue -> Unit
            }
        }
        when (val firstMax = readMaxResistance(transport, primary)) {
            MaxRead.Security -> {
                when (handleSecurityBlock(transport, allowlist, primary, adopted.deviceInfo)) {
                    N1Resume.Stop -> return SessionOutcome.Stopped
                    N1Resume.Continue -> when (val secondMax = readMaxResistance(transport, primary)) {
                        MaxRead.Security -> {
                            terminal("n1: post-unlock telemetry failed (SecurityBlock)")
                            snapshot.set(BridgeHttpJson.emptySnapshot(nowIso()))
                            return SessionOutcome.Stopped
                        }
                        is MaxRead.Value -> maxLevel = secondMax.level
                    }
                }
            }
            is MaxRead.Value -> maxLevel = firstMax.level
        }
        var machine = BridgeMachineJson(
            type = "Bike",
            canSetResistance = externalResistanceEnabled && controllerWorkout == null && writeReady(unlockRequired, maxLevel),
            maxResistanceLevel = (maxLevel ?: 0).toDouble(),
        )
        note("polling ${coldStartWritePlan.bootstrapLabel} primary=${primary.id} maxR=$maxLevel")
        phase.set(UsbPhase.Initialized)
        val qualifiedWorkout = controllerWorkout?.takeIf {
            primary == EquipmentDevice.FITNESS_BIKE && adopted.deviceInfo.softwareVersion == 83 &&
                coldStartWritePlan == ColdStartWritePlan.AuthOnly && unlockRequired &&
                controllerUnlocked.get() && maxLevel == 22
        }
        if (controllerWorkout != null && qualifiedWorkout == null) {
            Log.w(HostConstants.LOG_TAG, "Workout lifecycle qualification unavailable for this controller")
        }
        val localControl = stagingControl?.takeIf {
            qualifiedWorkout != null && !externalResistanceEnabled && it.enabled()
        }
        val localGeneration = localControl?.beginUsb(allowlist, adopted.deviceInfo.softwareVersion, maxLevel ?: 0)
        val sessionThread = Thread.currentThread()
        var cycle = 0
        var consecutiveFailures = 0
        var lastArmedTraceNanos: Long? = null
        val equipmentStatePlan = EquipmentStateReadPlan()
        while (running.get() && transport.isAttached()) {
            drainResistanceWrite(transport, allowlist, primary, maxLevel) {
                machine = it
            }
            val armed = manualHoldPolling()
            val traceNow = System.nanoTime()
            if (armed) lastArmedTraceNanos = traceNow
            val trace = armed || lastArmedTraceNanos?.let {
                traceNow - it in 0L..5_000_000_000L
            } == true
            val observingEquipmentState = !equipmentStateTraceDisabled &&
                primary.id == EquipmentDevice.FITNESS_BIKE.id && adopted.deviceInfo.softwareVersion == 83 &&
                controllerWorkout == null && (equipmentStateObservation() || trace)
            val fields = ContinuousReadPlan.fieldsForCycle(cycle, armed)
            val poll = readCycle(transport, primary, fields, if (trace) cycle else null) ?: run {
                if (!running.get()) return SessionOutcome.Stopped
                publishOffline()
                if (!transport.isAttached()) {
                    note("usb detached")
                    return SessionOutcome.Reconnect
                }
                consecutiveFailures += 1
                if (consecutiveFailures >= maxConsecutiveExchangeFailures) {
                    note("usb exchange failed $consecutiveFailures times; reopening")
                    return SessionOutcome.Reconnect
                }
                note("exchange failed")
                cycle += 1
                continue
            }
            val localReceivedMs = localControl?.now()
            consecutiveFailures = 0
            if (poll.securityBlocked) {
                if (controllerWorkout != null) {
                    workoutSecurityLatched.set(true)
                    controllerWorkout.disconnect()
                    terminal("Workout lifecycle qualification: telemetry security block")
                    return SessionOutcome.Stopped
                }
                onCyclingReading(null, null)
                when (handleSecurityBlock(transport, allowlist, primary, adopted.deviceInfo)) {
                    N1Resume.Stop -> return SessionOutcome.Stopped
                    N1Resume.Continue -> {
                        cycle += 1
                        continue
                    }
                }
            }
            val identity = machine.copy(
                canSetResistance = machine.canSetResistance && !writeSecurityBlocked.get(),
            )
            snapshot.set(
                ContinuousReadPlan.applyReadings(
                    previous = snapshot.get(),
                    readings = poll.readings,
                    nowIso = nowIso(),
                    maxResistanceLevel = maxLevel,
                    identity = identity,
                    requested = fields,
                ),
            )
            phase.set(UsbPhase.Streaming)
            val rpm = (poll.readings[BikeField.RPM] as? FieldValue.Number)?.value
                ?.takeIf { it in 0L..250L }?.toInt()
            val watts = (poll.readings[BikeField.WATTS] as? FieldValue.Number)?.value
                ?.takeIf { it in 0L..65_535L }?.toInt()
            onCyclingReading(rpm, watts)
            val resistancePolled = BikeField.RESISTANCE in fields
            val observed = if (resistancePolled) snapshot.get().resistance.takeIf { it.current }?.value else null
            if (trace || observingEquipmentState) {
                val current = snapshot.get()
                Log.i(HostConstants.LOG_TAG, "manual hold telemetry cycle=$cycle armed=$armed rpm=$rpm watts=$watts " +
                    "field2=$observed field2Polled=$resistancePolled " +
                    "field18=${current.actualResistance.value} field18Polled=${BikeField.ACTUAL_RESISTANCE in fields} " +
                    "field18Current=${current.actualResistance.current}")
            }
            if (qualifiedWorkout != null && (resistancePolled || BikeField.ACTUAL_RESISTANCE in fields)) {
                val current = snapshot.get()
                val actualPolled = BikeField.ACTUAL_RESISTANCE in fields
                val actual = if (actualPolled) current.actualResistance.takeIf { it.current }?.value else null
                Log.i(HostConstants.LOG_TAG, "Workout lifecycle telemetry cycle=$cycle rpm=$rpm watts=$watts " +
                    "field2=$observed field2Polled=$resistancePolled field18=$actual field18Polled=$actualPolled")
            }
            if (localControl != null && localGeneration != null && localReceivedMs != null) {
                val actualPolled = BikeField.ACTUAL_RESISTANCE in fields
                val actual = if (actualPolled) snapshot.get().actualResistance.takeIf { it.current }?.value else null
                localControl.sample(localGeneration, localReceivedMs, rpm.takeIf { watts != null },
                    resistancePolled, observed, actualPolled, actual)
            }
            val actualPolled = BikeField.ACTUAL_RESISTANCE in fields
            val actualForEvidence = if (qualifiedWorkout != null && actualPolled)
                snapshot.get().actualResistance.takeIf { it.current }?.value else null
            onWorkoutReading(rpm, watts, observed, resistancePolled, actualForEvidence, actualPolled)
            val hold = if (externalResistanceEnabled && controllerWorkout == null) onManualHoldPoll(rpm, observed, resistancePolled) else null
            if (hold != null) {
                val local = PendingResistanceWrite(hold.level, manualHold = hold)
                val current = snapshot.get()
                if (resistancePolled && observed != null && observed in 1..15 && observed == hold.level &&
                    rpm != null && rpm in 5..250 && hold.level in 1..15 &&
                    maxLevel != null && hold.level <= maxLevel &&
                    current.connected && current.initialized && current.machine.canSetResistance &&
                    hold.mayTransmit() && pendingResistance.compareAndSet(null, local)) {
                    try {
                        drainResistanceWrite(transport, allowlist, primary, maxLevel) { machine = it }
                    } finally {
                        val accepted = local.result.get()?.statusCode == 200
                        Log.i(HostConstants.LOG_TAG, "manual hold origin=${hold.origin} level=${hold.level} accepted=$accepted")
                        hold.complete(accepted)
                    }
                } else {
                    hold.complete(false)
                }
            }
            if (qualifiedWorkout != null) {
                if (cycle % 4 == 0 && running.get()) {
                    qualifiedWorkout.connect()
                    val mode = readControllerMode(transport, primary)
                    qualifiedWorkout.observe(mode)
                    Log.i(HostConstants.LOG_TAG, "Workout lifecycle readback mode=$mode rpm=$rpm watts=$watts")
                }
                if (!writeSecurityBlocked.get() && !workoutExchangeUncertain && running.get()) {
                    qualifiedWorkout.process(
                        stationary = rpm == 0 && watts == 0,
                        read = { readControllerWorkoutEvidence(transport, primary) },
                        write = { mode, valid -> writeControllerMode(transport, allowlist, primary, mode, valid) },
                        settle = { sleeper(200L) },
                    )
                }
                if (localControl != null && localGeneration != null && !writeSecurityBlocked.get() &&
                    !workoutExchangeUncertain && running.get()) {
                    val outcome = localControl.advance(
                        localGeneration, resistancePolled && observed != null, transport,
                        onUsbWorker = { Thread.currentThread() === sessionThread },
                        valid = { running.get() && transport.isAttached() && controllerUnlocked.get() &&
                            !writeSecurityBlocked.get() && !workoutSecurityLatched.get() && !workoutExchangeUncertain &&
                            qualifiedWorkout.view().let { it.owned && !it.busy && it.mode == WorkoutMode.RUNNING } },
                        beforeExchange = { waitForRequestSpacing() },
                        afterExchange = { lastExchangeAtMs = System.currentTimeMillis() },
                        controllerPaused = transport.isAttached() && controllerUnlocked.get() &&
                            !workoutSecurityLatched.get() && qualifiedWorkout.view().let {
                                (it.owned && it.mode == WorkoutMode.PAUSE) ||
                                    (localControl.isPausedForResume() &&
                                        (it.mode == WorkoutMode.RESULTS && it.owned || it.mode == WorkoutMode.IDLE))
                            },
                    )
                    if (outcome != null) Log.i(HostConstants.LOG_TAG, "Staging local resistance outcome=$outcome")
                    if (outcome == LocalExchangeResult.SECURITY_BLOCKED) {
                        workoutSecurityLatched.set(true)
                        writeSecurityBlocked.set(true)
                    }
                    if (outcome == LocalExchangeResult.UNCERTAIN) workoutExchangeUncertain = true
                }
                if (writeSecurityBlocked.get()) {
                    stagingControl?.disconnect()
                    workoutSecurityLatched.set(true)
                    qualifiedWorkout.disconnect()
                    terminal("Workout lifecycle qualification: security block; no further writes")
                    return SessionOutcome.Stopped
                }
                if (workoutExchangeUncertain) {
                    stagingControl?.disconnect()
                    qualifiedWorkout.disconnect()
                    note("usb workout lifecycle exchange uncertain; reopening without replay")
                    publishOffline()
                    return if (running.get()) SessionOutcome.Reconnect else SessionOutcome.Stopped
                }
            }
            if (observingEquipmentState && running.get() && pendingResistance.get() == null) {
                val field = equipmentStatePlan.next(cycle)
                if (field != null) {
                    val request = EquipmentRequests.read(primary, listOf(field))
                    val raw = exchange(transport, request)
                    val decoded = raw?.let { request.decode(it) }
                    Log.i(HostConstants.LOG_TAG, "equipment state cycle=$cycle field=${field.id} name=${field.name} " +
                        "result=${decoded ?: "unavailable"} rx=${raw?.let { Hex.format(it) } ?: "-"}")
                    when (decoded) {
                        is ReadWriteDataResult.Values -> {
                            val value = decoded.readings[field]
                            if (value !is FieldValue.Number && value !is FieldValue.Mode && value !is FieldValue.Flag) {
                                equipmentStatePlan.exclude(field)
                            }
                        }
                        is ReadWriteDataResult.StatusRejected, ReadWriteDataResult.FieldDataMissing ->
                            equipmentStatePlan.exclude(field)
                        ReadWriteDataResult.SecurityBlocked -> {
                            equipmentStateTraceDisabled = true
                            Log.w(HostConstants.LOG_TAG, "equipment state observation disabled: security block")
                        }
                        else -> {
                            equipmentStateTraceDisabled = true
                            Log.w(HostConstants.LOG_TAG, "equipment state observation disabled: uncertain exchange; reopening USB")
                            publishOffline()
                            return if (running.get()) SessionOutcome.Reconnect else SessionOutcome.Stopped
                        }
                    }
                }
            }
            cycle += 1
        }
        if (!running.get()) return SessionOutcome.Stopped
        return SessionOutcome.Reconnect
    }

    private enum class N1Resume {
        Stop,
        Continue,
    }

    private sealed class MaxRead {
        data class Value(val level: Int?) : MaxRead()
        object Security : MaxRead()
    }

    /**
     * Readable max resistance is not write authorization. AuthOnly/production
     * advertise writes only after this USB session's controller Unlocked.
     * WarmState still uses maxLevel, then fail-closed on SECURITY_BLOCK.
     */
    private fun writeReady(unlockRequired: Boolean, maxLevel: Int?): Boolean {
        if (maxLevel == null || maxLevel <= 0) return false
        if (writeSecurityBlocked.get()) return false
        if (coldStartWritePlan.allowsVerifySecurity && unlockRequired) return controllerUnlocked.get()
        return true
    }

    private fun readMaxResistance(transport: ProbeTransport, primary: EquipmentDevice): MaxRead {
        val request = EquipmentRequests.read(primary, listOf(BikeField.MAX_RESISTANCE_LEVEL))
        val raw = exchange(transport, request) ?: return MaxRead.Value(null)
        return when (val decoded = request.decode(raw)) {
            ReadWriteDataResult.SecurityBlocked -> MaxRead.Security
            is ReadWriteDataResult.Values ->
                MaxRead.Value(
                    (decoded.readings[BikeField.MAX_RESISTANCE_LEVEL] as? FieldValue.Number)?.value?.toInt(),
                )
            else -> MaxRead.Value(null)
        }
    }

    private fun authorizationSequence(
        exchange: EquipmentExchange,
        primary: EquipmentDevice,
    ): EquipmentAuthorizationSequence =
        EquipmentAuthorizationSequence(
            exchange = exchange,
            identityDevice = EquipmentDevice.MAIN,
            verifyDevice = primary,
        )

    private fun runColdStartAuthorization(
        transport: ProbeTransport,
        allowlist: TransmitAllowlist,
        primary: EquipmentDevice,
        deviceInfo: DeviceInfo,
    ): N1Resume {
        if (verifySecurityAttempted.get()) {
            terminal("cold-start: authentication already attempted this process")
            return N1Resume.Stop
        }
        val equipmentExchange = EquipmentExchange { request -> exchange(transport, request) }
        val sequence = authorizationSequence(equipmentExchange, primary)
        val identity = when (val collected = sequence.collectIdentity(deviceInfo)) {
            is IdentityCollectionResult.NotRequired -> {
                terminal("cold-start: unlock not required")
                return N1Resume.Stop
            }
            is IdentityCollectionResult.Aborted -> {
                terminal("cold-start: identity incomplete (${collected.step} ${collected.reason})")
                return N1Resume.Stop
            }
            is IdentityCollectionResult.Complete -> collected.identity
        }
        if (!verifySecurityAttempted.compareAndSet(false, true)) {
            terminal("cold-start: authentication already attempted this process")
            return N1Resume.Stop
        }
        allowlist.permitVerifySecurity()
        val outcome = try {
            sequence.verifyCollected(identity)
        } finally {
            allowlist.revokeVerifySecurity()
        }
        when (outcome) {
            is AuthorizationOutcome.Unlocked -> {
                // Controller Done on cmd=144. A usb tx attempt is not this outcome.
                controllerUnlocked.set(true)
                note("cold-start: VerifySecurity controller Unlocked")
            }
            is AuthorizationOutcome.NotRequired -> {
                terminal("cold-start: unlock not required")
                return N1Resume.Stop
            }
            is AuthorizationOutcome.Aborted -> {
                terminal("cold-start: identity incomplete (${outcome.step} ${outcome.reason})")
                return N1Resume.Stop
            }
            is AuthorizationOutcome.Refused -> {
                val vs = outcome.outcome
                when (vs) {
                    is VerifySecurityOutcome.NoResponse ->
                        terminal("cold-start: VerifySecurity no response")
                    is VerifySecurityOutcome.NotSupported ->
                        terminal("cold-start: authentication unsupported")
                    else ->
                        terminal("cold-start: VerifySecurity rejected ($vs)")
                }
                return N1Resume.Stop
            }
        }
        if (!coldStartWritePlan.writesIdleModeLockout) return N1Resume.Continue
        if (!idleLockoutQualificationAttempted.compareAndSet(false, true)) {
            terminal("cold-start: lockout qualification already attempted; cold reset and inspect")
            return N1Resume.Stop
        }
        val mode = qualificationField(transport, primary, BikeField.WORKOUT_MODE) as? FieldValue.Mode
        val before = qualificationField(transport, primary, BikeField.IDLE_MODE_LOCKOUT) as? FieldValue.Flag
        val resistance = qualificationField(transport, primary, BikeField.RESISTANCE) as? FieldValue.Undecoded
        val motion = readCycle(transport, primary, listOf(BikeField.WATTS, BikeField.RPM))
        val rpm = (motion?.readings?.get(BikeField.RPM) as? FieldValue.Number)?.value
        val watts = (motion?.readings?.get(BikeField.WATTS) as? FieldValue.Number)?.value
        val unloaded = resistance?.bytes()?.contentEquals(byteArrayOf(0, 0)) == true
        note("cold-start: lockout qualification baseline mode=$mode lockout=$before rpm=$rpm watts=$watts unloaded=$unloaded")
        if (mode?.mode != WorkoutMode.IDLE || before?.value != false || rpm != 0L || watts != 0L || !unloaded) {
            terminal("cold-start: lockout qualification requires idle, unloaded, stationary bike and lockout=false")
            return N1Resume.Stop
        }
        val lockout = EquipmentRequests.writeIdleModeLockout(primary)
        allowlist.permitIdleModeLockout()
        val raw = try {
            exchange(transport, lockout)
        } finally {
            allowlist.revokeIdleModeLockout()
        } ?: run {
            terminal("cold-start: IdleModeLockout rejected")
            return N1Resume.Stop
        }
        return when (val decoded = lockout.decode(raw)) {
            IdleModeLockoutWriteResult.Accepted -> {
                val confirmed = qualificationField(transport, primary, BikeField.IDLE_MODE_LOCKOUT) as? FieldValue.Flag
                val modeAfter = qualificationField(transport, primary, BikeField.WORKOUT_MODE) as? FieldValue.Mode
                if (confirmed?.value == true && modeAfter?.mode == WorkoutMode.IDLE) {
                    note("cold-start: IdleModeLockout written and confirmed true; mode=IDLE")
                    N1Resume.Continue
                } else {
                    terminal("cold-start: lockout readback or idle mode unconfirmed; cold reset and inspect")
                    N1Resume.Stop
                }
            }
            else -> {
                terminal("cold-start: IdleModeLockout rejected ($decoded)")
                N1Resume.Stop
            }
        }
    }

    private fun qualificationField(transport: ProbeTransport, primary: EquipmentDevice, field: BikeField): FieldValue? {
        val result = readFields(transport, primary, listOf(field), null)
        return (result as? FieldRead.Values)?.readings?.get(field)
    }

    private fun handleSecurityBlock(
        transport: ProbeTransport,
        allowlist: TransmitAllowlist,
        primary: EquipmentDevice,
        deviceInfo: DeviceInfo,
    ): N1Resume {
        note("n1: SecurityBlock encountered")
        snapshot.set(BridgeHttpJson.emptySnapshot(nowIso()))
        if (!deviceInfo.requiresUnlock) {
            terminal("n1: unlock not required")
            return N1Resume.Stop
        }
        if (verifySecurityAttempted.get()) {
            terminal("n1: authentication already attempted this process")
            return N1Resume.Stop
        }

        val equipmentExchange = EquipmentExchange { request -> exchange(transport, request) }
        val sequence = authorizationSequence(equipmentExchange, primary)
        val identity = when (val collected = sequence.collectIdentity(deviceInfo)) {
            is IdentityCollectionResult.NotRequired -> {
                terminal("n1: unlock not required")
                return N1Resume.Stop
            }
            is IdentityCollectionResult.Aborted -> {
                terminal("n1: identity incomplete (${collected.step} ${collected.reason})")
                return N1Resume.Stop
            }
            is IdentityCollectionResult.Complete -> collected.identity
        }

        if (securityHashCompatibility != SecurityHashCompatibility.IndependentlyEstablished) {
            terminal("n1: security hash unverified")
            return N1Resume.Stop
        }
        if (!verifySecurityAttempted.compareAndSet(false, true)) {
            terminal("n1: authentication already attempted this process")
            return N1Resume.Stop
        }

        allowlist.permitVerifySecurity()
        val outcome = try {
            sequence.verifyCollected(identity)
        } finally {
            allowlist.revokeVerifySecurity()
        }
        return when (outcome) {
            is AuthorizationOutcome.Unlocked -> {
                controllerUnlocked.set(true)
                note("n1: authentication succeeded")
                val probe = readCycle(transport, primary, listOf(BikeField.WATTS, BikeField.RPM))
                if (
                    probe == null ||
                    probe.securityBlocked ||
                    !ContinuousReadPlan.hasFreshWattsAndRpm(probe.readings)
                ) {
                    terminal("n1: post-unlock telemetry failed")
                    snapshot.set(BridgeHttpJson.emptySnapshot(nowIso()))
                    return N1Resume.Stop
                }
                snapshot.set(
                    ContinuousReadPlan.applyReadings(
                        previous = snapshot.get(),
                        readings = probe.readings,
                        nowIso = nowIso(),
                        maxResistanceLevel = 0,
                        identity = BridgeMachineJson(type = "Bike", canSetResistance = false, maxResistanceLevel = 0.0),
                        requested = listOf(BikeField.WATTS, BikeField.RPM),
                    ),
                )
                N1Resume.Continue
            }
            is AuthorizationOutcome.NotRequired -> {
                terminal("n1: unlock not required")
                N1Resume.Stop
            }
            is AuthorizationOutcome.Aborted -> {
                terminal("n1: identity incomplete (${outcome.step} ${outcome.reason})")
                N1Resume.Stop
            }
            is AuthorizationOutcome.Refused -> {
                val vs = outcome.outcome
                if (vs is VerifySecurityOutcome.NotSupported) {
                    terminal("n1: authentication unsupported")
                } else {
                    terminal("n1: VerifySecurity rejected ($vs)")
                }
                N1Resume.Stop
            }
        }
    }

    private class CycleRead(
        val readings: Map<BikeField, FieldValue>,
        val securityBlocked: Boolean,
    )

    private sealed class FieldRead {
        class Values(val readings: Map<BikeField, FieldValue>) : FieldRead()
        object Security : FieldRead()
        object Failed : FieldRead()
    }

    private fun readCycle(
        transport: ProbeTransport,
        primary: EquipmentDevice,
        fields: List<BikeField>,
        traceCycle: Int? = null,
    ): CycleRead? {
        val resolved = fields.filter { it.isResolved }
        val unresolved = fields.filter { !it.isResolved }
        val merged = LinkedHashMap<BikeField, FieldValue>()
        if (resolved.isNotEmpty()) {
            when (val part = readFields(transport, primary, resolved, traceCycle)) {
                FieldRead.Failed -> return null
                FieldRead.Security -> return CycleRead(emptyMap(), securityBlocked = true)
                is FieldRead.Values -> merged.putAll(part.readings)
            }
        }
        for (field in unresolved) {
            when (val part = readFields(transport, primary, listOf(field), traceCycle)) {
                FieldRead.Failed ->
                    return if (merged.isEmpty()) null else CycleRead(merged, securityBlocked = false)
                FieldRead.Security -> return CycleRead(emptyMap(), securityBlocked = true)
                is FieldRead.Values -> merged.putAll(part.readings)
            }
        }
        return CycleRead(merged, securityBlocked = false)
    }

    private fun readFields(
        transport: ProbeTransport,
        primary: EquipmentDevice,
        fields: List<BikeField>,
        traceCycle: Int?,
    ): FieldRead {
        val request = EquipmentRequests.read(primary, fields)
        val raw = exchange(transport, request)
        if (traceCycle != null) {
            Log.i(HostConstants.LOG_TAG, "manual hold read cycle=$traceCycle fields=${fields.map { it.id }} " +
                "rx=${raw?.let { Hex.format(it) } ?: "unavailable"}")
        }
        if (raw == null) return FieldRead.Failed
        return when (val decoded = request.decode(raw)) {
            ReadWriteDataResult.SecurityBlocked -> FieldRead.Security
            is ReadWriteDataResult.Values -> FieldRead.Values(decoded.readings)
            else -> FieldRead.Failed
        }
    }

    private fun workoutFields(
        transport: ProbeTransport,
        primary: EquipmentDevice,
        fields: List<BikeField>,
    ): Map<BikeField, FieldValue>? {
        if (!running.get() || writeSecurityBlocked.get() || workoutExchangeUncertain) return null
        return when (val result = readFields(transport, primary, fields, null)) {
            is FieldRead.Values -> result.readings
            FieldRead.Security -> {
                workoutSecurityLatched.set(true)
                writeSecurityBlocked.set(true)
                null
            }
            FieldRead.Failed -> {
                workoutExchangeUncertain = true
                null
            }
        }
    }

    private fun readControllerMode(transport: ProbeTransport, primary: EquipmentDevice): WorkoutMode? =
        (workoutFields(transport, primary, listOf(BikeField.WORKOUT_MODE))
            ?.get(BikeField.WORKOUT_MODE) as? FieldValue.Mode)?.mode

    private fun readControllerWorkoutEvidence(
        transport: ProbeTransport,
        primary: EquipmentDevice,
    ): ControllerWorkoutEvidence? {
        val start = System.nanoTime()
        val resistance = workoutFields(transport, primary, listOf(BikeField.RESISTANCE))
            ?.get(BikeField.RESISTANCE) as? FieldValue.Undecoded ?: return null
        val configuration = workoutFields(transport, primary,
            listOf(BikeField.IDLE_MODE_LOCKOUT, BikeField.PAUSE_TIMEOUT)) ?: return null
        val motion = workoutFields(transport, primary,
            listOf(BikeField.WORKOUT_MODE, BikeField.RPM, BikeField.WATTS)) ?: return null
        if (System.nanoTime() - start !in 0L..2_500_000_000L) return null
        return ControllerWorkoutEvidence(
            mode = (motion[BikeField.WORKOUT_MODE] as? FieldValue.Mode)?.mode,
            rpm = (motion[BikeField.RPM] as? FieldValue.Number)?.value,
            watts = (motion[BikeField.WATTS] as? FieldValue.Number)?.value,
            requestedZero = resistance.bytes().contentEquals(byteArrayOf(0, 0)),
            lockout = (configuration[BikeField.IDLE_MODE_LOCKOUT] as? FieldValue.Flag)?.value,
            pauseTimeout = (configuration[BikeField.PAUSE_TIMEOUT] as? FieldValue.Number)?.value,
        )
    }

    private fun writeControllerMode(
        transport: ProbeTransport,
        allowlist: TransmitAllowlist,
        primary: EquipmentDevice,
        mode: WorkoutMode,
        valid: () -> Boolean,
    ): Boolean {
        if (!running.get() || !controllerUnlocked.get() || writeSecurityBlocked.get() ||
            workoutExchangeUncertain || !valid()) return false
        val request = EquipmentRequests.writeWorkoutMode(primary, mode)
        allowlist.permitWorkoutModeWrite(mode)
        val outcome = try {
            exchangeOutcome(transport, request, mayTransmit = valid)
        } finally {
            allowlist.revokeWorkoutModeWrite()
        }
        val raw = when (outcome) {
            ExchangeOutcome.NotSent -> return false
            is ExchangeOutcome.Failed -> {
                workoutExchangeUncertain = !outcome.classification.definitelyNotTransmitted()
                Log.w(HostConstants.LOG_TAG, "Workout mode $mode exchange failed: ${outcome.classification.reportToken}")
                return false
            }
            is ExchangeOutcome.Response -> outcome.bytes
        }
        if (raw == null) {
            workoutExchangeUncertain = true
            return false
        }
        return when (val result = request.decode(raw)) {
            WorkoutModeWriteResult.Accepted -> {
                Log.i(HostConstants.LOG_TAG, "Workout mode $mode acknowledged; independent readback required")
                true
            }
            WorkoutModeWriteResult.SecurityBlocked -> {
                workoutSecurityLatched.set(true)
                writeSecurityBlocked.set(true)
                false
            }
            is WorkoutModeWriteResult.StatusRejected -> {
                Log.w(HostConstants.LOG_TAG, "Workout mode $mode rejected: ${result.statusCode}")
                false
            }
            is WorkoutModeWriteResult.Malformed -> {
                workoutExchangeUncertain = true
                false
            }
        }
    }

    private fun drainResistanceWrite(
        transport: ProbeTransport,
        allowlist: TransmitAllowlist,
        primary: EquipmentDevice,
        maxLevel: Int?,
        onMachine: (BridgeMachineJson) -> Unit,
    ) {
        val pending = pendingResistance.get() ?: return
        if (!pending.state.compareAndSet(WriteState.Queued, WriteState.Transmitting)) {
            pendingResistance.compareAndSet(pending, null)
            return
        }
        try {
            transmitResistance(pending, transport, allowlist, primary, maxLevel, onMachine)
        } catch (ex: Exception) {
            completePending(pending, uncertain(), "uncertain: ${ex.javaClass.simpleName} during transmit")
            throw ex
        } finally {
            if (pending.state.get() != WriteState.Completed) {
                completePending(pending, uncertain(), "uncertain: transmit did not complete")
            }
        }
    }

    private fun transmitResistance(
        pending: PendingResistanceWrite,
        transport: ProbeTransport,
        allowlist: TransmitAllowlist,
        primary: EquipmentDevice,
        maxLevel: Int?,
        onMachine: (BridgeMachineJson) -> Unit,
    ) {
        if (maxLevel == null || maxLevel <= 0) {
            completePending(pending, unavailable("max resistance unknown"), "not transmitted: max resistance unknown")
            return
        }
        val request = try {
            EquipmentRequests.writeResistance(primary, pending.level, maxLevel)
        } catch (ex: IllegalArgumentException) {
            completePending(
                pending,
                BridgeHttpResult(400, "Bad Request", BridgeHttpJson.error(ex.message ?: "invalid resistance")),
                "not transmitted: invalid resistance",
            )
            return
        }
        allowlist.permitResistanceWrite()
        val outcome = try {
            exchangeOutcome(transport, request, mayTransmit = {
                pending.manualHold?.mayTransmit?.invoke() ?: true
            })
        } finally {
            allowlist.revokeResistanceWrite()
        }
        val raw = when (outcome) {
            ExchangeOutcome.NotSent -> {
                completePending(
                    pending,
                    unavailable("resistance write not transmitted"),
                    "not transmitted: session stopping",
                )
                return
            }
            is ExchangeOutcome.Failed -> {
                if (outcome.classification.definitelyNotTransmitted()) {
                    completePending(
                        pending,
                        unavailable("resistance write not transmitted (${outcome.classification.reportToken})"),
                        "not transmitted: ${outcome.classification.reportToken}",
                    )
                } else {
                    completePending(
                        pending,
                        uncertain(),
                        "uncertain: ${outcome.classification.reportToken}",
                    )
                }
                return
            }
            is ExchangeOutcome.Response -> outcome.bytes
        }
        if (raw == null) {
            completePending(pending, uncertain(), "uncertain: empty response")
            return
        }
        when (val decoded = request.decode(raw)) {
            is ResistanceWriteResult.Accepted -> {
                val now = nowIso()
                val current = snapshot.get()
                writeSecurityBlocked.set(false)
                val acceptedMachine = current.machine.copy(canSetResistance = true)
                onMachine(acceptedMachine)
                snapshot.set(
                    current.copy(
                        machine = acceptedMachine,
                        requestedResistance = decoded.level,
                        requestedAt = now,
                    ),
                )
                completePending(
                    pending,
                    BridgeHttpResult(200, "OK", BridgeHttpJson.accepted(decoded.level)),
                    "accepted level=${decoded.level}",
                )
            }
            ResistanceWriteResult.SecurityBlocked -> {
                // Intentional: do not invoke handleSecurityBlock here. Production hash
                // compatibility is Unresolved, so N1 auth would terminal the session and kill
                // readable telemetry. Gate 1 also proved writes can succeed without VerifySecurity
                // on this bike; a write SECURITY_BLOCK is treated as session write-auth failure.
                writeSecurityBlocked.set(true)
                val current = snapshot.get()
                val blockedMachine = current.machine.copy(canSetResistance = false)
                onMachine(blockedMachine)
                snapshot.set(
                    current.copy(
                        machine = blockedMachine,
                        requestedResistance = null,
                        requestedAt = null,
                    ),
                )
                note("write security block; control unavailable")
                completePending(
                    pending,
                    rejectedAfterTransmit(
                        "security block after transmit; write authorization blocked",
                    ),
                    "rejected after transmit: security block",
                )
            }
            is ResistanceWriteResult.StatusRejected ->
                completePending(
                    pending,
                    rejectedAfterTransmit(
                        "resistance write rejected after transmit (${decoded.status}/${decoded.statusCode})",
                    ),
                    "rejected after transmit: ${decoded.status}",
                )
            is ResistanceWriteResult.Malformed ->
                completePending(pending, uncertain(), "uncertain: malformed response")
        }
    }

    private fun completePending(pending: PendingResistanceWrite, result: BridgeHttpResult, summary: String) {
        if (pending.state.get() == WriteState.Completed) return
        pending.result.set(result)
        pending.state.set(WriteState.Completed)
        pendingResistance.compareAndSet(pending, null)
        val outcome = "level=${pending.level} $summary"
        lastResistanceOutcome.set(outcome)
        val current = snapshot.get()
        snapshot.set(current.copy(lastResistanceOutcome = outcome))
        if (pending.abandoned.get()) {
            Log.w(HostConstants.LOG_TAG, "late resistance outcome after caller timeout: level=${pending.level} $summary")
        }
        pending.done.countDown()
    }

    private fun failPendingResistance(message: String) {
        val pending = pendingResistance.get() ?: return
        if (pending.state.compareAndSet(WriteState.Queued, WriteState.Cancelled)) {
            pendingResistance.compareAndSet(pending, null)
            pending.result.set(unavailable("$message; resistance write not transmitted"))
            pending.done.countDown()
            return
        }
        if (pending.state.get() == WriteState.Transmitting) {
            completePending(pending, uncertain(), "uncertain: $message during transmit")
        }
    }

    private fun awaitDone(pending: PendingResistanceWrite, timeoutMs: Long): Boolean =
        try {
            pending.done.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }

    private fun unavailable(message: String): BridgeHttpResult =
        BridgeHttpResult(503, "Service Unavailable", BridgeHttpJson.error(message))

    private fun rejectedAfterTransmit(message: String): BridgeHttpResult =
        BridgeHttpResult(502, "Bad Gateway", BridgeHttpJson.error(message))

    private fun uncertain(): BridgeHttpResult =
        BridgeHttpResult(504, "Gateway Timeout", BridgeHttpJson.error("resistance command outcome uncertain"))

    private class PendingResistanceWrite(
        val level: Int,
        val state: AtomicReference<WriteState> = AtomicReference(WriteState.Queued),
        val result: AtomicReference<BridgeHttpResult?> = AtomicReference(),
        val done: CountDownLatch = CountDownLatch(1),
        val abandoned: AtomicBoolean = AtomicBoolean(false),
        val manualHold: ManualHoldWrite? = null,
    )

    private sealed class ExchangeOutcome {
        object NotSent : ExchangeOutcome()
        class Failed(val classification: TransportFailureClass) : ExchangeOutcome()
        class Response(val bytes: ByteArray?) : ExchangeOutcome()
    }

    private fun exchange(transport: ProbeTransport, request: EquipmentRequest): ByteArray? =
        when (val outcome = exchangeOutcome(transport, request)) {
            is ExchangeOutcome.Response -> outcome.bytes
            else -> null
        }

    private fun waitForRequestSpacing() {
        val spacing = minRequestSpacingMs
        if (spacing > 0L && lastExchangeAtMs != 0L) {
            val wait = spacing - (System.currentTimeMillis() - lastExchangeAtMs)
            if (wait > 0L) sleeper(wait)
        }
    }

    private fun exchangeOutcome(transport: ProbeTransport, request: EquipmentRequest,
        mayTransmit: () -> Boolean = { true }): ExchangeOutcome {
        waitForRequestSpacing()
        if (!running.get() || !mayTransmit()) return ExchangeOutcome.NotSent
        val result = transport.exchange(request.encode())
        lastExchangeAtMs = System.currentTimeMillis()
        return when (result) {
            is TransportResult.Ok -> ExchangeOutcome.Response(result.response)
            is TransportResult.Failed -> ExchangeOutcome.Failed(result.classification)
        }
    }

    companion object {
        private fun isoNow(): String {
            val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
            format.timeZone = TimeZone.getTimeZone("UTC")
            return format.format(Date())
        }
    }
}

internal fun TransportFailureClass.definitelyNotTransmitted(): Boolean =
    this == TransportFailureClass.POLICY_REJECTED || this == TransportFailureClass.DETACHED_BEFORE_OUT
