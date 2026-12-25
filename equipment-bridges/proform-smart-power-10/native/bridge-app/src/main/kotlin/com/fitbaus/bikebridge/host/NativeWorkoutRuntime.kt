// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.content.Context
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import com.fitbaus.workout.WorkoutClock
import com.fitbaus.workout.WorkoutCoordinator
import com.fitbaus.workout.WorkoutResult
import com.fitbaus.workout.WorkoutStatus
import com.fitbaus.workout.WorkoutView
import java.util.UUID
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

internal class NativeWorkoutRuntime(context: Context) : AutoCloseable {
    private val database = NativeWorkoutDatabase(context)
    private val coordinator = WorkoutCoordinator(database,
        newId = { UUID.randomUUID().toString() },
        clock = { WorkoutClock(SystemClock.elapsedRealtime(), System.currentTimeMillis()) },
        hasCapacity = { StatFs(context.filesDir.absolutePath).availableBytes >= ConsoleStorageMonitor.LOW_BYTES },
    )
    @Volatile private var closed = false
    @Volatile private var latest = WorkoutView(null, false, false)
    private var checkpoint: ScheduledFuture<*>? = null

    init {
        restore()
    }

    fun view(): WorkoutView = latest

    fun restore(onResult: (WorkoutResult) -> Unit = {}) = submit(onResult) { this.restore() }

    fun start(onResult: (WorkoutResult) -> Unit = {}) = submit(onResult) { this.start() }

    fun pause(id: String, onResult: (WorkoutResult) -> Unit = {}) = submit(onResult) { this.pause(id) }

    fun resume(id: String, onResult: (WorkoutResult) -> Unit = {}) = submit(onResult) { this.resume(id) }

    fun finish(id: String, onResult: (WorkoutResult) -> Unit = {}) = submit(onResult) { this.finish(id) }

    fun retrySave(id: String, onResult: (WorkoutResult) -> Unit = {}) = submit(onResult) { this.retrySave(id) }

    fun discard(id: String, onResult: (WorkoutResult) -> Unit = {}) = submit(onResult) { this.discard(id) }

    private fun submit(onResult: (WorkoutResult) -> Unit = {}, action: WorkoutCoordinator.() -> WorkoutResult) {
        if (closed) return
        worker.execute {
            if (closed) return@execute
            val result = coordinator.action()
            publish()
            if (!closed) {
                try { onResult(result) } catch (_: Exception) {
                    Log.w(TAG, "Workout callback failed")
                }
            }
        }
    }

    private fun publish() {
        val previous = latest
        latest = coordinator.view()
        if (latest.storageError && !previous.storageError) Log.e(TAG, "Workout persistence unavailable; restore required")
        val session = latest.session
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
                    coordinator.checkpoint(id)
                    publish()
                }
            }, CHECKPOINT_MS, TimeUnit.MILLISECONDS)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        worker.execute {
            checkpoint?.cancel(false)
            checkpoint = null
            val session = coordinator.view().session
            if (session != null && !coordinator.view().storageError &&
                session.status in setOf(WorkoutStatus.RUNNING, WorkoutStatus.PAUSED)) {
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
