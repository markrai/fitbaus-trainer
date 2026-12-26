// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.bikebridge.protocol.BikeField

internal class EquipmentStateReadPlan {
    private val sequence = listOf(
        BikeField.WORKOUT_MODE, BikeField.IDLE_MODE_LOCKOUT,
        BikeField.WORKOUT_MODE, BikeField.IDLE_TIMEOUT,
        BikeField.WORKOUT_MODE, BikeField.PAUSE_TIMEOUT,
        BikeField.WORKOUT_MODE, BikeField.START_REQUESTED,
        BikeField.WORKOUT_MODE, BikeField.REQUIRE_START_REQUESTED,
    )
    private val excluded = mutableSetOf<BikeField>()
    private var index = 0

    fun next(cycle: Int): BikeField? {
        if (cycle % 2 != 0) return null
        repeat(sequence.size) {
            val field = sequence[index]
            index = (index + 1) % sequence.size
            if (field !in excluded) return field
        }
        return null
    }

    fun exclude(field: BikeField) {
        excluded.add(field)
    }
}
