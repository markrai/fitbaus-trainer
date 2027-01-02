// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class AthleteProgressionServiceTest {
    private val first = AthleteScope("a", "first")
    private val second = AthleteScope("b", "second")
    private fun data(count: Int) = HistoricalProgression(count, emptyList(), emptyList(), 0,
        null, null, null, emptyMap(), 0, emptyMap(), true)

    @Test
    fun sameScopeReusesOneCalculatedSnapshotUntilInvalidated() {
        val reads = AtomicInteger()
        val selected = AtomicReference(first)
        AthleteProgressionService({ it == selected.get() }, { data(reads.incrementAndGet()) }, { 123L }).use { service ->
            assertNull(service.current(first))
            val snapshot = service.read(first)
            assertEquals(1, snapshot.schemaVersion)
            assertEquals(HistoricalProgressionPolicy.algorithm, snapshot.algorithm)
            assertEquals(123L, snapshot.generatedWallMs)
            assertSame(snapshot, service.read(first))
            assertSame(snapshot, service.current(first))
            assertEquals(1, reads.get())
            service.invalidate()
            assertNull(service.current(first))
            val next = service.read(first)
            assertEquals(2, next.progression.rides)
            assertTrue(next.revision > snapshot.revision)
            selected.set(second)
            assertNull(service.current(first))
            assertThrows(IllegalStateException::class.java) { service.read(first) }
            val other = service.read(second)
            assertEquals(second, other.scope)
            assertNull(service.current(first))
            selected.set(first.copy(token = "returned"))
            assertNull(service.current(selected.get()))
            assertEquals(4, service.read(selected.get()).progression.rides)
        }
    }

    @Test
    fun concurrentConsumersShareWorkAndCancelledWaiterDoesNotCancelCalculation() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val consumers = Executors.newFixedThreadPool(2)
        try {
            AthleteProgressionService({ it == first }, {
                calls.incrementAndGet()
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                data(1)
            }).use { service ->
                val abandoned = consumers.submit<AthleteProgressionSnapshot> { service.read(first) }
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                val survivor = consumers.submit<AthleteProgressionSnapshot> { service.read(first) }
                assertTrue(abandoned.cancel(true))
                release.countDown()
                val value = survivor.get(5, TimeUnit.SECONDS)
                assertSame(value, service.current(first))
                assertEquals(1, calls.get())
            }
        } finally {
            release.countDown()
            consumers.shutdownNow()
        }
    }

    @Test
    fun invalidationFencesRunningWorkAndFailureAllowsRetry() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val consumer = Executors.newSingleThreadExecutor()
        try {
            AthleteProgressionService({ it == first }, {
                val call = calls.incrementAndGet()
                if (call == 1) {
                    entered.countDown()
                    try { release.await(5, TimeUnit.SECONDS) } catch (_: InterruptedException) { }
                }
                if (call == 2) error("read failed")
                data(call)
            }).use { service ->
                val stale = consumer.submit<AthleteProgressionSnapshot> { service.read(first) }
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                service.invalidate()
                release.countDown()
                assertThrows(java.util.concurrent.ExecutionException::class.java) { stale.get(5, TimeUnit.SECONDS) }
                assertNull(service.current(first))
                assertThrows(IllegalStateException::class.java) { service.read(first) }
                assertNull(service.current(first))
                assertEquals(3, service.read(first).progression.rides)
            }
        } finally {
            release.countDown()
            consumer.shutdownNow()
        }
    }

    @Test
    fun closingServiceRejectsFurtherReads() {
        val service = AthleteProgressionService({ true }, { data(1) })
        service.read(first)
        service.close()
        assertNull(service.current(first))
        assertThrows(IllegalStateException::class.java) { service.read(first) }
    }

    @Test
    fun runtimeOwnsCacheAndHistoryMutationsInvalidateWithoutDashboardResume() {
        val host = File("src/main/kotlin/com/fitbaus/bikebridge/host")
        val runtime = host.resolve("NativeWorkoutRuntime.kt").readText()
        val profile = host.resolve("AthleteProfileActivity.kt").readText()
        val load = runtime.substringAfter("private val progressionService = AthleteProgressionService(")
            .substringBefore("private var preferredWorkout")
        assertTrue(load.contains("db.readForAthlete(scope.athleteId) {"))
        assertTrue(load.contains("val progression = db.historicalProgression(detailed = true)"))
        assertTrue(load.contains("progression.copy("))
        assertTrue(load.contains("vo2 = progression.vo2.copy(manual = HistoricalVo2Projection.manual(db.loadAthleteProfile()))"))
        assertTrue(load.contains("hrv = HrvProgression.build(db.preWorkoutHrvHistory(scope.athleteId))"))
        assertTrue(load.indexOf("db.readForAthlete(scope.athleteId) {") in
            0 until load.indexOf("val progression = db.historicalProgression(detailed = true)"))
        assertTrue(load.contains("finally { db.close() }"))
        assertTrue(runtime.contains("if (previous != athlete.id) invalidateProgression()"))
        assertTrue(runtime.substringAfter("fun importHistory(").substringBefore("fun controllerWorkoutView(")
            .contains("invalidateProgression()"))
        assertTrue(runtime.substringAfter("fun deleteHistory(").substringBefore("fun history(")
            .contains("invalidateProgression()"))
        assertTrue(runtime.contains("previous.session?.status != WorkoutStatus.COMPLETED))\n            invalidateProgression()"))
        assertTrue(runtime.contains("progressionService.close()"))
        assertTrue(profile.substringAfter("private fun confirmEquipment()").substringBefore("private fun showSameBike(")
            .contains("runtime?.invalidateProgression()"))
        assertTrue(profile.substringAfter("private fun confirmHistoryClaim()").substringBefore("private fun renderHistoricalOverview(")
            .contains("runtime?.invalidateProgression()"))
        val progression = host.resolve("AthleteProgressionActivity.kt").readText()
        assertFalse(profile.contains("runtime.readProgression(scope)"))
        assertFalse(profile.contains("runtime.requestProgression(scope)"))
        assertTrue(progression.contains("runtime.requestProgression(scope)"))
        assertTrue(progression.contains("runtime.currentProgression(scope)"))
        assertFalse(progression.contains("db.historicalProgression(detailed = true)"))
        assertFalse(profile.contains("db.historicalProgression(detailed = true)"))
        assertFalse(host.resolve("NativeWorkoutPanel.kt").readText().contains("invalidateProgression()"))
    }
}
