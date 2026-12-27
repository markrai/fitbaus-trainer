// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.bikebridge.protocol.WorkoutMode
import com.fitbaus.workout.WorkoutStatus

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
