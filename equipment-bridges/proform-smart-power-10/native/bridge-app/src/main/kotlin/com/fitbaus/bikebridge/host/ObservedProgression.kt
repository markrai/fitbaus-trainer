// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.FrozenWorkoutPlan
import com.fitbaus.workout.NativePhaseKind
import java.time.LocalDate

internal data class ObservedPair(val second: Long, val hr: Double, val watts: Double)
internal data class ObservedBandPoint(val date: LocalDate, val context: String, val band: Int,
    val mean: Double, val seconds: Int)
internal data class ObservedBandSeries(val context: String, val band: Int, val points: List<ObservedBandPoint>)
internal data class ObservedBands(val heartRate: List<ObservedBandSeries> = emptyList(),
    val power: List<ObservedBandSeries> = emptyList())

internal object ObservedProgression {
    private const val MIN_SECONDS = 60

    fun nativeWork(plan: FrozenWorkoutPlan?, duration: Long, earlyCooldownMs: Long?): List<LongRange> {
        if (plan == null) return trimmedWork(duration)
        val end = minOf(duration, (earlyCooldownMs ?: plan.scheduledCooldownMs) / 1000)
        return plan.plan.phases.filter { it.kind == NativePhaseKind.WORK }.mapNotNull {
            val start = (it.activeStartSec ?: plan.plan.warmSec).toLong()
            val finish = minOf(end, (it.activeEndSec ?: (plan.plan.warmSec + plan.plan.sustainSec)).toLong())
            if (finish > start) start until finish else null
        }
    }

    fun trimmedWork(duration: Long): List<LongRange> =
        if (duration > 420) listOf(300L until duration - 120) else emptyList()

    fun importedWork(summary: Map<*, *>, session: String, owner: String?, duration: Long,
        cooldown: RecoveryBoundary?): List<LongRange> {
        val response = summary["workout_response"]
        if (owner != null && HistoricalResponseReader.valid(response, owner, session)) {
            val row = response.historyObject()
            if (HistoricalPassiveEvidence.responseSecond(row["completion"].historyObject()["completedActiveSec"]) == duration) {
                return row["phases"].historyArray().mapNotNull { item ->
                    val phase = item.historyObject()
                    if (phase["kind"] != "work") return@mapNotNull null
                    val start = HistoricalPassiveEvidence.responseSecond(phase["activeStartSec"])
                    val completed = HistoricalPassiveEvidence.responseSecond(phase["completedDurationSec"])
                    val end = minOf(duration, start + completed, cooldown?.second ?: duration)
                    if (end > start) start until end else null
                }
            }
        }
        val trimmed = trimmedWork(duration)
        return if (cooldown == null) trimmed else trimmed.mapNotNull {
            val end = minOf(it.last + 1, cooldown.second)
            if (end > it.first) it.first until end else null
        }
    }

    fun points(date: LocalDate, context: String, ranges: List<LongRange>,
        pairs: Sequence<ObservedPair>): Pair<List<ObservedBandPoint>, List<ObservedBandPoint>> {
        val valid = pairs.filter { pair ->
            pair.hr in 80.0..200.0 && pair.watts in 30.0..600.0 &&
                ranges.any { pair.second in it }
        }.distinctBy { it.second }.toList()
        fun group(band: (ObservedPair) -> Int, value: (ObservedPair) -> Double) =
            valid.groupBy(band).mapNotNull { (key, rows) ->
                if (rows.size < MIN_SECONDS) null else ObservedBandPoint(date, context, key,
                    rows.map(value).average(), rows.size)
            }
        return group({ it.watts.toInt() / 10 * 10 }, { it.hr }) to
            group({ it.hr.toInt() / 10 * 10 }, { it.watts })
    }

    fun series(points: List<ObservedBandPoint>): List<ObservedBandSeries> =
        points.groupBy { it.context to it.band }.map { (key, rows) ->
            val days = rows.groupBy { it.date }.toSortedMap().map { (date, values) ->
                val seconds = values.sumOf { it.seconds }
                ObservedBandPoint(date, key.first, key.second,
                    values.sumOf { it.mean * it.seconds } / seconds, seconds)
            }
            ObservedBandSeries(key.first, key.second, days)
        }.sortedWith(compareByDescending<ObservedBandSeries> { it.points.size }
            .thenByDescending { it.points.sumOf { point -> point.seconds } }
            .thenBy { it.context }.thenBy { it.band })
}
