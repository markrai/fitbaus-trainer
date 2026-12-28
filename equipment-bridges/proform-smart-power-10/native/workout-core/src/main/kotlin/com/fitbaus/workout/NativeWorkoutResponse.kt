// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

public enum class WorkoutEvidenceSource {
    DIRECT_HR, CONTROLLER_CADENCE, CONTROLLER_REPORTED_WATTS, CONTROLLER_REQUESTED_LEVEL_READBACK, CONTROLLER_ACTUAL_LEVEL_READBACK, UNKNOWN
}

public data class ResponseObservation(
    public val second: Long,
    public val metric: WorkoutMetric,
    public val value: Double,
    public val source: WorkoutEvidenceSource = WorkoutEvidenceSource.UNKNOWN,
)

public data class ResponseScalar(
    public val sampleCount: Int,
    public val coverageRatio: Double,
    public val mean: Double,
    public val median: Double,
    public val min: Double,
    public val max: Double,
    public val end: Double,
)

public data class NativePhaseResponse(
    public val phaseInstanceId: String,
    public val phase: NativePrescriptionPhase,
    public val activeStartSec: Long,
    public val activeEndSec: Long,
    public val completedDurationSec: Long,
    public val metrics: Map<WorkoutMetric, ResponseScalar>,
    public val sources: Map<WorkoutMetric, Set<WorkoutEvidenceSource>>,
)

public data class NativeWorkoutResponse(
    public val sessionId: String,
    public val athleteId: String,
    public val plannedActiveSec: Long,
    public val completedActiveSec: Long,
    public val completionFraction: Double,
    public val earlyCooldown: Boolean,
    public val unknownGap: Boolean,
    public val pausedMs: Long,
    public val finishReason: FinishReason,
    public val phases: List<NativePhaseResponse>,
    public val coverage: Map<WorkoutMetric, Double>,
) {
    public val schemaVersion: Int get() = 1
    public val eligibleForPrescription: Boolean get() = false
}

public object NativeWorkoutResponseDeriver {
    private data class Window(val phase: NativePrescriptionPhase, val start: Long, val end: Long)
    private fun ceilSecond(ms: Long): Long = ms / 1000 + if (ms % 1000 == 0L) 0 else 1
    private fun ratio(count: Int, duration: Long): Double =
        if (duration > 0) (count.toDouble() / duration).coerceIn(0.0, 1.0) else 0.0

    public fun summarize(values: List<Double>, duration: Long): ResponseScalar? {
        if (values.isEmpty()) return null
        require(duration >= values.size && values.all { it.isFinite() })
        val sorted = values.sorted()
        val middle = sorted.size / 2
        val median = if (sorted.size % 2 == 0) (sorted[middle - 1] + sorted[middle]) / 2 else sorted[middle]
        return ResponseScalar(values.size, ratio(values.size, duration), values.average(), median,
            sorted.first(), sorted.last(), values.last())
    }

    public fun derive(summary: WorkoutSummary, observations: Sequence<ResponseObservation>): NativeWorkoutResponse? {
        val frozen = summary.frozenPlan ?: return null
        val plan = frozen.plan
        val completed = summary.activeMs / 1000
        val planned = plan.totalSec.toLong()
        require(summary.activeMs in 0..frozen.endMs(summary.earlyCooldownMs))
        val cooldown = summary.earlyCooldownMs?.let(::ceilSecond) ?: (plan.warmSec + plan.sustainSec).toLong()
        val end = ceilSecond(frozen.endMs(summary.earlyCooldownMs))
        val warm = plan.phases.filter { it.kind == NativePhaseKind.WARMUP && it.activeStartSec != null }
            .ifEmpty { listOf(plan.phases.first()) }
        val main = plan.phases.filter { it.kind == NativePhaseKind.WORK || it.kind == NativePhaseKind.RECOVERY }
        val windows = (warm + main).mapNotNull { phase ->
            val start = phase.activeStartSec?.toLong() ?: if (phase.kind == NativePhaseKind.WARMUP) 0L else plan.warmSec.toLong()
            val normalEnd = phase.activeEndSec?.toLong() ?: if (phase.kind == NativePhaseKind.WARMUP)
                plan.warmSec.toLong() else (plan.warmSec + plan.sustainSec).toLong()
            val stop = minOf(normalEnd, cooldown)
            if (stop > start) Window(phase, start, stop) else null
        } + Window(plan.phases.last(), cooldown, end)
        val values = windows.map { mutableMapOf<WorkoutMetric, MutableList<Double>>() }
        val sources = windows.map { mutableMapOf<WorkoutMetric, MutableSet<WorkoutEvidenceSource>>() }
        val last = mutableMapOf<WorkoutMetric, Long>()
        var index = 0
        var prior = -1L
        val ambiguous = summary.earlyCooldownMs?.takeIf { it % 1000 != 0L }?.div(1000)
        for (observation in observations) {
            val second = observation.second
            require(second >= prior) { "Observations must be ordered by active second" }
            prior = second
            if (second < 0 || second >= completed || second == ambiguous) continue
            val valid = when (observation.metric) {
                WorkoutMetric.HR -> observation.value in 30.0..250.0
                WorkoutMetric.RPM -> observation.value in 0.0..250.0
                WorkoutMetric.WATTS -> observation.value in 0.0..5000.0
                WorkoutMetric.RESISTANCE -> observation.value in 0.0..255.0
                WorkoutMetric.ACTUAL_RESISTANCE -> observation.value in 0.0..22.0
            }
            if (!valid || last[observation.metric] == second) continue
            while (index < windows.lastIndex && second >= windows[index].end) index++
            val window = windows[index]
            if (second !in window.start until window.end) continue
            last[observation.metric] = second
            values[index].getOrPut(observation.metric) { mutableListOf() }.add(observation.value)
            sources[index].getOrPut(observation.metric) { mutableSetOf() }.add(observation.source)
        }
        val phases = windows.mapIndexed { i, window ->
            val duration = (minOf(window.end, completed) - window.start).coerceAtLeast(0)
            NativePhaseResponse("${window.phase.phaseId}@${window.start}-${window.end}", window.phase,
                window.start, window.end, duration,
                values[i].mapValues { requireNotNull(summarize(it.value, duration)) },
                sources[i].mapValues { it.value.toSet() })
        }
        return NativeWorkoutResponse(summary.sessionId, summary.athleteId, planned, completed,
            if (planned > 0) (completed.toDouble() / planned).coerceIn(0.0, 1.0) else 0.0,
            summary.earlyCooldownMs != null, summary.unknownGap, summary.pausedMs, summary.finishReason, phases,
            WorkoutMetric.values().associateWith { metric ->
                ratio(phases.sumOf { it.metrics[metric]?.sampleCount ?: 0 }, completed)
            })
    }
}
