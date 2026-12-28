// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File

class HistoricalPhonePolicyTest {
    @Test
    fun sharedHistoricalQualificationCasesMatchPhonePolicy() {
        val fixture = File("../../../../test-fixtures/native-workouts/fitness/v2/qualification.ndjson")
        for (line in fixture.readLines().filter { it.isNotBlank() }) {
            val row = HistoryJson.parse(line.toByteArray()).historyObject()
            val result = HistoricalPhonePolicy.qualify(row["summary"].historyObject(), row["owner"].historyString())
            val name = row["name"].historyString()
            assertEquals(row["qualified"], result.observations.isNotEmpty(), name)
            if (result.observations.isEmpty()) assertEquals(row["reasons"].historyArray().toSet(), result.reasons, name)
        }
    }

    @Test
    fun unlinkedCandidateIsNotLostFromPolicyDenominator() {
        val fixture = File("../../../../test-fixtures/native-workouts/fitness/v2/qualification.ndjson")
        val rows = fixture.readLines().filter { it.isNotBlank() }.map {
            HistoryJson.parse(it.toByteArray()).historyObject()
        }
        val audit = HistoricalPolicyAuditBuilder()
        for (name in listOf("qualified", "missing_response", "invalid_schema")) {
            val row = rows.single { it["name"] == name }
            audit.add(row["summary"].historyObject(), row["owner"].historyString(), false)
        }
        val result = audit.result()
        assertEquals(3, result.knownOwners)
        assertEquals(1, result.qualified)
        assertEquals(1, result.qualifiedButUnlinked)
        assertEquals(1, result.missingResponses)
        assertEquals(1, result.invalidResponses)
        assertEquals(2, result.rejected["invalid_response"])
    }
}
