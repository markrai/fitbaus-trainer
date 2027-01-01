// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import java.time.LocalDate
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class AerobicPerformanceTest {
    private val day = LocalDate.of(2026, 12, 30)
    private val work = listOf(255L until 900L)
    private fun estimate(hrOffset: Double = 0.0, flat: Boolean = false, pausedGeneration: Boolean = false,
        ranges: List<LongRange> = work, missing: Boolean = false, inverse: Boolean = false): AerobicFit {
        val hr = mutableMapOf<Long, AerobicReading>()
        val watts = mutableMapOf<Long, AerobicReading>()
        val rpm = mutableMapOf<Long, AerobicReading>()
        for (second in 300L until 900L) {
            val minute = (second - 300) / 60
            val heart = if (flat) 130.0 else 112.0 + 4 * minute + hrOffset
            val power = if (inverse) 180 - heart else 2 * heart - 170
            val earlier = second - 45
            val generation = if (pausedGeneration && second >= 600) "run:2" else "run:1"
            hr[second] = AerobicReading(heart, second * 1000, "strap-$second")
            watts[earlier] = AerobicReading(power, earlier * 1000, "$generation:$earlier")
            if (!missing || minute < 3) rpm[earlier] = AerobicReading(75.0, earlier * 1000, "$generation:$earlier")
        }
        return AerobicPerformance.estimate(day, true, ranges, hr, watts, rpm)
    }

    @Test
    fun interpolatesKnownLaggedRelationshipWithoutASecondPass() {
        val ride = requireNotNull(estimate().ride)
        assertEquals(90.0, ride.watts, 0.000001)
        assertEquals(10, ride.minutes)
        assertEquals(600, ride.pairedSeconds)
        assertEquals(75.0, ride.meanCadence)
        assertEquals(1.0, ride.fitR2, 0.000001)
        assertEquals(0.0, ride.rmseWatts, 0.000001)
        assertTrue(ride.freestyle)
    }

    @Test
    fun rejectsUnsupportedReferenceSparseCadenceContinuityAndInverseFit() {
        assertNull(estimate(hrOffset = 30.0).ride)
        assertNull(estimate(flat = true).ride)
        assertNull(estimate(pausedGeneration = true).ride)
        assertNull(estimate(missing = true).ride)
        assertNull(estimate(inverse = true).ride)
        assertNull(estimate(ranges = listOf(300L until 500L)).ride)
    }

    @Test
    fun laterWorkCanSupportTheSameReferenceWithoutExtrapolation() {
        val hr = mutableMapOf<Long, AerobicReading>()
        val watts = mutableMapOf<Long, AerobicReading>()
        val rpm = mutableMapOf<Long, AerobicReading>()
        for (second in 1500L until 2100L) {
            val heart = 110.0 + 4 * ((second - 1500) / 60)
            val earlier = second - 45
            hr[second] = AerobicReading(heart, second * 1000, "strap-$second")
            watts[earlier] = AerobicReading(2 * heart - 170, earlier * 1000, "run:1:$earlier")
            rpm[earlier] = AerobicReading(70.0, earlier * 1000, "run:1:$earlier")
        }
        val fit = AerobicPerformance.estimate(day, true, listOf(1455L until 2100L), hr, watts, rpm)
        assertEquals(90.0, requireNotNull(fit.ride).watts, 0.000001)
        assertEquals(10, fit.ride!!.minutes)
        val split = AerobicPerformance.estimate(day, true,
            listOf(1455L until 1740L, 1800L until 2100L), hr, watts, rpm)
        assertEquals(90.0, requireNotNull(split.ride).watts, 0.000001)
        assertTrue(split.ride!!.pairedSeconds < fit.ride!!.pairedSeconds)
    }

    @Test
    fun realPauseChangesBothGenerationsButDoesNotInvalidateSeparateSafeSegments() {
        val hr = mutableMapOf<Long, AerobicReading>()
        val watts = mutableMapOf<Long, AerobicReading>()
        val rpm = mutableMapOf<Long, AerobicReading>()
        val pauseSecond = 1483L
        fun received(second: Long) = second * 1000 + if (second >= pauseSecond) 11_600 else 0
        fun generation(second: Long) = if (second >= pauseSecond) 2 else 1
        for (second in 0L until 2274L) {
            val heart = 110.0 + ((second - 300).coerceAtLeast(0) / 60)
            val later = second + AerobicPerformance.lagSeconds
            val laterHeart = 110.0 + ((later - 300).coerceAtLeast(0) / 60)
            hr[second] = AerobicReading(heart, received(second), "strap" + generation(second) + "-$second")
            val id = "run:" + generation(second) + ":$second"
            watts[second] = AerobicReading(2 * laterHeart - 170, received(second), id)
            rpm[second] = AerobicReading(70.0, received(second), id)
        }
        val safe = ProgressionContinuity.safeRanges(watts, rpm)
        assertEquals(listOf(60L..1482L, 1543L..2273L), safe)
        val ranges = ProgressionContinuity.intersect(listOf(300L until 2154L), safe)
        val ride = requireNotNull(AerobicPerformance.estimate(day, true, ranges, hr, watts, rpm).ride)
        assertEquals(90.0, ride.watts, 0.000001)
        assertTrue(ride.minutes >= 25)
        assertTrue(ride.pairedSeconds < 1800)
        val unsplit = AerobicPerformance.estimate(day, true, listOf(300L until 2154L), hr, watts, rpm)
        assertNull(unsplit.ride)
        assertEquals("Telemetry continuity changed within work segment", unsplit.reason)
    }

    @Test
    fun doesNotJoinPartialMinutesAcrossSeparateWorkSegments() {
        val result = estimate(ranges = listOf(255L..619L, 621L..899L))
        val ride = requireNotNull(result.ride)
        assertEquals(9, ride.minutes)
        assertEquals(534, ride.pairedSeconds)
    }

    @Test
    fun partialWorkCanQualifyWithoutFillingMissingMinutes() {
        val ride = requireNotNull(estimate(ranges = listOf(255L until 660L)).ride)
        assertEquals(6, ride.minutes)
        assertEquals(360, ride.pairedSeconds)
    }
}
