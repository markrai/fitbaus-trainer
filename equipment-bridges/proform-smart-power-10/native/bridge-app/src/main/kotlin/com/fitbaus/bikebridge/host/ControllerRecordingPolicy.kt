// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.bikebridge.protocol.WorkoutMode
import com.fitbaus.workout.WorkoutStatus
import com.fitbaus.workout.WorkoutCoordinator
import com.fitbaus.workout.WorkoutResult

internal enum class RecordingAdjustment { None, Pause, Resume }

internal class ControllerRecordingPolicy {
    @Volatile private var automaticPauseId: String? = null

    fun isAutomaticPause(id: String?): Boolean = id != null && automaticPauseId == id

    fun clear() {
        automaticPauseId = null
    }

    fun arm(id: String) {
        automaticPauseId = id
    }

    fun resume(
        coordinator: WorkoutCoordinator,
        id: String,
        controller: ControllerWorkoutView,
        startController: () -> Boolean,
        endControllerWhenStationary: () -> Unit,
        closed: () -> Boolean,
    ): WorkoutResult {
        val view = coordinator.view()
        if (!view.ready) return WorkoutResult.STORAGE_FAILED
        val current = view.session
        if (closed() || current?.id != id ||
            current.status !in setOf(WorkoutStatus.PAUSED, WorkoutStatus.INTERRUPTED) ||
            !controller.canResumeWorkout) return WorkoutResult.REJECTED

        if (controller.canStart) {
            if (!startController()) return WorkoutResult.REJECTED
            clear()
            val result = if (closed()) WorkoutResult.REJECTED else coordinator.resume(id)
            if (result != WorkoutResult.APPLIED) endControllerWhenStationary()
            return result
        }
        if (controller.mode == WorkoutMode.PAUSE && current.status == WorkoutStatus.PAUSED) {
            arm(id)
            return WorkoutResult.APPLIED
        }
        if (controller.mode == WorkoutMode.RUNNING) {
            clear()
            return coordinator.resume(id)
        }
        return WorkoutResult.REJECTED
    }

    fun reconcile(id: String?, status: WorkoutStatus?, controller: ControllerWorkoutView): RecordingAdjustment {
        if (id == null || status !in setOf(WorkoutStatus.RUNNING, WorkoutStatus.PAUSED)) {
            clear()
            return RecordingAdjustment.None
        }
        if (!controller.canResumeRecording) {
            clear()
            return if (status == WorkoutStatus.RUNNING) RecordingAdjustment.Pause else RecordingAdjustment.None
        }
        if (automaticPauseId != id) clear()
        return when {
            status == WorkoutStatus.RUNNING && controller.mode == WorkoutMode.PAUSE -> {
                arm(id)
                RecordingAdjustment.Pause
            }
            status == WorkoutStatus.PAUSED && isAutomaticPause(id) && controller.mode == WorkoutMode.RUNNING -> {
                clear()
                RecordingAdjustment.Resume
            }
            else -> RecordingAdjustment.None
        }
    }
}
