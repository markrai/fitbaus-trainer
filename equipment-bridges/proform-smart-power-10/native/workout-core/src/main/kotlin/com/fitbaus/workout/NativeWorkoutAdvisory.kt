// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

public enum class AdvisoryStatus {
    UNAVAILABLE, WAITING_FOR_EVIDENCE, LOAD_DIFFERS, OBSERVING_RESPONSE, SHADOW_READY
}

public data class AdvisoryBikeEvidence(
    public val ready: Boolean,
    public val continuity: Long,
    public val resistance: WorkoutMetricReading?,
    public val cadence: WorkoutMetricReading?,
)

public data class WorkoutAdvisory(
    public val key: WorkoutPhaseKey?,
    public val status: AdvisoryStatus,
    public val issuedElapsedMs: Long,
    public val observedResistance: Int? = null,
    public val observedCadence: Int? = null,
    public val referenceResistance: Int? = null,
    public val referenceCadence: Int? = null,
    public val evaluation: GuidanceEvaluation? = null,
    public val requiresFreshHeartRate: Boolean = false,
) {
    public fun visibleFor(phase: WorkoutPhaseKey, nowMs: Long): Boolean =
        key == phase && nowMs >= issuedElapsedMs && nowMs - issuedElapsedMs <= 1500L
}

public class NativeWorkoutAdvisory {
    private var sessionId: String? = null
    private var phaseKey: WorkoutPhaseKey? = null
    private var continuity: Long? = null
    private var strapGeneration: String? = null
    private var state = BaselineGuidanceState()
    private var pendingHrTarget: Int? = null
    private var matchingSince: Long? = null
    private var lastHrId: String? = null
    private var lastHrMs: Long? = null
    private var lastTick: Long? = null
    private var lastSeenHr: Long? = null
    private var lastSeenResistance: Long? = null
    private var lastSeenCadence: Long? = null
    private val window = ArrayList<GuidanceHrSample>()
    private data class ShortResponse(val endMs: Long, val receivedMs: Long, val work: CompletedShortGuidanceWork)
    private var shortResponse: ShortResponse? = null

    public fun reset() {
        sessionId = null
        phaseKey = null
        continuity = null
        strapGeneration = null
        state = BaselineGuidanceState()
        pendingHrTarget = null
        lastTick = null
        lastSeenHr = null
        lastSeenResistance = null
        lastSeenCadence = null
        resetEvidence()
    }

    private fun clearResponse() {
        matchingSince = null
        shortResponse = null
        window.clear()
    }

    private fun resetEvidence() {
        clearResponse()
        lastHrId = null
        lastHrMs = null
    }

    private fun fresh(reading: WorkoutMetricReading?, now: Long): WorkoutMetricReading? =
        reading?.takeIf { it.sourceId.isNotBlank() && it.receivedElapsedMs >= 0 &&
            it.receivedElapsedMs <= now && now - it.receivedElapsedMs <= 2500L }

    private fun gap(previous: Long?, current: Long): Boolean =
        previous != null && (current < previous || current - previous > 2500L)

