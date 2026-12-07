package com.fitbaus.bikebridge.host.books

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BooksTvFrameTest {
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
