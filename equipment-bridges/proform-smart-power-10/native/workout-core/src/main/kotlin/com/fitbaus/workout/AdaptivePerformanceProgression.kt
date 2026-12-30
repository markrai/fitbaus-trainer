// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

public data class AdaptiveTrainingAttempt(
    public val planId: String,
    public val sessionId: String,
    public val endedMs: Long,
    public val plannedSec: Int,
    public val completedSec: Long,
    public val targetMin: Int,
    public val targetMax: Int,
    public val initialResistance: Int,
    public val response: AdaptiveResponseEvidence?,
) {
    init {
        require(planId.isNotBlank() && sessionId.matches(Regex("[A-Za-z0-9._:-]{1,256}")) && endedMs > 0)
        require(plannedSec in 180..86400 && completedSec in 0L..plannedSec.toLong())
        require(targetMin in 30..250 && targetMax in targetMin..250 && initialResistance in 1..9)
        require(response == null || (response.origin == AdaptiveEvidenceOrigin.NATIVE &&
            response.sessionId == sessionId && response.endedMs == endedMs))
    }
}

public enum class AdaptiveDurationDecision { HOLD, EXTEND, SHORTEN }

public data class AdaptiveDurationProgression(
    public val previousSec: Int,
    public val completedSec: Long,
    public val catalogSec: Int,
    public val nextSec: Int,
    public val previousMin: Int,
    public val previousMax: Int,
    public val decision: AdaptiveDurationDecision,
    public val corroboratingSessionId: String?,
) {
    init {
        require(catalogSec in 180..86400 && previousSec in lower(catalogSec)..upper(catalogSec))
        require(completedSec in 0L..previousSec.toLong() && nextSec in lower(catalogSec)..upper(catalogSec))
        require(previousMin in 30..250 && previousMax in previousMin..250)
        require(kotlin.math.abs(nextSec - previousSec) <= step(catalogSec))
        require(when (decision) {
            AdaptiveDurationDecision.HOLD -> nextSec == previousSec && corroboratingSessionId == null
            AdaptiveDurationDecision.SHORTEN -> nextSec < previousSec && corroboratingSessionId == null
            AdaptiveDurationDecision.EXTEND -> nextSec > previousSec &&
                corroboratingSessionId?.matches(Regex("[A-Za-z0-9._:-]{1,256}")) == true
        })
    }

    public val explanation: String get() = when (decision) {
        AdaptiveDurationDecision.HOLD -> "Sustained duration held at ${nextSec / 60} min"
        AdaptiveDurationDecision.EXTEND -> "Sustained duration ${previousSec / 60} → ${nextSec / 60} min after two comparable near-complete rides"
        AdaptiveDurationDecision.SHORTEN -> "Sustained duration ${previousSec / 60} → ${nextSec / 60} min after an early finish with elevated HR"
    }

    internal companion object {
        fun lower(base: Int): Int = maxOf(180, base * 80 / 100)
        fun upper(base: Int): Int = minOf(86400, base * 110 / 100)
        fun step(base: Int): Int = ((base / 20 / 60) * 60).coerceIn(60, 300)
    }
}

public object AdaptivePerformanceProgression {
    public fun decide(base: NativeWorkoutPlan, attempts: List<AdaptiveTrainingAttempt>): AdaptiveDurationProgression? =
        select(base, attempts)?.second

    internal fun select(base: NativeWorkoutPlan, attempts: List<AdaptiveTrainingAttempt>):
        Pair<AdaptiveTrainingAttempt, AdaptiveDurationProgression>? {
        val phase = AdaptiveWorkoutPrescription.phase(base) ?: return null
        val recent = attempts.filter { it.planId == base.id }
            .sortedWith(compareByDescending<AdaptiveTrainingAttempt> { it.endedMs }.thenBy { it.sessionId })
            .distinctBy { it.sessionId }
        for (index in recent.indices) {
            val attempt = recent[index]
            val decision = decideAttempt(base, phase, attempt, recent.getOrNull(index + 1))
            if (decision != null) return attempt to decision
        }
        return null
    }

    private fun decideAttempt(base: NativeWorkoutPlan, phase: NativePrescriptionPhase,
        latest: AdaptiveTrainingAttempt, previous: AdaptiveTrainingAttempt?): AdaptiveDurationProgression? {
        val response = latest.response ?: return null
        if (response.kind == AdaptiveResponseKind.ACTUAL_LEVEL_PHASE) return null
        val catalog = base.sustainSec
        if (latest.plannedSec !in AdaptiveDurationProgression.lower(catalog)..AdaptiveDurationProgression.upper(catalog) ||
            response.intensity != phase.intensityId || latest.targetMax - phase.heartRate.max !in -5..0 ||
            latest.targetMin - phase.heartRate.min != latest.targetMax - phase.heartRate.max) return null
        if (response.kind != AdaptiveResponseKind.STEADY && response.hr < latest.targetMax + 3) return null
        fun successful(attempt: AdaptiveTrainingAttempt): Boolean {
            val observed = attempt.response ?: return false
            return observed.kind == AdaptiveResponseKind.STEADY && observed.intensity == phase.intensityId &&
                attempt.completedSec * 100 >= attempt.plannedSec.toLong() * 95 &&
                observed.hr in attempt.targetMin.toDouble()..attempt.targetMax.toDouble() &&
                observed.resistance >= attempt.initialResistance
        }
        val shortened = latest.completedSec * 100 < latest.plannedSec.toLong() * 80 &&
            response.hr >= latest.targetMax + 3
        val comparable = previous != null && previous.endedMs < latest.endedMs &&
            latest.endedMs - previous.endedMs <= 28L * 86_400_000 &&
            previous.plannedSec == latest.plannedSec && previous.targetMin == latest.targetMin &&
            previous.targetMax == latest.targetMax && previous.initialResistance == latest.initialResistance &&
            previous.response?.resistance == response.resistance &&
            successful(previous) && successful(latest)
        val step = AdaptiveDurationProgression.step(catalog)
        val next = when {
            shortened -> maxOf(AdaptiveDurationProgression.lower(catalog), latest.plannedSec - step)
            comparable -> minOf(AdaptiveDurationProgression.upper(catalog), latest.plannedSec + step)
            else -> latest.plannedSec
        }
        val decision = when {
            next > latest.plannedSec -> AdaptiveDurationDecision.EXTEND
            next < latest.plannedSec -> AdaptiveDurationDecision.SHORTEN
            else -> AdaptiveDurationDecision.HOLD
        }
        return AdaptiveDurationProgression(latest.plannedSec, latest.completedSec, catalog, next,
            latest.targetMin, latest.targetMax, decision,
            previous?.sessionId?.takeIf { decision == AdaptiveDurationDecision.EXTEND })
    }
}
