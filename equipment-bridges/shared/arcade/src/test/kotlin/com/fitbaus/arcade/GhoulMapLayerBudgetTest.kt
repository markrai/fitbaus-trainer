// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.arcade

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GhoulMapLayerBudgetTest {
    @Test
    fun admitsOrdinaryLayersAndExactBudget() {
        assertTrue(GhoulMapLayerBudget.permits(800, 600))
        assertTrue(GhoulMapLayerBudget.permits(2048, 1024))
    }

    @Test
    fun rejectsOversizedEdgesAndPixelAllocation() {
        assertFalse(GhoulMapLayerBudget.permits(2049, 1))
        assertFalse(GhoulMapLayerBudget.permits(1, 2049))
        assertFalse(GhoulMapLayerBudget.permits(2048, 1025))
        assertFalse(GhoulMapLayerBudget.permits(2048, 2048))
    }

    @Test
    fun rejectsInvalidDimensionsWithoutOverflow() {
        assertFalse(GhoulMapLayerBudget.permits(0, 100))
        assertFalse(GhoulMapLayerBudget.permits(-1, 100))
        assertFalse(GhoulMapLayerBudget.permits(Int.MAX_VALUE, Int.MAX_VALUE))
    }
}
