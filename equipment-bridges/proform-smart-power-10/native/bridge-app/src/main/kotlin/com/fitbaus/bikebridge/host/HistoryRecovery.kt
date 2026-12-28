// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.WorkoutMetric
import com.fitbaus.workout.WorkoutSummary
import kotlin.math.abs

internal data class RecoveryBoundary(val second: Long, val estimated: Boolean = false)

internal data class RecoveryObservation(val second: Long, val bpm: Double)

internal data class RecoveryReading(val targetSecond: Long, val observation: RecoveryObservation, val drop: Double)

internal data class HistoryRecovery(
    val boundary: RecoveryBoundary?,
    val points: List<RecoveryObservation> = emptyList(),
    val baseline: RecoveryObservation? = null,
    val readings: List<RecoveryReading> = emptyList(),
    val trace: Boolean = false,
    val timingCaution: Boolean = false,
    val unavailable: String? = null,
)

internal object HistoryRecoveryBoundary {
    fun native(summary: WorkoutSummary): RecoveryBoundary? {
        val start = summary.earlyCooldownMs ?: summary.frozenPlan?.scheduledCooldownMs ?: return null
        if (start < 0 || start >= summary.activeMs) return null
        return RecoveryBoundary(start / 1000 + if (start % 1000 == 0L) 0 else 1)
    }

    private fun second(value: Any?): Long? = (value as? Number)?.toDouble()?.let {
        if (it.isFinite() && it >= 0 && it <= 9007199254740.0 && it % 1.0 == 0.0) it.toLong() else null
    }

    fun imported(summary: Map<*, *>, sessionId: String, durationSec: Long): RecoveryBoundary? {
        val vo2 = (summary["vo2_evidence"] as? Map<*, *>)?.takeIf { it["schema_version"] in setOf(1L, 2L) }
        val explicit = second(vo2?.get("cooldown_start_active_sec"))
        val response = (summary["workout_response"] as? Map<*, *>)?.takeIf {
            it["schemaVersion"] == 1L && it["sessionId"] == sessionId &&
                summary["athlete_id"] != null && it["athleteId"] == summary["athlete_id"]
        }
        val phases = (response?.get("phases") as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }
        val starts = phases.filter { it["kind"] == "cooldown" &&
            ((it["completedDurationSec"] as? Number)?.toDouble() ?: 0.0) > 0.0 }
            .mapNotNull { second(it["activeStartSec"]) }.distinct()
        if (starts.size > 1 || (explicit != null && starts.isNotEmpty() && starts.single() != explicit)) return null
        if (vo2?.containsKey("cooldown_start_active_sec") == true && explicit == null) return null
        val start = explicit ?: starts.singleOrNull() ?: return null
        return start.takeIf { it < durationSec }?.let { RecoveryBoundary(it) }
    }

    fun isFreestyle(summary: Map<*, *>): Boolean =
        (summary["intent"] as? String)?.equals("freestyle", ignoreCase = true) == true &&
            summary["vo2_evidence"] == null && summary["workout_response"] == null
}

