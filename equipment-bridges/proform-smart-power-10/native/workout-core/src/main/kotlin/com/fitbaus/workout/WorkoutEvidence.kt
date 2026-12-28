// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

public enum class WorkoutMetric { HR, RPM, WATTS, RESISTANCE, ACTUAL_RESISTANCE }

public data class WorkoutMetricReading(
    public val value: Int,
    public val sourceId: String,
    public val receivedElapsedMs: Long,
    public val evidenceSource: WorkoutEvidenceSource = WorkoutEvidenceSource.UNKNOWN,
)

public data class WorkoutSample(
    public val sessionId: String,
    public val activeSecond: Long,
    public val metric: WorkoutMetric,
    public val reading: WorkoutMetricReading,
)

public class WorkoutEvidenceBuffer {
    private val pending = linkedMapOf<Pair<Long, WorkoutMetric>, WorkoutSample>()
    private var owner: String? = null

    public fun clear() {
        pending.clear()
        owner = null
    }

    public fun observe(session: WorkoutSession, metric: WorkoutMetric, reading: WorkoutMetricReading, nowMs: Long): Boolean {
        if (session.status != WorkoutStatus.RUNNING) return false
        val anchor = requireNotNull(session.segmentElapsedMs)
        if (reading.receivedElapsedMs < anchor || reading.receivedElapsedMs > nowMs ||
            nowMs - reading.receivedElapsedMs > 2500L || reading.sourceId.isBlank()) return false
        val valid = when (metric) {
            WorkoutMetric.HR -> reading.value in 30..250
            WorkoutMetric.RPM -> reading.value in 0..250
            WorkoutMetric.WATTS -> reading.value in 0..5000
            WorkoutMetric.RESISTANCE -> reading.value in 0..255
            WorkoutMetric.ACTUAL_RESISTANCE -> reading.value in 0..22
        }
        if (!valid) return false
        if (owner != session.id) {
            clear()
            owner = session.id
        }
        val delta = reading.receivedElapsedMs - anchor
        if (delta > Long.MAX_VALUE - session.activeMs) return false
        val second = (session.activeMs + delta) / 1000L
        val key = second to metric
        if (pending.containsKey(key) || pending.size >= 64 ||
            pending.values.any { it.metric == metric && it.reading.sourceId == reading.sourceId }) return false
        pending[key] = WorkoutSample(session.id, second, metric, reading)
        return true
    }

    public fun completed(session: WorkoutSession): List<WorkoutSample> =
        if (owner == session.id) pending.values.filter { it.activeSecond < session.activeMs / 1000L } else emptyList()

    public fun committed(session: WorkoutSession) {
        if (owner != session.id || session.status != WorkoutStatus.RUNNING) {
            clear()
            return
        }
        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value.activeSecond < session.activeMs / 1000L) iterator.remove()
        }
    }
}

public data class WorkoutMetricStats(
    public val count: Long,
    public val sum: Long,
    public val min: Int?,
    public val max: Int?,
) {
    public val mean: Double? get() = if (count > 0) sum.toDouble() / count else null
    public fun coverage(activeMs: Long): Double =
        if (activeMs / 1000L > 0) (count.toDouble() / (activeMs / 1000L)).coerceIn(0.0, 1.0) else 0.0
}

public data class WorkoutHistoryEntry(
    public val summary: WorkoutSummary,
    public val metrics: Map<WorkoutMetric, WorkoutMetricStats>,
) {
    public val observedWorkKj: Double? get() = metrics[WorkoutMetric.WATTS]?.takeIf { it.count > 0 }?.sum?.div(1000.0)
}
