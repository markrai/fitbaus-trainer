// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NativeWorkoutPolicyTest {
    @Test
    fun productionEnablesQualifiedLifecycleWithoutStagingFlags() {
        val production = NativeWorkoutPolicy.resolve(productionIdentity = true, qualification = false)
        assertEquals(NativeWorkoutPolicy.ProductionLifecycle, production)
        assertTrue(production.lifecycleEnabled)
    }

    @Test
    fun stagingRetainsIsolatedQualificationAndDiagnostics() {
        val qualified = NativeWorkoutPolicy.resolve(productionIdentity = false, qualification = true)
        assertTrue(qualified.lifecycleEnabled)
        val diagnostic = NativeWorkoutPolicy.resolve(productionIdentity = false, qualification = false)
        assertFalse(diagnostic.lifecycleEnabled)
    }
}
