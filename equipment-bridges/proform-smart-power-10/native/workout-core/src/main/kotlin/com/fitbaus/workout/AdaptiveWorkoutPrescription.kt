// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import kotlin.math.roundToInt

public enum class AdaptiveEvidenceOrigin { NATIVE, HISTORICAL_REPORTED }

public enum class AdaptiveResponseKind { STEADY, ACTUAL_LEVEL_PHASE, REQUESTED_LEVEL_PHASE }

public data class AdaptiveResponseEvidence(
    public val sessionId: String,
    public val endedMs: Long,
    public val intensity: String,
    public val origin: AdaptiveEvidenceOrigin,
    public val hr: Double,
    public val resistance: Int,
    public val reportedWatts: Double,
    public val kind: AdaptiveResponseKind = AdaptiveResponseKind.STEADY,
) {
    init {
        require(sessionId.matches(Regex("[A-Za-z0-9._:-]{1,256}")) && endedMs > 0)
        require(intensity in setOf("aerobic_base", "threshold"))
        require(hr in 80.0..200.0 && resistance in 1..15 && reportedWatts in 30.0..600.0)
        require(kind == AdaptiveResponseKind.STEADY || origin == AdaptiveEvidenceOrigin.NATIVE)
    }
}

public data class AdaptivePrescriptionReceipt(
    public val evidence: AdaptiveResponseEvidence,
    public val originalMin: Int,
    public val originalMax: Int,
    public val targetShift: Int,
    public val initialResistance: Int,
    public val progression: AdaptiveDurationProgression? = null,
) {
    init {
        require(originalMin in 30..250 && originalMax in originalMin..250)
        require(targetShift in -5..0 && originalMin + targetShift >= 30)
        require(initialResistance in 1..9)
        require(initialResistance >= 7 || progression != null)
        require(evidence.kind == AdaptiveResponseKind.STEADY || (progression != null && initialResistance <= 8 &&
            progression.decision != AdaptiveDurationDecision.EXTEND && targetShift == progression.previousMin - originalMin &&
            evidence.hr >= progression.previousMax + 3 && initialResistance <= evidence.resistance))
        require(evidence.origin == AdaptiveEvidenceOrigin.NATIVE || initialResistance <= 8)
        require(progression == null || evidence.origin == AdaptiveEvidenceOrigin.NATIVE)
        require(progression?.corroboratingSessionId != evidence.sessionId)
    }
    public val algorithm: String get() = when {
        progression == null -> "adaptive-response-v1"
        evidence.kind != AdaptiveResponseKind.STEADY || initialResistance < 7 -> "adaptive-tolerance-v3"
        else -> "adaptive-performance-v2"
    }
    public val min: Int get() = originalMin + targetShift
    public val max: Int get() = originalMax + targetShift
    public val explanation: String get() =
        "HR $originalMin–$originalMax → $min–$max BPM; initial R$initialResistance. " +
            "Previous ${if (evidence.origin == AdaptiveEvidenceOrigin.NATIVE) "native" else "historical reported"} " +
            (when (evidence.kind) {
                AdaptiveResponseKind.STEADY -> "response: ${evidence.hr.roundToInt()} BPM at R${evidence.resistance}, "
                AdaptiveResponseKind.ACTUAL_LEVEL_PHASE -> "work-phase averages: ${evidence.hr.roundToInt()} BPM, actual level rounded down to R${evidence.resistance}, "
                AdaptiveResponseKind.REQUESTED_LEVEL_PHASE -> "work-phase averages: ${evidence.hr.roundToInt()} BPM, requested-level readback rounded down to R${evidence.resistance}, "
            }) +
            "${evidence.reportedWatts.roundToInt()} reported W." +
            (progression?.let { " ${it.explanation}. Completed ${it.completedSec / 60} of ${it.previousSec / 60} sustained min." } ?: "")
    internal fun encode(): String {
        val fields = listOf("A", algorithm, evidence.sessionId, evidence.endedMs,
            evidence.intensity, evidence.origin.name, evidence.hr, evidence.resistance, evidence.reportedWatts,
            originalMin, originalMax, targetShift, initialResistance)
        val extra = progression?.let { listOf(it.previousSec, it.completedSec, it.catalogSec, it.nextSec,
            it.previousMin, it.previousMax, it.decision.name, it.corroboratingSessionId ?: "-") }.orEmpty()
        return (fields + extra + if (algorithm == "adaptive-tolerance-v3") listOf(evidence.kind.name) else emptyList()).joinToString("\t")
    }

    internal companion object {
        fun parse(row: String): AdaptivePrescriptionReceipt {
            val f = row.split('\t')
            require(f.firstOrNull() == "A" &&
                ((f.size == 13 && f[1] == "adaptive-response-v1") ||
                    (f.size == 21 && f[1] == "adaptive-performance-v2") ||
                    (f.size == 22 && f[1] == "adaptive-tolerance-v3")))
            val progression = if (f.size >= 21) AdaptiveDurationProgression(f[13].toInt(), f[14].toLong(),
                f[15].toInt(), f[16].toInt(), f[17].toInt(), f[18].toInt(),
                AdaptiveDurationDecision.valueOf(f[19]), f[20].takeUnless { it == "-" }) else null
            return AdaptivePrescriptionReceipt(AdaptiveResponseEvidence(f[2], f[3].toLong(), f[4],
                AdaptiveEvidenceOrigin.valueOf(f[5]), f[6].toDouble(), f[7].toInt(), f[8].toDouble(),
                if (f.size == 22) AdaptiveResponseKind.valueOf(f[21]) else AdaptiveResponseKind.STEADY),
                f[9].toInt(), f[10].toInt(), f[11].toInt(), f[12].toInt(), progression).also {
                require(it.algorithm == f[1])
            }
        }
    }
}

