// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

internal class IdleAthleteGate {
    private var eligibleSince: Long? = null

    fun activity(now: Long) {
        eligibleSince = now
    }

    fun update(now: Long, eligible: Boolean): Boolean {
        if (!eligible) {
            eligibleSince = null
            return false
        }
        val since = eligibleSince
        if (since == null || now < since) {
            eligibleSince = now
            return false
        }
        return now - since >= 300_000L
    }
}

internal object IdleAthleteLayout {
    fun avatarSizeDp(rowCount: Int): Int = when (rowCount) {
        1 -> 224
        2 -> 160
        3 -> 112
        else -> 88
    }

    fun rows(count: Int): List<Int> = when (count) {
        0, 1 -> emptyList()
        2 -> listOf(2)
        3 -> listOf(3)
        4 -> listOf(2, 2)
        5 -> listOf(3, 2)
        6 -> listOf(3, 3)
        7 -> listOf(3, 2, 2)
        8 -> listOf(3, 3, 2)
        9 -> listOf(3, 3, 3)
        10 -> listOf(4, 3, 3)
        else -> if (count > 10) List(count / 4) { 4 } + listOf(count % 4).filter { it > 0 } else emptyList()
    }
}
