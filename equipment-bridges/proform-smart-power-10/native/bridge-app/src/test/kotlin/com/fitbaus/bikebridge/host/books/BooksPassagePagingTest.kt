package com.fitbaus.bikebridge.host.books

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class BooksPassagePagingTest {
    @Test
    fun controlsDependOnMeasuredOverflowNotTextLength() {
        assertFalse(BooksPassagePaging.needsControls(300, 300))
        assertFalse(BooksPassagePaging.needsControls(1000, 0))
        assertTrue(BooksPassagePaging.needsControls(301, 300))
    }

    @Test
    fun pagesOverlapOneLineAndReachEntirePassage() {
        assertEquals(260, BooksPassagePaging.target(0, 1000, 300, 40, 1))
        assertEquals(520, BooksPassagePaging.target(260, 1000, 300, 40, 1))
        assertEquals(700, BooksPassagePaging.target(520, 1000, 300, 40, 1))
        assertEquals(700, BooksPassagePaging.target(700, 1000, 300, 40, 1))
        assertEquals(440, BooksPassagePaging.target(700, 1000, 300, 40, -1))
        assertEquals(0, BooksPassagePaging.target(100, 1000, 300, 40, -1))
    }

    @Test
    fun resizeAndTinyViewportClampWithoutSkipping() {
        assertEquals(0, BooksPassagePaging.target(800, 500, 600, 40, 1))
        assertEquals(1, BooksPassagePaging.target(0, 1000, 20, 40, 1))
        assertEquals(300, BooksPassagePaging.target(300, 1000, 0, 40, 1))
    }

    @Test
    fun passageIdentityDoesNotTreatIdenticalTextAsIdenticalTiming() {
        val text = "The quiet forest. ".repeat(35)
        val first = BooksCue(0, 46700, text)
        val next = BooksCue(46700, 93400, text)
        val passage = BooksSourcePassage.from("binding", first)
        assertEquals(passage, BooksSourcePassage.from("binding", first.copy()))
        assertNotEquals(passage, BooksSourcePassage.from("binding", next))
        assertNotEquals(passage, BooksSourcePassage.from("new-binding", first))
        assertNull(BooksSourcePassage.from(null, first))
        assertNull(BooksSourcePassage.from("binding", null))
        assertEquals(text, passage?.cue?.text)
    }
}
