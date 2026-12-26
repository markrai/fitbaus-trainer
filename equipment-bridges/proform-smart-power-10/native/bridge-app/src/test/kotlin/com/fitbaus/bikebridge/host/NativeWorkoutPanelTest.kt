// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class NativeWorkoutPanelTest {
    private fun source(name: String): String =
        File("src/main/kotlin/com/fitbaus/bikebridge/host/$name.kt").readText()

    @Test
    fun dashboardOwnsControlsButServiceOwnsRecording() {
        val activity = source("NativeBridgeActivity")
        val panel = source("NativeWorkoutPanel")
        val service = source("NativeBridgeService")
        val runtime = source("NativeWorkoutRuntime")
        assertTrue(activity.contains("dashboardContent.setWorkoutContent(workoutPanel)"))
        assertTrue(activity.contains("workoutPanel.bind(service?.workoutRuntime())"))
        assertTrue(activity.contains("workoutPanel.onHostPause()"))
        assertTrue(service.contains("workouts = NativeWorkoutRuntime(this, readHeartRate = { chestStrap?.reading() }, bikeReady = {"))
        assertTrue(runtime.contains("ScheduledThreadPoolExecutor(1)"))
        for (name in listOf("Start", "Pause", "Resume", "Finish", "Discard", "Retry save", "History")) {
            assertTrue(panel.contains(name), name)
        }
        for (name in listOf(panel, runtime)) {
            assertFalse(name.contains("setResistance("))
            assertFalse(name.contains("NativeHttpServer("))
        }
    }

    @Test
    fun phaseCuesAreServiceOwnedAndDashboardOnly() {
        val runtime = source("NativeWorkoutRuntime")
        val panel = source("NativeWorkoutPanel")
        assertTrue(runtime.contains("WorkoutPhaseCueTracker()"))
        assertTrue(runtime.contains("cueTracker.update"))
        assertTrue(panel.contains("WorkoutPhaseProjection.project"))
        assertTrue(panel.contains("phaseCue()?.visibleFor"))
        assertTrue(panel.contains("Next:"))
        assertTrue(panel.contains("progress.progress"))
        assertFalse(runtime.contains("ToneGenerator"))
        assertFalse(panel.contains("setResistance("))
    }

    @Test
    fun advisoryUsesServiceOwnedReadOnlyEvidence() {
        val runtime = source("NativeWorkoutRuntime")
        val service = source("NativeBridgeService")
        val panel = source("NativeWorkoutPanel")
        assertTrue(runtime.contains("NativeWorkoutAdvisory()"))
        assertTrue(runtime.contains("AdvisoryBikeEvidence(bikeReady(), observations.continuity"))
        assertTrue(service.contains("current.machine.canSetResistance"))
        assertTrue(panel.contains("Advisory only"))
        assertTrue(panel.contains("load differs; HR adaptation withheld"))
        assertFalse(runtime.contains("setResistance("))
        assertFalse(panel.contains("setResistance("))
    }

    @Test
    fun manualRetentionIsOptInAndUsesOnlyExistingSerializedUsbWritePath() {
        val runtime = source("NativeWorkoutRuntime")
        val service = source("NativeBridgeService")
        val usb = source("NativeUsbSession")
        val panel = source("NativeWorkoutPanel")
        assertTrue(runtime.contains("ManualResistanceHold()"))
        assertTrue(runtime.contains("manualHold.authorized(decision)"))
        assertTrue(service.contains("workouts?.externalResistanceRequested()"))
        assertTrue(usb.contains("pendingResistance.compareAndSet(null, local)"))
        assertTrue(usb.contains("observed == hold.level"))
        assertTrue(panel.contains("A reset to zero after a latch suspends hold"))
        assertTrue(usb.contains("pending.manualHold?.mayTransmit?.invoke()"))
        assertTrue(panel.contains("Enable resistance hold"))
        assertTrue(panel.contains("Release resistance hold"))
        assertTrue(panel.contains("Hold enabled · release"))
        assertTrue(panel.contains("Hold suspended · re-enable"))
        assertTrue(panel.contains("Resistance hold enabled. Pedal at your selected level."))
        assertTrue(panel.contains("hold may latch the current observed resistance"))
        assertTrue(runtime.contains("Manual hold field2: elapsedMs="))
        assertTrue(runtime.contains("fun manualHoldPolling()"))
        assertTrue(usb.contains("fieldsForCycle(cycle, armed)"))
        assertTrue(usb.contains("val armed = manualHoldPolling()"))
        assertTrue(usb.contains("manual hold read cycle="))
        assertTrue(usb.contains("5_000_000_000L"))
        assertTrue(service.contains("manualHoldPolling = { workouts?.manualHoldPolling() == true }"))
        assertTrue(panel.contains("runtime?.releaseManualHold()"))
        assertFalse(runtime.contains("advisoryEngine.recommend"))
    }

    @Test
    fun workoutSamplesAreSeparateAndMigrationIsAdditive() {
        val store = source("NativeWorkoutDatabase")
        assertTrue(store.contains("\"fitbaus-workouts.db\", null, 3"))
        assertTrue(store.contains("oldVersion in 1..2 && newVersion == 3"))
        assertTrue(store.contains("ALTER TABLE workout_session ADD COLUMN frozen_plan TEXT"))
        assertTrue(store.contains("ALTER TABLE workout_session ADD COLUMN early_cooldown_ms INTEGER"))
        assertTrue(store.contains("PRIMARY KEY(session_id, active_sec, metric)"))
        assertTrue(store.contains("UNIQUE(session_id, metric, source_id)"))
        assertTrue(store.contains("evidence.completed(next)"))
        assertTrue(store.indexOf("evidence.committed(next)") > store.lastIndexOf("db.endTransaction()"))
        assertTrue(store.contains("LIMIT 20 OFFSET ?"))
        assertFalse(store.contains("DROP TABLE"))
        assertFalse(store.contains("fitbaus-cycling-analytics.db"))
    }
}
