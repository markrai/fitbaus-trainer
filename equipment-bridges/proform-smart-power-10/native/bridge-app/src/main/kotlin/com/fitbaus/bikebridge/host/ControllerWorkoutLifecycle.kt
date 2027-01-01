// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.bikebridge.protocol.WorkoutMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal data class ControllerWorkoutEvidence(
    val mode: WorkoutMode?,
    val rpm: Long?,
    val watts: Long?,
    val requestedZero: Boolean?,
    val lockout: Boolean?,
    val pauseTimeout: Long?,
) {
    val stationary: Boolean get() = rpm == 0L && watts == 0L
}

internal enum class ControllerWorkoutIntent { Start, End }

internal data class ControllerWorkoutOutcome(
    val confirmed: Boolean,
    val mode: WorkoutMode?,
    val owned: Boolean,
    val detail: String,
)

internal data class ControllerWorkoutView(
    val mode: WorkoutMode?,
    val owned: Boolean,
    val busy: Boolean,
    val detail: String,
    val ownershipGeneration: Long = 0L,
) {
    val canStart: Boolean get() = !busy && mode == WorkoutMode.IDLE
    val canEnd: Boolean get() = !busy && mode in setOf(WorkoutMode.RUNNING, WorkoutMode.PAUSE, WorkoutMode.RESULTS)
    val canResumeRecording: Boolean get() = !busy && owned && mode in setOf(WorkoutMode.RUNNING, WorkoutMode.PAUSE)
    val canResumeWorkout: Boolean get() = canResumeRecording || canStart
}

internal object ControllerWorkoutTransition {
    fun execute(
        intent: ControllerWorkoutIntent,
        owned: Boolean,
        read: () -> ControllerWorkoutEvidence?,
        write: (WorkoutMode) -> Boolean,
        settle: () -> Unit,
        valid: () -> Boolean,
    ): ControllerWorkoutOutcome {
        fun unknown(detail: String) = ControllerWorkoutOutcome(false, null, false, detail)
        fun known(evidence: ControllerWorkoutEvidence, detail: String) =
            ControllerWorkoutOutcome(false, evidence.mode,
                owned && evidence.mode in setOf(WorkoutMode.RUNNING, WorkoutMode.PAUSE, WorkoutMode.RESULTS), detail)

        if (!valid()) return unknown("Controller request cancelled")
        val before = read() ?: return unknown("Controller preflight unavailable")
        if (!valid()) return unknown("Controller request cancelled")
        if (intent == ControllerWorkoutIntent.Start) {
            if (before.rpm == null || before.watts == null || before.rpm < 0L || before.watts < 0L)
                return known(before, "Start requires fresh valid motion readings")
            if (owned || before.mode != WorkoutMode.IDLE || before.requestedZero != true ||
                before.lockout != false || before.pauseTimeout != 120L
            ) return known(before, "Start requires Idle, requested level 0, lockout off and baseline pause timeout")
            if (!valid() || !write(WorkoutMode.RUNNING)) return unknown("Running write not confirmed")
            if (!valid()) return unknown("Running outcome unresolved")
            val after = read()
            if (after?.mode != WorkoutMode.RUNNING || !valid()) return unknown("Running readback not confirmed")
            return ControllerWorkoutOutcome(true, WorkoutMode.RUNNING, true, "Bike session Running")
        }
        if (!before.stationary) return known(before, "Stop pedaling to end the bike session")
        if (before.mode == WorkoutMode.IDLE) {
            val detail = if (before.requestedZero == true) "Bike session already Idle; requested level 0"
                else "Bike session already Idle; requested level 0 not confirmed"
            return ControllerWorkoutOutcome(true, WorkoutMode.IDLE, false, detail)
        }
        if (before.mode !in setOf(WorkoutMode.RUNNING, WorkoutMode.PAUSE, WorkoutMode.RESULTS)) {
            return known(before, "Bike mode not eligible for normal termination")
        }
        if (before.mode != WorkoutMode.RESULTS) {
            if (!valid() || !write(WorkoutMode.RESULTS)) return unknown("Results write not confirmed")
            if (!valid()) return unknown("Results outcome unresolved")
            val results = read()
            if (results?.mode != WorkoutMode.RESULTS || !valid()) return unknown("Results readback not confirmed")
        }
        settle()
        if (!valid()) return unknown("End request cancelled before Idle")
        val results = read() ?: return unknown("Results preflight unavailable")
        if (!valid()) return unknown("End request cancelled before Idle")
        if (results.mode != WorkoutMode.RESULTS || !results.stationary) {
            return known(results, "Results no longer stationary; confirm bike state before ending")
        }
        if (!write(WorkoutMode.IDLE)) return unknown("Idle write not confirmed")
        if (!valid()) return unknown("Idle outcome unresolved")
        val idle = read()
        if (idle?.mode != WorkoutMode.IDLE || !valid()) return unknown("Idle readback not confirmed")
        val detail = if (idle.requestedZero == true) "Bike session ended; requested level 0"
            else "Bike session ended; requested level 0 not confirmed"
        return ControllerWorkoutOutcome(true, WorkoutMode.IDLE, false, detail)
    }
}

