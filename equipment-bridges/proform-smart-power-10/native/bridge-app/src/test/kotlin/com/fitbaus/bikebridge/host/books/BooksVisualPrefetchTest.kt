package com.fitbaus.bikebridge.host.books

import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

class BooksVisualPrefetchTest {
    private val payloads = (1..5).map { png(it) }
    private val keys = payloads.map(::sha)
    private val byDigest = keys.zip(payloads).toMap()
    private var now = 0L
    private var current = true
    private val calls = mutableListOf<String>()
    private val manifest = manifest()

    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun png(color: Int): ByteArray {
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
        DeflaterOutputStream(pixels).use { it.write(byteArrayOf(0, color.toByte(), 0, 0, -1)) }
        chunk("IHDR", header.toByteArray())
        chunk("IDAT", pixels.toByteArray())
        chunk("IEND", byteArrayOf())
        return output.toByteArray()
    }

    private fun manifest(): BooksVisualManifest {
        val images = JSONArray()
        for (digest in keys.sorted()) {
            images.put(JSONObject().put("png_sha256", digest).put("width", 1).put("height", 1)
                .put("size", byDigest.getValue(digest).size))
        }
        val rows = JSONArray()
        val intervals = listOf(
            Triple(2, 20_000, 21_000), Triple(0, 0, 1_000), Triple(1, 10_000, 11_000),
            Triple(0, 12_000, 13_000), Triple(3, 50_000, 51_000), Triple(4, 90_000, 91_000))
        for ((index, interval) in intervals.withIndex()) {
            rows.put(JSONObject().put("occurrence_index", index).put("png_sha256", keys[interval.first])
                .put("earliest_ms", interval.second).put("latest_ms", interval.third).put("method", "within_exact_cue"))
        }
        val value = JSONObject().put("schema", "fitbaus.visual-manifest/v1")
            .put("state", "staged_preview").put("available", true).put("source_id", "home").put("item_id", "book")
            .put("audio_revision", "a".repeat(64)).put("candidate_id", "b".repeat(64))
            .put("duration_ms", 120_000).put("profile", "large-v3").put("file_id", "42")
            .put("epub_sha256", "c".repeat(64)).put("transcript_sha256", "d".repeat(64))
            .put("render_policy", "static-rgba-png/v2").put("timing_policy", "exact-anchor-bounds/v2")
            .put("edition_verified", false).put("render_qualified", false).put("playback_qualified", false)
            .put("images", images).put("occurrences", rows).put("summary", JSONObject()
                .put("candidate_count", rows.length()).put("unique_png_count", images.length())
                .put("withheld_count", 0).put("withheld_reasons", JSONObject()))
        return requireNotNull(BooksVisualManifest.parse(value.toString(), "home", "book", "a".repeat(64), 120_000))
    }

    private fun newCache(maxBytes: Int = BooksVisualPrefetch.MAX_CACHE_BYTES,
                      maxEntries: Int = BooksVisualPrefetch.MAX_CACHE_ENTRIES,
                      fetch: (BooksVisualManifest, String) -> ByteArray = { value, digest ->
                          assertSame(manifest, value)
                          calls.add(digest)
                          byDigest.getValue(digest)
                      }): BooksVisualPrefetch =
        BooksVisualPrefetch(manifest, fetch, { current }, { now }, maxBytes, maxEntries)

    @Test
    fun prioritizesTimeNotEbookOrderAndDeduplicatesWithinBoundedLookahead() {
        val cache = newCache()
        assertEquals(BooksVisualPrefetchResult.IDLE, cache.prefetchOne())
        assertEquals(listOf(keys[0], keys[1], keys[2]), cache.updatePosition(0))
        repeat(3) { assertEquals(BooksVisualPrefetchResult.STORED, cache.prefetchOne()) }
        assertEquals(BooksVisualPrefetchResult.IDLE, cache.prefetchOne())
        assertEquals(keys.take(3), calls)
        assertEquals(listOf(keys[1], keys[0], keys[2]), cache.updatePosition(1_000))
        assertEquals(BooksVisualPrefetchResult.IDLE, cache.prefetchOne())
        assertArrayEquals(payloads[0], cache.cached(keys[0]))
        assertNull(cache.cached(keys[3]))
        assertEquals(emptyList<String>(), cache.updatePosition(120_000))
        assertEquals(BooksVisualPrefetchResult.IDLE, cache.prefetchOne())
        assertNull(cache.cached(keys[0]))
    }

