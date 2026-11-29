package com.fitbaus.bikebridge.host.books

import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

class RemoteBooksVisualsTest {
    private val address = "http://192.168.1.20:13378"
    private val transcriber = TranscriberConnection("http://192.168.1.21:8765", "a".repeat(64))
    private val books = BooksConnection(address, "source-token")
    private val revision = "b".repeat(64)
    private val candidate = "c".repeat(64)
    private val playback = BooksPlaybackSession("session",
        listOf(BooksAudioTrack("$address/api/items/book/file/1", 0, 1000)), emptyList(), 0)
    private val png = png()
    private val hash = sha(png)
    private var supported: Any = true
    private var sourceUrl = address
    private var audioRevision = revision
    private var current = true
    private var imageStatus = 200
    private var imageBody = png
    private var imageMime = "image/png"
    private var calls = mutableListOf<String>()
    private var manifestBody = manifest()

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun png(): ByteArray {
        val output = ByteArrayOutputStream()
        val stream = DataOutputStream(output)
        stream.writeInt(0x89504e47.toInt())
        stream.writeInt(0x0d0a1a0a)
        fun chunk(type: String, data: ByteArray) {
            val kind = type.toByteArray(Charsets.US_ASCII)
            stream.writeInt(data.size)
            stream.write(kind)
            stream.write(data)
            stream.writeInt(CRC32().apply { update(kind); update(data) }.value.toInt())
        }
        val header = ByteArrayOutputStream()
        DataOutputStream(header).apply { writeInt(1); writeInt(1); write(byteArrayOf(8, 6, 0, 0, 0)) }
        val pixels = ByteArrayOutputStream()
        DeflaterOutputStream(pixels).use { it.write(byteArrayOf(0, 0, 0, 0, -1)) }
        chunk("IHDR", header.toByteArray())
        chunk("IDAT", pixels.toByteArray())
        chunk("IEND", byteArrayOf())
        return output.toByteArray()
    }

    private fun manifest(): JSONObject = JSONObject()
        .put("schema", "fitbaus.visual-manifest/v1").put("state", "staged_preview").put("available", true)
        .put("source_id", "home").put("item_id", "book").put("audio_revision", revision)
        .put("candidate_id", candidate).put("duration_ms", 1000).put("profile", "large-v3")
        .put("file_id", "42").put("epub_sha256", "d".repeat(64)).put("transcript_sha256", "e".repeat(64))
        .put("timing_policy", "exact-anchor-bounds/v2").put("render_policy", "static-rgba-png/v2")
        .put("edition_verified", false).put("render_qualified", false).put("playback_qualified", false)
        .put("summary", JSONObject().put("candidate_count", 1).put("unique_png_count", 1)
            .put("withheld_count", 0).put("withheld_reasons", JSONObject()))
        .put("images", JSONArray().put(JSONObject().put("png_sha256", hash).put("width", 1)
            .put("height", 1).put("size", png.size)))
        .put("occurrences", JSONArray().put(JSONObject().put("occurrence_index", 0).put("png_sha256", hash)
            .put("earliest_ms", 0).put("latest_ms", 1000).put("method", "between_bounded_exact_cues")))

    private fun client(): RemoteBooksVisuals = RemoteBooksVisuals(transcriber, books,
        TranscriberHttp { url, headers, body ->
            assertNull(body)
            assertEquals("Bearer ${transcriber.token}", headers["Authorization"])
            calls.add(url)
            if (url.endsWith("/capabilities")) {
                assertFalse(headers.containsKey("X-Audiobookshelf-Token"))
                BooksHttpResponse(200, JSONObject().put("api_version", 1)
                    .put("transcript_schema", "fitbaus.transcript/v1").put("job_api", true)
                    .put("source_configured", true).put("source_id", "home")
                    .put("source_url", sourceUrl).put("transcription", false).put("engine_ready", false)
                    .put("max_window_ms", 300000).put("visual_preview_api", supported).toString())
            } else {
                assertEquals("${transcriber.address}/v1/items/book/manifest", url)
                assertEquals("source-token", headers["X-Audiobookshelf-Token"])
                BooksHttpResponse(200, JSONObject().put("source_id", "home").put("item_id", "book")
                    .put("audio_revision", audioRevision).put("duration_ms", 1000)
                    .put("tracks", JSONArray().put(JSONObject().put("file_id", "1")
                        .put("offset_ms", 0).put("duration_ms", 1000))).toString())
            }
        }, BooksVisualHttp { url, headers, limit, mime ->
            assertEquals("Bearer ${transcriber.token}", headers["Authorization"])
            assertEquals("source-token", headers["X-Audiobookshelf-Token"])
            calls.add(url)
            val path = "${transcriber.address}/v1/items/book/visuals/$revision"
            if (mime == "application/json") {
                assertEquals(path, url)
                assertEquals(BooksVisualManifest.MAX_MANIFEST_BYTES, limit)
                BooksVisualResponse(200, mime, manifestBody.toString().toByteArray())
            } else {
                assertEquals("$path/$candidate/png/$hash", url)
                assertEquals(png.size, limit)
                BooksVisualResponse(imageStatus, imageMime, imageBody)
            }
        }, current = { current })