internal class RecoveryCollector(
    private val durationSec: Long,
    private val boundary: RecoveryBoundary?,
    private val inferFreestyle: Boolean,
    private val timingCaution: Boolean,
    private val traceInterval: Long = 60,
) {
    private val rawHr = sortedMapOf<Long, Double>()
    private val traceHr = sortedMapOf<Long, Double>()
    private val watts = sortedMapOf<Long, Double>()
    private val resistance = sortedMapOf<Long, Double>()
    private val first = if (boundary != null) (boundary.second - 30).coerceAtLeast(0)
        else (durationSec - 360).coerceAtLeast(0)
    private val last = if (boundary != null) minOf(durationSec - 1, boundary.second + 150) else durationSec - 1

    fun observe(metric: WorkoutMetric, second: Long, value: Double, trace: Boolean = false) {
        if ((boundary == null && !inferFreestyle) || second !in first..last || !value.isFinite()) return
        val target = when (metric) {
            WorkoutMetric.HR -> if (value in 30.0..250.0) (if (trace) traceHr else rawHr) else null
            WorkoutMetric.WATTS -> watts.takeIf { inferFreestyle && value in 0.0..5000.0 }
            WorkoutMetric.RESISTANCE -> resistance.takeIf { inferFreestyle && value in 0.0..255.0 }
            WorkoutMetric.RPM, WorkoutMetric.ACTUAL_RESISTANCE -> null
        } ?: return
        if (!target.containsKey(second)) target[second] = value
    }

    private fun medians(start: Long, end: Long): Pair<Double, Double>? {
        val length = end - start
        if (length < 10) return null
        val power = watts.entries.filter { it.key in start until end }
        val load = resistance.entries.filter { it.key in start until end }
        if (power.size < length * 2 / 3 || load.size < maxOf(2L, (length + 7) / 8)) return null
        if (load.first().key - start > 8 || end - 1 - load.last().key > 8 ||
            load.zipWithNext().any { (a, b) -> b.key - a.key > 10 }) return null
        fun median(values: List<Double>): Double {
            val sorted = values.sorted()
            return (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2
        }
        return median(power.map { it.value }) to median(load.map { it.value })
    }

    private fun infer(): RecoveryBoundary? {
        if (!inferFreestyle || durationSec < 90) return null
        val from = maxOf(first + 30, durationSec - 300)
        val until = durationSec - 60
        if (from > until) return null
        for (candidate in from..until step 5) {
            val before = medians(candidate - 30, candidate) ?: continue
            if (before.first < 40 || before.second < 2) continue
            val after = medians(candidate, candidate + 30) ?: continue
            if (after.first > before.first * 0.7 || after.second > before.second - 1) continue
            val previous = medians(candidate - 10, candidate) ?: continue
            val immediate = medians(candidate, candidate + 10) ?: continue
            if (previous.first < before.first * 0.85 || previous.second < before.second - 0.5 ||
                immediate.first > before.first * 0.7 || immediate.second > before.second - 1) continue
            var cursor = candidate + 30
            var sustained = true
            while (cursor + 30 <= durationSec) {
                val next = medians(cursor, cursor + 30)
                if (next == null || next.first > before.first * 0.7 || next.second > before.second - 1) {
                    sustained = false
                    break
                }
                cursor += 30
            }
            if (sustained && durationSec - cursor >= 10) {
                val tail = medians(cursor, durationSec)
                sustained = tail != null && tail.first <= before.first * 0.7 && tail.second <= before.second - 1
            }
            if (sustained) return RecoveryBoundary(candidate, estimated = true)
        }
        return null
    }

    fun result(): HistoryRecovery {
        val start = boundary ?: infer() ?: return HistoryRecovery(null,
            unavailable = "Cooldown start could not be established.")
        val raw = build(start, rawHr, false, 5)
        if (raw.readings.isNotEmpty()) return raw
        val trace = build(start, traceHr, true, (traceInterval / 2).coerceIn(1, 30))
        return if (trace.readings.isNotEmpty() || (raw.baseline == null && trace.baseline != null)) trace else raw
    }

    private fun build(start: RecoveryBoundary, samples: Map<Long, Double>, trace: Boolean, tolerance: Long): HistoryRecovery {
        fun nearest(target: Long): RecoveryObservation? = samples.entries.asSequence()
            .filter { abs(it.key - target) <= tolerance }
            .minWithOrNull(compareBy<Map.Entry<Long, Double>> { abs(it.key - target) }.thenBy { it.key })
            ?.let { RecoveryObservation(it.key - start.second, it.value) }
        val baseline = nearest(start.second)
        val used = hashSetOf<Long>()
        val readings = if (baseline == null) emptyList() else listOf(60L, 120L).mapNotNull { elapsed ->
            if (start.second + elapsed > durationSec) return@mapNotNull null
            nearest(start.second + elapsed)?.takeIf { it.second > baseline.second && used.add(it.second) }?.let {
                RecoveryReading(elapsed, it, baseline.bpm - it.bpm)
            }
        }
        val points = samples.entries.filter { it.key - start.second in 0L..120L }
            .map { RecoveryObservation(it.key - start.second, it.value) }
        return HistoryRecovery(start, points, baseline, readings, trace, timingCaution,
            if (baseline == null) "No valid heart-rate reading near cooldown start." else null)
    }
}
