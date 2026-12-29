// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import java.io.File
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AthleteAvatarTest {
    @Test
    fun everyRequestedIconRoundTripsWithItsStableColor() {
        val expected = listOf("bird", "bone", "cat", "dog", "duck", "egg", "origami", "panda", "paw-print", "rabbit", "rat", "snail", "squirrel", "turtle", "worm")
        assertEquals(expected, AthleteAvatarIcon.entries.map { it.key })
        for (icon in AthleteAvatarIcon.entries) {
            val avatar = AthleteAvatar.choose(icon, null, Random(11))
            assertEquals(avatar, AthleteAvatar.decode(avatar.encode()))
            assertEquals(avatar, AthleteAvatar.choose(icon, avatar, Random(99)))
        }
        val previous = AthleteAvatar.choose(AthleteAvatarIcon.CAT, null, Random(11))
        val next = AthleteAvatar.choose(AthleteAvatarIcon.DOG, previous, Random(11))
        assertNotEquals(previous.colorIndex, next.colorIndex)
        assertNull(AthleteAvatar.decode(null))
        for (bad in listOf("cat", "alien:1", "cat:-1", "cat:999", "cat:x", "cat:1:2")) {
            assertNull(AthleteAvatar.decode(bad))
        }
        assertNotEquals(AthletePreferenceKeys.avatar("a"), AthletePreferenceKeys.avatar("b"))
        assertNotEquals(AthletePreferenceKeys.avatar("a"), AthletePreferenceKeys.plan("a"))
    }

    @Test
    fun avatarWritesAreScopedAndPickerUsesPersistedAppearance() {
        val host = File("src/main/kotlin/com/fitbaus/bikebridge/host")
        val runtime = host.resolve("NativeWorkoutRuntime.kt").readText()
        val setter = runtime.substringAfter("fun setAthleteAvatar(").substringBefore("fun athleteScope()")
        assertTrue(setter.contains("athleteScope() != scope -> WorkoutResult.REJECTED"))
        assertTrue(setter.contains("preferences.saveAvatar(scope.athleteId, icon)"))
        assertTrue(setter.contains("if (it.id == scope.athleteId) it.copy(avatar = saved)"))
        val preferences = host.resolve("AthleteWorkoutPreferences.kt").readText()
        assertTrue(preferences.contains("putString(AthletePreferenceKeys.avatar(athleteId), next.encode()).commit()"))
        val profile = host.resolve("AthleteProfileActivity.kt").readText()
        assertTrue(profile.contains("ListPopupWindow(this)"))
        assertTrue(profile.contains("runtime.setAthleteAvatar(scope, icon)"))
        val picker = host.resolve("IdleAthletePicker.kt").readText()
        assertTrue(picker.contains("AthleteAvatarDrawable.circle(context, athlete.avatar, avatarSize)"))
        assertTrue(picker.contains("text = athlete.name"))
        for (icon in AthleteAvatarIcon.entries) {
            assertTrue(File("src/main/res/drawable/avatar_${icon.key.replace('-', '_')}.xml").isFile, icon.key)
        }
    }
}
