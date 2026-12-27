// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

internal enum class NativeWorkoutPolicy {
    LegacyStaging,
    LifecycleQualification,
    ProductionLifecycle;

    val lifecycleEnabled: Boolean get() = this != LegacyStaging
    val idleResistanceAllowed: Boolean get() = this == ProductionLifecycle

    companion object {
        fun resolve(
            productionIdentity: Boolean = BuildConfig.PRODUCTION_IDENTITY,
            qualification: Boolean = BuildConfig.WORKOUT_LIFECYCLE_QUALIFICATION,
        ): NativeWorkoutPolicy = when {
            productionIdentity -> ProductionLifecycle
            qualification -> LifecycleQualification
            else -> LegacyStaging
        }
    }
}
