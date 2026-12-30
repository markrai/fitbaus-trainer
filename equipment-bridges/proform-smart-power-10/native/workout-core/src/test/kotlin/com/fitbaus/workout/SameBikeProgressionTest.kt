// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SameBikeProgressionTest {
    private fun samples(
        hr: Int = 135,
        actual: Boolean = true,
        staleActual: Boolean = false,
        mismatchedPoll: Boolean = false,
        changedLevel: Boolean = false,
        changedRequested: Boolean = false,
        actualOffset: Int = 0,
        unstableHr: Boolean = false,
        reconnect: Boolean = false,
        sparseHr: Boolean = false,
    ): Sequence<SameBikeSample> = sequence {
        for (second in 0L until 430L) {
            val generation = if (reconnect && second >= 360L) "controller:1" else "controller:0"
            val id = "$generation:$second"
            val time = 1000L + second * 1000
            val level = (if (changedLevel && second == 350L) 7 else 6) + actualOffset
            val requestedLevel = if (changedRequested && second == 350L) 7 else 6
            yield(SameBikeSample(second, WorkoutMetric.RPM,
                WorkoutMetricReading(70, if (mismatchedPoll) "$generation:other-$second" else id,
                    time, WorkoutEvidenceSource.CONTROLLER_CADENCE)))
            yield(SameBikeSample(second, WorkoutMetric.WATTS,
                WorkoutMetricReading(87, id, time, WorkoutEvidenceSource.CONTROLLER_REPORTED_WATTS)))
            if (second % 2 == 0L) yield(SameBikeSample(second, WorkoutMetric.RESISTANCE,
                WorkoutMetricReading(requestedLevel, id, time, WorkoutEvidenceSource.CONTROLLER_REQUESTED_LEVEL_READBACK)))
            if (actual && second % 2 == 0L && (!staleActual || second < 310L)) {
                yield(SameBikeSample(second, WorkoutMetric.ACTUAL_RESISTANCE,
                    WorkoutMetricReading(level, id, time, WorkoutEvidenceSource.CONTROLLER_ACTUAL_LEVEL_READBACK)))
            }
            if (!sparseHr || second % 2 == 0L) {
                val bpm = if (unstableHr && second >= 370L) hr + 10 else hr
                yield(SameBikeSample(second, WorkoutMetric.HR,
                    WorkoutMetricReading(bpm, "strap-$second", time, WorkoutEvidenceSource.DIRECT_HR)))
            }
        }
    }

    @Test
    fun matchedIndependentLevelAndSynchronousPowerYieldSteadyWindow() {
        val window = SameBikeProgression.windows(430, samples()).single()
        assertEquals(310L, window.startSecond)
        assertEquals(6, window.resistance)
        assertEquals(87, window.reportedWatts)
        assertEquals(135.0, window.steadyHr)
    }

    @Test
    fun independentlyStableUnequalReadbacksQualifyWithoutAssumingAnOffset() {
        for (offset in listOf(-2, 0, 2, 3, 4)) {
            val window = SameBikeProgression.windows(430, samples(actualOffset = offset)).single()
            assertEquals(6, window.resistance)
            assertEquals(6 + offset, window.actualResistance)
            assertEquals(87, window.reportedWatts)
            assertEquals(135.0, window.steadyHr)
        }
        assertTrue(SameBikeProgression.windows(430, samples(actualOffset = 3, changedLevel = true)).isEmpty())
        assertTrue(SameBikeProgression.windows(430, samples(actualOffset = 3, changedRequested = true)).isEmpty())
        assertTrue(SameBikeProgression.windows(430, samples(actualOffset = 3, staleActual = true)).isEmpty())
    }

    @Test
    fun rejectsMissingStaleOrConflictingEvidenceAndUnstableHr() {
        assertTrue(SameBikeProgression.windows(430, samples(actual = false)).isEmpty())
        assertTrue(SameBikeProgression.windows(430, samples(staleActual = true)).isEmpty())
        assertTrue(SameBikeProgression.windows(430, samples(mismatchedPoll = true)).isEmpty())
        assertTrue(SameBikeProgression.windows(430, samples(changedLevel = true)).isEmpty())
        assertTrue(SameBikeProgression.windows(430, samples(unstableHr = true)).isEmpty())
        assertTrue(SameBikeProgression.windows(430, samples(reconnect = true)).isEmpty())
        assertTrue(SameBikeProgression.windows(430, samples(sparseHr = true)).isEmpty())
    }

    private fun days(hrs: List<Double>): List<SameBikeDay> = hrs.mapIndexed { index, hr ->
        SameBikeDay("2026-12-${(index + 1).toString().padStart(2, '0')}", 6, 87, hr)
    }

    @Test
    fun comparesIndependentDatesOnlyAndNeverPromotesToPrescription() {
        val rows = days(listOf(138.0, 136.0, 137.0, 131.0, 129.0, 125.0))
        val result = requireNotNull(SameBikeProgression.trend(rows))
        assertEquals(137.0, result.baselineHr)
        assertEquals(129.0, result.recentHr)
        assertEquals(-8.0, result.changeBpm)
        assertTrue(result.meaningfulChange)
        assertFalse(result.eligibleForPrescription)
        assertEquals(result, SameBikeProgression.trend((rows + rows).reversed()))
        assertNull(SameBikeProgression.trend(rows.dropLast(1)))
        assertNull(SameBikeProgression.trend(rows.map { it.copy(date = "2026-12-01") }))
        assertNull(SameBikeProgression.trend(rows.mapIndexed { i, day ->
            day.copy(actualResistance = if (i < 3) 8 else 9)
        }))
        val offset = requireNotNull(SameBikeProgression.trend(rows.map { it.copy(actualResistance = 9) }))
        assertEquals(9, offset.actualResistance)
        assertEquals(-8.0, offset.changeBpm)
        assertNull(SameBikeProgression.trend(rows.mapIndexed { i, day ->
            day.copy(reportedWatts = if (i < 3) 87 else 88)
        }))
        assertFalse(requireNotNull(SameBikeProgression.trend(days(
            listOf(135.0, 135.0, 136.0, 134.0, 133.0, 134.0)))).meaningfulChange)
    }

    @Test
    fun earliestEligibleCohortIsNotSelectedForBestImprovement() {
        val original = days(listOf(138.0, 138.0, 138.0, 137.0, 137.0, 137.0))
        val other = original.mapIndexed { i, day -> day.copy(resistance = 8, reportedWatts = 102,
            heartRate = if (i < 3) 150.0 else 130.0) }
        val result = requireNotNull(SameBikeProgression.trend(other + original))
        assertEquals(6, result.resistance)
        assertFalse(result.meaningfulChange)
    }
}
