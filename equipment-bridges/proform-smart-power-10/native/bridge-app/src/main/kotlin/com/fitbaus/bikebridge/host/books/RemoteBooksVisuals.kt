package com.fitbaus.bikebridge.host.books

import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import kotlin.math.abs

internal data class BooksVisualResponse(val status: Int, val contentType: String?, val bytes: ByteArray)

internal fun interface BooksVisualHttp {
    fun get(url: String, headers: Map<String, String>, limit: Int, mime: String): BooksVisualResponse
}

internal class BooksVisualUrlHttp(
    private val open: (String) -> HttpURLConnection = { BooksServer.openConnection(it) },
) : BooksVisualHttp {
    override fun get(url: String, headers: Map<String, String>, limit: Int, mime: String): BooksVisualResponse {
        require(limit in 1..BooksVisualManifest.MAX_MANIFEST_BYTES)
        checkVisualCancelled()
        val connection = open(url)
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 150_000
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", mime)
            connection.setRequestProperty("Accept-Encoding", "identity")
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(165)
            val status = connection.responseCode
            checkVisualCancelled()
            if (status != 200) return BooksVisualResponse(status, null, ByteArray(0))
            val type = connection.contentType?.substringBefore(';')?.trim()
            if (type != mime) throw IOException("Unexpected visual response type")
            val length = connection.getHeaderField("Content-Length")?.toIntOrNull()
                ?: throw IOException("Missing visual response length")
            if (length !in 1..limit) throw IOException("Visual response exceeds limit")
            val bytes = ByteArray(length)
            connection.inputStream.use { input ->
                var offset = 0
                while (offset < length) {
                    checkVisualCancelled()
                    if (System.nanoTime() >= deadline) throw IOException("Visual response deadline exceeded")
                    val count = input.read(bytes, offset, length - offset)
                    if (count <= 0) throw IOException("Incomplete visual response")
                    offset += count
                }
                if (input.read() != -1) throw IOException("Unexpected visual response length")
            }
            checkVisualCancelled()
            if (System.nanoTime() >= deadline) throw IOException("Visual response deadline exceeded")
            return BooksVisualResponse(status, type, bytes)
        } finally {
            connection.disconnect()
        }
    }
}

private fun checkVisualCancelled() {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Visual request cancelled")
}

