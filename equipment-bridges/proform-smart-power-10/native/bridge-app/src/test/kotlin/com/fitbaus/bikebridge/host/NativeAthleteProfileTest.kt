// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NativeAthleteProfileTest {
    @Test
    fun blankProfileDoesNotInventPhysiology() {
        assertEquals(AthleteDemographics(), AthleteDemographics.parse("", "", " ", null, ""))
        assertThrows(IllegalArgumentException::class.java) {
            AthleteDemographics.parse("NaN", "", "", null, "")
        }
        assertThrows(IllegalArgumentException::class.java) {
            AthleteDemographics.parse("40", "10", "", null, "")
        }
        assertThrows(IllegalArgumentException::class.java) {
            AthleteDemographics.parse("", "", "", null, "101")
        }
    }

    @Test
    fun editingPreservesIdentityAndUnchangedVo2Observation() {
        val original = NativeAthleteProfile("rider", AthleteDemographics(userVo2 = 35.0), 1000, 2000, 2000)
        val edited = original.edited(AthleteDemographics(ageYears = 40.0, userVo2 = 35.0), 3000)
        assertEquals("rider", edited.athleteId)
        assertEquals(1000L, edited.createdMs)
        assertEquals(2000L, edited.vo2ObservedMs)
        assertEquals(3000L, edited.updatedMs)
        val cleared = edited.edited(AthleteDemographics(), 4000)
        assertNull(cleared.vo2ObservedMs)
        assertNull(cleared.demographics.userVo2)
        assertEquals(cleared, cleared.edited(AthleteDemographics(), 5000))
    }

    @Test
    fun inventoryNeverAssignsUnknownAthleteOrPromotesReportedVo2() {
        val builder = ProfileInventoryBuilder()
        val raw = """{"summary":{"external_session_id":"ride","athlete_id":"phone","activity":"bike","vo2_assessment":{"status":"estimated","estimate_ml_kg_min":35,"fit_quality":"good"}}}""".toByteArray()
        builder.add("ride", "phone", true, 2000, 0, raw, 120, 0)
        builder.add("ride2", null, false, 3000, 0, raw, 0, 0)
        builder.add("ride3", "other", false, 4000, 0, raw, 0, 2)
        val result = builder.result(1, 1, 0)
        assertEquals(3, result.importedCount)
        assertEquals(1, result.linkedCount)
        assertEquals(1, result.unknownCount)
        assertEquals(1, result.unlinkedCount)
        assertEquals(120L, result.rawHrRows)
        assertEquals(35.0, result.latestReportedVo2?.value)
        assertEquals(2000L, result.latestReportedVo2?.endedMs)
        assertEquals(2, result.screeningReasons["Unlinked or mismatched owner"])
        assertEquals(1, result.screeningReasons["Missing or unsupported response"])
    }

    @Test
    fun claimedWorkoutCountsAsAssignedWithoutInventingOriginalAthleteEvidence() {
        val builder = ProfileInventoryBuilder()
        val raw = """{"summary":{"external_session_id":"ride","activity":"bike","vo2_assessment":{"status":"estimated","estimate_ml_kg_min":35}}}""".toByteArray()
        builder.add("ride", null, true, 2000, HistoryQuality.UNKNOWN_ATHLETE, raw, 120, 0, claimed = true)
        val result = builder.result(0, 0, 0)
        assertEquals(1, result.linkedCount)
        assertEquals(1, result.claimedCount)
        assertEquals(1, result.originalUnknownCount)
        assertEquals(0, result.unknownCount)
        assertNull(result.latestReportedVo2)
        assertEquals(1, result.screeningReasons["Assigned history; original athlete evidence absent"])
    }

    @Test
    fun responseInventoryDistinguishesOwnershipAndPreliminaryCandidates() {
        val builder = ProfileInventoryBuilder()
        val raw = """{"summary":{"external_session_id":"ride","athlete_id":"phone","activity":"bike","workout_response":{"schemaVersion":1,"sessionId":"ride","athleteId":"phone","completion":{"cancelled":false},"evidence":{"bike":{"wattsProvenance":"measured_watts"}},"phases":[{"kind":"work","intensityId":"threshold"}]}}}""".toByteArray()
        builder.add("ride", "phone", true, 2000, 0, raw, 600, 600)
        builder.add("ride", "phone", true, 3000, HistoryQuality.INVALID_TIMING, raw, 600, 600)
        val result = builder.result(0, 0, 0)
        assertEquals(2, result.responseVersions["v1"])
        assertEquals(2, result.workloadSources["measured_watts"])
        assertEquals(2, result.phaseKinds["work"])
        assertEquals(2, result.screeningReasons["Invalid response contract"])
    }
}
