// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.AdaptiveEvidenceOrigin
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
    fun adaptiveAnalysisAndAcceptanceRemainScopedAndDoNotBlockRecordingThread() {
        val host = File("src/main/kotlin/com/fitbaus/bikebridge/host")
        val reader = host.resolve("AdaptiveResponseReader.kt").readText()
        assertTrue(reader.contains("s.athlete_id=?"))
        assertTrue(reader.contains("o.native_athlete_id=?"))
        assertTrue(reader.contains("w.same_bike_epoch=(SELECT epoch_id"))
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
