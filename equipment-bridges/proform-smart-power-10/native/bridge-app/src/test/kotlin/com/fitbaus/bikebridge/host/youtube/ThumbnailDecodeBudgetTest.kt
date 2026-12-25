// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host.youtube

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ThumbnailDecodeBudgetTest {
    @Test
    fun preservesNormalWidthBasedSampling() {
        assertEquals(1, ThumbnailDecodeBudget.sample(320, 180, 180))
        assertEquals(2, ThumbnailDecodeBudget.sample(640, 360, 180))
        assertEquals(4, ThumbnailDecodeBudget.sample(1280, 720, 180))
    }

    @Test
    fun alsoBoundsPortraitAndLargeImages() {
        assertEquals(16, ThumbnailDecodeBudget.sample(100, 16384, 180))
        assertEquals(2, ThumbnailDecodeBudget.sample(320, 1025, 180))
        assertEquals(16, ThumbnailDecodeBudget.sample(16384, 16384, Int.MAX_VALUE))
    }

    @Test
    fun rejectsInvalidOrExtremeMetadata() {
        assertNull(ThumbnailDecodeBudget.sample(0, 100, 180))
        assertNull(ThumbnailDecodeBudget.sample(100, -1, 180))
        assertNull(ThumbnailDecodeBudget.sample(100, 16385, 180))
        assertNull(ThumbnailDecodeBudget.sample(Int.MAX_VALUE, 100, 180))
        assertNull(ThumbnailDecodeBudget.sample(100, 100, 0))
    }

    @Test
    fun verifiesActualDecodedDimensionsAndAllocation() {
        assertTrue(ThumbnailDecodeBudget.acceptDecoded(1024, 1024, 4 * 1024 * 1024))
        assertFalse(ThumbnailDecodeBudget.acceptDecoded(1025, 1, 4100))
        assertFalse(ThumbnailDecodeBudget.acceptDecoded(1024, 1024, 4 * 1024 * 1024 + 1))
        assertFalse(ThumbnailDecodeBudget.acceptDecoded(100, 100, 0))
    }
}
