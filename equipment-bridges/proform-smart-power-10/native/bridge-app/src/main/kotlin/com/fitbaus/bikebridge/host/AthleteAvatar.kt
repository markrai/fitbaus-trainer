// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import kotlin.random.Random

internal enum class AthleteAvatarIcon(val key: String, val label: String) {
    BIRD("bird", "Bird"),
    BONE("bone", "Bone"),
    CAT("cat", "Cat"),
    DOG("dog", "Dog"),
    DUCK("duck", "Duck"),
    EGG("egg", "Egg"),
    ORIGAMI("origami", "Origami"),
    PANDA("panda", "Panda"),
    PAW_PRINT("paw-print", "Paw Print"),
    RABBIT("rabbit", "Rabbit"),
    RAT("rat", "Rat"),
    SNAIL("snail", "Snail"),
    SQUIRREL("squirrel", "Squirrel"),
    TURTLE("turtle", "Turtle"),
    WORM("worm", "Worm");

    companion object {
        fun fromKey(key: String): AthleteAvatarIcon? = entries.firstOrNull { it.key == key }
    }
}

internal data class AthleteAvatar(val icon: AthleteAvatarIcon, val colorIndex: Int) {
    init { require(colorIndex in palette.indices) }

    val color: Int get() = palette[colorIndex]
    fun encode(): String = "${icon.key}:$colorIndex"

    companion object {
        private val palette = listOf(
            0xFF80CBC4.toInt(), 0xFFFFB74D.toInt(), 0xFF90CAF9.toInt(), 0xFFCE93D8.toInt(),
            0xFFF48FB1.toInt(), 0xFFA5D6A7.toInt(), 0xFFFFD54F.toInt(), 0xFF9FA8DA.toInt(),
            0xFFFFAB91.toInt(), 0xFF80DEEA.toInt(), 0xFFC5E1A5.toInt(), 0xFFB39DDB.toInt(),
        )

        fun choose(icon: AthleteAvatarIcon, previous: AthleteAvatar?, random: Random = Random.Default): AthleteAvatar {
            if (previous?.icon == icon) return previous
            val choices = palette.indices.filter { it != previous?.colorIndex }
            return AthleteAvatar(icon, choices[random.nextInt(choices.size)])
        }

        fun decode(raw: String?): AthleteAvatar? {
            val parts = raw?.split(':') ?: return null
            if (parts.size != 2) return null
            val icon = AthleteAvatarIcon.fromKey(parts[0]) ?: return null
            val color = parts[1].toIntOrNull()?.takeIf { it in palette.indices } ?: return null
            return AthleteAvatar(icon, color)
        }
    }
}