    @Test
    fun stagedManifestAndSinglePngUseCurrentIdentityAndBothCredentials() {
        val client = client()
        val value = requireNotNull(client.load("book", playback, revision))
        assertEquals(candidate, value.candidateId)
        assertEquals(hash, value.occurrences.single().pngSha256)
        assertFalse(value.playbackQualified)
        assertEquals(3, calls.size)
        assertArrayEquals(png, client.fetch(value, hash))
        assertEquals(5, calls.size)
    }

    @Test
    fun oldServerOrSourceMismatchDoesNotSendSourceCredentials() {
        for (flag in listOf(false, "true", JSONObject.NULL)) {
            supported = flag
            calls.clear()
            assertNull(client().load("book", playback, revision))
            assertEquals(1, calls.size)
        }
        supported = true
        sourceUrl = "http://192.168.1.99:13378"
        calls.clear()
        assertNull(client().load("book", playback, revision))
        assertEquals(1, calls.size)
    }

    @Test
    fun wrongRevisionAndTrackMismatchRejectBeforeVisualRequest() {
        audioRevision = "f".repeat(64)
        assertThrows(IllegalArgumentException::class.java) { client().load("book", playback, revision) }
        assertEquals(2, calls.size)
        audioRevision = revision
        calls.clear()
        val changed = BooksPlaybackSession("session",
            listOf(BooksAudioTrack("$address/api/items/book/file/2", 0, 1000)), emptyList(), 0)
        assertThrows(IllegalArgumentException::class.java) { client().load("book", changed, revision) }
        assertEquals(2, calls.size)
    }

    @Test
    fun unavailableManifestReturnsNull() {
        manifestBody = JSONObject().put("schema", "fitbaus.visual-manifest/v1")
            .put("source_id", "home").put("item_id", "book").put("audio_revision", revision)
            .put("state", "unavailable").put("available", false).put("playback_qualified", false)
        assertNull(client().load("book", playback, revision))
    }

    @Test
    fun rejectsMalformedManifestAndUnexpectedQualification() {
        val changes: List<(JSONObject) -> Unit> = listOf(
            { it.put("playback_qualified", true) },
            { it.put("edition_verified", true) },
            { it.put("audio_revision", "f".repeat(64)) },
            { it.put("timing_policy", "exact-anchor-bounds/v1") },
            { it.getJSONArray("images").getJSONObject(0).put("width", 1025) },
            { it.getJSONArray("images").getJSONObject(0).put("size", "64") },
            { it.getJSONArray("occurrences").getJSONObject(0).put("png_sha256", "f".repeat(64)) },
            { it.getJSONArray("occurrences").getJSONObject(0).put("latest_ms", 1001) },
            { it.getJSONObject("summary").put("candidate_count", 2) },
            { it.getJSONArray("images").put(it.getJSONArray("images").getJSONObject(0)) }
        )
        for (change in changes) {
            manifestBody = manifest().also(change)
            assertThrows(IllegalArgumentException::class.java) { client().load("book", playback, revision) }
        }
    }

    @Test
    fun rejectsUnknownImageReplacementAndCorruption() {
        val client = client()
        val value = requireNotNull(client.load("book", playback, revision))
        assertThrows(IllegalArgumentException::class.java) { client.fetch(value, "f".repeat(64)) }
        imageStatus = 409
        val failure = assertThrows(BooksHttpFailure::class.java) { client.fetch(value, hash) }
        assertEquals(409, failure.status)
        imageStatus = 200
        imageBody = png.clone().apply { this[lastIndex] = 1 }
        assertThrows(IllegalArgumentException::class.java) { client.fetch(value, hash) }
        imageBody = png
        imageMime = "text/html"
        assertThrows(java.io.IOException::class.java) { client.fetch(value, hash) }
    }

    @Test
    fun rejectsInvalidPngStructureEvenWithMatchingDigest() {
        val broken = png.clone().apply { this[lastIndex] = 1 }
        assertThrows(IllegalArgumentException::class.java) {
            RemoteBooksVisuals.verifyPng(BooksVisualImage(sha(broken), 1, 1, broken.size), broken)
        }
    }

    @Test
    fun staleSessionCannotFetch() {
        val client = client()
        val value = requireNotNull(client.load("book", playback, revision))
        current = false
        assertThrows(InterruptedIOException::class.java) { client.fetch(value, hash) }
    }

    @Test
    fun httpsSourceCannotUseCleartextTranscriber() {
        assertThrows(IllegalArgumentException::class.java) {
            RemoteBooksVisuals(transcriber, BooksConnection("https://books.example", "source-token"))
        }
    }
}
