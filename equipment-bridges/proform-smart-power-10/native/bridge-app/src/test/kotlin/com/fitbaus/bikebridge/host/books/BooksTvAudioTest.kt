package com.fitbaus.bikebridge.host.books

import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BooksTvAudioTest {
    private val session = BooksPlaybackSession("session",
        listOf(BooksAudioTrack("http://192.168.1.1/api/items/book/file/one", 0, 10000, "mp3"),
            BooksAudioTrack("http://192.168.1.1/api/items/book/file/two", 10000, 20000, "mp4")),
        emptyList(), 0)

    @Test
    fun commandsPreserveSeekAcrossPauseResumeAndStop() {
        val commands = BooksTvAudioCommands(session)
        val intent = BooksTvAudioIntent(12000, 0, true)
        val start = commands.next(intent, false)
        assertEquals(BooksTvAudioCommand(0, 0, 1, 2000, "playing", "mp4"), start)
        assertEquals(start, commands.next(intent, false))
        val pause = commands.next(intent.copy(playing = false), false)
        assertEquals(start.copy(generation = 1, mode = "paused"), pause)
        val resume = commands.next(intent, false)
        assertEquals(start.copy(generation = 2), resume)
        val seek = commands.next(BooksTvAudioIntent(4000, 1, true), false)
        assertEquals(BooksTvAudioCommand(3, 3, 0, 4000, "playing", "mp3"), seek)
        val stop = commands.next(intent, true)
        assertEquals(seek.copy(generation = 4, mode = "stopped"), stop)
        assertEquals(stop, commands.next(intent, false))
        assertFalse(commands.accepts(BooksTvAudioReport(3, 0, 4000, "stopped")))
        assertFalse(commands.accepts(BooksTvAudioReport(4, 1, 4000, "stopped")))
        assertFalse(commands.accepts(BooksTvAudioReport(4, 0, 10001, "stopped")))
        assertTrue(commands.accepts(BooksTvAudioReport(4, 0, 4500, "stopped")))
    }

    @Test
    fun directPlayFormatsAreExplicit() {
        assertEquals("mp4", rokuAudioFormat("audio/mp4", ".M4B"))
        assertEquals("mp3", rokuAudioFormat("audio/mpeg", ""))
        assertEquals("flac", rokuAudioFormat("audio/flac", ".flac"))
        assertNull(rokuAudioFormat("audio/ogg", ".opus"))
        assertNull(rokuAudioFormat("application/octet-stream", ""))
    }

    @Test
    fun reportsRequireIntegralFieldsAndKnownState() {
        val json = JSONObject().put("generation", 3).put("track", 0).put("position_ms", 4500).put("state", "playing")
        assertEquals(BooksTvAudioReport(3, 0, 4500, "playing"), BooksTvAudioReport.parse(json))
        assertNull(BooksTvAudioReport.parse(json.put("position_ms", 4500.5)))
        assertNull(BooksTvAudioReport.parse(json.put("position_ms", -1)))
        assertNull(BooksTvAudioReport.parse(json.put("position_ms", 4500).put("state", "unknown")))
    }

    @Test
    fun manifestMustMatchExactSourceTracksAndTimeline() {
        val rows = JSONArray().put(JSONObject().put("file_id", "one").put("offset_ms", 0)
            .put("duration_ms", 10000).put("size", 100))
            .put(JSONObject().put("file_id", "two").put("offset_ms", 10000)
                .put("duration_ms", 20000).put("size", 200))
        val revision = "a".repeat(64)
        val manifest = JSONObject().put("source_id", "source").put("item_id", "book")
            .put("audio_revision", revision).put("duration_ms", 30000).put("tracks", rows)
        assertEquals(revision, verifyTvAudioManifest(manifest, "book", "source", session))
        assertThrows(IllegalArgumentException::class.java) {
            verifyTvAudioManifest(manifest, "other", "source", session)
        }
        rows.getJSONObject(1).put("file_id", "different")
        assertThrows(IllegalArgumentException::class.java) {
            verifyTvAudioManifest(manifest, "book", "source", session)
        }
    }
}
