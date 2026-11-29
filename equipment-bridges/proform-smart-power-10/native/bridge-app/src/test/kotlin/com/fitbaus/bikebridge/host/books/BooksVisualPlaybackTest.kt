package com.fitbaus.bikebridge.host.books

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class BooksVisualPlaybackTest {
    private val fixture = BooksVisualTestFixture()
    private val manifest = fixture.manifest()
    private val revision = manifest.revision
    private val item = BooksItem("book", "Book", "Author", 120.0, 1)
    private val session = BooksPlaybackSession("session", listOf(
        BooksAudioTrack("http://192.168.1.20/api/items/book/file/1", 0, 120_000)), emptyList(), 0)
    private var now = 0L
    private var current = true
    private var loads = 0
    private var requests = 0
    private var nextManifest: BooksVisualManifest? = manifest

    private fun state(position: Long, seek: Long = 0, playing: Boolean = true) =
        BooksPlayerState(item = item, session = session, positionMs = position,
            playing = playing, wantsPlay = playing, seekGeneration = seek)

    private fun newPlayback(fetch: (BooksVisualManifest, String) -> ByteArray = { _, key ->
        requests++
        fixture.byDigest.getValue(key)
    }): BooksVisualPlayback = BooksVisualPlayback(item.id, session, revision,
        { loads++; nextManifest }, fetch, { current }, { now })

    @Test
    fun manifestOnlyDiscoveryKeepsSettingsAvailableWithoutFetchingImages() {
        val playback = newPlayback()
        playback.advance(state(0), revision)
        assertFalse(playback.hasIllustrations())
        assertTrue(playback.needsWork(allowImages = false))
        assertEquals(BooksVisualWorkResult.MANIFEST_READY, playback.workOne(allowImages = false))
        assertTrue(playback.hasIllustrations())
        assertFalse(playback.needsWork(allowImages = false))
        assertEquals(BooksVisualWorkResult.IDLE, playback.workOne(allowImages = false))
        assertEquals(0, requests)
        assertTrue(playback.needsWork())
        assertEquals(BooksVisualWorkResult.IMAGE_READY, playback.workOne())
        assertNotNull(playback.preview())
        now = BooksVisualPrefetch.AUTHORIZATION_LEASE_MS
        assertFalse(playback.hasIllustrations())
        assertTrue(playback.needsWork(allowImages = false))
        nextManifest = fixture.manifest(emptyList())
        assertEquals(BooksVisualWorkResult.MANIFEST_READY, playback.workOne(allowImages = false))
        assertFalse(playback.hasIllustrations())
        assertFalse(playback.needsWork())
        assertEquals(1, requests)
        now += BooksVisualPrefetch.AUTHORIZATION_LEASE_MS
        nextManifest = null
        assertEquals(BooksVisualWorkResult.UNAVAILABLE, playback.workOne(allowImages = false))
        assertFalse(playback.hasIllustrations())
        current = false
        assertFalse(playback.hasIllustrations())
    }

    @Test
    fun workAdmissionAvoidsIdleWorkerTasksAndRespectsRetryDeadline() {
        val playback = newPlayback()
        assertFalse(playback.needsWork())
        playback.advance(state(0), revision)
        assertTrue(playback.needsWork())
        assertEquals(BooksVisualWorkResult.MANIFEST_READY, playback.workOne())
        repeat(3) {
            assertTrue(playback.needsWork())
            assertEquals(BooksVisualWorkResult.IMAGE_READY, playback.workOne())
        }
        assertFalse(playback.needsWork())
        playback.advance(state(50_000, seek = 1), revision)
        assertTrue(playback.needsWork())
        assertEquals(BooksVisualWorkResult.IMAGE_READY, playback.workOne())
        assertFalse(playback.needsWork())
        now = BooksVisualPrefetch.AUTHORIZATION_LEASE_MS
        assertTrue(playback.needsWork())
        nextManifest = null
        assertEquals(BooksVisualWorkResult.UNAVAILABLE, playback.workOne())
        assertFalse(playback.needsWork())
        now += BooksVisualPlayback.MAX_RETRY_MS
        assertTrue(playback.needsWork())
        playback.close()
        assertFalse(playback.needsWork())
    }

    @Test
    fun historyRetrievalRequiresCurrentCandidateAndSeekAndDoesNotChangeLiveTiming() {
        val playback = newPlayback()
        playback.advance(state(0), revision)
        playback.workOne()
        playback.workOne()
        val first = requireNotNull(playback.preview())
        playback.advance(state(2_000), revision)
        assertNull(playback.preview())
        assertNull(playback.read(first))
        val historical = requireNotNull(playback.historyTicket(first.occurrence, first.candidateId))
        assertArrayEquals(fixture.payloads[0], playback.readHistory(historical))
        assertNull(playback.preview())
        assertNull(playback.historyTicket(first.occurrence, "f".repeat(64)))
        assertNull(playback.historyTicket(manifest.occurrences.first { it.earliestMs > 2_000 }, first.candidateId))
        playback.advance(state(2_000, seek = 1), revision)
        assertNull(playback.readHistory(historical))
        now = BooksVisualPrefetch.AUTHORIZATION_LEASE_MS
        assertNull(playback.historyContext())
        assertNull(playback.readHistory(historical))
    }

    @Test
    fun imageIsEligibleOnlyInsideHalfOpenTimingBoundsAndWhenCached() {
        val playback = newPlayback()
        assertEquals(BooksVisualWorkResult.UNAVAILABLE, playback.workOne())
        playback.advance(state(0), revision)
        assertNull(playback.preview())
        assertEquals(BooksVisualWorkResult.MANIFEST_READY, playback.workOne())
        assertNull(playback.preview())
        assertEquals(BooksVisualWorkResult.IMAGE_READY, playback.workOne())
        val first = requireNotNull(playback.preview())
        assertEquals(fixture.keys[0], first.image.sha256)
        assertArrayEquals(fixture.payloads[0], playback.read(first))
        playback.advance(state(999, playing = false), revision)
        assertEquals(first, playback.preview())
        playback.advance(state(1000), revision)
        assertNull(playback.preview())
        assertNull(playback.read(first))
        assertEquals(BooksVisualWorkResult.IMAGE_READY, playback.workOne())
        playback.advance(state(10_000), revision)
        assertEquals(fixture.keys[1], playback.preview()?.image?.sha256)
        playback.advance(state(120_000), revision)
        assertNull(playback.preview())
    }

    @Test
    fun overlappingTimingIntervalsSuppressSelection() {
        nextManifest = fixture.manifest(BooksVisualTestFixture.DEFAULT_INTERVALS.map {
            if (it.first == 1) Triple(1, 500, 1100) else it
        })
        val playback = newPlayback()
        playback.advance(state(0), revision)
        assertEquals(BooksVisualWorkResult.MANIFEST_READY, playback.workOne())
        repeat(2) { assertEquals(BooksVisualWorkResult.IMAGE_READY, playback.workOne()) }
        assertNotNull(playback.preview())
        playback.advance(state(500), revision)
        assertNull(playback.preview())
        playback.advance(state(1000), revision)
        assertEquals(fixture.keys[1], playback.preview()?.image?.sha256)
    }

    @Test
    fun seeksInvalidateTicketsEvenWhenSameImageRemainsEligible() {
        val playback = newPlayback()
        playback.advance(state(0), revision)
        playback.workOne()
        playback.workOne()
        val first = requireNotNull(playback.preview())
        playback.advance(state(0, seek = 1), revision)
        assertNull(playback.read(first))
        val second = requireNotNull(playback.preview())
        assertNotEquals(first, second)
        assertArrayEquals(fixture.payloads[0], playback.read(second))
        playback.advance(state(200, seek = 1), revision)
        playback.advance(state(100, seek = 1), revision)
        assertNull(playback.read(second))
        assertNotNull(playback.preview())
    }

    @Test
    fun leaseExpiryAndReplacementInvalidateTicketAndReloadManifest() {
        val playback = newPlayback()
        playback.advance(state(0), revision)
        playback.workOne()
        playback.workOne()
        val first = requireNotNull(playback.preview())
        now = BooksVisualPrefetch.AUTHORIZATION_LEASE_MS
        assertNull(playback.read(first))
        nextManifest = fixture.manifest(candidate = "e".repeat(64))
        assertEquals(BooksVisualWorkResult.MANIFEST_READY, playback.workOne())
        assertNull(playback.preview())
        assertEquals(BooksVisualWorkResult.IMAGE_READY, playback.workOne())
        assertEquals("e".repeat(64), playback.preview()?.candidateId)
        assertNull(playback.read(first))
        assertEquals(2, loads)
    }

    @Test
    fun unavailableAndFailuresHaveBoundedRetryIntervals() {
        nextManifest = null
        val playback = newPlayback { _, _ -> throw BooksHttpFailure(409) }
        playback.advance(state(0), revision)
        assertEquals(BooksVisualWorkResult.UNAVAILABLE, playback.workOne())
        repeat(4) { assertEquals(BooksVisualWorkResult.IDLE, playback.workOne()) }
        assertEquals(1, loads)
        now = 60_000
        nextManifest = manifest
        assertEquals(BooksVisualWorkResult.MANIFEST_READY, playback.workOne())
        assertEquals(BooksVisualWorkResult.UNAVAILABLE, playback.workOne())
        assertEquals(BooksVisualWorkResult.IDLE, playback.workOne())
        now += 15_000
        assertEquals(BooksVisualWorkResult.MANIFEST_READY, playback.workOne())
        assertEquals(BooksVisualWorkResult.UNAVAILABLE, playback.workOne())
        now += 15_000
        assertEquals(BooksVisualWorkResult.IDLE, playback.workOne())
        now += 15_000
        assertEquals(BooksVisualWorkResult.MANIFEST_READY, playback.workOne())
    }

    @Test
    fun wrongNarrationRevisionOrSessionPermanentlyRetiresBinding() {
        val playback = newPlayback()
        playback.advance(state(0), revision)
        playback.workOne()
        playback.workOne()
        val ticket = requireNotNull(playback.preview())
        playback.advance(state(0), "f".repeat(64))
        assertNull(playback.read(ticket))
        playback.advance(state(0), revision)
        assertEquals(BooksVisualWorkResult.UNAVAILABLE, playback.workOne())
        val another = newPlayback()
        another.advance(state(0).copy(session = BooksPlaybackSession(session.id, session.tracks,
            session.chapters, 0)), revision)
        assertEquals(BooksVisualWorkResult.UNAVAILABLE, another.workOne())
    }

    @Test
    fun oneWorkerAndSeekDiscardOldFetchWithoutBlockingStateUpdates() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val playback = newPlayback { _, key ->
            started.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            fixture.byDigest.getValue(key)
        }
        val executor = Executors.newSingleThreadExecutor()
        try {
            playback.advance(state(0), revision)
            playback.workOne()
            val pending = executor.submit<BooksVisualWorkResult> { playback.workOne() }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertEquals(BooksVisualWorkResult.BUSY, playback.workOne())
            playback.advance(state(0, seek = 1), revision)
            release.countDown()
            assertEquals(BooksVisualWorkResult.DISCARDED, pending.get(5, TimeUnit.SECONDS))
            assertNull(playback.preview())
            assertEquals(BooksVisualWorkResult.IMAGE_READY, playback.workOne())
            assertNotNull(playback.preview())
            current = false
            assertNull(playback.preview())
            assertEquals(BooksVisualWorkResult.UNAVAILABLE, playback.workOne())
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }
}
