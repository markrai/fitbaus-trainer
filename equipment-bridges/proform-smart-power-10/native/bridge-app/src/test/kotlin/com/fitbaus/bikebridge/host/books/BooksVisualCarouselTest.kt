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
