// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Vo2AssessmentTest {
    private fun workload(watts: Double, source: String): Vo2StageWorkload = Vo2StageWorkload(
        source, watts.takeUnless { source == "prescribed_only" }, watts,
        if (source == "measured_watts") 90 else 0,
        watts.takeIf { source == "measured_watts" },
        if (source == "prescribed_only") 0 else 90,
        70.0.takeUnless { source == "prescribed_only" },
        1.0.takeUnless { source == "prescribed_only" },
        source == "measured_watts", source != "prescribed_only",
    )

    @Test
    fun sharedPhoneEstimatorFixtures() {
        val rows = requireNotNull(javaClass.getResourceAsStream("/v2/estimator.tsv"))
            .bufferedReader().use { it.readLines().drop(1) }
        for (row in rows) {
            val f = row.split('\t')
            val name = f[0]
            val hr = f[5].split(',').map(String::toDouble)
            val stages = f[4].split(',').map(String::toDouble).mapIndexed { i, watts ->
                Vo2AssessmentStage("stage:${i + 1}", "accepted", hr[i], workload(watts, f[6]))
            }
            val result = Vo2Assessment.estimate(2, "bike-submax-70rpm", f[1].toInt(),
                Vo2ProfileInputs(f[2].toDouble(), f[3].toDouble()), stages)
            assertEquals(f[7], if (result.estimateMlKgMin == null) "insufficient_evidence" else "estimated", name)
            if (f[8] == "-") {
                assertNull(result.estimateMlKgMin, name)
                assertTrue(f[10] in result.reasons, name)
            } else {
                assertEquals(f[8].toDouble(), requireNotNull(result.estimateMlKgMin), 1e-8, name)
                assertEquals(f[9], result.fitQuality, name)
                assertTrue(result.reasons.isEmpty(), name)
            }
        }
    }

    @Test
    fun stageWindowsSlideAtExtensionsAndDoNotUseBoundarySample() {
        val samples = (0L..300L).map { second ->
            Vo2TimedHr(second, when {
                second < 120 -> 110.0
                second < 180 -> 125.0
                second < 300 -> 128.0
                else -> 250.0
            })
        }
        assertNull(Vo2Assessment.steadyState(samples, 0, 179))
        assertNull(Vo2Assessment.steadyState(samples, 0, 180)?.steadyBpm)
        assertEquals(128.0, Vo2Assessment.steadyState(samples, 0, 240)?.steadyBpm)
        assertEquals(128.0, Vo2Assessment.steadyState(samples, 0, 300)?.steadyBpm)
        assertNull(Vo2Assessment.steadyState(samples.filter { it.second % 2 == 0L }, 0, 300)?.steadyBpm)
    }

    @Test
    fun measuredOrCalibratedLabelsAloneDoNotEstablishPerformedWorkload() {
        val stage = Vo2AssessmentStage("stage:1", "accepted", 120.0, workload(100.0, "measured_watts"))
        assertTrue(Vo2Assessment.classify(stage, 180.0).eligible)
        assertFalse(Vo2Assessment.classify(stage.copy(workload = stage.workload?.copy(measuredWattsCount = 44)), 180.0).eligible)
        val calibrated = stage.copy(workload = workload(100.0, "calibrated_at_verified_cadence"))
        assertTrue(Vo2Assessment.classify(calibrated, 180.0).eligible)
        assertFalse(Vo2Assessment.classify(calibrated.copy(workload = calibrated.workload?.copy(cadenceMedian = 80.0)), 180.0).eligible)
    }
}
