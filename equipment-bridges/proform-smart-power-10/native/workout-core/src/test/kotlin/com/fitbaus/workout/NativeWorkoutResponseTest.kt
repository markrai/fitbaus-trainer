// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NativeWorkoutResponseTest {
    private val catalog = NativeWorkoutCatalog.loadBundled()
    private fun summary(plan: FrozenWorkoutPlan?, activeMs: Long, early: Long? = null,
        gap: Boolean = false): WorkoutSummary = WorkoutSummary("session", "athlete", 1000,
        1000 + activeMs, activeMs, 0, gap, FinishReason.USER_FINISHED, plan, early)

    @Test
    fun windowsMatchFrozenCatalogIncludingWarmupDetailsAndIntervals() {
        for (plan in catalog.plans) {
            val frozen = catalog.freeze(plan.id)
            val response = requireNotNull(NativeWorkoutResponseDeriver.derive(
                summary(frozen, plan.totalSec * 1000L), emptySequence()))
            assertEquals(plan.totalSec.toLong(), response.phases.sumOf { it.completedDurationSec })
            assertEquals(1.0, response.completionFraction)
            for (phase in response.phases) {
                for (second in phase.activeStartSec until phase.activeEndSec) {
                    assertEquals(plan.phaseAt(second * 1000L)?.phase, phase.phase)
                }
            }
            assertTrue(response.phases.all { it.metrics.isEmpty() })
            assertFalse(response.eligibleForPrescription)
        }
    }

    @Test
    fun responseScalarMatchesPhoneMedianMeanCoverageAndEndSemantics() {
        val scalar = requireNotNull(NativeWorkoutResponseDeriver.summarize(listOf(120.0, 100.0, 140.0, 110.0), 10))
        assertEquals(ResponseScalar(4, 0.4, 117.5, 115.0, 100.0, 140.0, 110.0), scalar)
        assertNull(NativeWorkoutResponseDeriver.summarize(emptyList(), 10))
    }

    @Test
    fun earlyCooldownAndMissingObservationsDoNotInventPowerOrTime() {
        val plan = catalog.freeze("Tuesday:bike-aerobic-base-v1")
        val start = plan.plan.warmSec.toLong()
        val early = (start + 20) * 1000 + 500
        val active = early + 5000
        val result = requireNotNull(NativeWorkoutResponseDeriver.derive(summary(plan, active, early, true), sequenceOf(
            ResponseObservation(start, WorkoutMetric.HR, 125.0, WorkoutEvidenceSource.DIRECT_HR),
            ResponseObservation(start, WorkoutMetric.WATTS, 100.0, WorkoutEvidenceSource.CONTROLLER_REPORTED_WATTS),
            ResponseObservation(start, WorkoutMetric.WATTS, 200.0),
            ResponseObservation(start + 1, WorkoutMetric.HR, 0.0),
            ResponseObservation(start + 2, WorkoutMetric.RESISTANCE, 7.0, WorkoutEvidenceSource.CONTROLLER_REQUESTED_LEVEL_READBACK),
            ResponseObservation(start + 20, WorkoutMetric.HR, 160.0),
            ResponseObservation(start + 21, WorkoutMetric.HR, 120.0),
            ResponseObservation(active / 1000, WorkoutMetric.HR, 190.0),
        )))
        val work = result.phases.single { it.phase.kind == NativePhaseKind.WORK }
        val cooldown = result.phases.last()
        assertEquals(start + 21, cooldown.activeStartSec)
        assertEquals(4L, cooldown.completedDurationSec)
        assertEquals(125.0, work.metrics[WorkoutMetric.HR]?.mean)
        assertEquals(100.0, work.metrics[WorkoutMetric.WATTS]?.mean)
        assertEquals(setOf(WorkoutEvidenceSource.CONTROLLER_REPORTED_WATTS), work.sources[WorkoutMetric.WATTS])
        assertEquals(setOf(WorkoutEvidenceSource.CONTROLLER_REQUESTED_LEVEL_READBACK), work.sources[WorkoutMetric.RESISTANCE])
        assertEquals(120.0, cooldown.metrics[WorkoutMetric.HR]?.mean)
        assertNull(cooldown.metrics[WorkoutMetric.WATTS])
        assertTrue(result.earlyCooldown)
        assertTrue(result.unknownGap)
        assertFalse(result.eligibleForPrescription)
    }

    @Test
    fun sharedPhoneIntervalFixtureMatchesNativeResponse() {
        val rows = listOf(
            listOf("FITBAUS_NATIVE_CATALOG", "1", "legacy-hr-target-resolver", "1", "0".repeat(64)),
            listOf("W", "Tuesday", "Tuesday", "-", "Fixture", "vo2_primer", "6", "12", "6"),
            listOf("P", "warmup", "warmup", "warmup_easy", "-", "-", "-", "-", "100-110", "100", "110"),
            listOf("P", "cycle:0:0", "work", "vo2_short", "Work", "1", "6", "9", "150-160", "150", "160"),
            listOf("P", "cycle:0:1", "recovery", "recovery", "Recovery", "1", "9", "12", "110-120", "110", "120"),
            listOf("P", "cycle:1:0", "work", "vo2_short", "Work", "2", "12", "15", "150-160", "150", "160"),
            listOf("P", "cycle:1:1", "recovery", "recovery", "Recovery", "2", "15", "18", "110-120", "110", "120"),
            listOf("P", "cooldown", "cooldown", "cooldown", "-", "-", "-", "-", "95-105", "95", "105"),
        )
        val frozen = NativeWorkoutCatalog.parse(rows.joinToString("\n", postfix = "\n") { it.joinToString("\t") }).freeze("Tuesday")
        val observed = sequence {
            for (second in 0L until 22L) {
                yield(ResponseObservation(second, WorkoutMetric.HR, 100.0 + second))
                if (second in setOf(1L, 6L, 7L, 11L, 14L, 20L)) {
                    yield(ResponseObservation(second, WorkoutMetric.WATTS, 120.0 + second))
                }
            }
        }
        val result = requireNotNull(NativeWorkoutResponseDeriver.derive(summary(frozen, 22000), observed))
        val expected = requireNotNull(javaClass.getResourceAsStream("/phase-response.tsv"))
            .bufferedReader().use { it.readLines().drop(1) }
        fun number(value: Double): String = if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()
        fun scalar(value: ResponseScalar?): List<String> = if (value == null) listOf("0", "-", "-", "-", "-", "-")
            else listOf(value.sampleCount.toString(), number(value.mean), number(value.median), number(value.min),
                number(value.max), number(value.end))
        val actual = result.phases.map { phase ->
            (listOf(phase.phase.phaseId, phase.activeStartSec.toString(), phase.activeEndSec.toString(),
                phase.completedDurationSec.toString()) + scalar(phase.metrics[WorkoutMetric.HR]) +
                scalar(phase.metrics[WorkoutMetric.WATTS])).joinToString("\t")
        }
        assertEquals(expected, actual)
        for (phase in result.phases) {
            for (metric in phase.metrics.values) {
                assertEquals(metric.sampleCount.toDouble() / phase.completedDurationSec, metric.coverageRatio)
            }
        }
    }

    @Test
    fun freestyleHasNoFabricatedStructuredPhasePlan() {
        assertNull(NativeWorkoutResponseDeriver.derive(summary(null, 60000), emptySequence()))
    }
}
