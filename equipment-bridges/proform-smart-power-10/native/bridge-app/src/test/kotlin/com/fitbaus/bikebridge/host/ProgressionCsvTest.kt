// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate

class ProgressionCsvTest {
    @Test
    fun exportPreservesMetricValuesContextsAndMissingness() {
        val day = LocalDate.of(2026, 12, 28)
        val progression = HistoricalProgression(2,
            listOf(HistoricalWeek(day, 30.5, 5.0, 2, 1, null)),
            listOf(0.0, 1.0, 2.0, 3.0, 4.0), 1,
            HistoricalSeries("native", listOf(HistoricalPoint(day, 123.0))),
            null, HistoricalSeries("imported", listOf(HistoricalPoint(day, -2.0))),
            mapOf("recovery" to listOf(HistoricalPoint(day, 12.0))), 1,
            mapOf("excluded" to 1), true, 1, 1,
            ObservedBands(listOf(ObservedBandSeries("native, \"bike\"", 80,
                listOf(ObservedBandPoint(day, "native, \"bike\"", 80, 130.0, 100))))))
        val snapshot = AthleteProgressionSnapshot(AthleteScope("internal-id", "internal-token"), 7, 123L, progression)
        val learning = JSONObject("""{"recommendationStatus":"ready","adaptiveEnabled":true,"adaptiveStatus":"ready","recommendation":{"planId":"base","reason":"=not a formula"},"adjustments":[{"planId":"base","totalSec":4200,"initialResistance":3}]}""")
        val csv = ProgressionCsv.encode(ProgressionHttpJson.snapshot(snapshot, "=Athlete", learning))
        assertTrue(csv.startsWith("\uFEFF\"athlete\",\"schema_version\""))
        assertTrue(csv.contains("\"'=Athlete\",\"1\",\"7\",\"1970-01-01T00:00:00.123Z\""))
        assertTrue(csv.contains("\"weekly\",\"activeMinutes\",\"2026-12-28\",\"\",\"\",\"\",\"\",\"30.5\",\"min\",\"\""))
        assertTrue(csv.contains("\"observed\",\"heartRate\",\"2026-12-28\",\"native, \"\"bike\"\"\",\"80\",\"89\",\"W\",\"130.0\",\"BPM\",\"100\""))
        assertTrue(csv.contains("\"-2.0\",\"BPM\""))
        assertTrue(csv.contains("\"'=not a formula\""))
        assertTrue(csv.contains("\"4200\",\"s\""))
        assertFalse(csv.contains("\"longestActiveMinutes\""))
        assertFalse(csv.contains("\"loadAtHr\""))
        assertFalse(csv.contains("internal-id"))
        assertFalse(csv.contains("internal-token"))
        assertEquals(1, csv.lineSequence().count { it.contains("\"observed\",\"heartRate\"") })
        assertTrue(csv.endsWith("\r\n"))
    }
}
