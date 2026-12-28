// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import kotlin.math.abs
import kotlin.math.floor

public data class PassivePhase(
    public val kind: String,
    public val intensity: String?,
    public val plannedSec: Long,
    public val completedSec: Long,
    public val hr: ResponseScalar?,
    public val watts: ResponseScalar?,
    public val cadence: ResponseScalar?,
    public val workloadSource: String?,
)

public data class PassiveObservation(
    public val sessionId: String,
    public val observedAt: String,
    public val intensity: String,
    public val hr: Double,
    public val watts: Double,
    public val workloadSource: String,
)

public data class PassiveQualification(
    public val observations: List<PassiveObservation>,
    public val reasons: Set<String>,
)

public data class PassiveTrend(
    public val intensity: String,
    public val hrMin: Int,
    public val baselineWatts: Double,
    public val candidateWatts: Double,
    public val guardedWatts: Double,
    public val changePercent: Double,
    public val quality: String,
    public val sampleCount: Int,
    public val distinctDates: Int,
    public val firstAt: String,
    public val lastAt: String,
    public val recentSessionIds: List<String>,
    public val digest: String,
) {
    public val algorithm: String get() = "fitness-refinement-v2"
    public val eligibleForPrescription: Boolean get() = false
}

public object PassiveFitness {
    private fun round(value: Double): Double = floor(value * 1000 + 0.5) / 1000
    private fun window(hr: Double): Int = floor(hr / 2).toInt() * 2
    private fun median(values: List<Double>): Double {
        val ordered = values.sorted()
        val middle = ordered.size / 2
        return if (ordered.size % 2 == 0) (ordered[middle - 1] + ordered[middle]) / 2 else ordered[middle]
    }

    public fun phaseReason(phase: PassivePhase): String? {
        if (phase.kind != "work" || phase.intensity !in setOf("aerobic_base", "threshold")) return "unsupported_phase_semantics"
        if (phase.plannedSec < 480 || phase.completedSec < 480) return "phase_too_short"
        if (phase.completedSec.toDouble() / phase.plannedSec < 0.9) return "low_phase_completion"
        val hr = phase.hr ?: return "low_phase_hr_coverage"
        if (hr.coverageRatio < 0.8) return "low_phase_hr_coverage"
        val watts = phase.watts ?: return "unsupported_workload_provenance"
        if (phase.workloadSource !in setOf("measured_watts", "calibrated_watts")) return "unsupported_workload_provenance"
        if (watts.coverageRatio < if (phase.workloadSource == "measured_watts") 0.8 else 0.9) return "low_phase_workload_coverage"
        if (hr.median !in 80.0..200.0) return "implausible_hr"
        if (watts.median !in 30.0..600.0) return "implausible_watts"
        if (hr.max - hr.min > 45 || abs(hr.end - hr.median) > 20) return "unstable_hr"
        if ((watts.max - watts.min) / watts.mean > 0.35) return "unstable_workload"
        val cadence = phase.cadence ?: return "missing_or_unstable_cadence"
        if (cadence.coverageRatio < 0.75 || cadence.mean !in 45.0..120.0 || cadence.max - cadence.min > 25)
            return "missing_or_unstable_cadence"
        return null
    }

    public fun qualify(sessionId: String, observedAt: String, cancelled: Boolean, completion: Double,
        hrCoverage: Double, freshCoverage: Double, phases: List<PassivePhase>): PassiveQualification {
        val reason = when {
            cancelled -> "cancelled"
            completion < 0.8 -> "low_completion"
            hrCoverage < 0.75 -> "low_session_hr_coverage"
            freshCoverage < 0.75 -> "low_fresh_workload_coverage"
            else -> null
        }
        if (reason != null) return PassiveQualification(emptyList(), setOf(reason))
        val reasons = linkedSetOf<String>()
        val groups = linkedMapOf<Pair<String, Int>, MutableList<PassivePhase>>()
        for (phase in phases) {
            val rejection = phaseReason(phase)
            if (rejection != null) reasons.add(rejection)
            else groups.getOrPut(requireNotNull(phase.intensity) to window(round(requireNotNull(phase.hr).median))) {
                mutableListOf()
            }.add(phase)
        }
        if (groups.isEmpty()) return PassiveQualification(emptyList(), reasons + "no_qualified_phase")
        val observations = groups.mapNotNull { (key, group) ->
            val sources = group.map { it.workloadSource }.distinct()
            if (sources.size != 1) return@mapNotNull null
            val duration = group.sumOf { it.completedSec }
            fun weighted(selector: (PassivePhase) -> Double): Double =
                round(group.sumOf { selector(it) * it.completedSec } / duration)
            PassiveObservation(sessionId, observedAt, key.first,
                weighted { round(requireNotNull(it.hr).median) }, weighted { requireNotNull(it.watts).median },
                requireNotNull(sources.single()))
        }
        return PassiveQualification(observations, if (observations.isEmpty()) setOf("unsupported_workload_provenance") else reasons)
    }

