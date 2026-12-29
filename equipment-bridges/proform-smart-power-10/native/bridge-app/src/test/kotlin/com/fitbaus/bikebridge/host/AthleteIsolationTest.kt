// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AthleteIsolationTest {
    private val host = File("src/main/kotlin/com/fitbaus/bikebridge/host")

    @Test
    fun preferenceKeysSeparateRidersAndSettingTypes() {
        val a = "athlete-a"
        val b = "athlete-b"
        val values = mutableMapOf(
            AthletePreferenceKeys.plan(a) to "threshold",
            AthletePreferenceKeys.plan(b) to "aerobic",
            AthletePreferenceKeys.strapAddress(a) to "strap-a",
            AthletePreferenceKeys.strapAddress(b) to "strap-b",
            AthletePreferenceKeys.strapName(a) to "Alpha",
            AthletePreferenceKeys.strapName(b) to "Beta",
        )
        assertEquals(6, values.size)
        values.remove(AthletePreferenceKeys.plan(b))
        values.remove(AthletePreferenceKeys.strapAddress(b))
        assertEquals("threshold", values[AthletePreferenceKeys.plan(a)])
        assertEquals("strap-a", values[AthletePreferenceKeys.strapAddress(a)])
        assertEquals("Alpha", values[AthletePreferenceKeys.strapName(a)])
        assertEquals(null, values[AthletePreferenceKeys.plan(b)])
        assertEquals(null, values[AthletePreferenceKeys.strapAddress(b)])
    }

    @Test
    fun legacyStrapIsAdoptedOnlyOnUnambiguousFirstBinding() {
        assertTrue(AthletePreferenceKeys.adoptLegacyStrap(initialized = false, onlyAthlete = true))
        assertFalse(AthletePreferenceKeys.adoptLegacyStrap(initialized = false, onlyAthlete = false))
        assertFalse(AthletePreferenceKeys.adoptLegacyStrap(initialized = true, onlyAthlete = true))
        assertFalse(AthletePreferenceKeys.adoptLegacyStrap(initialized = true, onlyAthlete = false))
    }

    @Test
    fun selectionScopeDistinguishesReturningRiderFromOldScreen() {
        val first = AthleteScope("a", "first")
        val second = AthleteScope("b", "second")
        val returned = AthleteScope("a", "third")
        assertNotEquals(first, second)
        assertNotEquals(first, returned)
        assertEquals(first, first.copy())
    }

    @Test
    fun runtimeRestoresPreferencesAndResetsTransientEvidenceOnRiderChange() {
        val runtime = host.resolve("NativeWorkoutRuntime.kt").readText()
        val publish = runtime.substringAfter("private fun publishAthlete(").substringBefore("fun choosePreferredWorkout(")
        for (marker in listOf("preferences.read(athlete.id)", "database.clearPending()", "resetBikeReadings()",
            "advisoryEngine.reset()", "recordingPolicy.clear()", "AthleteScope(athlete.id", "onAthleteSelected(")) {
            assertTrue(publish.contains(marker), marker)
        }
        val choice = runtime.substringAfter("fun choosePreferredWorkout(").substringBefore("fun view()")
        assertTrue(choice.contains("worker.execute"))
        assertTrue(choice.contains("selectedAthlete?.id != expectedAthlete"))
        assertTrue(choice.contains("current.session?.terminal == false"))
        assertTrue(choice.contains("preferences.save(expectedAthlete, planId)"))
        assertTrue(host.resolve("NativeWorkoutPanel.kt").readText().contains("preferredPlanId(it.id)"))
    }

    @Test
    fun dashboardUsesCompactActionsAndProfileSwitchChangesTheActiveRider() {
        val panel = host.resolve("NativeWorkoutPanel.kt").readText()
        assertFalse(panel.contains("\"WORKOUTS\""))
        assertFalse(panel.contains("switchAthlete"))
        for (icon in listOf("books_play", "workout_square_library", "ic_settings", "workout_previous_triangle", "workout_next_triangle")) {
            assertTrue(panel.contains("iconButton(R.drawable.$icon,"), icon)
        }
        assertTrue(panel.contains("start.setOnClickListener(primaryAction)"))
        assertTrue(panel.contains("start.isEnabled = primary.isEnabled"))
        assertTrue(panel.contains("primary.visibility = if (showStart || showPause) View.GONE else View.VISIBLE"))
        assertFalse(panel.contains("athleteName"))
        assertTrue(panel.contains("selectedAthleteId != athlete?.id"))
        val header = host.resolve("BridgeNavigationHeader.kt").readText()
        val activity = host.resolve("NativeBridgeActivity.kt").readText()
        assertTrue(header.contains("R.drawable.workout_user_round"))
        assertTrue(header.contains("AthleteAvatarDrawable.icon(context, avatar?.icon, avatar?.color ?: PRIMARY, PROFILE_ICON_DP)"))
        assertTrue(header.contains("if (displayedAvatar != avatar)"))
        assertTrue(activity.contains("navigationHeader.bindProfile(profileRuntime?.activeAthlete(), workoutPanel.profileAvailable(profileRuntime))"))
        assertTrue(activity.contains("onOpenProfile = ::openAthleteProfile"))
        assertTrue(activity.contains("NativeWorkoutPanel(this, ::openPairingSettings)"))
        assertTrue(panel.contains("cooldown, discard, history, settings))"))
        assertFalse(panel.contains("private val profile ="))
        assertFalse(panel.contains("R.drawable.workout_person_cycling"))
        val profile = host.resolve("AthleteProfileActivity.kt").readText()
        assertTrue(profile.contains("changeAthlete(LocalAthleteChange.Select(choices[which].id))"))
        assertTrue(profile.contains("runtime.changeAthlete(current.id, change)"))
        assertTrue(profile.contains("result.onSuccess {\n                    finish()"))
        assertFalse(profile.contains("EXTRA_SELECT_ATHLETE"))
    }

    @Test
    fun athleteProfileUsesOneEditableDemographicsRow() {
        val profile = host.resolve("AthleteProfileActivity.kt").readText()
        val row = profile.substringAfter("val demographicsRow =").substringBefore("status = label(")
        val fields = listOf("Age", "Weight", "Height", "Sex", "VO₂", "Avatar")
        var previous = -1
        for (field in fields) {
            val index = row.indexOf("demographicButton(demographicsRow, \"$field\")")
            assertTrue(index > previous, field)
            previous = index
        }
        assertFalse(profile.contains("toolbar.addView(edit)"))
        assertFalse(profile.contains("toolbar.addView(save)"))
        assertTrue(profile.contains("PopupMenu(this, sex)"))
        assertTrue(profile.contains("values.copy(userVo2 = number)"))
        assertTrue(profile.contains("it.saveAthleteProfile(values, owner)"))
        assertTrue(profile.contains("if (!loaded || busy || !scopeCurrent()) return"))
    }

    @Test
    fun peripheralBindingAndHistoryActionsRejectPreviousRider() {
        val strap = host.resolve("NativeChestStrap.kt").readText()
        val bind = strap.substringAfter("fun bindAthlete(").substringBefore("fun selected()")
        assertTrue(bind.indexOf("boundScope = null") in 0 until bind.indexOf("disconnectGatt()"))
        assertTrue(bind.indexOf("disconnectGatt()") < bind.indexOf("boundScope = scope"))
        assertTrue(bind.contains("AthletePreferenceKeys.strapAddress(athleteId)"))
        assertTrue(strap.contains("if (scope == null || boundScope != scope) return null"))
        assertTrue(strap.contains("observation?.takeIf { boundScope == scope }"))
        val service = host.resolve("NativeBridgeService.kt").readText()
        assertTrue(service.contains("chestStrap?.readingFor(workouts?.athleteScope())"))
        assertTrue(service.contains("chestStrap?.bindAthlete(scope, onlyAthlete)"))
        val runtime = host.resolve("NativeWorkoutRuntime.kt").readText()
        assertTrue(runtime.contains("athleteScope() != expectedScope -> WorkoutResult.REJECTED"))
        assertTrue(runtime.contains("athleteScope() == expectedScope && database.athleteId() == expectedAthlete"))
        for (name in listOf("AthleteProfileActivity", "WorkoutHistoryActivity")) {
            val screen = host.resolve("$name.kt").readText()
            assertTrue(screen.contains("scopeCurrent()"))
            assertTrue(screen.contains("readForAthlete(scope.athleteId)"))
            assertTrue(screen.contains("override fun onResume()"))
        }
    }
}
