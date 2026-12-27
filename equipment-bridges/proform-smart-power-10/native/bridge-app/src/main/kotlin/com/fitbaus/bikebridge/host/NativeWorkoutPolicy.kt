// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

internal enum class NativeWorkoutPolicy {
    DiagnosticStaging,
    LifecycleQualification,
    ProductionLifecycle;

    val lifecycleEnabled: Boolean get() = this != DiagnosticStaging

    companion object {
        fun resolve(
            productionIdentity: Boolean = BuildConfig.PRODUCTION_IDENTITY,
            qualification: Boolean = BuildConfig.WORKOUT_LIFECYCLE_QUALIFICATION,
        ): NativeWorkoutPolicy = when {
            productionIdentity -> ProductionLifecycle
            qualification -> LifecycleQualification
            else -> DiagnosticStaging
        }
    }
}
