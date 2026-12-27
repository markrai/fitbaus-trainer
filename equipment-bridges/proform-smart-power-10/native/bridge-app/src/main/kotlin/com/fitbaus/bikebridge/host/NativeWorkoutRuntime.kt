// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.content.Context
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import com.fitbaus.workout.NativeHeartRateObservation
import com.fitbaus.workout.NativeWorkoutCatalog
import com.fitbaus.workout.NativeWorkoutPlan
import com.fitbaus.workout.FrozenWorkoutPlan
import com.fitbaus.workout.WorkoutClock
import com.fitbaus.workout.WorkoutHistoryEntry
import com.fitbaus.workout.WorkoutMetric
import com.fitbaus.workout.WorkoutMetricReading
import com.fitbaus.workout.WorkoutCoordinator
import com.fitbaus.workout.WorkoutResult
import com.fitbaus.workout.WorkoutStatus
import com.fitbaus.workout.WorkoutView
import com.fitbaus.workout.WorkoutPhaseCue
import com.fitbaus.workout.WorkoutPhaseCueTracker
import com.fitbaus.workout.NativeWorkoutAdvisory
import com.fitbaus.workout.AdvisoryBikeEvidence
import com.fitbaus.workout.WorkoutAdvisory
import com.fitbaus.workout.ManualResistanceHold
import com.fitbaus.workout.ManualHoldView
import com.fitbaus.bikebridge.protocol.WorkoutMode
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

