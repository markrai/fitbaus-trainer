// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.WorkoutStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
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
        assertTrue(service.contains("workouts = NativeWorkoutRuntime(this, readHeartRate = { chestStrap?.readingFor(workouts?.athleteScope()) }, bikeReady = {"))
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
        assertTrue(panel.contains("private val progress = WorkoutProgressView(activity)"))
        assertTrue(panel.contains("progress.bind(timeline)"))
        assertTrue(source("WorkoutProgressView").contains("addView(bar, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))"))
        assertFalse(panel.contains("ProgressBar(activity"))
        assertFalse(runtime.contains("ToneGenerator"))
        assertFalse(panel.contains("setResistance("))
    }

    @Test
    fun nativeGuidanceUsesServiceOwnedEvidenceAndSimpleTargets() {
        val runtime = source("NativeWorkoutRuntime")
        val service = source("NativeBridgeService")
        val panel = source("NativeWorkoutPanel")
        assertTrue(runtime.contains("NativeWorkoutAdvisory()"))
        assertTrue(runtime.contains("AdvisoryBikeEvidence(bikeReady(), observations.continuity"))
        assertTrue(service.contains("controllerWorkout?.view()?.canResumeRecording == true"))
        assertTrue(panel.contains("Target R"))
        assertTrue(panel.contains("Automatic resistance unavailable"))
        assertFalse(panel.contains("resistanceMode"))
        assertFalse(panel.contains("enableAutomaticResistance()"))
        assertFalse(panel.contains("cancelStagingTest()"))
        assertFalse(source("NativeBridgeActivity").contains("cancelStagingControl()"))
        assertTrue(runtime.contains("stagingControl?.pauseAutomatic()"))
        val start = runtime.substringAfter("private fun WorkoutCoordinator.startControllerWorkout(").substringBefore("private fun submit(")
        assertTrue(start.contains("if (result != WorkoutResult.APPLIED) controller.endWhenStationary()"))
        assertTrue(start.contains("else view().session?.let { session ->"))
        assertTrue(start.contains("if (plan != null) stagingControl?.startAutomatic(session.id)"))
        assertTrue(start.indexOf("val result = start(plan)") < start.indexOf("stagingControl?.startAutomatic(session.id)"))
        for (diagnostic in listOf("Advisory only", "STAGING ONLY", "Test once", "fixed legacy HR targets", "field 2 R")) {
            assertFalse(panel.contains(diagnostic), diagnostic)
        }
        assertFalse(runtime.contains("setResistance("))
        assertFalse(panel.contains("setResistance("))
    }

    @Test
    fun nativeAppHasNoManualHoldOrExternalResistanceControlPath() {
        val runtime = source("NativeWorkoutRuntime")
        val service = source("NativeBridgeService")
        val usb = source("NativeUsbSession")
        val panel = source("NativeWorkoutPanel")
        val activity = source("NativeBridgeActivity")
        assertTrue(service.contains("externalResistanceEnabled = false"))
        assertFalse(service.contains("onResistance ="))
        assertFalse(service.contains("onManualHoldPoll ="))
        assertFalse(service.contains("manualHoldPolling ="))
        assertFalse(runtime.contains("ManualResistanceHold"))
        assertFalse(panel.contains("Enable resistance hold"))
        assertFalse(activity.contains("releaseManualHold"))
        assertTrue(usb.contains("externalResistanceEnabled && controllerWorkout == null"))
        assertFalse(runtime.contains("advisoryEngine.recommend"))
    }

    @Test
    fun recordingPausePresentationDistinguishesAutomaticAndExplicitPause() {
        assertEquals("BIKE PAUSED · Pedal to resume recording",
            WorkoutPausePresentation.notice(WorkoutStatus.PAUSED, true, true))
        assertEquals("RECORDING PAUSED · Pedaling is not being recorded. Tap Resume.",
            WorkoutPausePresentation.notice(WorkoutStatus.PAUSED, false, true))
        for (automatic in listOf(false, true)) {
            assertEquals("RECORDING PAUSED · Pedaling is not being recorded. Resume when the bike session is ready.",
                WorkoutPausePresentation.notice(WorkoutStatus.PAUSED, automatic, false))
        }
        assertNull(WorkoutPausePresentation.notice(null, false, false))
        for (status in WorkoutStatus.values().filter { it != WorkoutStatus.PAUSED }) {
            assertNull(WorkoutPausePresentation.notice(status, false, true))
        }
        val panel = source("NativeWorkoutPanel")
        assertTrue(panel.contains("WorkoutPausePresentation.notice("))
        assertTrue(panel.contains("sessionStatus in setOf(WorkoutStatus.PAUSED, WorkoutStatus.INTERRUPTED) -> !assessment && controller.canResumeWorkout"))
        val resume = source("NativeWorkoutRuntime").substringAfter("fun resume(id: String").substringBefore("fun finish(")
        assertTrue(resume.contains("if (NativeVo2Workout.isAssessment(view().session?.frozenPlan)) return@submit WorkoutResult.REJECTED"))
        assertTrue(resume.indexOf("NativeVo2Workout.isAssessment") in 0 until resume.indexOf("recordingPolicy.resume"))
        assertTrue(source("NativeWorkoutRuntime").contains("recordingPolicy.resume(this, id, controller.view(), controller::start,"))
        assertTrue(panel.contains("timer.setTextColor(timerColor)"))
        assertTrue(panel.contains("status.setTextColor(statusColor)"))
    }

    @Test
    fun bottomControlsUseTransparentOutlinedBackgrounds() {
        val panel = source("NativeWorkoutPanel")
        assertFalse(panel.contains("athleteName"))
        val controls = panel.substringAfter("for (button in listOf(useRecommendation,").substringBefore("cooldown.setOnClickListener")
        assertTrue(controls.contains("applyOutline(button)"))
        assertTrue(controls.contains("applyOutline(endBikeSession)"))
        assertTrue(controls.contains("setMargins(dp(3), dp(3), dp(3), dp(3))"))
        val outline = panel.substringAfter("private fun applyOutline(").substringBefore("private fun iconButton(")
        assertTrue(outline.contains("setColor(Color.TRANSPARENT)"))
        assertTrue(outline.contains("setStroke(dp(width).coerceAtLeast(1), color)"))
        assertTrue(outline.contains("width: Int = 1"))
        assertTrue(outline.contains("addState(intArrayOf(), outline(Color.WHITE))"))
        assertTrue(outline.contains("-android.R.attr.state_enabled"))
        assertTrue(outline.contains("android.R.attr.state_pressed"))
        assertTrue(outline.contains("android.R.attr.state_focused"))
        assertTrue(outline.contains("button.backgroundTintList = null"))
    }

    @Test
    fun idleStatusReclaimsSpaceWithoutHidingWorkoutWarnings() {
        val panel = source("NativeWorkoutPanel")
        val status = panel.substringAfter("setText(status, when {").substringBefore("if (automationWarning.isNotEmpty())")
        assertFalse(panel.contains("Ride at your own pace"))
        assertTrue(status.contains("null -> \"\""))
        assertTrue(status.contains("if (session.status == WorkoutStatus.COMPLETED) \"Last workout saved\" else \"\""))
        assertTrue(status.contains("status.visibility = if (status.text.isEmpty()) View.GONE else View.VISIBLE"))
        assertTrue(status.contains("Workout storage unavailable"))
        assertTrue(status.contains("Planned workout completed"))
        assertTrue(status.contains("requireNotNull(pauseNotice)"))
    }

    @Test
    fun titleSelectionCyclesAllWorkoutsIncludingFreestyleAndWraps() {
        val plans = listOf("aerobic", "threshold", "recovery")
        assertEquals("aerobic", WorkoutSelectionCycle.next(plans, null, 1))
        assertEquals("threshold", WorkoutSelectionCycle.next(plans, "aerobic", 1))
        assertEquals("recovery", WorkoutSelectionCycle.next(plans, "threshold", 1))
        assertNull(WorkoutSelectionCycle.next(plans, "recovery", 1))
        assertEquals("recovery", WorkoutSelectionCycle.next(plans, null, -1))
        assertNull(WorkoutSelectionCycle.next(plans, "aerobic", -1))
        assertEquals("aerobic", WorkoutSelectionCycle.next(plans, "missing", 1))
        assertNull(WorkoutSelectionCycle.next(emptyList(), null, 1))
        val panel = source("NativeWorkoutPanel")
        assertTrue(panel.contains("timer.gravity = Gravity.CENTER"))
        assertTrue(panel.contains("heading.gravity = Gravity.CENTER"))
        assertTrue(panel.contains("timer.setOnClickListener { chooseWorkout() }"))
        assertTrue(panel.contains("previousWorkout.setOnClickListener { cycleWorkout(-1) }"))
        assertTrue(panel.contains("nextWorkout.setOnClickListener { cycleWorkout(1) }"))
        assertTrue(panel.contains("previousWorkout.visibility = if (live) View.GONE else View.VISIBLE"))
        assertTrue(panel.contains("timer.isClickable = canChoose"))
        assertTrue(panel.contains("target.choosePreferredWorkout(scope.athleteId, planId, it, scope)"))
        assertFalse(panel.contains("R.drawable.workout_person_cycling"))
    }

    @Test
    fun activeWorkoutIconsPreserveActionAndRecoverySemantics() {
        val panel = source("NativeWorkoutPanel")
        for (icon in listOf("books_pause", "workout_flag", "workout_trash", "workout_trending_down")) {
            assertTrue(panel.contains("iconButton(R.drawable.$icon,"), icon)
        }
        assertTrue(panel.contains("pause.setOnClickListener(primaryAction)"))
        assertTrue(panel.contains("val showPause = live && sessionStatus == WorkoutStatus.RUNNING && !importing && view?.storageError != true"))
        assertTrue(panel.contains("pause.isEnabled = primary.isEnabled"))
        assertTrue(panel.contains("primary.visibility = if (showStart || showPause) View.GONE else View.VISIBLE"))
        assertTrue(panel.contains("runAction(target) { target.finish(session.id, it) }"))
        assertTrue(panel.contains("setTitle(\"Discard workout?\")"))
        assertTrue(panel.contains(".setPositiveButton(\"Discard\")"))
        assertTrue(panel.contains("runAction(target) { target.discard(session.id, it) }"))
        assertFalse(panel.contains("setText(secondary,"))
        assertFalse(panel.contains("setText(discard,"))
        assertFalse(panel.contains("cooldown.text ="))
        assertTrue(panel.contains("runAction(target) { target.earlyCooldown(session.id, it) }"))
        assertTrue(panel.contains("cooldown.isEnabled = !busy && canCool"))
        for (label in listOf("Keep paused", "Resume", "Retry save", "Recover", "Cool down")) {
            assertTrue(panel.contains(label), label)
        }
    }

    @Test
    fun finishAndDiscardDoNotDependOnControllerReadinessOrStationaryPedals() {
        val panel = source("NativeWorkoutPanel")
        val runtime = source("NativeWorkoutRuntime")
        val finish = runtime.substringAfter("fun finish(id:").substringBefore("fun retrySave")
        val discard = runtime.substringAfter("fun discard(id:").substringBefore("fun endBikeSession")
        assertTrue(finish.contains("this.finish(id)"))
        assertTrue(discard.contains("this.discard(id)"))
        assertFalse(finish.contains("controllerWorkout"))
        assertFalse(discard.contains("controllerWorkout"))
        assertTrue(panel.lineSequence().any { it.trim() == "secondary.isEnabled = !busy && canFinish" })
        assertTrue(panel.lineSequence().any { it.trim() == "discard.isEnabled = !busy && ready && live" })
        val publish = runtime.substringAfter("private fun publish()")
        assertTrue(publish.contains("controllerWorkout.endWhenStationary()"))
        assertTrue(publish.contains("session == null || session.terminal"))
        assertTrue(publish.contains("WorkoutStatus.FINALIZING, WorkoutStatus.SAVE_FAILED"))
        assertTrue(runtime.substringAfter("fun endBikeSession(").substringBefore("private fun WorkoutCoordinator").contains("controllerWorkout?.end()"))
    }

    @Test
    fun workoutSamplesAreSeparateAndMigrationIsAdditive() {
        val store = source("NativeWorkoutDatabase")
        assertTrue(store.contains("databaseName: String = \"fitbaus-workouts.db\""))
        assertTrue(store.contains("databaseName, null, 11"))
        assertTrue(store.contains("oldVersion in 1..10 && newVersion == 11"))
        assertTrue(store.contains("if (oldVersion < 10) expandAthleteIdentity(db)"))
        assertTrue(store.contains("CREATE TABLE pre_workout_hrv"))
        assertTrue(store.contains("REFERENCES workout_session(id) ON DELETE CASCADE"))
        assertTrue(store.contains("createPreWorkoutHrv(db)"))
        assertTrue(store.contains("ALTER TABLE workout_session ADD COLUMN frozen_plan TEXT"))
        assertTrue(store.contains("ALTER TABLE workout_session ADD COLUMN early_cooldown_ms INTEGER"))
        assertTrue(store.contains("PRIMARY KEY(session_id, active_sec, metric)"))
        assertTrue(store.contains("UNIQUE(session_id, metric, source_id)"))
        assertTrue(store.contains("evidence.completed(next)"))
        assertTrue(store.indexOf("evidence.committed(next)") > store.lastIndexOf("db.endTransaction()"))
        assertTrue(store.contains("LIMIT 20 OFFSET ?"))
        assertEquals(listOf("DROP TABLE athlete_identity"), Regex("DROP TABLE [A-Za-z_]+").findAll(store).map { it.value }.toList())
        assertTrue(store.contains("PRAGMA foreign_key_check"))
        assertFalse(store.contains("fitbaus-cycling-analytics.db"))
    }
}
