// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import kotlin.math.roundToInt

public enum class AdaptiveEvidenceOrigin { NATIVE, HISTORICAL_REPORTED }

public data class AdaptiveResponseEvidence(
    public val sessionId: String,
    public val endedMs: Long,
    public val intensity: String,
    public val origin: AdaptiveEvidenceOrigin,
    public val hr: Double,
    public val resistance: Int,
    public val reportedWatts: Double,
) {
    init {
        require(sessionId.matches(Regex("[A-Za-z0-9._:-]{1,256}")) && endedMs > 0)
        require(intensity in setOf("aerobic_base", "threshold"))
        require(hr in 80.0..200.0 && resistance in 1..15 && reportedWatts in 30.0..600.0)
    }
}

public data class AdaptivePrescriptionReceipt(
    public val evidence: AdaptiveResponseEvidence,
    public val originalMin: Int,
    public val originalMax: Int,
    public val targetShift: Int,
    public val initialResistance: Int,
) {
    init {
        require(originalMin in 30..250 && originalMax in originalMin..250)
        require(targetShift in -5..0 && originalMin + targetShift >= 30)
        require(initialResistance in 7..9)
        require(evidence.origin == AdaptiveEvidenceOrigin.NATIVE || initialResistance <= 8)
    }
    public val algorithm: String get() = "adaptive-response-v1"
    public val min: Int get() = originalMin + targetShift
    public val max: Int get() = originalMax + targetShift
    public val explanation: String get() =
        "HR $originalMin–$originalMax → $min–$max BPM; initial R$initialResistance. " +
            "Previous ${if (evidence.origin == AdaptiveEvidenceOrigin.NATIVE) "native" else "historical reported"} " +
            "response: ${evidence.hr.roundToInt()} BPM at R${evidence.resistance}, " +
            "${evidence.reportedWatts.roundToInt()} reported W."
    internal fun encode(): String = listOf("A", algorithm, evidence.sessionId, evidence.endedMs,
        evidence.intensity, evidence.origin.name, evidence.hr, evidence.resistance, evidence.reportedWatts,
        originalMin, originalMax, targetShift, initialResistance).joinToString("\t")

    internal companion object {
        fun parse(row: String): AdaptivePrescriptionReceipt {
            val f = row.split('\t')
            require(f.size == 13 && f[0] == "A" && f[1] == "adaptive-response-v1")
            return AdaptivePrescriptionReceipt(AdaptiveResponseEvidence(f[2], f[3].toLong(), f[4],
                AdaptiveEvidenceOrigin.valueOf(f[5]), f[6].toDouble(), f[7].toInt(), f[8].toDouble()),
                f[9].toInt(), f[10].toInt(), f[11].toInt(), f[12].toInt())
        }
    }
}

public object AdaptiveWorkoutPrescription {
    public fun phase(plan: NativeWorkoutPlan): NativePrescriptionPhase? =
        plan.phases.singleOrNull { it.phaseId == "sustain" && it.kind == NativePhaseKind.WORK &&
            it.intensityId in setOf("aerobic_base", "threshold") && it.heartRate.min >= 35 &&
            plan.sustainSec >= 180 }

    public fun freeze(base: FrozenWorkoutPlan, evidence: List<AdaptiveResponseEvidence>): FrozenWorkoutPlan {
        require(base.adaptiveReceipt == null)
        val phase = phase(base.plan) ?: return base
        val observed = evidence.filter { it.intensity == phase.intensityId }
            .sortedWith(compareByDescending<AdaptiveResponseEvidence> { it.origin == AdaptiveEvidenceOrigin.NATIVE }
                .thenByDescending { it.endedMs }.thenBy { it.sessionId }).firstOrNull() ?: return base
        val target = phase.heartRate
        val midpoint = (target.min + target.max) / 2.0
        val shift = (observed.hr - midpoint).roundToInt().coerceIn(-5, 0)
        val initial = when {
            observed.hr > target.max || observed.resistance < 8 -> 7
            observed.origin == AdaptiveEvidenceOrigin.NATIVE && observed.resistance >= 9 &&
                observed.hr in (target.min + shift).toDouble()..(target.max + shift).toDouble() -> 9
            else -> 8
        }
        if (shift == 0 && initial == 8) return base
        val receipt = AdaptivePrescriptionReceipt(observed, target.min, target.max, shift, initial)
        val rows = base.payload.trimEnd('\n').split('\n').map { line ->
            val f = line.split('\t').toMutableList()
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
