package com.fitbaus.bikebridge.host.books

import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer

internal data class BooksNotationLoad(val manifest: BooksNotationManifest?, val pending: Boolean = false)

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

    private fun capabilities(source: BooksNotationSource): TranscriberCapabilities? {
        checkCurrent()
        val caps = transcriber.test(http)
        checkCurrent()
        return caps.takeIf { it.sourceId == source.sourceId &&
            it.sourceUrl?.trimEnd('/') == books.address.trimEnd('/') &&
            it.maxWindowMs.toLong() == RemoteBooksTranscript.WINDOW_MS }
    }

    private fun supported(source: BooksNotationSource, local: Boolean): Boolean {
        val caps = capabilities(source) ?: return false
        return if (local) caps.jobNotationPreviewApi && source.jobId != null
            else caps.notationPreviewApi && source.stagedEligible
    }

    private fun path(source: BooksNotationSource, local: Boolean): String =
        if (local) "/v1/jobs/${requireNotNull(source.jobId)}/notation/${source.windowSha256}"
        else "/v1/items/${source.itemId}/notation/${source.revision}/${source.startMs}"

    private fun request(source: BooksNotationSource, local: Boolean, path: String, limit: Int, mime: String): ByteArray =
        books.session.authorized { token ->
            checkCurrent()
            val headers = mapOf("Authorization" to "Bearer ${transcriber.token}", "X-Audiobookshelf-Token" to token)
            val response = imageHttp.get(transcriber.address + path, headers, limit, mime)
            checkCurrent()
            if (response.status == 401 && !supported(source, local)) throw IOException("Notation authorization changed")
            if (response.status != 200) throw BooksHttpFailure(response.status)
            if (response.contentType != mime || response.bytes.size !in 1..limit) throw IOException("Invalid notation response")
            response.bytes
        }

    fun load(source: BooksNotationSource): BooksNotationManifest? = loadState(source).manifest

    fun loadState(source: BooksNotationSource): BooksNotationLoad {
        val caps = capabilities(source) ?: run {
            BooksNotationDiagnostics.report("capability_mismatch window=${source.startMs}")
            return BooksNotationLoad(null)
        }
        if (caps.notationPreviewApi && source.stagedEligible) {
            val staged = loadManifest(source, local = false)
            if (staged != null) return BooksNotationLoad(staged)
        }
        if (!caps.jobNotationPreviewApi || source.jobId == null) {
            BooksNotationDiagnostics.report("no_notation_route window=${source.startMs}")
            return BooksNotationLoad(null)
        }
        val manifest = loadManifest(source, local = true)
        return BooksNotationLoad(manifest, pending = manifest == null)
    }

    private fun loadManifest(source: BooksNotationSource, local: Boolean): BooksNotationManifest? {
        val kind = if (local) "local" else "staged"
        var phase = "http"
        try {
            val raw = request(source, local, path(source, local), BooksNotationManifest.MAX_BYTES, "application/json")
            phase = "parse"
            val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString()
            val manifest = if (local) BooksNotationManifest.parseLocal(text, source)
                else BooksNotationManifest.parse(text, source)
            checkCurrent()
            BooksNotationDiagnostics.report("manifest window=${source.startMs} kind=$kind " +
                "state=${if (manifest != null) "ready" else if (local) "pending" else "unavailable"} " +
                "annotations=${manifest?.annotations?.size ?: 0} images=${manifest?.images?.size ?: 0}")
            return manifest
        } catch (error: Exception) {
            if (error !is InterruptedIOException || error is java.net.SocketTimeoutException) {
                BooksNotationDiagnostics.report("manifest_failed window=${source.startMs} kind=$kind phase=$phase " +
                    "reason=${BooksNotationDiagnostics.failure(error)}")
            }
            throw error
        }
    }

    fun fetch(manifest: BooksNotationManifest, pngSha256: String): ByteArray {
        val image = requireNotNull(manifest.images[pngSha256])
        if (!supported(manifest.source, manifest.local)) throw IOException("Notation source changed")
        val raw = request(manifest.source, manifest.local, path(manifest.source, manifest.local) + "/${manifest.candidateId}/png/$pngSha256",
            image.size, "image/png")
        RemoteBooksVisuals.verifyPng(image, raw)
        checkCurrent()
        return raw
    }
}
