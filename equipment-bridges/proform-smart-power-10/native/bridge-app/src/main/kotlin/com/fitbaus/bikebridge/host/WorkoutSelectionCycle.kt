// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

internal object WorkoutSelectionCycle {
    fun next(planIds: List<String>, current: String?, direction: Int): String? {
        require(direction == -1 || direction == 1)
        val choices = listOf<String?>(null) + planIds
        val index = choices.indexOf(current).coerceAtLeast(0)
        return choices[(index + direction + choices.size) % choices.size]
    }
}
