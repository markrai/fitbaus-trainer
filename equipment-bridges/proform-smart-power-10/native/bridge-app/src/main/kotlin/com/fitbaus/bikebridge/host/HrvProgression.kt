// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import java.time.LocalDate
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

internal data class HrvDay(
    val date: LocalDate,
    val observation: StoredPreWorkoutHrv,
    val rollingMs: Double?,
    val rollingDays: Int,
)

internal data class HrvBaseline(
    val days: Int,
    val lowerMs: Double?,
    val upperMs: Double?,
    val comparison: String,
)

internal data class HrvProgression(
    val observations: List<StoredPreWorkoutHrv> = emptyList(),
    val daily: List<HrvDay> = emptyList(),
    val baseline: HrvBaseline = HrvBaseline(0, null, null, "insufficient"),
) {
    companion object {
        const val baselineDays = 28L
        const val minimumBaselineDays = 10
        const val trendDays = 7L
        const val minimumTrendDays = 3

        fun build(rows: List<StoredPreWorkoutHrv>): HrvProgression {
            val observations = rows.filter {
                it.algorithm == PreWorkoutHrvCapture.ALGORITHM && it.endedWallMs > 0 &&
                    it.rmssdMs.isFinite() && it.rmssdMs >= 0 &&
                    it.meanHrBpm.isFinite() && it.meanHrBpm in 30.0..250.0 &&
                    it.durationMs in 59_000.0..62_000.0 && it.intervals >= 16 &&
                    it.pairs == it.intervals - 1 && it.retransmits >= 0
            }.sortedBy { it.endedWallMs }
            val selected = observations.distinctBy { HistoricalProgressionPolicy.date(it.endedWallMs) }
            val daily = selected.mapIndexed { index, row ->
                val date = HistoricalProgressionPolicy.date(row.endedWallMs)
                val recent = selected.subList(0, index + 1).asReversed().takeWhile {
                    HistoricalProgressionPolicy.date(it.endedWallMs) >= date.minusDays(trendDays - 1)
                }
                val logs = recent.mapNotNull { it.rmssdMs.takeIf { value -> value > 0 }?.let(::ln) }
                HrvDay(date, row, if (logs.size >= minimumTrendDays) exp(logs.average()) else null, logs.size)
            }
            val latest = daily.lastOrNull() ?: return HrvProgression(observations, daily)
            val prior = daily.asReversed().drop(1).takeWhile { it.date >= latest.date.minusDays(baselineDays) }
                .mapNotNull { it.observation.rmssdMs.takeIf { value -> value > 0 }?.let(::ln) }
            val baseline = if (prior.size < minimumBaselineDays) HrvBaseline(prior.size, null, null, "insufficient")
            else {
                val mean = prior.average()
                val sd = sqrt(prior.sumOf { (it - mean) * (it - mean) } / (prior.size - 1))
                val lower = exp(mean - sd)
                val upper = exp(mean + sd)
                val value = latest.observation.rmssdMs
                val comparison = when {
                    value <= 0 -> "unclassified"
                    value < lower -> "below"
                    value > upper -> "above"
                    else -> "within"
                }
                HrvBaseline(prior.size, lower, upper, comparison)
            }
            return HrvProgression(observations, daily, baseline)
        }
    }
}
