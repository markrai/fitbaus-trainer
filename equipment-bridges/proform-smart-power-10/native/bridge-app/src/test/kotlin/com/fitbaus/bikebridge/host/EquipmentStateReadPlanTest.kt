// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.bikebridge.protocol.BikeField
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class EquipmentStateReadPlanTest {
    @Test
    fun alternatesModeAndConfigurationWithoutAddingReadsOnOddCycles() {
        val plan = EquipmentStateReadPlan()
        val actual = (0 until 20).map { plan.next(it) }
        assertEquals(listOf(BikeField.WORKOUT_MODE, BikeField.IDLE_MODE_LOCKOUT,
            BikeField.WORKOUT_MODE, BikeField.IDLE_TIMEOUT, BikeField.WORKOUT_MODE,
            BikeField.PAUSE_TIMEOUT, BikeField.WORKOUT_MODE, BikeField.START_REQUESTED,
            BikeField.WORKOUT_MODE, BikeField.REQUIRE_START_REQUESTED), actual.filterNotNull())
        for (i in 1 until 20 step 2) assertNull(actual[i])
        assertEquals(BikeField.WORKOUT_MODE, plan.next(20))
    }

    @Test
    fun exclusionsAreSessionScopedAndDoNotRepeatRefusedReads() {
        val plan = EquipmentStateReadPlan()
        plan.exclude(BikeField.WORKOUT_MODE)
        plan.exclude(BikeField.IDLE_MODE_LOCKOUT)
        assertEquals(BikeField.IDLE_TIMEOUT, plan.next(0))
        assertEquals(BikeField.PAUSE_TIMEOUT, plan.next(2))
        for (field in listOf(BikeField.IDLE_TIMEOUT, BikeField.PAUSE_TIMEOUT,
            BikeField.START_REQUESTED, BikeField.REQUIRE_START_REQUESTED)) plan.exclude(field)
        assertNull(plan.next(4))
        assertEquals(BikeField.WORKOUT_MODE, EquipmentStateReadPlan().next(0))
    }
}
