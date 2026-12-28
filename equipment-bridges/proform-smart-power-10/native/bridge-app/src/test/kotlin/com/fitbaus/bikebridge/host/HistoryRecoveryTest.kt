// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.FinishReason
import com.fitbaus.workout.WorkoutMetric
import com.fitbaus.workout.WorkoutSummary
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HistoryRecoveryTest {
    @Test
    fun recordedCooldownUsesItsStartRatherThanWorkoutPeak() {
        val collector = RecoveryCollector(500, RecoveryBoundary(300), false, false)
        collector.observe(WorkoutMetric.HR, 150, 190.0)
        collector.observe(WorkoutMetric.HR, 300, 152.0)
        collector.observe(WorkoutMetric.HR, 360, 131.0)
        collector.observe(WorkoutMetric.HR, 420, 118.0)
        collector.observe(WorkoutMetric.HR, 421, 0.0)
        val result = collector.result()
        assertEquals(RecoveryObservation(0, 152.0), result.baseline)
        assertEquals(listOf(21.0, 34.0), result.readings.map { it.drop })
        assertEquals(listOf(60L, 120L), result.readings.map { it.observation.second })
        assertFalse(result.trace)
    }

    @Test
    fun truncatedCooldownDoesNotInventTwoMinuteRecovery() {
        val collector = RecoveryCollector(390, RecoveryBoundary(300), false, true)
        collector.observe(WorkoutMetric.HR, 299, 150.0)
        collector.observe(WorkoutMetric.HR, 362, 130.0)
        collector.observe(WorkoutMetric.HR, 420, 110.0)
        val result = collector.result()
        assertEquals(listOf(60L), result.readings.map { it.targetSecond })
        assertEquals(62L, result.readings.single().observation.second)
        assertTrue(result.timingCaution)
    }

    @Test
    fun sparseTraceIsSeparateAndOneSampleCannotRepresentBothMilestones() {
        val collector = RecoveryCollector(500, RecoveryBoundary(300), false, false)
        collector.observe(WorkoutMetric.HR, 300, 152.0, trace = true)
        collector.observe(WorkoutMetric.HR, 390, 125.0, trace = true)
        collector.observe(WorkoutMetric.HR, 300, 155.0)
        val result = collector.result()
        assertTrue(result.trace)
        assertEquals(152.0, result.baseline?.bpm)
        assertEquals(1, result.readings.size)
        assertEquals(27.0, result.readings.single().drop)
        assertEquals(90L, result.readings.single().observation.second)
    }

    @Test
    fun noBaselineOrMissingBoundaryLeavesRecoveryUnavailable() {
        val collector = RecoveryCollector(500, RecoveryBoundary(300), false, false)
        collector.observe(WorkoutMetric.HR, 360, 130.0)
        assertTrue(collector.result().readings.isEmpty())
        assertNull(collector.result().baseline)
        val absent = RecoveryCollector(500, null, false, false)
        assertNull(absent.result().boundary)
    }

    @Test
    fun estimatedFreestyleUsesSustainedObservedPowerAndResistance() {
        fun ride(rebound: Boolean, hasResistance: Boolean): HistoryRecovery {
            val collector = RecoveryCollector(480, null, true, false)
            for (second in 0L until 480L) {
                val working = second < 300 || (rebound && second >= 390)
                collector.observe(WorkoutMetric.WATTS, second, if (working) 160.0 else 75.0)
                if (hasResistance && second % 4 == 0L) {
                    collector.observe(WorkoutMetric.RESISTANCE, second, if (working) 8.0 else 3.0)
                }
                collector.observe(WorkoutMetric.HR, second, if (second < 300) 150.0 else 150.0 - (second - 300) / 6.0)
            }
            return collector.result()
        }
        val result = ride(false, true)
        assertTrue(result.boundary?.estimated == true)
        assertEquals(300L, result.boundary?.second)
        assertEquals(listOf(10.0, 20.0), result.readings.map { it.drop })
        assertNull(ride(true, true).boundary)
        assertNull(ride(false, false).boundary)
    }

    @Test
    fun historicalBoundariesUseExplicitVersionedEvidenceAndRejectConflicts() {
        val vo2 = mapOf("schema_version" to 2L, "cooldown_start_active_sec" to 300L)
        val phase = mapOf("kind" to "cooldown", "activeStartSec" to 300L, "completedDurationSec" to 120L)
        val response = mapOf("schemaVersion" to 1L, "sessionId" to "ride", "athleteId" to "athlete",
            "phases" to listOf(phase))
        val summary = mapOf("athlete_id" to "athlete", "vo2_evidence" to vo2, "workout_response" to response)
        assertEquals(RecoveryBoundary(300), HistoryRecoveryBoundary.imported(summary, "ride", 450))
        assertEquals(RecoveryBoundary(300),
            HistoryRecoveryBoundary.imported(summary - "vo2_evidence", "ride", 450))
        assertNull(HistoryRecoveryBoundary.imported(summary - "vo2_evidence", "other", 450))
        assertNull(HistoryRecoveryBoundary.imported(summary, "ride", 300))
        assertNull(HistoryRecoveryBoundary.imported(summary + ("vo2_evidence" to
            (vo2 + ("cooldown_start_active_sec" to 280L))), "ride", 450))
        assertNull(HistoryRecoveryBoundary.imported(summary + ("vo2_evidence" to
            (vo2 + ("cooldown_start_active_sec" to null))), "ride", 450))
    }

    @Test
    fun nativeEarlyCooldownOverridesScheduledBoundaryAndRequiresRecordedTime() {
        val summary = WorkoutSummary("ride", "athlete", 1000L, 500000L, 400000L, 0L, false,
            FinishReason.USER_FINISHED, earlyCooldownMs = 300000L)
        assertEquals(RecoveryBoundary(300), HistoryRecoveryBoundary.native(summary))
        assertNull(HistoryRecoveryBoundary.native(summary.copy(activeMs = 300000L)))
        assertNull(HistoryRecoveryBoundary.native(summary.copy(earlyCooldownMs = null)))
    }
}
