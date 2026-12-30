// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.AdaptiveEvidenceOrigin
import com.fitbaus.workout.AdaptiveResponseKind
import com.fitbaus.workout.AdaptiveTrainingAttempt
import com.fitbaus.workout.AdaptiveWorkoutPrescription
import com.fitbaus.workout.NativeWorkoutCatalog
import com.fitbaus.workout.NativePhaseResponse
import com.fitbaus.workout.WorkoutMetric
import com.fitbaus.workout.WorkoutEvidenceSource
import com.fitbaus.workout.FrozenWorkoutPlan
import com.fitbaus.workout.ResponseScalar
import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AdaptiveResponseTest {
    private fun scalar(value: Double, range: Double = 0.0, coverage: Double = 0.9) =
        ResponseScalar((600 * coverage).toInt(), coverage, value, value, value - range, value + range, value)

    @Test
    fun responsePolicyUsesRecordedStableSustainedPhaseWithoutFormalFitnessPromotion() {
        val hr = scalar(121.0, 6.0)
        val rpm = scalar(70.0, 2.0)
        val watts = scalar(101.0, 5.0)
        val level = scalar(8.0, coverage = 0.15)
        fun observation(duration: Long = 600, h: ResponseScalar? = hr, r: ResponseScalar? = rpm,
            w: ResponseScalar? = watts, load: ResponseScalar? = level) =
            AdaptiveResponsePolicy.observation("ride", 1000, "aerobic_base", AdaptiveEvidenceOrigin.NATIVE,
                duration, h, r, w, load)
        val result = requireNotNull(observation())
        assertEquals(121.0, result.hr)
        assertEquals(8, result.resistance)
        assertEquals(101.0, result.reportedWatts)
        assertNull(observation(duration = 179))
        assertNull(observation(h = scalar(121.0, 6.0, 0.5)))
        assertNull(observation(h = scalar(121.0, 16.0)))
        assertNull(observation(r = scalar(65.0)))
        assertNull(observation(w = scalar(101.0, 20.0)))
        assertNull(observation(load = scalar(8.0, 1.0)))
        assertNull(observation(load = null))
        assertNotNull(observation(load = scalar(8.0, coverage = 0.1)))
    }

    @Test
    fun december29ReportedAveragesSupportReductionWithoutSteadyStateEvidence() {
        val base = NativeWorkoutCatalog.loadBundled().freeze("Tuesday:bike-aerobic-base-v1")
        val target = requireNotNull(AdaptiveWorkoutPrescription.phase(base.plan))
        val metrics = mapOf(
            WorkoutMetric.HR to ResponseScalar(927, 927.0 / 929, 135.2, 135.0, 112.0, 153.0, 132.0),
            WorkoutMetric.RPM to ResponseScalar(928, 928.0 / 929, 68.7, 69.0, 56.0, 82.0, 69.0),
            WorkoutMetric.WATTS to ResponseScalar(928, 928.0 / 929, 75.1, 75.0, 43.0, 102.0, 70.0),
            WorkoutMetric.RESISTANCE to ResponseScalar(712, 712.0 / 929, 3.9, 4.0, 2.0, 6.0, 3.0),
        )
        val sources = mapOf(
            WorkoutMetric.HR to setOf(WorkoutEvidenceSource.DIRECT_HR),
            WorkoutMetric.RPM to setOf(WorkoutEvidenceSource.CONTROLLER_CADENCE),
            WorkoutMetric.WATTS to setOf(WorkoutEvidenceSource.CONTROLLER_REPORTED_WATTS),
            WorkoutMetric.RESISTANCE to setOf(WorkoutEvidenceSource.CONTROLLER_REQUESTED_LEVEL_READBACK),
        )
        val phase = NativePhaseResponse("sustain@480-1409", target, 480, 1409, 929, metrics, sources)
        val response = requireNotNull(AdaptiveResponsePolicy.tolerance("synthetic-ride", 2000, phase, 130).evidence)
        assertEquals(AdaptiveResponseKind.REQUESTED_LEVEL_PHASE, response.kind)
        assertEquals(135.2, response.hr)
        assertEquals(3, response.resistance)
        val attempt = AdaptiveTrainingAttempt(base.plan.id, "synthetic-ride", 2000, 3600, 929, 115, 130, 8, response)
        val adapted = AdaptiveWorkoutPrescription.freeze(base, listOf(response), listOf(attempt))
        val receipt = requireNotNull(adapted.adaptiveReceipt)
        assertEquals(70 * 60, adapted.plan.totalSec)
        assertEquals(3, receipt.initialResistance)
        assertEquals(0, receipt.targetShift)
        assertEquals("adaptive-tolerance-v3", receipt.algorithm)
        assertTrue(receipt.explanation.contains("requested-level readback"))
        assertEquals(adapted, FrozenWorkoutPlan(adapted.payload))
        assertEquals(base, AdaptiveWorkoutPrescription.freeze(base, listOf(response)))
        assertNull(AdaptiveResponsePolicy.tolerance("synthetic-ride", 2000, phase.copy(completedDurationSec = 179), 130).evidence)
        val missingHr = phase.copy(sources = sources - WorkoutMetric.HR)
        assertTrue(AdaptiveResponsePolicy.tolerance("synthetic-ride", 2000, missingHr, 130).reason.contains("HR coverage"))
        val noLevel = phase.copy(metrics = metrics - WorkoutMetric.RESISTANCE)
        assertTrue(AdaptiveResponsePolicy.tolerance("synthetic-ride", 2000, noLevel, 130).reason.contains("level readback"))
        assertNull(AdaptiveResponsePolicy.tolerance("synthetic-ride", 2000, phase, 140).evidence)
        val actual = phase.copy(metrics = metrics + (WorkoutMetric.ACTUAL_RESISTANCE to
            ResponseScalar(712, 712.0 / 929, 4.8, 5.0, 2.0, 7.0, 4.0)),
            sources = sources + (WorkoutMetric.ACTUAL_RESISTANCE to setOf(WorkoutEvidenceSource.CONTROLLER_ACTUAL_LEVEL_READBACK)))
        val actualResponse = requireNotNull(AdaptiveResponsePolicy.tolerance("synthetic-ride", 2000, actual, 130).evidence)
        assertEquals(AdaptiveResponseKind.REQUESTED_LEVEL_PHASE, actualResponse.kind)
        assertEquals(3, actualResponse.resistance)
        val withOffset = actual.copy(metrics = actual.metrics + (WorkoutMetric.ACTUAL_RESISTANCE to
            ResponseScalar(712, 712.0 / 929, 6.93, 7.0, 4.0, 11.0, 6.0)))
        val offsetResponse = requireNotNull(AdaptiveResponsePolicy.tolerance("synthetic-ride", 2000, withOffset, 130).evidence)
        assertEquals(response, offsetResponse)
        assertEquals(3, AdaptiveWorkoutPrescription.freeze(base, listOf(offsetResponse),
            listOf(attempt.copy(response = offsetResponse))).adaptiveReceipt?.initialResistance)
        val actualOnly = withOffset.copy(metrics = withOffset.metrics - WorkoutMetric.RESISTANCE)
        assertNull(AdaptiveResponsePolicy.tolerance("synthetic-ride", 2000, actualOnly, 130).evidence)
    }

    @Test
    fun steadyNativeResponseRequiresBothLevelsToBeIndependentlyStableButNotEqual() {
        val base = NativeWorkoutCatalog.loadBundled().freeze("Tuesday:bike-aerobic-base-v1")
        val target = requireNotNull(AdaptiveWorkoutPrescription.phase(base.plan))
        val metrics = mapOf(
            WorkoutMetric.HR to scalar(122.0),
            WorkoutMetric.RPM to scalar(70.0),
            WorkoutMetric.WATTS to scalar(105.0),
            WorkoutMetric.RESISTANCE to scalar(8.0),
            WorkoutMetric.ACTUAL_RESISTANCE to scalar(11.0),
        )
        val sources = mapOf(
            WorkoutMetric.HR to setOf(WorkoutEvidenceSource.DIRECT_HR),
            WorkoutMetric.RPM to setOf(WorkoutEvidenceSource.CONTROLLER_CADENCE),
            WorkoutMetric.WATTS to setOf(WorkoutEvidenceSource.CONTROLLER_REPORTED_WATTS),
            WorkoutMetric.RESISTANCE to setOf(WorkoutEvidenceSource.CONTROLLER_REQUESTED_LEVEL_READBACK),
            WorkoutMetric.ACTUAL_RESISTANCE to setOf(WorkoutEvidenceSource.CONTROLLER_ACTUAL_LEVEL_READBACK),
        )
        val phase = NativePhaseResponse("sustain@480-1080", target, 480, 1080, 600, metrics, sources)
        fun observe(value: NativePhaseResponse) = AdaptiveResponsePolicy.steadyNative("ride", 2000, value)
        val evidence = requireNotNull(observe(phase))
        assertEquals(8, evidence.resistance)
        assertEquals(AdaptiveResponseKind.STEADY, evidence.kind)
        val attempt = AdaptiveTrainingAttempt(base.plan.id, "ride", 2000, 3600, 3600, 115, 130, 8, evidence)
        val earlier = attempt.copy(sessionId = "earlier", endedMs = 1000,
            response = evidence.copy(sessionId = "earlier", endedMs = 1000))
        assertEquals(3780, AdaptiveWorkoutPrescription.freeze(base, listOf(evidence, requireNotNull(earlier.response)),
            listOf(earlier, attempt)).plan.sustainSec)
        for (metric in listOf(WorkoutMetric.RESISTANCE, WorkoutMetric.ACTUAL_RESISTANCE)) {
            assertNull(observe(phase.copy(metrics = metrics - metric)))
            assertNull(observe(phase.copy(sources = sources - metric)))
            assertNull(observe(phase.copy(metrics = metrics + (metric to scalar(8.0, range = 1.0)))))
            assertNull(observe(phase.copy(metrics = metrics + (metric to scalar(8.0, coverage = 0.05)))))
        }
    }

    @Test
    fun briefPausesAndClockRoundingAreAcceptedButLongPausesAndGapsAreNot() {
        val start = 100000L
        val active = 600000L
        fun reason(paused: Long = 0, error: Long = 0, gap: Boolean = false, completed: Long = 300,
            activeMs: Long = active) = AdaptiveResponsePolicy.timingRejection(start,
                start + activeMs + paused + error, activeMs, paused, gap, completed)
        assertNull(reason())
        assertNull(reason(paused = 1000))
        assertNull(reason(paused = 5000))
        assertNull(reason(error = -1))
        assertNull(reason(paused = 5000, error = 5000))
        assertTrue(requireNotNull(reason(paused = 5001)).contains("pauses"))
        assertTrue(requireNotNull(reason(error = 5001)).contains("timing"))
        assertTrue(requireNotNull(reason(gap = true)).contains("gap"))
        assertTrue(requireNotNull(reason(completed = 92)).contains("Less than 3 min"))
        assertTrue(requireNotNull(reason(completed = 100, activeMs = 100000)).contains("Less than 3 min"))
    }

    @Test
    fun adaptiveAnalysisAndAcceptanceRemainScopedAndDoNotBlockRecordingThread() {
        val host = File("src/main/kotlin/com/fitbaus/bikebridge/host")
        val reader = host.resolve("AdaptiveResponseReader.kt").readText()
        assertTrue(reader.contains("s.athlete_id=?"))
        assertTrue(reader.contains("o.native_athlete_id=?"))
        assertTrue(reader.contains("w.same_bike_epoch=(SELECT epoch_id"))
        val nativeQuery = reader.substringAfter("val nativeKeys =").substringBefore("for (key in nativeKeys)")
        assertTrue(nativeQuery.contains("s.ended_ms>=? AND s.ended_ms<=?"))
        assertFalse(nativeQuery.contains("LIMIT"))
        assertTrue(reader.contains("now - 90L * WorkoutRecommendationPolicy.DAY_MS"))
        assertTrue(reader.contains("CONTROLLER_ACTUAL_LEVEL_READBACK"))
        assertTrue(reader.contains("attempts.add(AdaptiveTrainingAttempt"))
        assertTrue(reader.contains("if (timingValid) database.nativeWorkoutResponse(summary) else null"))
        assertTrue(reader.contains("HistoricalResponseReader.valid(response, originalOwner, id)"))
        val runtime = host.resolve("NativeWorkoutRuntime.kt").readText()
        val start = runtime.substringAfter("fun startStructured(").substringBefore("fun earlyCooldown(")
        assertTrue(start.contains("preview != expectedPreview"))
        assertTrue(start.contains("startControllerWorkout(frozen)"))
        assertFalse(start.contains("adaptiveResponses("))
        val loader = host.resolve("WorkoutRecommendationLoader.kt").readText()
        assertTrue(loader.contains("db.adaptiveResponses(scope.athleteId"))
        assertTrue(loader.contains("AdaptiveWorkoutPrescription.freeze(catalog.freeze(plan.id), evidence.responses, evidence.attempts)"))
        assertTrue(loader.contains("it.scope == scope && it.revision == revision.get()"))
        val panel = host.resolve("NativeWorkoutPanel.kt").readText()
        assertTrue(panel.contains("target.startStructured(id, owner, it, preview)"))
        assertTrue(host.resolve("AthleteWorkoutPreferences.kt").readText().contains("adaptive:\$athleteId"))
        assertTrue(host.resolve("HistoryDetailLoader.kt").readText().contains("adaptiveReceipt"))
    }
}
