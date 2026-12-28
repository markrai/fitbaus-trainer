// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HistoricalResponseReaderTest {
    private val raw = """
        {"schemaVersion":1,"athleteId":"phone","sessionId":"ride",
         "completion":{"plannedActiveSec":600,"completedActiveSec":600,"completionFraction":1,"cancelled":false,"earlyCooldown":false},
         "evidence":{"hr":{"expectedDurationSec":600,"validSampleCount":480,"coverageRatio":0.8,"source":"ble_chest_strap"},
          "bike":{"expectedDurationSec":600,"rowCount":500,"freshSampleCount":480,"staleSampleCount":10,"unavailableSampleCount":10,
          "implicitMissingCount":100,"freshRowCoverageRatio":0.8,"wattsProvenance":"measured_watts"},
          "rawTelemetry":{"store":"ordinary_bike_telemetry","schemaVersion":1}},
         "phases":[{"phaseInstanceId":"sustain@0-600","phaseId":"sustain","kind":"work","intensityId":"threshold",
          "activeStartSec":0,"activeEndSec":600,"plannedDurationSec":600,"completedDurationSec":600,
          "hr":{"sampleCount":480,"coverageRatio":0.8,"mean":130,"median":130,"min":125,"max":135,"end":131},
          "watts":{"sampleCount":480,"coverageRatio":0.8,"mean":100,"median":100,"min":95,"max":105,"end":102,
          "provenance":"measured_watts"}}]}
    """.trimIndent()

    private fun valid(text: String = raw, owner: String = "phone", session: String = "ride"): Boolean =
        HistoricalResponseReader.valid(HistoryJson.parse(text.toByteArray()), owner, session)

    @Test
    fun acceptsConsistentPhoneContractAndRejectsOtherOwners() {
        assertTrue(valid())
        assertFalse(valid(owner = "other"))
        assertFalse(valid(session = "other"))
    }

    @Test
    fun rejectsInconsistentCoverageBoundsAndProvenance() {
        assertFalse(valid(raw.replaceFirst("\"coverageRatio\":0.8", "\"coverageRatio\":0.7")))
        assertFalse(valid(raw.replace("\"activeStartSec\":0", "\"activeStartSec\":1")))
        assertFalse(valid(raw.replace("\"completedDurationSec\":600", "\"completedDurationSec\":599")))
        assertFalse(valid(raw.replace("\"provenance\":\"measured_watts\"", "\"provenance\":\"prescribed\"")))
        assertFalse(valid(raw.replace("\"median\":130", "\"median\":140")))
        assertFalse(valid(raw.replace("\"implicitMissingCount\":100", "\"implicitMissingCount\":99")))
    }
}
