package com.fitbaus.bikebridge.host.books

import java.util.LinkedHashMap
import java.util.concurrent.TimeUnit

internal enum class BooksVisualPrefetchResult {
    IDLE, BUSY, STORED, DISCARDED, UNAVAILABLE
}

internal class BooksVisualPrefetch(
    private val manifest: BooksVisualManifest,
    private val fetch: (BooksVisualManifest, String) -> ByteArray,
    private val current: () -> Boolean,
    private val clockMs: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
    private val maxBytes: Int = MAX_CACHE_BYTES,
    private val maxEntries: Int = MAX_CACHE_ENTRIES,
) {
    init {
        require(maxBytes in 1..MAX_CACHE_BYTES && maxEntries in 1..MAX_CACHE_ENTRIES)
        require(!manifest.playbackQualified)
    }

    private val ordered = manifest.occurrences.sortedWith(
        compareBy<BooksVisualOccurrence> { it.earliestMs }.thenBy { it.index })
    private val cache = LinkedHashMap<String, ByteArray>(16, 0.75f, true)
    private val startedMs = clockMs()
    private var usedBytes = 0
    private var generation = 0L
    private var plan = emptyList<String>()
    private var inFlight = false
    private var closed = false

    private data class Work(val generation: Long, val digest: String)

    private fun activeLocked(): Boolean {
        if (closed) return false
        val elapsed = clockMs() - startedMs
        if (elapsed !in 0L until AUTHORIZATION_LEASE_MS || !guardCurrent()) {
            closeLocked()
            return false
        }
        return true
    }

    private fun guardCurrent(): Boolean = try { current() } catch (_: Exception) { false }

    private fun closeLocked() {
        closed = true
        generation++
        plan = emptyList()
        cache.clear()
        usedBytes = 0
    }

    @Synchronized
    fun close() = closeLocked()

    @Synchronized
    fun isActive(): Boolean = activeLocked()

    @Synchronized
    fun updatePosition(positionMs: Long, seek: Boolean = false): List<String> {
        if (!activeLocked()) return emptyList()
        require(positionMs in 0..manifest.durationMs)
        if (seek) generation++
        val end = minOf(positionMs + LOOKAHEAD_MS, manifest.durationMs)
        val selected = LinkedHashSet<String>()
        var bytes = 0
        for (row in ordered) {
            if (row.earliestMs > end) break
            if (row.latestMs <= positionMs || row.pngSha256 in selected) continue
            val image = manifest.images.getValue(row.pngSha256)
            if (image.size > maxBytes - bytes) continue
            selected.add(row.pngSha256)
            bytes += image.size
            if (selected.size == minOf(MAX_PREFETCH_IMAGES, maxEntries)) break
        }
        plan = selected.toList()
        return plan.toList()
    }

    @Synchronized
    fun hasPending(): Boolean = activeLocked() && !inFlight && plan.any { !cache.containsKey(it) }

    @Synchronized
    fun hasCached(digest: String): Boolean = activeLocked() && digest in plan && cache.containsKey(digest)

    @Synchronized
    fun cached(digest: String): ByteArray? {
        if (!activeLocked() || digest !in plan) return null
        return cache[digest]?.copyOf()
    }

    @Synchronized
    fun retainedBytes(): Int = if (activeLocked()) usedBytes else 0

    @Synchronized
    fun retainedCount(): Int = if (activeLocked()) cache.size else 0

    fun prefetchOne(): BooksVisualPrefetchResult {
        val work = synchronized(this) {
            if (!activeLocked()) return BooksVisualPrefetchResult.UNAVAILABLE
            if (inFlight) return BooksVisualPrefetchResult.BUSY
            if (Thread.currentThread().isInterrupted) {
                closeLocked()
                return BooksVisualPrefetchResult.UNAVAILABLE
            }
            val digest = plan.firstOrNull { !cache.containsKey(it) } ?: return BooksVisualPrefetchResult.IDLE
            inFlight = true
            Work(generation, digest)
        }
        try {
            val bytes = fetch(manifest, work.digest)
            RemoteBooksVisuals.verifyPng(manifest.images.getValue(work.digest), bytes)
            synchronized(this) {
                if (!activeLocked()) return BooksVisualPrefetchResult.UNAVAILABLE
                if (Thread.currentThread().isInterrupted) {
                    closeLocked()
                    return BooksVisualPrefetchResult.UNAVAILABLE
                }
                if (generation != work.generation || work.digest !in plan) return BooksVisualPrefetchResult.DISCARDED
                while (cache.size >= maxEntries || bytes.size > maxBytes - usedBytes) {
                    val victim = cache.keys.firstOrNull { it !in plan } ?: cache.keys.first()
                    usedBytes -= cache.remove(victim)!!.size
                }
                cache[work.digest] = bytes.copyOf()
                usedBytes += bytes.size
                return BooksVisualPrefetchResult.STORED
            }
        } catch (error: Exception) {
            if (error is InterruptedException) Thread.currentThread().interrupt()
            synchronized(this) { closeLocked() }
            return BooksVisualPrefetchResult.UNAVAILABLE
        } finally {
            synchronized(this) { inFlight = false }
        }
    }

    companion object {
        const val MAX_CACHE_BYTES = 2 * 1024 * 1024
        const val MAX_CACHE_ENTRIES = 4
        const val MAX_PREFETCH_IMAGES = 3
        const val LOOKAHEAD_MS = 30_000L
        const val AUTHORIZATION_LEASE_MS = 60_000L
    }
}
