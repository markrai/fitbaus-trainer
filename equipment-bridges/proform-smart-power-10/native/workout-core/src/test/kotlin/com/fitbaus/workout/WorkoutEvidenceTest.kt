// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WorkoutEvidenceTest {
    private val start = WorkoutTransitions.start("session", "athlete", WorkoutClock(1000, 10000))
    private val buffer = WorkoutEvidenceBuffer()

    private fun reading(value: Int, at: Long, id: String = "source-$at") = WorkoutMetricReading(value, id, at)

    @Test
    fun completedSecondsOnlyAndFirstFreshReadingPerMetric() {
        assertTrue(buffer.observe(start, WorkoutMetric.WATTS, reading(100, 1200), 1400))
        assertFalse(buffer.observe(start, WorkoutMetric.WATTS, reading(200, 1500), 1700))
        assertTrue(buffer.observe(start, WorkoutMetric.HR, reading(130, 1500), 1700))
        assertFalse(buffer.observe(start, WorkoutMetric.WATTS, reading(100, 2200, "source-1200"), 2400))
        assertTrue(buffer.observe(start, WorkoutMetric.WATTS, reading(150, 2200), 2400))
        val checkpoint = WorkoutTransitions.checkpoint(start, WorkoutClock(2500, 11500))
        assertEquals(listOf(100, 130), buffer.completed(checkpoint).map { it.reading.value })
        buffer.committed(checkpoint)
        assertFalse(buffer.observe(checkpoint, WorkoutMetric.WATTS, reading(150, 2200), 2500))
        val finish = WorkoutTransitions.finish(checkpoint, WorkoutClock(3100, 12100))
        assertEquals(listOf(150), buffer.completed(finish).map { it.reading.value })
        buffer.committed(finish)
        assertTrue(buffer.completed(finish).isEmpty())
    }

    @Test
    fun missingStaleFutureInvalidAndPreStartAreNotZero() {
        assertFalse(buffer.observe(start, WorkoutMetric.WATTS, reading(100, 999), 1100))
        assertFalse(buffer.observe(start, WorkoutMetric.WATTS, reading(100, 1100), 3601))
        assertFalse(buffer.observe(start, WorkoutMetric.WATTS, reading(100, 1200), 1100))
        assertFalse(buffer.observe(start, WorkoutMetric.WATTS, reading(5001, 1200), 1200))
        assertFalse(buffer.observe(start, WorkoutMetric.HR, reading(0, 1200), 1200))
        assertTrue(buffer.observe(start, WorkoutMetric.RPM, reading(0, 1200), 1200))
        val finished = WorkoutTransitions.finish(start, WorkoutClock(5000, 14000))
        assertEquals(listOf(0), buffer.completed(finished).map { it.reading.value })
    }

    @Test
    fun pauseAndRecoveryCannotReuseOldSourceOrCountDowntime() {
        assertTrue(buffer.observe(start, WorkoutMetric.HR, reading(123, 1300), 1300))
        val paused = WorkoutTransitions.pause(start, WorkoutClock(1800, 10800))
        assertTrue(buffer.completed(paused).isEmpty())
        buffer.committed(paused)
        assertFalse(buffer.observe(paused, WorkoutMetric.HR, reading(124, 2000), 2000))
        val resumed = WorkoutTransitions.resume(paused, WorkoutClock(9000, 18000))
        assertFalse(buffer.observe(resumed, WorkoutMetric.HR, reading(124, 8999), 9000))
        assertTrue(buffer.observe(resumed, WorkoutMetric.HR, reading(125, 9200), 9200))
        val finished = WorkoutTransitions.finish(resumed, WorkoutClock(10200, 19200))
        assertEquals(2000L, finished.activeMs)
        assertEquals(1L, buffer.completed(finished).single().activeSecond)
    }

    @Test
    fun boundedBufferAndSessionReplacement() {
        repeat(100) {
            val at = 1000L + it * 1000L
            buffer.observe(start, WorkoutMetric.RPM, reading(50, at), at)
        }
        val checkpoint = WorkoutTransitions.checkpoint(start, WorkoutClock(102000, 111000))
        assertEquals(64, buffer.completed(checkpoint).size)
        val other = WorkoutTransitions.start("other", "athlete", WorkoutClock(103000, 112000))
        assertTrue(buffer.observe(other, WorkoutMetric.HR, reading(100, 103100), 103100))
        assertTrue(buffer.completed(checkpoint).isEmpty())
    }

    @Test
    fun descriptiveWorkAndCoverageDoNotInterpolate() {
        val finished = WorkoutTransitions.completed(WorkoutTransitions.finish(start, WorkoutClock(5000, 14000)))
        val stats = WorkoutMetricStats(2, 250, 100, 150)
        val entry = WorkoutHistoryEntry(WorkoutSummary.from(finished), mapOf(WorkoutMetric.WATTS to stats))
        assertEquals(125.0, requireNotNull(stats.mean), 0.000001)
        assertEquals(0.5, stats.coverage(finished.activeMs))
        assertEquals(0.25, requireNotNull(entry.observedWorkKj), 0.000001)
        assertNull(WorkoutHistoryEntry(entry.summary, emptyMap()).observedWorkKj)
    }
}
