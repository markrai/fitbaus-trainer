package com.fitbaus.bikebridge.host.books

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class BooksVisualPrefetchTest {
    private val fixture = BooksVisualTestFixture()
    private val payloads = fixture.payloads
    private val keys = fixture.keys
    private val byDigest = fixture.byDigest
    private var now = 0L
    private var current = true
    private val calls = mutableListOf<String>()
    private val manifest = fixture.manifest()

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
