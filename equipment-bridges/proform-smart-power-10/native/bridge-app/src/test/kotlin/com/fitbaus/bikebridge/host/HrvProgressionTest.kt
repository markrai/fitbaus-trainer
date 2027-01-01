// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneOffset

class HrvProgressionTest {
    private val start = LocalDate.of(2026, 12, 1).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
    private fun row(day: Int, value: Double = 40.0, offset: Long = 0L,
        algorithm: String = PreWorkoutHrvCapture.ALGORITHM) =
        StoredPreWorkoutHrv(start + day * 86_400_000L + offset, value, 75.0, 60_000.0, 75, 74, 0, algorithm)

    @Test
    fun priorBaselineDoesNotIncludeLatestAndUsesFirstOfEachDay() {
        val rows = (0..9).map { row(it) } + listOf(row(10, 60.0), row(10, 20.0, 1000))
        val result = HrvProgression.build(rows.reversed())
        assertEquals(12, result.observations.size)
        assertEquals(11, result.daily.size)
        assertEquals(60.0, result.daily.last().observation.rmssdMs)
        assertEquals(10, result.baseline.days)
        assertEquals(40.0, requireNotNull(result.baseline.lowerMs), 0.000001)
        assertEquals(40.0, requireNotNull(result.baseline.upperMs), 0.000001)
        assertEquals("above", result.baseline.comparison)
        assertEquals(7, result.daily.last().rollingDays)
        assertEquals(kotlin.math.exp((6 * kotlin.math.ln(40.0) + kotlin.math.ln(60.0)) / 7),
            requireNotNull(result.daily.last().rollingMs), 0.000001)
    }

    @Test
    fun noBaselineFromSparseOldUnsupportedOrZeroReadings() {
        val result = HrvProgression.build((0..9).map { row(it) } +
            listOf(row(40, 0.0), row(41, 45.0), row(41, 70.0, algorithm = "other"), row(42, Double.NaN)))
        assertEquals(12, result.daily.size)
        assertEquals(0, result.baseline.days)
        assertNull(result.baseline.lowerMs)
        assertNull(result.daily.last().rollingMs)
        assertEquals("insufficient", result.baseline.comparison)
    }

    @Test
    fun zeroDoesNotBecomeLogarithmicReadinessClassification() {
        val result = HrvProgression.build((0..9).map { row(it) } + row(10, 0.0))
        assertEquals(10, result.baseline.days)
        assertEquals("unclassified", result.baseline.comparison)
        assertEquals(0.0, result.daily.last().observation.rmssdMs)
    }

    @Test
    fun emptyEvidenceStaysEmpty() {
        val result = HrvProgression.build(emptyList())
        assertTrue(result.daily.isEmpty())
        assertTrue(result.observations.isEmpty())
        assertNull(result.baseline.upperMs)
    }
}
