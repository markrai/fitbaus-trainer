package com.fitbaus.bikebridge.host.books

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class BooksVisualCarouselTest {
    private fun image(index: Int) = BooksVisualOccurrence(index, "a".repeat(64),
        index * 1000L, index * 1000L + 500, "within_exact_cue")

    @Test
    fun retainsThreeMostRecentAndFadesWhenTimingEnds() {
        val carousel = BooksVisualCarousel()
        repeat(5) { carousel.update(image(it)) }
        assertEquals(listOf(2, 3, 4), carousel.visible().map { it.index })
        assertEquals(image(4), carousel.selected())
        carousel.update(null)
        assertNull(carousel.selected())
        assertEquals(listOf(2, 3, 4), carousel.visible().map { it.index })
        carousel.select(image(3))
        assertEquals(image(3), carousel.selected())
        carousel.update(null)
        assertEquals(image(3), carousel.selected())
        carousel.update(image(5))
        assertEquals(listOf(3, 4, 5), carousel.visible().map { it.index })
        assertEquals(image(5), carousel.selected())
    }

    @Test
    fun swipesMoveOneOccurrenceAndDoNotFollowNewImagesUntilReturningLive() {
        val carousel = BooksVisualCarousel()
        repeat(5) { carousel.update(image(it)) }
        carousel.older()
        assertEquals(listOf(1, 2, 3), carousel.visible().map { it.index })
        assertEquals(image(3), carousel.selected())
        carousel.older()
        carousel.older()
        assertEquals(listOf(0, 1, 2), carousel.visible().map { it.index })
        carousel.update(image(5))
        assertFalse(carousel.following)
        assertEquals(listOf(0, 1, 2), carousel.visible().map { it.index })
        carousel.newer()
        carousel.newer()
        carousel.newer()
        assertTrue(carousel.following)
        assertEquals(listOf(3, 4, 5), carousel.visible().map { it.index })
        assertEquals(image(5), carousel.selected())
    }

    @Test
    fun focusShowsOneFullySelectedImageAndCanBrowseAllHistory() {
        val carousel = BooksVisualCarousel()
        repeat(5) { carousel.update(image(it)) }
        carousel.configure(BooksVisualPreferences(mode = BooksVisualMode.FOCUS))
        assertEquals(listOf(image(4)), carousel.visible())
        carousel.update(null)
        assertEquals(image(4), carousel.selected())
        repeat(4) { carousel.older() }
        assertEquals(listOf(image(0)), carousel.visible())
        assertEquals(image(0), carousel.selected())
        carousel.update(image(5))
        assertEquals(listOf(image(0)), carousel.visible())
        repeat(5) { carousel.newer() }
        assertTrue(carousel.following)
        assertEquals(listOf(image(5)), carousel.visible())
        assertEquals(image(5), carousel.selected())
    }

    @Test
    fun retentionOffHidesBetweenIntervalsWithoutDiscardingHistory() {
        for (mode in BooksVisualMode.values()) {
            val carousel = BooksVisualCarousel()
            carousel.configure(BooksVisualPreferences(mode = mode, retain = false))
            repeat(5) { carousel.update(image(it)) }
            assertEquals(image(4), carousel.selected())
            carousel.older()
            carousel.update(null)
            assertFalse(carousel.visible().isEmpty())
            carousel.newer()
            assertTrue(carousel.visible().isEmpty())
            assertNull(carousel.selected())
            assertEquals(5, carousel.size)
            carousel.update(image(5))
            assertEquals(image(5), carousel.selected())
            assertEquals(mode.visibleCount, carousel.visible().size)
        }
    }

    @Test
    fun presetsPreserveDefaultsAndHaveBoundedHeight() {
        assertEquals(BooksVisualPreferences(BooksVisualMode.CAROUSEL, BooksVisualPreset.MEDIUM, true), BooksVisualPreferences())
        assertEquals(BooksVisualMode.CAROUSEL, BooksVisualMode.fromKey("unknown"))
        assertEquals(BooksVisualMode.FOCUS, BooksVisualMode.fromKey("focus"))
        assertEquals(BooksVisualPreset.MEDIUM, BooksVisualPreset.fromKey(null))
        assertEquals(BooksVisualPreset.LARGE, BooksVisualPreset.fromKey("large"))
        for ((size, expected) in listOf(BooksVisualPreset.SMALL to 136, BooksVisualPreset.MEDIUM to 192,
            BooksVisualPreset.LARGE to 240)) {
            assertEquals(expected, BooksVisualPreviewLayout.illustrationHeight(400, size.maxHeightDp, size))
            assertEquals(size.maxHeightDp, BooksVisualPreviewLayout.illustrationHeight(2000, size.maxHeightDp, size))
            assertEquals(0, BooksVisualPreviewLayout.illustrationHeight(0, size.maxHeightDp, size))
        }
    }

    @Test
    fun repeatedTicksDoNotDuplicateHistoryAndClearDropsAllSelection() {
        val carousel = BooksVisualCarousel()
        repeat(100) { carousel.update(image(0)) }
        assertEquals(1, carousel.size)
        carousel.select(image(0))
        carousel.clear()
        assertEquals(0, carousel.size)
        assertTrue(carousel.following)
        assertNull(carousel.selected())
    }

    @Test
    fun retainsOnlyBoundedMetadata() {
        val carousel = BooksVisualCarousel()
        repeat(BooksVisualCarousel.MAX_HISTORY + 5) { carousel.update(image(it)) }
        assertEquals(BooksVisualCarousel.MAX_HISTORY, carousel.size)
        assertEquals(BooksVisualCarousel.VISIBLE_COUNT, carousel.visible().size)
    }

    @Test
    fun carouselUsesMoreStageHeightWithoutTakingOverNarration() {
        assertEquals(192, BooksVisualPreviewLayout.carouselHeight(400, 300))
        assertEquals(300, BooksVisualPreviewLayout.carouselHeight(1000, 300))
        assertEquals(0, BooksVisualPreviewLayout.carouselHeight(0, 300))
    }
}