    @Test
    fun byteBudgetAndEntryBudgetPreventPrefetchThrashing() {
        val budget = payloads[0].size + payloads[1].size
        val cache = newCache(maxBytes = budget)
        assertEquals(keys.take(2), cache.updatePosition(0))
        repeat(2) { assertEquals(BooksVisualPrefetchResult.STORED, cache.prefetchOne()) }
        assertEquals(BooksVisualPrefetchResult.IDLE, cache.prefetchOne())
        assertTrue(cache.retainedBytes() <= budget)
        assertEquals(2, cache.retainedCount())
        cache.updatePosition(50_000, seek = true)
        assertEquals(BooksVisualPrefetchResult.STORED, cache.prefetchOne())
        assertTrue(cache.retainedBytes() <= budget)
        assertTrue(cache.retainedCount() <= 2)
        assertArrayEquals(payloads[3], cache.cached(keys[3]))
        cache.updatePosition(0, seek = true)
        assertEquals(BooksVisualPrefetchResult.STORED, cache.prefetchOne())
        assertEquals(BooksVisualPrefetchResult.IDLE, cache.prefetchOne())
        assertEquals(listOf(keys[0], keys[1], keys[3], keys[0]), calls)
        assertTrue(cache.retainedBytes() <= budget)
        val one = newCache(maxEntries = 1)
        assertEquals(listOf(keys[0]), one.updatePosition(0))
        assertEquals(BooksVisualPrefetchResult.STORED, one.prefetchOne())
        assertEquals(1, one.retainedCount())
        assertEquals(BooksVisualPrefetchResult.IDLE, one.prefetchOne())
    }

    @Test
    fun cachedBytesCannotBeMutatedByCallerOrFetcher() {
        val returned = payloads[0].clone()
        val cache = newCache { _, _ -> returned }
        cache.updatePosition(0)
        assertEquals(BooksVisualPrefetchResult.STORED, cache.prefetchOne())
        returned[0] = 0
        val copy = requireNotNull(cache.cached(keys[0]))
        copy[0] = 0
        assertArrayEquals(payloads[0], cache.cached(keys[0]))
    }

    @Test
    fun expiryAndSessionChangeClearAllRetainedBytes() {
        val cache = newCache()
        cache.updatePosition(0)
        assertEquals(BooksVisualPrefetchResult.STORED, cache.prefetchOne())
        now = BooksVisualPrefetch.AUTHORIZATION_LEASE_MS - 1
        assertNotNull(cache.cached(keys[0]))
        now++
        assertNull(cache.cached(keys[0]))
        assertEquals(0, cache.retainedBytes())
        assertFalse(cache.isActive())
        assertEquals(BooksVisualPrefetchResult.UNAVAILABLE, cache.prefetchOne())
        val next = newCache()
        next.updatePosition(0)
        assertEquals(BooksVisualPrefetchResult.STORED, next.prefetchOne())
        current = false
        assertNull(next.cached(keys[0]))
        assertEquals(0, next.retainedCount())
        current = true
        assertFalse(next.isActive())
    }

    @Test
    fun corruptOrRejectedFetchInvalidatesScopeRatherThanServingOldImages() {
        val cache = newCache { _, digest ->
            if (digest == keys[0]) payloads[0] else throw BooksHttpFailure(409)
        }
        cache.updatePosition(0)
        assertEquals(BooksVisualPrefetchResult.STORED, cache.prefetchOne())
        assertEquals(BooksVisualPrefetchResult.UNAVAILABLE, cache.prefetchOne())
        assertNull(cache.cached(keys[0]))
        assertEquals(0, cache.retainedBytes())
        val corrupt = newCache { _, _ -> payloads[0].clone().apply { this[lastIndex] = 1 } }
        corrupt.updatePosition(0)
        assertEquals(BooksVisualPrefetchResult.UNAVAILABLE, corrupt.prefetchOne())
        assertFalse(corrupt.isActive())
    }

    @Test
    fun oneInFlightAndSeekDiscardsEvenMatchingOldWork() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val cache = newCache { _, digest ->
            started.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            byDigest.getValue(digest)
        }
        val executor = Executors.newSingleThreadExecutor()
        try {
            cache.updatePosition(0)
            val pending = executor.submit<BooksVisualPrefetchResult> { cache.prefetchOne() }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertEquals(BooksVisualPrefetchResult.BUSY, cache.prefetchOne())
            cache.updatePosition(0, seek = true)
            release.countDown()
            assertEquals(BooksVisualPrefetchResult.DISCARDED, pending.get(5, TimeUnit.SECONDS))
            assertNull(cache.cached(keys[0]))
            assertEquals(BooksVisualPrefetchResult.STORED, cache.prefetchOne())
            assertArrayEquals(payloads[0], cache.cached(keys[0]))
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun closingDuringFetchRejectsLateCompletionAndCannotReopen() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val cache = newCache { _, digest ->
            started.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            byDigest.getValue(digest)
        }
        val executor = Executors.newSingleThreadExecutor()
        try {
            cache.updatePosition(0)
            val pending = executor.submit<BooksVisualPrefetchResult> { cache.prefetchOne() }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            cache.close()
            assertEquals(0, cache.retainedCount())
            release.countDown()
            assertEquals(BooksVisualPrefetchResult.UNAVAILABLE, pending.get(5, TimeUnit.SECONDS))
            assertNull(cache.cached(keys[0]))
            assertEquals(emptyList<String>(), cache.updatePosition(0))
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun cannotConfigureBeyondPhysicalBudget() {
        assertThrows(IllegalArgumentException::class.java) { newCache(maxBytes = BooksVisualPrefetch.MAX_CACHE_BYTES + 1) }
        assertThrows(IllegalArgumentException::class.java) { newCache(maxEntries = BooksVisualPrefetch.MAX_CACHE_ENTRIES + 1) }
    }
}
