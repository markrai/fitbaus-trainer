package com.fitbaus.bikebridge.host.books

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class ReadAlongWindowBufferTest {
    private val duration = 1_250_000L

    private fun window(start: Long) = RemoteBooksWindow(start, minOf(start + 300_000, duration), "revision",
        BooksTranscript(listOf(BooksCue(start, start + 1000, "Window $start"))))

    private fun ready(buffer: ReadAlongWindowBuffer, start: Long, position: Long = start) {
        buffer.begin(ReadAlongWindowRequest(start, false))
        buffer.complete(window(start), position, duration)
    }

    @Test
    fun timedCuesSpanCachedWindowsButRejectMismatchedRevision() {
        val buffer = ReadAlongWindowBuffer()
        buffer.begin(ReadAlongWindowRequest(0, false))
        buffer.complete(window(0).copy(transcript = BooksTranscript(listOf(
            BooksCue(299_000, 300_000, "End of first window")))), 299_000, duration)
        ready(buffer, 300_000, 299_000)
        assertEquals(listOf("End of first window", "Window 300000"),
            buffer.timedCues("revision", 299_500, 301_000, duration).map { it.text })
        assertTrue(buffer.timedCues("other", 299_500, 301_000, duration).isEmpty())
        buffer.clear()
        assertTrue(buffer.timedCues("revision", 299_500, 301_000, duration).isEmpty())
    }

    @Test
    fun prefetchKeepsCurrentTextAndSwitchesAtBoundary() {
        val buffer = ReadAlongWindowBuffer()
        assertEquals(ReadAlongWindowRequest(0, false), buffer.plan(10, duration, true))
        ready(buffer, 0)
        val next = requireNotNull(buffer.plan(10, duration, true))
        assertEquals(ReadAlongWindowRequest(300_000, false), next)
        buffer.begin(next)
        assertEquals("Window 0", buffer.current(10, duration)?.transcript?.cueAt(10)?.text)
        assertNull(buffer.plan(100, duration, true))
        buffer.complete(window(300_000), 100, duration)
        assertEquals(0L, buffer.current(299_999, duration)?.startMs)
        assertEquals("Window 300000", buffer.current(300_000, duration)?.transcript?.cueAt(300_000)?.text)
        assertEquals(ReadAlongWindowRequest(600_000, false), buffer.plan(300_000, duration, true))
    }

    @Test
    fun crossingWhilePrefetchPendingDoesNotSubmitAgain() {
        val buffer = ReadAlongWindowBuffer()
        ready(buffer, 0)
        buffer.begin(requireNotNull(buffer.plan(100, duration, true)))
        assertNull(buffer.plan(300_001, duration, true))
        assertNull(buffer.current(300_001, duration))
        buffer.complete(window(300_000), 300_001, duration)
        assertEquals(300_000L, buffer.current(300_001, duration)?.startMs)
    }

    @Test
    fun seekingPrioritizesMissingCurrentWindow() {
        val buffer = ReadAlongWindowBuffer()
        ready(buffer, 0)
        buffer.begin(requireNotNull(buffer.plan(100, duration, true)))
        val seek = buffer.plan(900_500, duration, true)
        assertEquals(ReadAlongWindowRequest(900_000, false), seek)
        buffer.begin(requireNotNull(seek))
        buffer.complete(window(900_000), 900_500, duration)
        assertNull(buffer.current(0, duration))
        assertEquals(ReadAlongWindowRequest(1_200_000, false), buffer.plan(900_500, duration, true))
    }

    @Test
    fun previousWindowIsRetainedAndOlderWindowsAreEvicted() {
        val buffer = ReadAlongWindowBuffer()
        ready(buffer, 0)
        ready(buffer, 300_000, 0)
        ready(buffer, 600_000, 300_000)
        assertEquals(0L, buffer.current(100, duration)?.startMs)
        buffer.plan(600_001, duration, true)
        assertNull(buffer.current(100, duration))
        assertEquals(300_000L, buffer.current(300_001, duration)?.startMs)
    }

    @Test
    fun failedPrefetchRetriesOnDemandButForegroundFailureWaitsForReload() {
        val buffer = ReadAlongWindowBuffer()
        ready(buffer, 0)
        buffer.begin(requireNotNull(buffer.plan(100, duration, true)))
        buffer.fail(100, duration)
        assertFalse(buffer.failed(100, duration))
        assertNull(buffer.plan(100, duration, true))
        val next = buffer.plan(300_001, duration, true)
        assertEquals(ReadAlongWindowRequest(300_000, true), next)
        buffer.begin(requireNotNull(next))
        buffer.fail(300_001, duration)
        assertTrue(buffer.failed(300_001, duration))
        assertNull(buffer.plan(300_001, duration, true))
        assertEquals(ReadAlongWindowRequest(300_000, true), buffer.reload(300_001, duration))
    }

    @Test
    fun latestRemoteCapabilityIsRetainedAcrossMissingWindowsAndClearedOnClose() {
        val buffer = ReadAlongWindowBuffer()
        assertFalse(buffer.summaryAvailable)
        buffer.begin(ReadAlongWindowRequest(0, false))
        buffer.complete(window(0).copy(summaryAvailable = true), 0, duration)
        assertTrue(buffer.summaryAvailable)
        buffer.plan(600_001, duration, true)
        assertTrue(buffer.summaryAvailable)
        buffer.begin(ReadAlongWindowRequest(600_000, false))
        buffer.complete(window(600_000), 600_001, duration)
        assertFalse(buffer.summaryAvailable)
        buffer.begin(ReadAlongWindowRequest(900_000, false))
        buffer.complete(window(900_000).copy(summaryAvailable = true), 900_001, duration)
        assertTrue(buffer.summaryAvailable)
        buffer.clear()
        assertFalse(buffer.summaryAvailable)
    }

    @Test
    fun pausedAndFinalWindowsDoNotPrefetchAndClearResetsIdentity() {
        val buffer = ReadAlongWindowBuffer()
        ready(buffer, 0)
        assertNull(buffer.plan(10, duration, false))
        ready(buffer, 1_200_000)
        assertNull(buffer.plan(1_249_000, duration, true))
        buffer.clear()
        assertNull(buffer.revision)
        assertNull(buffer.pendingStart)
        assertNull(buffer.current(1_249_000, duration))
    }

    private fun original(start: Long, binding: String) = window(start).copy(
        narrationModel = BooksNarrationModel.ORIGINAL_EPUB, sourceBinding = binding)

    private val crossing = BooksCue(275_000, 310_000, "The quiet forest. ".repeat(35))
    private val beforeCrossing = crossing.copy(endMs = 300_000)
    private val afterCrossing = crossing.copy(startMs = 300_000)
    private val repeated = crossing.copy(startMs = 310_000, endMs = 320_000)

    private fun crossingWindow(start: Long, binding: String, provenance: Boolean = true,
                               full: BooksCue = crossing): RemoteBooksWindow {
        val fragment = if (start == 0L) beforeCrossing else afterCrossing
        val cues = if (start == 0L) listOf(fragment) else listOf(fragment, repeated)
        return original(start, binding).copy(transcript = BooksTranscript(cues),
            passageBounds = if (provenance) mapOf(fragment to full) else emptyMap())
    }

    @Test
    fun sourceCrossingUsesSamePassageOnTrainerAndOneCompleteCueOnTv() {
        val buffer = ReadAlongWindowBuffer()
        val binding = "a".repeat(64)
        buffer.begin(ReadAlongWindowRequest(0, false))
        buffer.complete(crossingWindow(0, binding), 299_000, duration)
        buffer.begin(ReadAlongWindowRequest(300_000, false))
        buffer.complete(crossingWindow(300_000, binding), 299_000, duration)
        val left = requireNotNull(buffer.current(299_999, duration))
        val right = requireNotNull(buffer.current(300_000, duration))
        fun passage(window: RemoteBooksWindow, position: Long): BooksSourcePassage? =
            BooksSourcePassage.from(window.sourceBinding,
                window.transcript.cueAt(position)?.let(window::presentationCue))
        assertEquals(passage(left, 299_999), passage(right, 300_000))
        assertEquals(crossing, passage(right, 300_000)?.cue)
        assertFalse(passage(right, 310_000) == passage(right, 300_000))
        assertEquals(beforeCrossing, left.transcript.cueAt(299_999))
        assertEquals(afterCrossing, right.transcript.cueAt(300_000))
        assertEquals(listOf(crossing, repeated), buffer.timedCues("revision", 299_000, 320_000, duration))
        assertEquals(listOf(crossing, repeated), buffer.timedCues("revision", 300_000, 320_000, duration))
        val track = BooksAudioTrack("http://example.test", 0, duration, "mp3")
        val tvRows = trackLocalTvCues(track, buffer.timedCues("revision", 299_000, 320_000, duration))
        assertEquals(listOf(crossing, repeated), tvRows)
        val frame = BooksTvFrame("Book", "Author", "", crossing.text, "", "PLAYING", 0)
        val first = org.json.JSONObject(frame.payload("a".repeat(32), 1, BooksTvTimedCues(0, 0, tvRows), true))
            .getJSONObject("frame").getJSONObject("timed_cues").getJSONArray("rows").getJSONObject(0)
        assertEquals(crossing.startMs, first.getLong("start_ms"))
        assertEquals(crossing.endMs, first.getLong("end_ms"))
        assertEquals(crossing.text, first.getString("text"))
    }

    @Test
    fun crossingWithoutCompleteConsistentProvenanceFallsBackToOriginalFragments() {
        val binding = "a".repeat(64)
        for (right in listOf(crossingWindow(300_000, binding, provenance = false),
            crossingWindow(300_000, binding, full = crossing.copy(startMs = 274_000)))) {
            val buffer = ReadAlongWindowBuffer()
            buffer.begin(ReadAlongWindowRequest(0, false))
            buffer.complete(crossingWindow(0, binding), 299_000, duration)
            buffer.begin(ReadAlongWindowRequest(300_000, false))
            buffer.complete(right, 299_000, duration)
            assertEquals(listOf(beforeCrossing, afterCrossing, repeated),
                buffer.timedCues("revision", 299_000, 320_000, duration))
        }
        val legacy = ReadAlongWindowBuffer()
        legacy.begin(ReadAlongWindowRequest(0, false))
        legacy.complete(crossingWindow(0, binding, provenance = false), 299_000, duration)
        legacy.begin(ReadAlongWindowRequest(300_000, false))
        legacy.complete(crossingWindow(300_000, binding, provenance = false), 299_000, duration)
        assertEquals(listOf(beforeCrossing, afterCrossing, repeated),
            legacy.timedCues("revision", 299_000, 320_000, duration))
    }

    @Test
    fun replacementCannotReuseOldCrossingPassageIdentity() {
        val buffer = ReadAlongWindowBuffer()
        val old = "a".repeat(64)
        val new = "b".repeat(64)
        buffer.begin(ReadAlongWindowRequest(0, false))
        buffer.complete(crossingWindow(0, old), 299_000, duration)
        val previous = BooksSourcePassage.from(old, crossing)
        buffer.begin(ReadAlongWindowRequest(300_000, false))
        buffer.complete(crossingWindow(300_000, new), 300_000, duration)
        assertNull(buffer.current(299_999, duration))
        val current = requireNotNull(buffer.current(300_000, duration))
        assertFalse(previous == BooksSourcePassage.from(current.sourceBinding,
            current.presentationCue(afterCrossing)))
        assertEquals(listOf(crossing, repeated), buffer.timedCues("revision", 300_000, 320_000, duration))
        buffer.invalidateTimeline(300_000, duration)
        assertTrue(buffer.timedCues("revision", 299_000, 320_000, duration).isEmpty())
    }

    @Test
    fun replacementAndRollbackNeverMixCachedGenerations() {
        val buffer = ReadAlongWindowBuffer()
        val old = "a".repeat(64)
        val new = "b".repeat(64)
        buffer.begin(ReadAlongWindowRequest(0, false))
        buffer.complete(original(0, old), 0, duration)
        buffer.begin(ReadAlongWindowRequest(300_000, false))
        buffer.complete(original(300_000, old), 100, duration)
        buffer.begin(ReadAlongWindowRequest(0, false, sourceOnly = true))
        buffer.complete(original(0, new), 100, duration)
        assertEquals(new, buffer.sourceBinding)
        assertNull(buffer.current(300_000, duration))
        assertEquals(listOf("Window 0"), buffer.timedCues("revision", 0, 301_000, duration).map { it.text })
        buffer.begin(ReadAlongWindowRequest(300_000, false))
        buffer.complete(original(300_000, new), 100, duration)
        buffer.begin(ReadAlongWindowRequest(0, false, sourceOnly = true))
        buffer.complete(original(0, old), 100, duration)
        assertEquals(old, buffer.sourceBinding)
        assertNull(buffer.current(300_000, duration))
        buffer.begin(ReadAlongWindowRequest(300_000, false))
        assertThrows(IllegalArgumentException::class.java) {
            buffer.complete(window(300_000), 100, duration)
        }
    }

    @Test
    fun explicitUnavailabilityClearsTextAndCapabilitiesButPinsSource() {
        val buffer = ReadAlongWindowBuffer()
        val binding = "a".repeat(64)
        buffer.begin(ReadAlongWindowRequest(0, false))
        buffer.complete(original(0, binding), 0, duration)
        buffer.begin(ReadAlongWindowRequest(300_000, false))
        buffer.complete(original(300_000, binding), 100, duration)
        buffer.invalidateTimeline(100, duration)
        assertEquals(binding, buffer.sourceBinding)
        assertEquals("revision", buffer.revision)
        assertNull(buffer.current(100, duration))
        assertNull(buffer.current(300_000, duration))
        assertTrue(buffer.failed(100, duration))
        assertTrue(buffer.timedCues("revision", 0, 301_000, duration).isEmpty())
        assertFalse(buffer.summaryAvailable)
        assertNull(buffer.plan(100, duration, true))
        buffer.begin(buffer.reload(100, duration))
        buffer.complete(original(0, binding), 100, duration)
        assertFalse(buffer.failed(100, duration))
    }

    @Test
    fun refreshIsBoundedSourceOnlyAndDoesNotDiscardOnTransientFailure() {
        val buffer = ReadAlongWindowBuffer()
        ready(buffer, 0)
        assertNull(buffer.planSourceCheck(100, duration, 10))
        assertNull(buffer.planSourceCheck(100, duration, 30_009))
        val probe = requireNotNull(buffer.planSourceCheck(100, duration, 30_010))
        assertEquals(ReadAlongWindowRequest(0, false, sourceOnly = true), probe)
        buffer.begin(probe)
        assertNull(buffer.planSourceCheck(100, duration, 60_010))
        buffer.finishSourceCheck()
        assertEquals("Window 0", buffer.current(100, duration)?.transcript?.cueAt(100)?.text)
        assertNull(buffer.planSourceCheck(100, duration, 60_009))
        assertEquals(probe, buffer.planSourceCheck(100, duration, 60_010))
        buffer.clear()
        assertNull(buffer.planSourceCheck(100, duration, 90_010))
    }

    @Test
    fun switchingToOriginalSourceEvictsWhisperWindowsAndRetainsBinding() {
        val buffer = ReadAlongWindowBuffer()
        ready(buffer, 0)
        buffer.begin(ReadAlongWindowRequest(300_000, false))
        buffer.complete(window(300_000).copy(narrationModel = BooksNarrationModel.ORIGINAL_EPUB,
            sourceBinding = "a".repeat(64)), 100, duration)
        assertNull(buffer.current(100, duration))
        assertEquals("a".repeat(64), buffer.sourceBinding)
        assertEquals(BooksNarrationModel.ORIGINAL_EPUB, buffer.current(300_000, duration)?.narrationModel)
        assertEquals(ReadAlongWindowRequest(0, false), buffer.plan(100, duration, true))
        buffer.clear()
        assertNull(buffer.sourceBinding)
    }

}
