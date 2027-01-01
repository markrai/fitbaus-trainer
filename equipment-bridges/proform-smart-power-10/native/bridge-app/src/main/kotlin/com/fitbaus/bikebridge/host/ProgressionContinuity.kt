// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import kotlin.math.abs

internal object ProgressionContinuity {
    const val MAX_PAUSED_MS = 60_000L
    const val RESUME_SETTLE_SECONDS = 60L
    private const val MAX_GAP_SECONDS = 5L
    private const val MAX_CLOCK_SPREAD_MS = 2000L

    fun safeRanges(watts: Map<Long, AerobicReading>, cadence: Map<Long, AerobicReading>): List<LongRange> {
        val result = mutableListOf<LongRange>()
        var first: Long? = null
        var previous = 0L
        var minOffset = 0L
        var maxOffset = 0L
        var generation = ""
        fun finish() {
            val from = first ?: return
            if (from + RESUME_SETTLE_SECONDS <= previous)
                result.add(from + RESUME_SETTLE_SECONDS..previous)
            first = null
        }
        for ((second, power) in watts.toSortedMap()) {
            val rpm = cadence[second] ?: continue
            if (second < 0 || power.received < 0 || power.sourceId != rpm.sourceId ||
                power.received != rpm.received || rpm.value !in 1.0..300.0 ||
                power.value !in 0.0..5000.0) continue
            val group = power.sourceId.substringBeforeLast(':', "")
            if (group.count { it == ':' } != 1) continue
            val offset = power.received - second * 1000L
            if (first != null && (second - previous > MAX_GAP_SECONDS || group != generation ||
                    maxOf(maxOffset, offset) - minOf(minOffset, offset) > MAX_CLOCK_SPREAD_MS)) finish()
            if (first == null) {
                first = second
                minOffset = offset
                maxOffset = offset
                generation = group
            } else {
                minOffset = minOf(minOffset, offset)
                maxOffset = maxOf(maxOffset, offset)
            }
            previous = second
        }
        finish()
        return result
    }

    fun intersect(work: List<LongRange>, safe: List<LongRange>): List<LongRange> =
        work.flatMap { range -> safe.mapNotNull {
            val start = maxOf(range.first, it.first)
            val end = minOf(range.last, it.last)
            if (start <= end) start..end else null
        } }

    fun rejection(unknownGap: Boolean, overlapping: Boolean, pausedMs: Long,
        activeMs: Long, wallMs: Long, equipmentCurrent: Boolean, sameDate: Boolean): String? = when {
        !equipmentCurrent -> "Outside confirmed equipment period"
        unknownGap -> "Unknown recording gap"
        overlapping -> "Overlapping native rides"
        pausedMs < 0L -> "Invalid pause duration"
        pausedMs > MAX_PAUSED_MS -> "More than 60 seconds paused"
        activeMs <= 0L || activeMs > 14_400_000L ||
            abs(wallMs - activeMs - pausedMs) > 5000L -> "Inconsistent ride timing"
        !sameDate -> "Crosses UTC date boundary"
        else -> null
    }
}
