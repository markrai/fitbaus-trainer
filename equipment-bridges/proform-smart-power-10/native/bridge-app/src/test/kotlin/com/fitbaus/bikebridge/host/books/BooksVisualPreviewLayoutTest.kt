package com.fitbaus.bikebridge.host.books

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class BooksVisualPreviewLayoutTest {
    @Test
    fun limitsHeightToPreserveNarrationSpace() {
        assertEquals(BooksVisualSize(256, 150), BooksVisualPreviewLayout.fit(1024, 600, 800, 395, 220))
        assertEquals(BooksVisualSize(375, 220), BooksVisualPreviewLayout.fit(1024, 600, 800, 800, 220))
    }

    @Test
    fun preservesAspectRatioWithinNarrowStage() {
        assertEquals(BooksVisualSize(200, 100), BooksVisualPreviewLayout.fit(800, 400, 200, 600, 220))
        assertEquals(BooksVisualSize(32, 16), BooksVisualPreviewLayout.fit(32, 16, 800, 600, 220))
    }

    @Test
    fun rejectsUnmeasuredOrInvalidStage() {
        assertNull(BooksVisualPreviewLayout.fit(1024, 600, 0, 400, 220))
        assertNull(BooksVisualPreviewLayout.fit(1024, 600, 800, 0, 220))
        assertNull(BooksVisualPreviewLayout.fit(0, 600, 800, 400, 220))
    }
}