    public fun update(view: WorkoutView, bike: AdvisoryBikeEvidence, hr: NativeHeartRateObservation?,
        nowMs: Long, allowZeroBootstrap: Boolean = false,
        allowBaselineWithoutHr: Boolean = false): WorkoutAdvisory {
        val session = view.session
        if (!view.ready || session == null || session.status != WorkoutStatus.RUNNING || session.frozenPlan == null) {
            reset()
            return WorkoutAdvisory(null, AdvisoryStatus.UNAVAILABLE, nowMs)
        }
        val active = session.activeAt(nowMs)
        val projection = WorkoutPhaseProjection.project(session, active)
        if (projection == null) {
            reset()
            return WorkoutAdvisory(null, AdvisoryStatus.UNAVAILABLE, nowMs)
        }
        val phase = projection.current
        val key = projection.key
        val validHr = hr?.takeIf { it.bpm in 30..250 && it.sourceSampleId.isNotBlank() &&
            it.receivedElapsedMs >= 0 && it.receivedElapsedMs <= nowMs && nowMs - it.receivedElapsedMs <= 2500L }
        val generation = validHr?.sourceSampleId?.substringBeforeLast('-')
        val observed = fresh(bike.resistance, nowMs)?.takeIf { it.value in 1..15 || (allowZeroBootstrap && it.value == 0) }
        val cadence = fresh(bike.cadence, nowMs)?.takeIf { it.value in 5..250 }
        if (!bike.ready || observed == null || cadence == null || (!allowBaselineWithoutHr && validHr == null)) {
            reset()
            return WorkoutAdvisory(key, AdvisoryStatus.WAITING_FOR_EVIDENCE, nowMs)
        }
        val hrDiscontinuity = strapGeneration != generation ||
            (validHr != null && gap(lastSeenHr, validHr.receivedElapsedMs))
        val discontinuity = sessionId != session.id || continuity != bike.continuity ||
            (!allowBaselineWithoutHr && hrDiscontinuity) || gap(lastTick, nowMs) ||
            gap(lastSeenResistance, observed.receivedElapsedMs) || gap(lastSeenCadence, cadence.receivedElapsedMs)
        if (discontinuity) {
            reset()
            sessionId = session.id
            continuity = bike.continuity
            strapGeneration = generation
        } else if (hrDiscontinuity || validHr == null) {
            resetEvidence()
            if (pendingHrTarget != null && pendingHrTarget != observed.value && observed.value in 1..15) {
                state = state.copy(currentResistance = observed.value,
                    nextWorkResistance = if (state.phaseKind == NativePhaseKind.WORK) observed.value else state.nextWorkResistance)
            }
            pendingHrTarget = null
            if (hrDiscontinuity) state = state.copy(nextWorkResistance = null)
            strapGeneration = generation
        }
        lastTick = nowMs
        lastSeenHr = validHr?.receivedElapsedMs
        lastSeenResistance = observed.receivedElapsedMs
        lastSeenCadence = cadence.receivedElapsedMs
        val completed = if (phaseKey != key) shortResponse?.takeIf {
            it.endMs == phase.startMs && nowMs - it.receivedMs in 0L..2500L &&
                it.work.phaseId == state.phaseId
        }?.work else null
        val changedPhase = phaseKey != key
        if (changedPhase) {
            pendingHrTarget = null
            if (validHr == null) state = state.copy(nextWorkResistance = null)
            phaseKey = key
            resetEvidence()
        }
        val p = phase.phase
        val duration = ((phase.endMs - phase.startMs) / 1000L).toInt()
        val elapsed = ((active - phase.startMs) / 1000L).toInt()
        val seed = if (duration >= 180) AdaptiveWorkoutPrescription.initialResistance(session.frozenPlan.adaptiveReceipt, p, validHr?.bpm) else null
        val input = BaselineGuidanceInput(p.phaseId, p.kind, elapsed, duration, session.frozenPlan.plan.intent,
            p.heartRate.min, p.heartRate.max, emptyList(), completed, seed)
        val inheritedWorkTarget = changedPhase && p.kind == NativePhaseKind.WORK && state.nextWorkResistance != null
        val personalizedIncrease = changedPhase && seed == 9 && state.nextWorkResistance == null
        val baseline = ProFormBaselineGuidance.recommend(input, state)
        if (baseline.resistance != observed.value) {
            if (validHr != null && (personalizedIncrease || inheritedWorkTarget || baseline.priorEvaluation?.classification != null)) {
                pendingHrTarget = baseline.resistance
            }
            state = baseline.state
            resetEvidence()
            return WorkoutAdvisory(key, AdvisoryStatus.LOAD_DIFFERS, nowMs, observed.value, cadence.value,
                baseline.resistance, baseline.cadenceRpm,
                requiresFreshHeartRate = pendingHrTarget == baseline.resistance)
        }
        pendingHrTarget = null
        if (validHr == null) {
            state = baseline.state
            return WorkoutAdvisory(key, AdvisoryStatus.OBSERVING_RESPONSE, nowMs, observed.value, cadence.value,
                baseline.resistance, baseline.cadenceRpm)
        }
        val since = matchingSince ?: nowMs.also { matchingSince = it }
        val hrTime = validHr.receivedElapsedMs
        if (hrTime >= since && validHr.sourceSampleId != lastHrId && (lastHrMs?.let { hrTime > it } ?: true)) {
            lastHrId = validHr.sourceSampleId
            lastHrMs = hrTime
            val seconds = ((active - (nowMs - hrTime)).coerceAtLeast(0L) / 1000L).toDouble()
            if (window.lastOrNull()?.elapsedSeconds != seconds) window.add(GuidanceHrSample(seconds, validHr.bpm.toDouble()))
        }
        val cutoff = active / 1000L - 15L
        window.removeAll { it.elapsedSeconds < cutoff.toDouble() }
        while (window.size > 32) window.removeAt(0)
        val requiredWait = when (p.kind) {
            NativePhaseKind.WARMUP, NativePhaseKind.COOLDOWN -> 0
            NativePhaseKind.RECOVERY -> 30
            NativePhaseKind.WORK -> when {
                duration <= 75 -> (duration - 1).coerceAtLeast(0)
                duration <= 150 -> 60
                input.intent == "vo2_priority" && duration <= 240 -> 60
                else -> 90
            }
        }
        val responseQualified = nowMs - since >= requiredWait * 1000L &&
            GuidanceHrQuality.qualifiedMedian(window) != null
        val result = if (responseQualified) ProFormBaselineGuidance.recommend(input.copy(recentHeartRates = window.toList()), state)
            else baseline
        state = result.state
        if (result.resistance != observed.value) {
            if (responseQualified) pendingHrTarget = result.resistance
            resetEvidence()
        }
        else if (p.kind == NativePhaseKind.WORK && duration <= 75 && !state.shortEvaluated &&
            phase.remainingMs in 1L..2500L && nowMs - since >= (duration - 5).coerceAtLeast(0) * 1000L &&
            GuidanceHrQuality.qualifiedMedian(window) != null) {
            shortResponse = ShortResponse(phase.endMs, nowMs, CompletedShortGuidanceWork(p.phaseId,
                duration, observed.value, p.heartRate.min, p.heartRate.max, window.toList()))
        }
        return WorkoutAdvisory(key, if (responseQualified) AdvisoryStatus.SHADOW_READY else AdvisoryStatus.OBSERVING_RESPONSE,
            nowMs, observed.value, cadence.value, result.resistance, result.cadenceRpm, result.evaluation,
            requiresFreshHeartRate = pendingHrTarget == result.resistance)
    }
}