internal class RemoteBooksVisuals(
    private val transcriber: TranscriberConnection,
    private val books: BooksConnection,
    private val http: TranscriberHttp = TranscriberHttp { url, headers, _ ->
        BooksUrlConnectionHttp(readTimeoutMs = 30_000).getWithHeaders(url, headers)
    },
    private val visualHttp: BooksVisualHttp = BooksVisualUrlHttp(),
    private val current: () -> Boolean = { true },
) {
    init {
        require(books.server.isCleartext || !transcriber.address.startsWith("http://", ignoreCase = true))
    }

    private fun checkCurrent() {
        checkVisualCancelled()
        if (!current()) throw InterruptedIOException("Visual session changed")
    }

    private fun capabilities(): TranscriberCapabilities {
        checkCurrent()
        val caps = transcriber.test(BooksHttp { url, token ->
            http.request(url, mapOf("Authorization" to "Bearer $token"), null)
        })
        checkCurrent()
        return caps
    }

    private fun source(): String? {
        val caps = capabilities()
        if (!caps.visualPreviewApi || caps.sourceUrl?.trimEnd('/') != books.address.trimEnd('/')) return null
        return caps.sourceId
    }

    private fun <T> authorized(sourceId: String, action: (Map<String, String>) -> T): T =
        books.session.authorized { token ->
            checkCurrent()
            val headers = mapOf("Authorization" to "Bearer ${transcriber.token}", "X-Audiobookshelf-Token" to token)
            try {
                action(headers).also { checkCurrent() }
            } catch (error: BooksHttpFailure) {
                if (error.status == 401 && source() != sourceId) throw IOException("Visual authorization changed")
                throw error
            }
        }

    fun load(itemId: String, playback: BooksPlaybackSession, revision: String): BooksVisualManifest? {
        require(BooksIdentifier.isValid(itemId) && BooksVisualManifest.DIGEST.matches(revision))
        val sourceId = source() ?: return null
        return authorized(sourceId) { headers ->
            val response = http.request(transcriber.address + "/v1/items/$itemId/manifest", headers, null)
            if (response.status != 200) throw BooksHttpFailure(response.status)
            val audio = JSONObject(response.body)
            require(audio.opt("source_id") == sourceId && audio.opt("item_id") == itemId &&
                audio.opt("audio_revision") == revision)
            val duration = integer(audio, "duration_ms")
            require(duration in 1..BooksTranscript.MAX_TIME_MS && abs(duration - playback.durationMs) <= 1000)
            val tracks = audio.getJSONArray("tracks")
            require(tracks.length() == playback.tracks.size)
            for (i in playback.tracks.indices) {
                val track = tracks.getJSONObject(i)
                val local = playback.tracks[i]
                require(track.opt("file_id") == local.url.substringAfterLast('/') &&
                    abs(integer(track, "offset_ms") - local.offsetMs) <= 1000 &&
                    abs(integer(track, "duration_ms") - local.durationMs) <= 1000)
            }
            val result = visualHttp.get(transcriber.address + "/v1/items/$itemId/visuals/$revision", headers,
                BooksVisualManifest.MAX_MANIFEST_BYTES, "application/json")
            if (result.status != 200) throw BooksHttpFailure(result.status)
            require(result.contentType == "application/json" && result.bytes.size in 1..BooksVisualManifest.MAX_MANIFEST_BYTES)
            val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(result.bytes)).toString()
            BooksVisualManifest.parse(text, sourceId, itemId, revision, duration)
        }
    }

    fun fetch(manifest: BooksVisualManifest, pngSha256: String): ByteArray {
        checkCurrent()
        val image = requireNotNull(manifest.images[pngSha256])
        require(source() == manifest.sourceId)
        return authorized(manifest.sourceId) { headers ->
            val path = "/v1/items/${manifest.itemId}/visuals/${manifest.revision}/${manifest.candidateId}/png/$pngSha256"
            val response = visualHttp.get(transcriber.address + path, headers, image.size, "image/png")
            if (response.status != 200) throw BooksHttpFailure(response.status)
            if (response.contentType != "image/png" || response.bytes.size != image.size) throw IOException("Invalid visual PNG response")
            verifyPng(image, response.bytes)
            response.bytes
        }
    }

    private fun integer(json: JSONObject, key: String): Long {
        val raw = json.get(key)
        require(raw is Int || raw is Long)
        return (raw as Number).toLong().also { require(it in 0..BooksTranscript.MAX_TIME_MS) }
    }

    companion object {
        internal fun verifyPng(image: BooksVisualImage, bytes: ByteArray) {
            require(bytes.size == image.size && bytes.size in 45..BooksVisualManifest.MAX_PNG_BYTES)
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            require(digest == image.sha256)
            val buffer = ByteBuffer.wrap(bytes)
            require(buffer.int == 0x89504e47.toInt() && buffer.int == 0x0d0a1a0a && buffer.int == 13 && buffer.int == 0x49484452)
            require(buffer.int == image.width && buffer.int == image.height)
            require(buffer.get().toInt() == 8 && buffer.get().toInt() == 6 &&
                buffer.get().toInt() == 0 && buffer.get().toInt() == 0 && buffer.get().toInt() == 0)
            require(image.width in 1..1024 && image.height in 1..600)
            buffer.position(8)
            var header = false
            var data = false
            while (buffer.remaining() >= 12) {
                val length = buffer.int
                require(length >= 0 && length <= buffer.remaining() - 8)
                val start = buffer.position()
                val kind = buffer.int
                buffer.position(start + 4 + length)
                val expected = buffer.int.toLong() and 0xffffffffL
                val crc = CRC32().apply { update(bytes, start, length + 4) }
                require(crc.value == expected)
                when (kind) {
                    0x49484452 -> { require(!header && !data && length == 13); header = true }
                    0x49444154 -> { require(header && length > 0); data = true }
                    0x49454e44 -> { require(header && data && length == 0 && !buffer.hasRemaining()); return }
                    else -> throw IllegalArgumentException("Unsupported visual PNG chunk")
                }
            }
            throw IllegalArgumentException("Incomplete visual PNG")
        }
    }
}
