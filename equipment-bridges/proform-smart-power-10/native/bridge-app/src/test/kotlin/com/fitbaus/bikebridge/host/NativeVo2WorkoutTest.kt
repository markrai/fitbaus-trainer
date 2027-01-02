// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.NativeVo2Phase
import com.fitbaus.workout.NativeVo2View
import com.fitbaus.workout.WorkoutEvidenceSource
import com.fitbaus.workout.WorkoutMetricReading
import com.fitbaus.workout.FrozenWorkoutPlan
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NativeVo2WorkoutTest {
    private val scope = AthleteScope("owner", "selection")
    private fun publication(phase: NativeVo2Phase, target: Int = 4) = NativeVo2Publication(
        "session", scope, "usb:0", "strap-1", 1L, 1000L, 153.0,
        NativeVo2View(phase, target, 70, 300, 480, emptyList(), null, null))
    private fun resistance(value: Int = 3) = WorkoutMetricReading(value, "bike", 1000L,
        WorkoutEvidenceSource.CONTROLLER_REQUESTED_LEVEL_READBACK)
    private fun hr(value: Int = 120, source: String = "strap-1-1") =
        WorkoutMetricReading(value, source, 1000L, WorkoutEvidenceSource.DIRECT_HR)

    @Test
    fun envelopeRoundTripsOutsideOrdinaryCatalogAndIsNotExposedYet() {
        val frozen = NativeVo2Workout.frozen
        assertEquals(NativeVo2Workout.ID, frozen.plan.id)
        assertEquals("vo2_estimation", frozen.plan.intent)
        assertEquals(1800, frozen.plan.totalSec)
        assertEquals(1_500_000L, frozen.scheduledCooldownMs)
        assertEquals(900_000L, frozen.endMs(600_000L))
        assertEquals(frozen.plan.id, FrozenWorkoutPlan(frozen.payload).plan.id)
        assertNull(frozen.adaptiveReceipt)
        assertFalse(NativeVo2Workout.ENABLED)
    }

    @Test
    fun preflightUsesExplicitFrozenAgeAndMass() {
        assertNull(NativeVo2Workout.inputs(null, 180.0))
        assertNull(NativeVo2Workout.inputs(40.0, null))
        assertNull(NativeVo2Workout.inputs(40.0, 1.0))
        assertEquals(81.6466266, requireNotNull(NativeVo2Workout.inputs(40.0, 180.0)?.weightKg), 1e-7)
    }

    @Test
    fun workTargetExpiresAndCannotEscalateOnHighStaleOrForeignHr() {
        val p = publication(NativeVo2Phase.WORK)
        assertEquals(4, p.target(1000, resistance(), hr()))
        assertNull(p.target(2501, resistance(), hr()))
        assertNull(p.target(1000, resistance(), null))
        assertNull(p.target(1000, resistance(), hr(142)))
        assertNull(p.target(1000, resistance(), hr(154)))
        assertNull(p.target(1000, resistance(), hr(source = "other-1-1")))
        assertNull(p.target(1000, resistance().copy(evidenceSource = WorkoutEvidenceSource.UNKNOWN), hr()))
    }

    @Test
    fun cooldownPermitsOnlyFreshReadbackDecreaseWithoutHr() {
        val p = publication(NativeVo2Phase.COOLDOWN, 1)
        assertEquals(1, p.target(1000, resistance(4), null))
        assertNull(p.target(1000, resistance(0), null))
        assertNull(p.target(1000, null, null))
        assertNull(p.target(2501, resistance(4), null))
        assertNull(publication(NativeVo2Phase.COMPLETE).target(1000, resistance(), hr()))
    }

    @Test
    fun runtimeIntegrationDoesNotRouteAssessmentIntoOrdinaryAdvisoryOrCatalog() {
        val root = java.io.File("src/main/kotlin/com/fitbaus/bikebridge/host")
        val runtime = root.resolve("NativeWorkoutRuntime.kt").readText()
        val panel = root.resolve("NativeWorkoutPanel.kt").readText()
        assertTrue(runtime.contains("fun selectablePlans()"))
        assertTrue(runtime.contains("if (id == NativeVo2Workout.ID) return@submit startVo2(expectedAthlete)"))
        assertTrue(runtime.contains("if (tickVo2())"))
        assertTrue(runtime.contains("publication.target(now, observations.resistance, reading)"))
        assertTrue(runtime.contains("if (NativeVo2Workout.isAssessment(coordinator.view().session?.frozenPlan))"))
        assertTrue(runtime.contains("coordinator.earlyCooldown(session.id)"))
        assertTrue(panel.contains("target.selectablePlans()"))
        assertTrue(panel.contains("Assessment interrupted · Finish or discard"))
    }
}
