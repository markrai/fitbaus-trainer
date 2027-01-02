// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NativeVo2ProtocolTest {
    private val profile = Vo2ProfileInputs(40.0, 80.0)
    private val ladder = listOf(60.0, 70.0, 80.0, 90.0, 100.0, 110.0).mapIndexed { i, w ->
        NativeVo2Level(i + 1, w)
    }

    private fun protocol() = NativeVo2Protocol(profile, ladder, "epoch")

    private fun frame(second: Long, resistance: Int, hr: Int, watts: Int, rpm: Int = 70,
        token: String = "epoch", sourceSecond: Long = second,
        source: WorkoutEvidenceSource = WorkoutEvidenceSource.CONTROLLER_REPORTED_WATTS): NativeVo2Frame {
        val now = second * 1000
        val received = sourceSecond * 1000
        return NativeVo2Frame(second, now, token, true,
            WorkoutMetricReading(hr, "hr:$sourceSecond", received, WorkoutEvidenceSource.DIRECT_HR),
            WorkoutMetricReading(rpm, "bike:$sourceSecond", received, WorkoutEvidenceSource.CONTROLLER_CADENCE),
            WorkoutMetricReading(watts, "bike:$sourceSecond", received, source),
            WorkoutMetricReading(resistance, "level:$second", now, WorkoutEvidenceSource.CONTROLLER_REQUESTED_LEVEL_READBACK))
    }

    private fun runUntil(p: NativeVo2Protocol, from: Long, to: Long, hr: (Long, Int) -> Int,
        power: (Int) -> Int = { 50 + it * 10 }): NativeVo2View {
        for (s in from..to) {
            val r = p.view().targetResistance ?: 1
            p.advance(frame(s, r, hr(s, r), power(r)))
        }
        return p.view()
    }

    @Test
    fun completeUsesReportedNotNominalWattsAndDistinctMethod() {
        val p = protocol()
        val result = runUntil(p, 0, 1200, { _, r -> if (r == 1) 100 else 104 + r * 4 },
            { r -> 45 + r * 10 })
        assertEquals(NativeVo2Phase.COMPLETE, result.phase)
        assertEquals("protocol_complete", result.termination)
        assertEquals(3, result.stages.size)
        assertTrue(result.stages.all { it.workloadSource == "controller_reported_watts" &&
            it.point.eligible && it.reportedWatts != it.level.nominalWatts })
        val estimate = requireNotNull(result.estimate)
        assertEquals("native-controller-submax-linear-hr-workload", estimate.estimatorId)
        assertEquals(1, estimate.estimatorVersion)
        assertEquals(Vo2Assessment.predictedHrMax(40.0), estimate.predictedHrMax)
        assertEquals(10.8 * ((180.0 - 86.0) / 0.4) / 80.0 + 7.0,
            requireNotNull(estimate.estimateMlKgMin), 1e-8)
    }

    @Test
    fun unstableStageExtendsAtExactBoundariesThenEndsWithoutEscalating() {
        val p = protocol()
        val first = runUntil(p, 0, 480, { s, _ -> if (s < 300) 100 else if (s / 60 % 2 == 0L) 112 else 125 })
        assertEquals(NativeVo2Phase.WORK, first.phase)
        assertEquals(540L, first.phaseEndSecond)
        val second = runUntil(p, 481, 540, { s, _ -> if (s / 60 % 2 == 0L) 112 else 125 })
        assertEquals(600L, second.phaseEndSecond)
        val end = runUntil(p, 541, 600, { s, _ -> if (s / 60 % 2 == 0L) 112 else 125 })
        assertEquals(NativeVo2Phase.COOLDOWN, end.phase)
        assertEquals("insufficient_stage_evidence", end.termination)
        assertNull(end.estimate)
        assertEquals(1, end.stages.size)
    }

    @Test
    fun unknownOrDuplicateWorkloadNeverBecomesEligible() {
        val p = protocol()
        runUntil(p, 0, 300, { _, _ -> 100 })
        for (s in 301L..600L) {
            p.advance(frame(s, requireNotNull(p.view().targetResistance), 115, 80,
                source = WorkoutEvidenceSource.UNKNOWN))
        }
        assertEquals("insufficient_stage_evidence", p.view().termination)
        assertNull(p.view().estimate)
        val duplicate = protocol()
        runUntil(duplicate, 0, 300, { _, _ -> 100 })
        for (s in 301L..600L) {
            val f = frame(s, requireNotNull(duplicate.view().targetResistance), 115, 80)
            duplicate.advance(f.copy(hr = f.hr?.copy(sourceId = "same"), watts = f.watts?.copy(sourceId = "same-bike"),
                rpm = f.rpm?.copy(sourceId = "same-bike")))
        }
        assertNull(duplicate.view().estimate)
        assertEquals("insufficient_stage_evidence", duplicate.view().termination)
    }

    @Test
    fun ceilingMissingHrAndControllerLossStopAssessment() {
        val p = protocol()
        runUntil(p, 0, 300, { _, _ -> 100 })
        assertEquals("submax_hr_ceiling", p.advance(frame(301, 2, 154, 70)).termination)
        assertNull(p.view().estimate)
        val lost = protocol()
        lost.advance(frame(0, 1, 100, 60))
        assertEquals("hr_lost", lost.advance(frame(1, 1, 100, 60).copy(hr = null)).termination)
        val controller = protocol()
        controller.advance(frame(0, 1, 100, 60))
        assertEquals("controller_lost", controller.advance(frame(1, 1, 100, 60).copy(controllerReady = false)).termination)
    }

    @Test
    fun gapsContinuityAndExplicitStopDoNotCreateEstimate() {
        val p = protocol()
        p.advance(frame(0, 1, 100, 60))
        assertEquals("interrupted", p.advance(frame(1, 1, 100, 60, token = "other")).termination)
        val gap = protocol()
        gap.advance(frame(0, 1, 100, 60))
        assertEquals("interrupted", gap.advance(frame(6, 1, 100, 60)).termination)
        val stopped = protocol()
        runUntil(stopped, 0, 320, { _, _ -> 105 })
        assertEquals("early_cooldown", stopped.stop("early_cooldown").termination)
        assertNull(stopped.view().estimate)
        assertEquals(1, stopped.view().stages.size)
        assertFalse(stopped.view().stages.single().point.eligible)
    }

    @Test
    fun nativeNominalLadderRetainsPhonePlanningValuesOnly() {
        assertEquals(listOf(66.0, 69.0, 70.0, 78.0, 82.0, 86.0, 97.0, 108.0, 114.0, 123.0),
            NativeVo2Protocol.proFormNominalLevels().map { it.nominalWatts })
    }
}
