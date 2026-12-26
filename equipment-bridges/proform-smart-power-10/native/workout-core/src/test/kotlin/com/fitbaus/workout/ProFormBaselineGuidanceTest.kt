// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

class ProFormBaselineGuidanceTest {
    private fun optionalInt(value: String): Int? = value.takeUnless { it == "-" }?.toInt()
    private fun samples(value: String): List<GuidanceHrSample> =
        if (value == "-") emptyList() else value.split(',').map {
            val (time, bpm) = it.split(':')
            GuidanceHrSample(time.toDouble(), bpm.toDouble())
        }
    private fun field(value: Any?): String = value?.toString() ?: "-"
    private fun action(value: GuidanceAction?): String = value?.name?.lowercase(Locale.ROOT) ?: "-"
    private fun decimal(value: Double): String = if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
    private fun observation(value: GuidanceEvaluation?): String {
        if (value == null) return "-"
        if (value.deferred) return "deferred"
        val hr = requireNotNull(value.median)
        val c = requireNotNull(value.classification)
        return listOf(decimal(hr.median), hr.sampleCount, decimal(hr.spanSeconds), c.assessment,
            action(c.decision), c.constraint, c.reason, c.before, c.after).joinToString(":")
    }

    @Test
    fun referenceReplay() {
        val rows = requireNotNull(javaClass.getResourceAsStream("/replay.tsv")).bufferedReader().use { it.readLines() }.drop(1)
        assertEquals(53, rows.size)
        var scenario = ""
        var state = BaselineGuidanceState()
        for (line in rows) {
            val f = line.split('\t')
            if (scenario != f[0]) {
                state = BaselineGuidanceState()
                scenario = f[0]
            }
            val prior = f[9].takeUnless { it == "-" }?.split(';')?.let {
                CompletedShortGuidanceWork(it[0], it[1].toInt(), it[2].toInt(), optionalInt(it[3]),
                    optionalInt(it[4]), samples(it[5]))
            }
            val input = BaselineGuidanceInput(f[1], NativePhaseKind.valueOf(f[2].uppercase(Locale.ROOT)),
                f[3].toInt(), f[4].toInt(), f[5].takeUnless { it == "-" }, optionalInt(f[6]),
                optionalInt(f[7]), samples(f[8]), prior)
            val result = ProFormBaselineGuidance.recommend(input, state)
            state = result.state
            val actual = listOf(result.resistance, result.cadenceRpm, result.estimatedWatts, action(result.action),
                state.nextWorkResistance, if (state.shortEvaluated) 1 else 0, if (state.mediumEvaluated) 1 else 0,
                state.lastEvaluationSeconds, state.evaluationCooldownSeconds, action(state.lastAdjustment),
                result.initialEvaluationWaitSeconds, observation(result.evaluation), observation(result.priorEvaluation)).map(::field)
            assertEquals(f.drop(10), actual, "${f[0]}/${f[1]}/${f[3]}")
        }
    }

    @Test
    fun qualityRejectsInvalidAndDuplicateTimesAndUsesEvenMedian() {
        val values = listOf(GuidanceHrSample(0.0, 100.0), GuidanceHrSample(1.0, 120.0),
            GuidanceHrSample(2.0, 130.0), GuidanceHrSample(3.0, 140.0), GuidanceHrSample(4.0, 150.0),
            GuidanceHrSample(5.0, 160.0), GuidanceHrSample(0.0, 110.0),
            GuidanceHrSample(Double.NaN, 200.0), GuidanceHrSample(8.0, Double.NaN), GuidanceHrSample(9.0, 0.0))
        assertEquals(GuidanceHrMedian(135.0, 6, 5.0), GuidanceHrQuality.qualifiedMedian(values))
        assertNull(GuidanceHrQuality.qualifiedMedian(List(10) { GuidanceHrSample(0.0, 130.0) }))
    }

    @Test
    fun allValidClassificationsRemainBoundedAndNeverStepMoreThanOne() {
        for (r in 1..15) for (bpm in 30..250) {
            val c = ProFormBaselineGuidance.classify(bpm.toDouble(), 115, 130, r)
            assertTrue(c.after in 1..15)
            assertTrue(kotlin.math.abs(c.after - r) <= 1)
        }
        assertEquals("r1_floor", ProFormBaselineGuidance.classify(173.0, 160, 170, 1).constraint)
        assertNull(ProFormBaselineGuidance.estimatedWatts(16))
    }
}
