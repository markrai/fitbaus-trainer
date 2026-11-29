package com.fitbaus.bikebridge.host.books

import java.util.concurrent.TimeUnit
import kotlin.math.abs

internal data class BooksVisualTicket(
    val candidateId: String,
    val occurrence: BooksVisualOccurrence,
    val image: BooksVisualImage,
    internal val scope: Long,
    internal val seek: Long,
)

internal data class BooksVisualHistoryContext(val candidateId: String, val seek: Long, val scope: Long)

internal enum class BooksVisualWorkResult {
    IDLE, BUSY, MANIFEST_READY, IMAGE_READY, DISCARDED, UNAVAILABLE
}

internal class BooksVisualPlayback(
    private val itemId: String,
    private val session: BooksPlaybackSession,
    private val revision: String,
    private val load: () -> BooksVisualManifest?,
    private val fetch: (BooksVisualManifest, String) -> ByteArray,
    private val current: () -> Boolean,
    private val clockMs: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
) {
    init {
        require(BooksIdentifier.isValid(itemId) && BooksVisualManifest.DIGEST.matches(revision))
        require(session.durationMs in 1..BooksTranscript.MAX_TIME_MS)
    }

    private data class Scope(val manifest: BooksVisualManifest, val cache: BooksVisualPrefetch, val serial: Long)
    private var scope: Scope? = null
    private var serial = 0L
    private var seek = 0L
    private var seekGeneration: Long? = null
    private var position: Long? = null
    private var nextAttemptMs = Long.MIN_VALUE
    private var failures = 0
    private var inFlight = false
    private var closed = false

    private fun activeLocked(): Boolean {
        if (closed) return false
        val valid = try { current() } catch (_: Exception) { false }
        if (!valid) closeLocked()
        return valid
    }

    private fun closeLocked() {
        closed = true
        position = null
        retireLocked()
    }

    private fun retireLocked() {
        scope?.cache?.close()
        scope = null
    }

    private fun scopeLocked(): Scope? {
        if (!activeLocked()) return null
        val value = scope ?: return null
        if (!value.cache.isActive()) {
            if (!inFlight) retireLocked()
            return null
        }
        return value
    }

    @Synchronized
    fun close() = closeLocked()

    @Synchronized
    fun advance(state: BooksPlayerState, narrationRevision: String?) {
        if (!activeLocked()) return
        if (state.failed || state.item?.id != itemId || state.session !== session || narrationRevision != revision) {
            closeLocked()
            return
        }
        val next = state.positionMs.coerceIn(0, session.durationMs)
        val previous = position
        val jumped = seekGeneration != null && (seekGeneration != state.seekGeneration ||
            (previous != null && next < previous))
        if (jumped) seek++
        seekGeneration = state.seekGeneration
        position = next
        scopeLocked()?.let { value ->
            value.cache.updatePosition(next.coerceAtMost(value.manifest.durationMs), jumped)
        }
    }

    @Synchronized
    fun preview(): BooksVisualTicket? {
        val value = scopeLocked() ?: return null
        val at = position ?: return null
        var match: BooksVisualOccurrence? = null
        for (row in value.manifest.occurrences) {
            if (at < row.earliestMs || at >= row.latestMs) continue
            if (match != null) return null
            match = row
        }
        val row = match ?: return null
        if (!value.cache.hasCached(row.pngSha256)) return null
        return BooksVisualTicket(value.manifest.candidateId, row,
            value.manifest.images.getValue(row.pngSha256), value.serial, seek)
    }

    @Synchronized
    fun read(ticket: BooksVisualTicket): ByteArray? {
        if (preview() != ticket) return null
        return scope?.cache?.cached(ticket.image.sha256)
    }

    @Synchronized
    fun historyContext(): BooksVisualHistoryContext? {
        val value = scopeLocked() ?: return null
        return BooksVisualHistoryContext(value.manifest.candidateId, seek, value.serial)
    }

    @Synchronized
    fun historyTicket(occurrence: BooksVisualOccurrence, candidateId: String): BooksVisualTicket? {
        val value = scopeLocked() ?: return null
        val at = position ?: return null
        if (value.manifest.candidateId != candidateId || occurrence.earliestMs > at ||
            value.manifest.occurrences.none { it == occurrence }) return null
        return BooksVisualTicket(candidateId, occurrence, value.manifest.images.getValue(occurrence.pngSha256),
            value.serial, seek)
    }

    fun readHistory(ticket: BooksVisualTicket): ByteArray? {
        val value = synchronized(this) {
            if (historyTicket(ticket.occurrence, ticket.candidateId) != ticket || inFlight) return null
            val selected = scope ?: return null
            selected.cache.cached(ticket.image.sha256)?.let { return it }
            inFlight = true
            selected
        }
        try {
            val bytes = fetch(value.manifest, ticket.image.sha256)
            RemoteBooksVisuals.verifyPng(ticket.image, bytes)
            synchronized(this) {
                if (Thread.currentThread().isInterrupted ||
                    historyTicket(ticket.occurrence, ticket.candidateId) != ticket) return null
                return bytes
            }
        } catch (error: Exception) {
            if (error is InterruptedException) Thread.currentThread().interrupt()
            synchronized(this) {
                if (scope === value) {
                    retireLocked()
                    if (activeLocked()) backoffLocked(false)
                }
            }
            return null
        } finally {
            synchronized(this) { inFlight = false }
        }
    }

    private fun backoffLocked(unavailable: Boolean) {
        val delay = if (unavailable) {
            failures = 0
            MAX_RETRY_MS
        } else {
            failures = minOf(failures + 1, 3)
            MIN_RETRY_MS * (1L shl (failures - 1))
        }
        nextAttemptMs = clockMs() + delay
    }

    @Synchronized
    fun hasIllustrations(): Boolean = scopeLocked()?.manifest?.occurrences?.isNotEmpty() == true

    @Synchronized
    fun needsWork(allowImages: Boolean = true): Boolean {
        if (!activeLocked() || position == null || inFlight) return false
        val value = scopeLocked()
        return if (value == null) clockMs() >= nextAttemptMs else allowImages && value.cache.hasPending()
    }

    fun workOne(allowImages: Boolean = true): BooksVisualWorkResult {
        val work = synchronized(this) {
            if (!activeLocked() || position == null) return BooksVisualWorkResult.UNAVAILABLE
            if (inFlight) return BooksVisualWorkResult.BUSY
            if (Thread.currentThread().isInterrupted) return BooksVisualWorkResult.DISCARDED
            val value = scopeLocked()
            if (value == null && clockMs() < nextAttemptMs) return BooksVisualWorkResult.IDLE
            if (value != null && !allowImages) return BooksVisualWorkResult.IDLE
            inFlight = true
            value
        }
        try {
            if (work == null) {
                val manifest = load()
                synchronized(this) {
                    if (!activeLocked() || Thread.currentThread().isInterrupted) return BooksVisualWorkResult.DISCARDED
                    if (manifest == null) {
                        backoffLocked(true)
                        return BooksVisualWorkResult.UNAVAILABLE
                    }
                    require(manifest.itemId == itemId && manifest.revision == revision &&
                        abs(manifest.durationMs - session.durationMs) <= 1000 && !manifest.playbackQualified)
                    val cache = BooksVisualPrefetch(manifest, fetch, current, clockMs)
                    cache.updatePosition(requireNotNull(position).coerceAtMost(manifest.durationMs))
                    scope = Scope(manifest, cache, ++serial)
                    nextAttemptMs = Long.MIN_VALUE
                    return BooksVisualWorkResult.MANIFEST_READY
                }
            }
            val result = work.cache.prefetchOne()
            synchronized(this) {
                if (!activeLocked() || scope !== work) return BooksVisualWorkResult.DISCARDED
                return when (result) {
                    BooksVisualPrefetchResult.STORED -> {
                        failures = 0
                        BooksVisualWorkResult.IMAGE_READY
                    }
                    BooksVisualPrefetchResult.IDLE -> BooksVisualWorkResult.IDLE
                    BooksVisualPrefetchResult.BUSY -> BooksVisualWorkResult.BUSY
                    BooksVisualPrefetchResult.DISCARDED -> BooksVisualWorkResult.DISCARDED
                    BooksVisualPrefetchResult.UNAVAILABLE -> {
                        retireLocked()
                        backoffLocked(false)
                        BooksVisualWorkResult.UNAVAILABLE
                    }
                }
            }
        } catch (error: Exception) {
            if (error is InterruptedException) Thread.currentThread().interrupt()
            synchronized(this) {
                retireLocked()
                if (activeLocked()) backoffLocked(false)
            }
            return BooksVisualWorkResult.UNAVAILABLE
        } finally {
            synchronized(this) { inFlight = false }
        }
    }

    companion object {
        const val MIN_RETRY_MS = 15_000L
        const val MAX_RETRY_MS = 60_000L

        fun remote(itemId: String, session: BooksPlaybackSession, revision: String,
                   transcriber: TranscriberConnection, books: BooksConnection,
                   current: () -> Boolean): BooksVisualPlayback {
            val client = RemoteBooksVisuals(transcriber, books, current = current)
            return BooksVisualPlayback(itemId, session, revision,
                { client.load(itemId, session, revision) }, client::fetch, current)
        }
    }
}
