// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

public data class FrozenWorkoutPlan(public val payload: String) {
    private val catalog = NativeWorkoutCatalog.parse(payload)
    public val plan: NativeWorkoutPlan = catalog.plans.single()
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
