// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.NativeWorkoutCatalog
import com.fitbaus.workout.WorkoutClock
import com.fitbaus.workout.WorkoutTransitions
import com.fitbaus.workout.WorkoutView
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class DashboardWorkoutTargetsTest {
    private val catalog = NativeWorkoutCatalog.loadBundled()

    @Test
    fun cadenceAndHeartRateDirectionsRespectExactTargets() {
        val targets = DashboardWorkoutTargets(70, 140, 160)
        assertEquals(MetricDirection.Up, targets.rpmDirection(69))
        assertEquals(MetricDirection.None, targets.rpmDirection(70))
        assertEquals(MetricDirection.Down, targets.rpmDirection(71))
        assertEquals(MetricDirection.None, targets.rpmDirection(null))
        assertEquals(MetricDirection.Up, targets.hrDirection(139))
        assertEquals(MetricDirection.None, targets.hrDirection(140))
        assertEquals(MetricDirection.None, targets.hrDirection(160))
        assertEquals(MetricDirection.Down, targets.hrDirection(161))
        assertEquals(MetricDirection.None, targets.hrDirection(null))
        assertEquals(MetricDirection.None, targets.hrDirection(0))
        assertEquals(MetricDirection.None, targets.hrDirection(251))
    }

    @Test
    fun thresholdTargetsFollowWarmupWorkAndCooldown() {
        val session = WorkoutTransitions.start("ride", "athlete", WorkoutClock(0, 1000), catalog.freeze("Thursday"))
        val view = WorkoutView(session, false, true)
        for ((seconds, rpm) in listOf(0 to 60, 199 to 60, 200 to 65, 399 to 65,
            400 to 70, 599 to 70, 600 to 70, 1799 to 70, 1800 to 63, 2099 to 63)) {
            val active = seconds * 1000L
            val targets = requireNotNull(DashboardWorkoutTargets.project(view, active))
            val phase = requireNotNull(session.phaseAt(active)).phase
            assertEquals(rpm, targets.rpm)
            assertEquals(phase.heartRate.min, targets.hrMin)
            assertEquals(phase.heartRate.max, targets.hrMax)
        }
        assertNull(DashboardWorkoutTargets.project(view, 2_100_000))
    }

    @Test
    fun everyCatalogPlanHasTargetsAndUsesItsOwnHeartRateBounds() {
        for (plan in catalog.plans) {
            val session = WorkoutTransitions.start("ride", "athlete", WorkoutClock(0, 1000), catalog.freeze(plan.id))
            for (second in 0 until plan.totalSec) {
                val active = second * 1000L
                val targets = requireNotNull(DashboardWorkoutTargets.project(WorkoutView(session, false, true), active))
                val phase = requireNotNull(session.phaseAt(active)).phase
                assertEquals(phase.heartRate.min, targets.hrMin)
                assertEquals(phase.heartRate.max, targets.hrMax)
                assertTrue(targets.rpm in setOf(60, 63, 65, 70))
            }
        }
    }

    @Test
    fun noTargetsForFreestylePausedInterruptedOrUnavailableWorkout() {
        val clock = WorkoutClock(0, 1000)
        val structured = WorkoutTransitions.start("ride", "athlete", clock, catalog.freeze("Thursday"))
        val freestyle = WorkoutTransitions.start("free", "athlete", clock)
        val paused = WorkoutTransitions.pause(structured, WorkoutClock(10_000, 11_000))
        for (view in listOf(null, WorkoutView(freestyle, false, true), WorkoutView(paused, false, true),
            WorkoutView(WorkoutTransitions.recover(structured), false, true),
            WorkoutView(structured, true, false), WorkoutView(null, false, true))) {
            assertNull(DashboardWorkoutTargets.project(view, 20_000))
        }
    }

    @Test
    fun earlyCooldownUsesActualShortenedPlan() {
        val session = WorkoutTransitions.start("ride", "athlete", WorkoutClock(0, 1000), catalog.freeze("Thursday"))
        val cooled = requireNotNull(WorkoutTransitions.earlyCooldown(session, WorkoutClock(240_500, 241_500)))
        val targets = requireNotNull(DashboardWorkoutTargets.project(WorkoutView(cooled, false, true), 240_500))
        assertEquals(63, targets.rpm)
        assertEquals(requireNotNull(cooled.phaseAt(240_500)).phase.heartRate.max, targets.hrMax)
    }

    @Test
    fun dashboardOnlyBindsCuesForCadenceAndFreshHeartRate() {
        val root = File("src/main/kotlin/com/fitbaus/bikebridge/host")
        val dashboard = root.resolve("BridgeDashboardView.kt").readText()
        val activity = root.resolve("NativeBridgeActivity.kt").readText()
        assertTrue(dashboard.contains("activeTargets?.rpmDirection(rpm)"))
        assertTrue(dashboard.contains("activeTargets?.hrDirection(hr)"))
        assertTrue(dashboard.contains("heartRate?.takeIf { it.fresh }?.bpm"))
        assertTrue(dashboard.contains("tile.up.bind(direction == MetricDirection.Up, live)"))
        assertTrue(dashboard.contains("tile.down.bind(direction == MetricDirection.Down, live)"))
        assertTrue(dashboard.contains("postInvalidateDelayed(50L)"))
        assertTrue(activity.contains("DashboardWorkoutTargets.project(service?.workoutRuntime()?.view()"))
    }
}
