// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.WorkoutStatus

internal object WorkoutPausePresentation {
    fun notice(status: WorkoutStatus?, automaticPause: Boolean, canResume: Boolean): String? {
        if (status != WorkoutStatus.PAUSED) return null
        return when {
            automaticPause && canResume -> "BIKE PAUSED · Pedal to resume recording"
            canResume -> "RECORDING PAUSED · Pedaling is not being recorded. Tap Resume."
            else -> "RECORDING PAUSED · Pedaling is not being recorded. Resume when the bike session is ready."
        }
    }
}
