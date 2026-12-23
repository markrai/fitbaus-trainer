package com.fitbaus.bikebridge.host.books

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BooksTvFrameTest {
    @Test
    fun timedCuesClipAtTrackBoundariesWithoutChangingTextOrRelativeTiming() {
        val track = BooksAudioTrack("http://example.test", 1000, 2000, "mp3")
        val cues = listOf(BooksCue(0, 900, "before"), BooksCue(900, 1200, "first"),
            BooksCue(1400, 1800, "middle"), BooksCue(2800, 3500, "last"),
            BooksCue(3500, 4000, "after"))
        assertEquals(listOf(BooksCue(0, 200, "first"), BooksCue(400, 800, "middle"),
            BooksCue(1800, 2000, "last")), trackLocalTvCues(track, cues))
    }

    @Test
    fun timedPacketRetainsSeekAndTrackEvenWhenNoTranscriptIsAvailable() {
        val frame = BooksTvFrame("Book", "Author", "", "Old", "", "PLAYING", 0)
        val packet = JSONObject(frame.payload("a".repeat(32), 1, BooksTvTimedCues(3, 7, emptyList())))
            .getJSONObject("frame").getJSONObject("timed_cues")
        assertEquals(3, packet.getInt("track"))
        assertEquals(7, packet.getInt("seek"))
        assertEquals(0, packet.getJSONArray("rows").length())
    }

    @Test
    fun longPassagesRequireBothCapabilities() {
        assertTrue(extendedTvPassages(true, true))
        assertEquals(false, extendedTvPassages(false, true))
        assertEquals(false, extendedTvPassages(true, false))
        assertEquals(false, extendedTvPassages(false, false))
    }

    @Test
    fun extendedFrameRetainsFullSourceCueAndOriginalTiming() {
        val text = "The quiet forest. ".repeat(35) + "End."
        val cue = BooksCue(1000, 47700, text)
        val frame = BooksTvFrame("Book", "Author", "", text, "", "PLAYING", 0)
        val timed = BooksTvTimedCues(3, 7, listOf(cue))
        val extended = JSONObject(frame.payload("a".repeat(32), 1, timed, true)).getJSONObject("frame")
        val row = extended.getJSONObject("timed_cues").getJSONArray("rows").getJSONObject(0)
        assertEquals(text, extended.getString("narration"))
        assertEquals(text, row.getString("text"))
        assertEquals(cue.startMs, row.getLong("start_ms"))
        assertEquals(cue.endMs, row.getLong("end_ms"))
        val legacy = JSONObject(frame.payload("a".repeat(32), 1, timed)).getJSONObject("frame")
        assertEquals(text.take(480), legacy.getString("narration"))
        assertEquals(text.take(480), legacy.getJSONObject("timed_cues")
            .getJSONArray("rows").getJSONObject(0).getString("text"))
    }

    @Test
    fun extendedUnicodeFrameKeepsFirstCompleteCueWithinBothBudgets() {
        val text = "界".repeat(1200)
        val frame = BooksTvFrame("界".repeat(200), "界".repeat(160), "", text,
            "界".repeat(240), "PLAYING", 0)
        val cues = (0 until 12).map { BooksCue(it * 1000L, (it + 1) * 1000L, text) }
        val encoded = frame.payload("a".repeat(32), 1, BooksTvTimedCues(0, 0, cues), true)
        assertTrue(encoded.toByteArray(Charsets.UTF_8).size <= 16384)
        assertTrue(fitsTvFrame(encoded, true, true))
        val rows = JSONObject(encoded).getJSONObject("frame").getJSONObject("timed_cues").getJSONArray("rows")
        assertTrue(rows.length() in 1..11)
        for (index in 0 until rows.length()) {
            assertEquals(text, rows.getJSONObject(index).getString("text"))
            assertEquals(cues[index].startMs, rows.getJSONObject(index).getLong("start_ms"))
        }
    }

    @Test
    fun timedPacketRespectsBothWireBudgetsAndPreservesOrderedPrefix() {
        val frame = BooksTvFrame("Book", "Author", "", "Narration", "Summary", "PLAYING", 1)
        val cues = (0 until 12).map { index ->
            BooksCue(index * 1000L, (index + 1) * 1000L, "界".repeat(480))
        }
        val encoded = frame.payload("a".repeat(32), 1, BooksTvTimedCues(0, 0, cues))
        assertTrue(encoded.toByteArray(Charsets.UTF_8).size <= 4096)
        assertTrue(encoded.length + 5 * encoded.count { it.code > 127 } <= 6500)
        val rows = JSONObject(encoded).getJSONObject("frame").getJSONObject("timed_cues").getJSONArray("rows")
        assertTrue(rows.length() in 1..11)
        for (index in 0 until rows.length()) {
            assertEquals(cues[index].startMs, rows.getJSONObject(index).getLong("start_ms"))
            assertEquals(cues[index].endMs, rows.getJSONObject(index).getLong("end_ms"))
            assertEquals(cues[index].text, rows.getJSONObject(index).getString("text"))
        }
    }

    @Test
    fun remotePlaybackIntentDistinguishesPauseFromBuffering() {
        assertEquals(true, playbackIntent("PLAYING"))
        assertEquals(true, playbackIntent("BUFFERING"))
        assertEquals(false, playbackIntent("PAUSED"))
        assertEquals(null, playbackIntent("DISCONNECTED"))
    }

    @Test
    fun boundedFramePreservesPlaybackAndStripsControls() {
        val frame = BooksTvFrame("Book\u0000", "Author", "0:01 / 1:00", "Narration\nnext",
            "Summary", "PLAYING", 1400)
        val payload = JSONObject(frame.payload("a".repeat(32), 12))
        val body = payload.getJSONObject("frame")
        assertEquals(12L, payload.getLong("sequence"))
        assertEquals("Book", body.getString("title"))
        assertEquals("Narration\nnext", body.getString("narration"))
        assertEquals(1000, body.getInt("progress"))
        assertEquals(setOf("title", "author", "clock", "narration", "summary", "status", "progress"),
            body.keys().asSequence().toSet())
    }

    @Test
    fun multibyteAndEscapedTextRespectsServerRequestLimit() {
        val frame = BooksTvFrame("界".repeat(200), "界".repeat(160), "界".repeat(64),
            "界".repeat(480), "界".repeat(240), "界".repeat(64), 0)
        val payload = frame.payload("a".repeat(32), 1)
        assertTrue(payload.toByteArray(Charsets.UTF_8).size <= 4096)
        assertEquals(0, JSONObject(payload).getJSONObject("frame").getInt("progress"))
    }
}
