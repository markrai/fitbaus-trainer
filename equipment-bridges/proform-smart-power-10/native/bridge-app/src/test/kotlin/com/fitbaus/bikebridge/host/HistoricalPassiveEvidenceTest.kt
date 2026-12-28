// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.ResponseScalar
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HistoricalPassiveEvidenceTest {
    @Test
    fun reportedMachineRequiresFrozenMatchingSelection() {
        val machine = mapOf("machineId" to "proform-smart-power-10", "machineProfileVersion" to 1L,
            "status" to "selected", "selectionChangedDuringWorkout" to false)
        val execution = mapOf("schemaVersion" to 1L, "sessionId" to "ride", "machine" to machine)
        val summary = mapOf("machine_id" to "proform-smart-power-10", "machine_profile_version" to 1L,
            "execution_provenance" to execution)
        assertEquals("proform-smart-power-10 / profile 1", HistoricalPassiveEvidence.reportedMachine(summary, "ride"))
        assertNull(HistoricalPassiveEvidence.reportedMachine(summary, "another"))
        assertNull(HistoricalPassiveEvidence.reportedMachine(summary - "execution_provenance", "ride"))
        assertNull(HistoricalPassiveEvidence.reportedMachine(summary + ("machine_profile_version" to 2L), "ride"))
        assertNull(HistoricalPassiveEvidence.reportedMachine(summary + ("execution_provenance" to
            (execution + ("machine" to (machine + ("selectionChangedDuringWorkout" to true))))), "ride"))
    }

    @Test
    fun scalarReconciliationChecksAllReportedStatisticsAndMissingness() {
        val actual = listOf(120.0, 130.0, 140.0)
        val expected = ResponseScalar(3, 0.75, 130.0, 130.0, 120.0, 140.0, 140.0)
        assertTrue(HistoricalPassiveEvidence.sameScalar(expected, actual, 4))
        assertFalse(HistoricalPassiveEvidence.sameScalar(expected.copy(mean = 131.0), actual, 4))
        assertFalse(HistoricalPassiveEvidence.sameScalar(expected.copy(end = 120.0), actual, 4))
        assertFalse(HistoricalPassiveEvidence.sameScalar(expected, actual.dropLast(1), 4))
        assertFalse(HistoricalPassiveEvidence.sameScalar(null, actual, 4))
        assertTrue(HistoricalPassiveEvidence.sameScalar(null, emptyList(), 4))
    }

    @Test
    fun canonicalPhoneTimestampRequired() {
        assertEquals("2026-01-01T12:10:00.000Z",
            HistoricalPassiveEvidence.canonicalTime("2026-01-01T12:10:00.000Z"))
        assertNull(HistoricalPassiveEvidence.canonicalTime("2026-01-01T12:10:00Z"))
        assertNull(HistoricalPassiveEvidence.canonicalTime("bad"))
    }
}