internal class NativeWorkoutRuntime(
    context: Context,
    private val readHeartRate: () -> NativeHeartRateObservation? = { null },
    private val bikeReady: () -> Boolean = { false },
    private val controllerWorkout: ControllerWorkoutLifecycle? = null,
) : AutoCloseable {
    private val epoch = UUID.randomUUID().toString()
    private val sequence = AtomicLong()
    private data class BikeReadings(
        val rpm: WorkoutMetricReading?,
        val watts: WorkoutMetricReading?,
        val resistance: WorkoutMetricReading?,
        val continuity: Long = 0L,
    )
    private val bike = AtomicReference(BikeReadings(null, null, null))
    private val database = NativeWorkoutDatabase(context)
    private val capacityAvailable = { StatFs(context.filesDir.absolutePath).availableBytes >= ConsoleStorageMonitor.LOW_BYTES }
    private val coordinator = WorkoutCoordinator(database,
        newId = { UUID.randomUUID().toString() },
        clock = { WorkoutClock(SystemClock.elapsedRealtime(), System.currentTimeMillis()) },
        hasCapacity = capacityAvailable,
    )
    @Volatile private var closed = false
    @Volatile private var latest = WorkoutView(null, false, false)
    private var checkpoint: ScheduledFuture<*>? = null
    private var sampling: ScheduledFuture<*>? = null
    private val cueTracker = WorkoutPhaseCueTracker()
    @Volatile private var latestCue: WorkoutPhaseCue? = null
    private val advisoryEngine = NativeWorkoutAdvisory()
    private val manualHold = ManualResistanceHold()
    private val recordingPolicy = ControllerRecordingPolicy()
    private data class AdvisoryPublication(
        val value: WorkoutAdvisory,
        val continuity: Long,
        val strapGeneration: String?,
    )
    @Volatile private var latestAdvisory: AdvisoryPublication? = null
    private var lastAdvisoryTrace: String? = null
    @Volatile private var catalog: NativeWorkoutCatalog? = null

    init {
        worker.execute {
            if (!closed) catalog = runCatching { NativeWorkoutCatalog.loadBundled() }.getOrElse {
                Log.e(TAG, "Structured workout catalog unavailable", it)
                null
            }
        }
        restore()
    }

    fun view(): WorkoutView = latest

    fun controllerWorkoutView(): ControllerWorkoutView? = controllerWorkout?.view()

    fun isControllerPaused(id: String?): Boolean = recordingPolicy.isAutomaticPause(id)

    fun phaseCue(): WorkoutPhaseCue? = if (closed) null else latestCue

    fun manualHoldView(): ManualHoldView = manualHold.view()

    private fun holdSessionAllowed(id: String): Boolean {
        val current = latest
        val session = current.session ?: return false
        return !closed && current.ready && session.id == id && session.status == WorkoutStatus.RUNNING &&
            session.plannedEndMs?.let { session.activeAt(SystemClock.elapsedRealtime()) >= it } != true
    }

    private fun holdAllowed(id: String): Boolean = holdSessionAllowed(id) && bikeReady()

    fun manualHoldPolling(): Boolean = !closed && manualHold.view().armed

    fun equipmentStateObservationActive(): Boolean = latest.session?.id?.let { holdSessionAllowed(it) } == true

    private fun traceHold(before: ManualHoldView, event: String) {
        val after = manualHold.view()
        if (before != after) {
            Log.i(TAG, "Manual hold $event: status=${after.status} target=${after.target} " +
                "candidate=${after.candidate} reason=${after.reason ?: "-"}")
        }
    }

    fun armManualHold(id: String): Boolean {
        if (controllerWorkout != null || !holdSessionAllowed(id)) {
            Log.i(TAG, "Manual hold arm rejected: workout not running or lifecycle qualification active")
            return false
        }
        val before = manualHold.view()
        manualHold.arm(id)
        if (!holdSessionAllowed(id)) {
            releaseManualHold()
            return false
        }
        traceHold(before, "armed")
        return true
    }

    fun releaseManualHold() {
        val before = manualHold.view()
        manualHold.release()
        traceHold(before, "released")
    }

    private fun suspendManualHold(reason: String) {
        val before = manualHold.view()
        manualHold.suspend(reason)
        traceHold(before, "suspended")
    }

    fun externalResistanceRequested() = suspendManualHold("External resistance request; re-arm manually")

    fun manualHoldPoll(rpm: Int?, resistance: Int?, resistancePolled: Boolean): ManualHoldWrite? {
        val id = latest.session?.id ?: return null
        val now = SystemClock.elapsedRealtime()
        if (!holdSessionAllowed(id)) {
            suspendManualHold("Workout no longer running; re-arm manually")
            return null
        }
        val before = manualHold.view()
        val decision = manualHold.observe(id, holdAllowed(id), rpm, resistancePolled, resistance, now)
        if (before.armed) {
            traceHold(before, "poll rpm=$rpm resistance=$resistance polled=$resistancePolled")
            if (resistancePolled) {
                val after = manualHold.view()
                Log.i(TAG, "Manual hold field2: elapsedMs=$now rpm=$rpm observed=$resistance " +
                    "status=${after.status} target=${after.target} candidate=${after.candidate} " +
                    "decision=${decision?.trigger ?: "-"}")
            }
        }
        if (decision == null) return null
        Log.i(TAG, "Manual hold decision: ${decision.trigger} level=${decision.level}")
        return ManualHoldWrite(decision.level, decision.trigger.name, {
            holdAllowed(id) && manualHold.authorized(decision) && SystemClock.elapsedRealtime() - now in 0L..1000L
        }, { accepted ->
            val previous = manualHold.view()
            manualHold.complete(decision, accepted, SystemClock.elapsedRealtime())
            traceHold(previous, "write accepted=$accepted")
        })
    }

    fun advisory(): WorkoutAdvisory? {
        if (closed || !bikeReady()) return null
        val published = latestAdvisory ?: return null
        val observations = bike.get()
        val hr = readHeartRate() ?: return null
        val now = SystemClock.elapsedRealtime()
        val resistance = observations.resistance ?: return null
        val cadence = observations.rpm ?: return null
        if (published.continuity != observations.continuity ||
            published.strapGeneration != hr.sourceSampleId.substringBeforeLast('-') ||
            now - hr.receivedElapsedMs !in 0L..2500L ||
            now - resistance.receivedElapsedMs !in 0L..2500L ||
            now - cadence.receivedElapsedMs !in 0L..2500L ||
            resistance.value != published.value.observedResistance || cadence.value !in 5..250) return null
        return published.value
    }

    private fun updateAdvisory() {
        val observations = bike.get()
        val hr = readHeartRate()
        val value = advisoryEngine.update(coordinator.view(),
            AdvisoryBikeEvidence(bikeReady(), observations.continuity, observations.resistance, observations.rpm),
            hr, SystemClock.elapsedRealtime())
        latestAdvisory = AdvisoryPublication(value, observations.continuity, hr?.sourceSampleId?.substringBeforeLast('-'))
        val key = value.key
        if (key == null) {
            lastAdvisoryTrace = null
            return
        }
        val trace = "phase=${key.phaseId} status=${value.status} observedR=${value.observedResistance} " +
            "referenceR=${value.referenceResistance} rpm=${value.observedCadence} referenceRpm=${value.referenceCadence}"
        val signature = "${key.sessionId}:${key.startMs}:${value.status}:${value.observedResistance}:${value.referenceResistance}"
        val evaluation = value.evaluation?.takeUnless { it.deferred }
        if (signature != lastAdvisoryTrace || evaluation != null) {
            lastAdvisoryTrace = signature
            Log.i(TAG, "Advisory only: $trace evaluation=${evaluation?.classification?.reason ?: "-"}")
        }
    }

    fun observeBike(rpm: Int?, watts: Int?, resistance: Int?, resistancePolled: Boolean) {
        if (closed || latest.session?.status != WorkoutStatus.RUNNING || !latest.ready) return
        val now = SystemClock.elapsedRealtime()
        val id = "$epoch-${sequence.incrementAndGet()}"
        val old = bike.get()
        bike.compareAndSet(old, BikeReadings(rpm?.let { WorkoutMetricReading(it, id, now) },
            watts?.let { WorkoutMetricReading(it, id, now) },
            if (resistancePolled) resistance?.let { WorkoutMetricReading(it, id, now) } else old.resistance,
            old.continuity))
    }

    fun clearBike() {
        suspendManualHold("Bike continuity lost; re-arm manually")
        while (true) {
            val old = bike.get()
            if (bike.compareAndSet(old, BikeReadings(null, null, null, old.continuity + 1))) break
        }
        latestAdvisory = null
    }

    fun history(offset: Int, onResult: (Result<List<WorkoutHistoryEntry>>) -> Unit) {
        if (closed) {
            onResult(Result.failure(IllegalStateException("Workout runtime closed")))
            return
        }
        worker.execute {
            val result = runCatching {
                check(!closed)
                database.history(offset)
            }
            try { onResult(result) } catch (_: Exception) { Log.w(TAG, "History callback failed") }
        }
    }

    fun restore(onResult: (WorkoutResult) -> Unit = {}) = submit(onResult) {
        if (!view().ready) database.clearPending()
        this.restore()
    }

    fun plans(): List<NativeWorkoutPlan> = catalog?.plans.orEmpty()

    fun start(onResult: (WorkoutResult) -> Unit = {}) = submit(onResult) { startControllerWorkout(null) }

    fun startStructured(id: String, onResult: (WorkoutResult) -> Unit) = submit(onResult) {
        val plan: FrozenWorkoutPlan = catalog?.let { available ->
            if (available.plans.none { it.id == id }) null else available.freeze(id)
        } ?: return@submit WorkoutResult.REJECTED
        startControllerWorkout(plan)
    }

    fun earlyCooldown(id: String, onResult: (WorkoutResult) -> Unit = {}) = submit(onResult) {
        if (controllerWorkout != null && (view().session?.status != WorkoutStatus.RUNNING ||
            !controllerWorkout.view().canResumeRecording || controllerWorkout.view().mode != WorkoutMode.RUNNING))
            WorkoutResult.REJECTED else this.earlyCooldown(id)
    }

    fun pause(id: String, onResult: (WorkoutResult) -> Unit = {}) = submit(onResult) {
        val current = view().session
        if (current?.id == id && current.status == WorkoutStatus.PAUSED && recordingPolicy.isAutomaticPause(id)) {
            recordingPolicy.clear()
            WorkoutResult.APPLIED
        } else {
            if (current?.id == id) recordingPolicy.clear()
            this.pause(id)
        }
    }

    fun resume(id: String, onResult: (WorkoutResult) -> Unit = {}) = submit(onResult) {
        val controller = controllerWorkout?.view()
        val current = view().session
        when {
            controller == null -> this.resume(id)
            !controller.canResumeRecording || current?.id != id -> WorkoutResult.REJECTED
            controller.mode == WorkoutMode.PAUSE && current.status == WorkoutStatus.PAUSED -> {
                recordingPolicy.arm(id)
                WorkoutResult.APPLIED
            }
            controller.mode == WorkoutMode.RUNNING -> {
                recordingPolicy.clear()
                this.resume(id)
            }
            else -> WorkoutResult.REJECTED
        }
    }

    fun finish(id: String, onResult: (WorkoutResult) -> Unit = {}) = submit(onResult) {
        val current = view().session
        if (controllerWorkout != null && (current?.id != id ||
            current.status !in setOf(WorkoutStatus.RUNNING, WorkoutStatus.PAUSED, WorkoutStatus.INTERRUPTED) ||
            !controllerWorkout.end())) WorkoutResult.REJECTED else this.finish(id)
    }

    fun retrySave(id: String, onResult: (WorkoutResult) -> Unit = {}) = submit(onResult) { this.retrySave(id) }

    fun discard(id: String, onResult: (WorkoutResult) -> Unit = {}) = submit(onResult) {
        val current = view().session
        if (controllerWorkout != null && (current?.id != id || current.terminal || !controllerWorkout.end()))
            WorkoutResult.REJECTED else this.discard(id)
    }

    fun endBikeSession(onResult: (WorkoutResult) -> Unit = {}) = submit(onResult) {
        if (controllerWorkout?.end() == true) WorkoutResult.APPLIED else WorkoutResult.REJECTED
    }

    private fun WorkoutCoordinator.startControllerWorkout(plan: FrozenWorkoutPlan?): WorkoutResult {
        val controller = controllerWorkout ?: return start(plan)
        val current = view()
        if (!current.ready) return WorkoutResult.STORAGE_FAILED
        if (current.session?.terminal == false || closed || !runCatching { capacityAvailable() }.getOrDefault(false))
            return WorkoutResult.REJECTED
        if (!controller.start()) return WorkoutResult.REJECTED
        if (closed) {
            controller.endWhenStationary()
            return WorkoutResult.REJECTED
        }
        recordingPolicy.clear()
        val result = start(plan)
        if (result != WorkoutResult.APPLIED) controller.endWhenStationary()
        return result
    }

    private fun submit(onResult: (WorkoutResult) -> Unit = {}, action: WorkoutCoordinator.() -> WorkoutResult) {
        releaseManualHold()
        if (closed) {
            onResult(WorkoutResult.STORAGE_FAILED)
            return
        }
        worker.execute {
            if (closed) {
                onResult(WorkoutResult.STORAGE_FAILED)
                return@execute
            }
            releaseManualHold()
            reconcileControllerRecording()
            collect()
            val result = coordinator.action()
            reconcileControllerRecording()
            publish()
            try { onResult(result) } catch (_: Exception) {
                Log.w(TAG, "Workout callback failed")
            }
        }
    }

    private fun reconcileControllerRecording(): Boolean {
        val controller = controllerWorkout?.view() ?: return false
        val current = coordinator.view()
        val session = current.session
        if (!current.ready || session == null) {
            recordingPolicy.clear()
            return false
        }
        val adjustment = recordingPolicy.reconcile(session.id, session.status, controller)
        val result = when (adjustment) {
            RecordingAdjustment.None -> return false
            RecordingAdjustment.Pause -> coordinator.pause(session.id)
            RecordingAdjustment.Resume -> coordinator.resume(session.id)
        }
        if (result != WorkoutResult.APPLIED || coordinator.view().session?.status !in
            setOf(WorkoutStatus.RUNNING, WorkoutStatus.PAUSED)) recordingPolicy.clear()
        Log.i(TAG, "Controller recording adjustment=$adjustment result=$result mode=${controller.mode}")
        return true
    }

    private fun collect() {
        val view = coordinator.view()
        val session = view.session ?: return
        if (!view.ready || session.status != WorkoutStatus.RUNNING) return
        val controller = controllerWorkout?.view()
        if (controller != null && (!controller.canResumeRecording || controller.mode != WorkoutMode.RUNNING)) return
        val now = SystemClock.elapsedRealtime()
        val observations = bike.get()
        observations.rpm?.let { database.observe(session, WorkoutMetric.RPM, it, now) }
        observations.watts?.let { database.observe(session, WorkoutMetric.WATTS, it, now) }
        observations.resistance?.let { database.observe(session, WorkoutMetric.RESISTANCE, it, now) }
        readHeartRate()?.let {
            database.observe(session, WorkoutMetric.HR,
                WorkoutMetricReading(it.bpm, it.sourceSampleId, it.receivedElapsedMs), now)
        }
    }

    private fun publish() {
        val previous = latest
        latest = coordinator.view()
        latestCue = cueTracker.update(latest, SystemClock.elapsedRealtime())
        updateAdvisory()
        if (latest.storageError && !previous.storageError) Log.e(TAG, "Workout persistence unavailable; restore required")
        val session = latest.session
        if (controllerWorkout != null && (latest.storageError || (previous.session?.terminal == false &&
            (session == null || session.terminal || session.status in setOf(WorkoutStatus.FINALIZING, WorkoutStatus.SAVE_FAILED))))) {
            controllerWorkout.endWhenStationary()
        }
        val recording = !closed && latest.ready && session?.status == WorkoutStatus.RUNNING
        if (!recording) {
            releaseManualHold()
            clearBike()
        }
        val monitor = recording || (!closed && latest.ready && controllerWorkout != null &&
            session?.status == WorkoutStatus.PAUSED)
        if (!monitor) {
            sampling?.cancel(false)
            sampling = null
            recordingPolicy.clear()
        } else if (sampling == null) {
            sampling = worker.scheduleWithFixedDelay({
                if (!closed) {
                    if (reconcileControllerRecording()) {
                        publish()
                        return@scheduleWithFixedDelay
                    }
                    collect()
                    val current = coordinator.view().session
                    if (current?.plannedEndMs != null && current.status == WorkoutStatus.RUNNING) {
                        val result = coordinator.completeIfDue(current.id)
                        if (result != WorkoutResult.NO_OP) publish()
                        else {
                            latestCue = cueTracker.update(coordinator.view(), SystemClock.elapsedRealtime())
                            updateAdvisory()
                        }
                    }
                }
            }, 0L, 500L, TimeUnit.MILLISECONDS)
        }
        val needsCheckpoint = !closed && latest.ready && session != null &&
            session.status in setOf(WorkoutStatus.RUNNING, WorkoutStatus.PAUSED)
        if (!needsCheckpoint || previous.session?.id != session?.id) {
            checkpoint?.cancel(false)
            checkpoint = null
        }
        if (needsCheckpoint && checkpoint == null) {
            val id = requireNotNull(session).id
            checkpoint = worker.schedule({
                checkpoint = null
                if (!closed) {
                    reconcileControllerRecording()
                    collect()
                    coordinator.checkpoint(id)
                    publish()
                }
            }, CHECKPOINT_MS, TimeUnit.MILLISECONDS)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        releaseManualHold()
        worker.execute {
            sampling?.cancel(false)
            sampling = null
            checkpoint?.cancel(false)
            checkpoint = null
            val session = coordinator.view().session
            if (session != null && !coordinator.view().storageError &&
                session.status in setOf(WorkoutStatus.RUNNING, WorkoutStatus.PAUSED)) {
                collect()
                coordinator.checkpoint(session.id)
            }
            database.close()
        }
    }

    companion object {
        private const val TAG = "FitBausWorkouts"
        private const val CHECKPOINT_MS = 5_000L
        private val worker = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "fitbaus-workouts").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
    }
}
