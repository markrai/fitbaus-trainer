// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

public data class FrozenWorkoutPlan(public val payload: String) {
    private val rows = payload.also { require(it.length in 1..262_144) }.trimEnd('\n').split('\n')
    public val adaptiveReceipt: AdaptivePrescriptionReceipt? = rows.last().takeIf { it.startsWith("A\t") }
        ?.let { AdaptivePrescriptionReceipt.parse(it) }
    private val catalog = NativeWorkoutCatalog.parse(if (adaptiveReceipt == null) payload else
        rows.dropLast(1).joinToString("\n", postfix = "\n"))
    public val plan: NativeWorkoutPlan = catalog.plans.single()
    init {
        adaptiveReceipt?.let { receipt ->
            val phase = requireNotNull(AdaptiveWorkoutPrescription.phase(plan))
            require(phase.intensityId == receipt.evidence.intensity &&
                phase.heartRate.min == receipt.min && phase.heartRate.max == receipt.max &&
                phase.heartRate.display == "${receipt.min}–${receipt.max}")
            receipt.progression?.let { require(plan.sustainSec == it.nextSec) }
        }
    }
    public val sourceSha256: String get() = catalog.sourceSha256
    public val scheduledCooldownMs: Long get() = (plan.warmSec + plan.sustainSec) * 1000L

    public fun endMs(earlyCooldownMs: Long?): Long {
        require(earlyCooldownMs == null || earlyCooldownMs in 0 until scheduledCooldownMs)
        return (earlyCooldownMs ?: scheduledCooldownMs) + plan.coolSec * 1000L
    }

    public fun phaseAt(activeMs: Long, earlyCooldownMs: Long?): NativeWorkoutPhaseState? {
        require(activeMs >= 0)
        val end = endMs(earlyCooldownMs)
        if (activeMs >= end) return null
        if (earlyCooldownMs != null && activeMs >= earlyCooldownMs) {
            return NativeWorkoutPhaseState(plan.phases.last(), earlyCooldownMs, end, activeMs)
        }
        return plan.phaseAt(activeMs)
    }
}
