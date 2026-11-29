package com.fitbaus.bikebridge.host.books

import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer

internal class RemoteBooksNotation(
    private val transcriber: TranscriberConnection,
    private val books: BooksConnection,
    private val http: BooksHttp = BooksUrlConnectionHttp(readTimeoutMs = 30_000),
    private val imageHttp: BooksVisualHttp = BooksVisualUrlHttp(),
    private val current: () -> Boolean,
) {
    init {
        require(books.server.isCleartext || !transcriber.address.startsWith("http://", ignoreCase = true))
    }

    private fun checkCurrent() {
        if (Thread.currentThread().isInterrupted || !current())
            throw InterruptedIOException("Notation session changed")
    }

    private fun supported(source: BooksNotationSource): Boolean {
        checkCurrent()
        val caps = transcriber.test(http)
        checkCurrent()
        return caps.notationPreviewApi && caps.sourceId == source.sourceId &&
            caps.sourceUrl?.trimEnd('/') == books.address.trimEnd('/') &&
            caps.maxWindowMs.toLong() == RemoteBooksTranscript.WINDOW_MS
    }

    private fun path(source: BooksNotationSource): String =
        "/v1/items/${source.itemId}/notation/${source.revision}/${source.startMs}"

    private fun request(source: BooksNotationSource, path: String, limit: Int, mime: String): ByteArray =
        books.session.authorized { token ->
            checkCurrent()
            val headers = mapOf("Authorization" to "Bearer ${transcriber.token}", "X-Audiobookshelf-Token" to token)
            val response = imageHttp.get(transcriber.address + path, headers, limit, mime)
            checkCurrent()
            if (response.status == 401 && !supported(source)) throw IOException("Notation authorization changed")
            if (response.status != 200) throw BooksHttpFailure(response.status)
            if (response.contentType != mime || response.bytes.size !in 1..limit) throw IOException("Invalid notation response")
            response.bytes
        }

    fun load(source: BooksNotationSource): BooksNotationManifest? {
        if (!supported(source)) return null
        val raw = request(source, path(source), BooksNotationManifest.MAX_BYTES, "application/json")
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString()
        return BooksNotationManifest.parse(text, source).also { checkCurrent() }
    }

    fun fetch(manifest: BooksNotationManifest, pngSha256: String): ByteArray {
        val image = requireNotNull(manifest.images[pngSha256])
        if (!supported(manifest.source)) throw IOException("Notation source changed")
        val raw = request(manifest.source, path(manifest.source) + "/${manifest.candidateId}/png/$pngSha256",
            image.size, "image/png")
        RemoteBooksVisuals.verifyPng(image, raw)
        checkCurrent()
        return raw
    }
}