    private fun minimum(rows: List<PassiveObservation>): Int =
        if (rows.any { it.workloadSource == "calibrated_watts" }) 5 else 4
    private fun dates(rows: List<PassiveObservation>): Int = rows.map { it.observedAt.take(10) }.distinct().size
    private data class Selection(val eligibleAt: String, val rows: List<PassiveObservation>)
    private fun digest(rows: List<PassiveObservation>): String {
        var hash = 0x811c9dc5.toInt()
        val value = rows.joinToString("\n") {
            listOf(it.sessionId, it.observedAt, it.intensity,
                java.lang.String.format(java.util.Locale.US, "%.3f", it.hr),
                java.lang.String.format(java.util.Locale.US, "%.3f", it.watts), it.workloadSource).joinToString("\u001f")
        }
        for (ch in value) hash = (hash xor ch.code) * 0x01000193
        return (hash.toLong() and 0xffffffffL).toString(16).padStart(8, '0')
    }

    public fun rebuild(observations: List<PassiveObservation>, formalAnchor: String? = null): PassiveTrend? {
        val sorted = observations.filter { formalAnchor == null || it.observedAt > formalAnchor }
            .sortedWith(compareBy<PassiveObservation> { it.observedAt }.thenBy { it.sessionId })
        val groups = sorted.groupBy { it.intensity to window(it.hr) }
        val selection = groups.values.mapNotNull { group ->
            val rows = group.distinctBy { it.sessionId }
            val first = rows.indices.firstOrNull { end ->
                val prefix = rows.subList(0, end + 1)
                prefix.size >= minimum(prefix) && dates(prefix) >= 4
            } ?: return@mapNotNull null
            Selection(rows[first].observedAt, rows)
        }.sortedWith(compareBy<Selection> { it.eligibleAt }.thenBy { it.rows.first().intensity }
            .thenBy { window(it.rows.first().hr) }).firstOrNull() ?: return null
        val selected = selection.rows
        val min = minimum(selected)
        if (selected.size < min || dates(selected) < 4) return null
        val baseline = median(selected.take(min).map { it.watts })
        var guarded = baseline
        var candidate = baseline
        for (index in min until selected.size) {
            candidate = median(selected.subList(maxOf(0, index - 3), index + 1).map { it.watts })
            if (candidate > guarded) guarded += minOf(candidate - guarded, guarded * 0.015)
            else if (selected.subList(index - 2, index + 1).all { it.watts < guarded * 0.98 }) {
                guarded -= minOf(guarded - candidate, guarded * 0.0075)
            }
        }
        val watts = selected.map { it.watts }
        val center = median(watts)
        val mad = round(median(watts.map { abs(it - center) }))
        val storedBaseline = round(baseline)
        val storedGuarded = round(guarded)
        val measured = selected.all { it.workloadSource == "measured_watts" }
        val quality = when {
            measured && selected.size >= 8 && mad / storedBaseline <= 0.05 -> "high"
            measured && selected.size >= 6 && mad / storedBaseline <= 0.1 -> "moderate"
            else -> "low"
        }
        return PassiveTrend(selected.first().intensity, window(selected.first().hr), storedBaseline, round(candidate),
            storedGuarded, round((storedGuarded - storedBaseline) / storedBaseline * 100),
            quality, selected.size, dates(selected), selected.first().observedAt, selected.last().observedAt,
            selected.takeLast(16).map { it.sessionId }, digest(selected))
    }
}
