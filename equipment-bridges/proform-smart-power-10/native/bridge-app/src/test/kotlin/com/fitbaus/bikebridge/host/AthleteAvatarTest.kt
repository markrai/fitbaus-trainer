// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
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
}