public object AdaptiveWorkoutPrescription {
    public fun phase(plan: NativeWorkoutPlan): NativePrescriptionPhase? =
        plan.phases.singleOrNull { it.phaseId == "sustain" && it.kind == NativePhaseKind.WORK &&
            it.intensityId in setOf("aerobic_base", "threshold") && it.heartRate.min >= 35 &&
            plan.sustainSec >= 180 }

    public fun freeze(base: FrozenWorkoutPlan, evidence: List<AdaptiveResponseEvidence>,
        attempts: List<AdaptiveTrainingAttempt> = emptyList()): FrozenWorkoutPlan {
        require(base.adaptiveReceipt == null)
        val phase = phase(base.plan) ?: return base
        val latestAttempt = attempts.filter { it.planId == base.plan.id }
            .sortedWith(compareByDescending<AdaptiveTrainingAttempt> { it.endedMs }.thenBy { it.sessionId }).firstOrNull()
        val progression = AdaptivePerformanceProgression.decide(base.plan, attempts)
        if (latestAttempt != null && progression == null) return base
        val observed = latestAttempt?.response ?: evidence.filter { it.intensity == phase.intensityId && it.kind == AdaptiveResponseKind.STEADY }
            .sortedWith(compareByDescending<AdaptiveResponseEvidence> { it.origin == AdaptiveEvidenceOrigin.NATIVE }
                .thenByDescending { it.endedMs }.thenBy { it.sessionId }).firstOrNull() ?: return base
        if (observed.kind == AdaptiveResponseKind.ACTUAL_LEVEL_PHASE) return base
        val target = phase.heartRate
        val midpoint = (target.min + target.max) / 2.0
        val bootstrap = progression == null || (observed.kind == AdaptiveResponseKind.STEADY && progression.decision == AdaptiveDurationDecision.HOLD &&
            progression.previousSec == base.plan.sustainSec && latestAttempt?.initialResistance == 8 &&
            progression.previousMin == target.min && progression.previousMax == target.max)
        val shift = if (!bootstrap) progression.previousMin - target.min
            else (observed.hr - midpoint).roundToInt().coerceIn(-5, 0)
        val initial = if (observed.kind != AdaptiveResponseKind.STEADY) {
            minOf(observed.resistance, (requireNotNull(latestAttempt).initialResistance - 1).coerceAtLeast(1), 8)
        } else if (!bootstrap && latestAttempt != null) {
            if (observed.hr >= latestAttempt.targetMax + 3 || observed.resistance < latestAttempt.initialResistance)
                (latestAttempt.initialResistance - 1).coerceAtLeast(if (latestAttempt.initialResistance < 7) 1 else 7)
            else latestAttempt.initialResistance
        } else when {
            observed.hr > target.max || observed.resistance < 8 -> 7
            observed.origin == AdaptiveEvidenceOrigin.NATIVE && observed.resistance >= 9 &&
                (latestAttempt == null || latestAttempt.completedSec * 100 >= latestAttempt.plannedSec.toLong() * 95) &&
                observed.hr in (target.min + shift).toDouble()..(target.max + shift).toDouble() -> 9
            else -> 8
        }
        if (shift == 0 && initial == 8 && progression == null) return base
        val receipt = AdaptivePrescriptionReceipt(observed, target.min, target.max, shift, initial, progression)
        val rows = base.payload.trimEnd('\n').split('\n').map { line ->
            val f = line.split('\t').toMutableList()
            if (f.first() == "W" && progression != null) f[7] = progression.nextSec.toString()
            if (f.first() == "P" && f[1] == phase.phaseId) {
                f[8] = "${receipt.min}–${receipt.max}"
                f[9] = receipt.min.toString()
                f[10] = receipt.max.toString()
            }
            f.joinToString("\t")
        }
        return FrozenWorkoutPlan(rows.joinToString("\n", postfix = "\n") + receipt.encode() + "\n")
    }

    public fun initialResistance(receipt: AdaptivePrescriptionReceipt?, phase: NativePrescriptionPhase,
        freshHr: Int?): Int? {
        if (receipt == null || phase.phaseId != "sustain" || phase.kind != NativePhaseKind.WORK ||
            phase.intensityId != receipt.evidence.intensity) return null
        if (receipt.initialResistance > 8 && (freshHr == null || freshHr !in 30..receipt.max)) return 8
        return receipt.initialResistance
    }
}