internal class ControllerWorkoutLifecycle(
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val waitMs: Long = 10_000L,
) {
    private class Ticket(val intent: ControllerWorkoutIntent) {
        val done = CountDownLatch(1)
        @Volatile var confirmed = false
    }

    private var connected = false
    private var mode: WorkoutMode? = null
    private var observedAt: Long? = null
    private var owned = false
    private var ownershipGeneration = 0L
    private var pending: Ticket? = null
    private var deferredEnd = false
    private var detail = "Bike session not verified"

    @Synchronized
    fun view(): ControllerWorkoutView {
        val fresh = observedAt?.let { nowMs() - it in 0L..2500L } == true
        return ControllerWorkoutView(
            if (connected && fresh) mode else null,
            owned && connected && fresh,
            pending != null || deferredEnd,
            if (connected && !fresh && pending == null) "Bike mode not current; wait for readback" else detail,
            ownershipGeneration,
        )
    }

    @Synchronized
    fun connect() {
        if (connected) return
        connected = true
        detail = "Waiting for independent bike mode readback"
    }

    @Synchronized
    fun disconnect() {
        connected = false
        mode = null
        observedAt = null
        owned = false
        deferredEnd = false
        pending?.done?.countDown()
        pending = null
        detail = "Bike connection lost; prior session not resumed"
    }

    @Synchronized
    fun observe(readback: WorkoutMode?) {
        if (!connected) return
        if (readback == null) {
            mode = null
            observedAt = null
            owned = false
            deferredEnd = false
            pending?.done?.countDown()
            pending = null
            detail = "Bike mode unknown; no commands authorized"
            return
        }
        val changed = mode != readback
        mode = readback
        observedAt = nowMs()
        when (readback) {
            WorkoutMode.IDLE -> {
                owned = false
                deferredEnd = false
                if (changed) detail = "Bike session Idle"
            }
            WorkoutMode.RUNNING, WorkoutMode.PAUSE, WorkoutMode.RESULTS -> {
                if (owned && readback == WorkoutMode.RESULTS && changed) deferredEnd = true
                if (changed) {
                    detail = if (!owned) "Bike session left open; stop pedaling and end it explicitly"
                    else if (readback == WorkoutMode.PAUSE) "Bike paused by controller"
                    else if (readback == WorkoutMode.RESULTS) "Bike finished; waiting for stationary termination"
                    else "Bike session Running"
                }
            }
            else -> {
                owned = false
                deferredEnd = false
                detail = "Unsupported bike mode: $readback; no commands authorized"
            }
        }
    }

    fun start(): Boolean = request(ControllerWorkoutIntent.Start)

    fun end(): Boolean = request(ControllerWorkoutIntent.End)

    private fun request(intent: ControllerWorkoutIntent): Boolean {
        val ticket = synchronized(this) {
            val current = view()
            if (!connected || pending != null || current.mode == null ||
                (intent == ControllerWorkoutIntent.Start && !current.canStart) ||
                (intent == ControllerWorkoutIntent.End &&
                    current.mode !in setOf(WorkoutMode.IDLE, WorkoutMode.RUNNING, WorkoutMode.PAUSE, WorkoutMode.RESULTS))
            ) return false
            deferredEnd = false
            Ticket(intent).also {
                pending = it
                detail = if (intent == ControllerWorkoutIntent.Start) "Confirming bike session start" else "Confirming bike session end"
            }
        }
        val completed = try {
            ticket.done.await(waitMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!completed) synchronized(this) {
            if (pending === ticket) {
                pending = null
                mode = null
                observedAt = null
                owned = false
                detail = "Controller request timed out; wait for independent readback"
                ticket.done.countDown()
            }
        }
        return ticket.confirmed
    }

    @Synchronized
    fun endWhenStationary() {
        if (connected && owned && pending == null &&
            mode in setOf(WorkoutMode.RUNNING, WorkoutMode.PAUSE, WorkoutMode.RESULTS)
        ) {
            deferredEnd = true
            detail = "Stop pedaling to end the bike session"
        }
    }

    fun process(
        stationary: Boolean,
        read: () -> ControllerWorkoutEvidence?,
        write: (WorkoutMode, () -> Boolean) -> Boolean,
        settle: () -> Unit,
    ) {
        val (ticket, wasOwned) = synchronized(this) {
            if (!connected) return
            val next = pending ?: if (deferredEnd && stationary && owned) {
                deferredEnd = false
                Ticket(ControllerWorkoutIntent.End).also { pending = it }
            } else return
            next to owned
        }
        fun valid(): Boolean = synchronized(this) { connected && pending === ticket }
        val result = try {
            ControllerWorkoutTransition.execute(ticket.intent, wasOwned, read,
                { target -> write(target, ::valid) }, settle, ::valid)
        } catch (failure: Exception) {
            complete(ticket, ControllerWorkoutOutcome(false, null, false, "Controller exchange failed; state unknown"))
            throw failure
        }
        complete(ticket, result)
    }

    @Synchronized
    private fun complete(ticket: Ticket, result: ControllerWorkoutOutcome) {
        if (pending !== ticket) return
        mode = result.mode
        observedAt = result.mode?.let { nowMs() }
        if (result.owned && !owned) ownershipGeneration++
        owned = result.owned
        deferredEnd = false
        detail = result.detail
        pending = null
        ticket.confirmed = result.confirmed
        ticket.done.countDown()
    }
}
