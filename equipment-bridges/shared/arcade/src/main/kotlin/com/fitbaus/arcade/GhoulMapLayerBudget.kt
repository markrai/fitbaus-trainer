// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.arcade

internal object GhoulMapLayerBudget {
    const val MAX_EDGE = 2048
    const val MAX_BYTES = 8L * 1024 * 1024

    fun permits(width: Int, height: Int): Boolean =
        width in 1..MAX_EDGE && height in 1..MAX_EDGE &&
            width.toLong() * height * 4 <= MAX_BYTES
}
