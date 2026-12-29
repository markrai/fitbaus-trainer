// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IdleAthletePickerTest {
    @Test
    fun fiveMinutesOfContinuousEligibilityAndInactivityAreRequired() {
        val gate = IdleAthleteGate()
        assertFalse(gate.update(0L, true))
        assertFalse(gate.update(299_999L, true))
        assertTrue(gate.update(300_000L, true))
        gate.activity(300_001L)
        assertFalse(gate.update(600_000L, true))
        assertTrue(gate.update(600_001L, true))
        assertFalse(gate.update(600_002L, false))
        assertFalse(gate.update(900_002L, true))
        assertTrue(gate.update(1_200_002L, true))
    }

    @Test
    fun requestedRowsAndLargerRosterRemainComplete() {
        val expected = listOf(emptyList(), emptyList(), listOf(2), listOf(3), listOf(2, 2),
            listOf(3, 2), listOf(3, 3), listOf(3, 2, 2), listOf(3, 3, 2), listOf(3, 3, 3), listOf(4, 3, 3))
        for (count in expected.indices) assertEquals(expected[count], IdleAthleteLayout.rows(count))
        for (count in 11..32) {
            val rows = IdleAthleteLayout.rows(count)
            assertEquals(count, rows.sum())
            assertTrue(rows.all { it in 1..4 })
        }
    }

    @Test
    fun avatarSizesScaleWithRowsAndAvatarAndNameShareCenteredTile() {
        assertEquals(224, IdleAthleteLayout.avatarSizeDp(1))
        assertEquals(160, IdleAthleteLayout.avatarSizeDp(2))
        assertEquals(112, IdleAthleteLayout.avatarSizeDp(3))
        assertEquals(88, IdleAthleteLayout.avatarSizeDp(4))
        val picker = File("src/main/kotlin/com/fitbaus/bikebridge/host/IdleAthletePicker.kt").readText()
        val tile = picker.substringAfter("val button = LinearLayout(context).apply").substringBefore("buttons.add(button)")
        assertTrue(tile.contains("orientation = LinearLayout.VERTICAL"))
        assertTrue(tile.contains("gravity = Gravity.CENTER"))
        assertTrue(tile.contains("LinearLayout.LayoutParams(dp(avatarSize), dp(avatarSize))"))
        assertTrue(tile.indexOf("addView(ImageView(context)") in 0 until tile.indexOf("addView(TextView(context)"))
        assertTrue(tile.contains("topMargin = dp(12)"))
        assertTrue(tile.contains("if (!switching) onSelect(athlete)"))
        assertFalse(tile.contains("setCompoundDrawables"))
        assertTrue(picker.contains("dp(avatarSize + 80)"))
    }

    @Test
    fun pickerShowsOnlyNamesAndCurrentAthleteDismissesWithoutSwitching() {
        val host = File("src/main/kotlin/com/fitbaus/bikebridge/host")
        val picker = host.resolve("IdleAthletePicker.kt").readText()
        assertTrue(picker.contains("text = athlete.name"))
        assertTrue(picker.contains("contentDescription = athlete.name"))
        assertFalse(picker.contains("Current rider"))
        assertFalse(picker.contains("text = \"Cancel\""))
        assertFalse(picker.contains("panel.addView(cancel"))
        assertTrue(picker.contains("if (!switching) onCancel()"))
        val activity = host.resolve("NativeBridgeActivity.kt").readText()
        val select = activity.substringAfter("private fun selectIdleAthlete(").substringBefore("private fun refreshStorage(")
        val current = select.indexOf("if (scope.athleteId == athlete.id)")
        val service = select.indexOf("val service = NativeBridgeService.instance")
        assertTrue(current >= 0 && service > current)
        val dismissal = select.substring(current, service)
        assertTrue(dismissal.contains("dismissIdleAthletePicker()"))
        assertTrue(dismissal.contains("return"))
        assertFalse(dismissal.contains("changeAthlete"))
        assertFalse(dismissal.contains("applyState()"))
        assertTrue(service < select.indexOf("runtime.changeAthlete("))
    }

    @Test
    fun dashboardUsesRealMediaCadenceAndAthleteSwitchingGuards() {
        val host = File("src/main/kotlin/com/fitbaus/bikebridge/host")
        val activity = host.resolve("NativeBridgeActivity.kt").readText()
        val guard = activity.substringAfter("private fun idlePickerEligible(").substringBefore("private fun updateIdleAthletePicker(")
        for (marker in listOf("hasWindowFocus()", "ArcadeMode.Dashboard", "floatingPlayer.visibility != View.VISIBLE",
            "booksContent.floatingPlayer.visibility != View.VISIBLE", "rpm == 0", "view.session?.terminal != false",
            "!runtime.historyImportStatus().running", "workoutPanel.idlePickerAvailable()")) assertTrue(guard.contains(marker), marker)
        assertTrue(activity.contains("roster.size > 1"))
        assertTrue(activity.contains("LocalAthleteChange.Select(athlete.id), expectedScope = scope"))
        assertTrue(activity.contains("scope.athleteId == athlete.id"))
        assertTrue(activity.contains("override fun onUserInteraction()"))
        val runtime = host.resolve("NativeWorkoutRuntime.kt").readText()
        assertTrue(runtime.contains("check(expectedScope == null || athleteScope() == expectedScope)"))
        assertTrue(runtime.contains("localAthleteRoster = athletes"))
        assertTrue(runtime.contains("localAthleteRoster = runCatching { database.localAthletes() }"))
    }
}
