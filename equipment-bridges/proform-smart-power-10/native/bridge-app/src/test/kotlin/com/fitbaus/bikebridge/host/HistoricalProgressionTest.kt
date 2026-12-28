// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HistoricalProgressionTest {
    private val day = LocalDate.parse("2026-12-21")
    private val start = 1797868800000L
    private val end = start + 600000
    private val zones = mapOf("zone_minutes" to mapOf("z1" to 1.0, "z2" to 4.0, "z3" to 0.0, "z4" to 0.0, "z5" to 0.0))

    @Test
    fun trainingUsesRecordedTimeOrSeparatelyReportedDurationWithoutInventingActiveTime() {
        val actual = requireNotNull(HistoricalProgressionPolicy.training(start, end, 300000, 10.0, 0, zones))
        assertEquals(5.0, actual.activeMinutes)
        assertNull(actual.reportedMinutes)
        assertEquals(listOf(1.0, 4.0, 0.0, 0.0, 0.0), actual.zones)
        val legacy = requireNotNull(HistoricalProgressionPolicy.training(start, end, null, 10.0,
            HistoryQuality.UNKNOWN_ACTIVE_TIME or HistoryQuality.UNKNOWN_ATHLETE, zones))
        assertNull(legacy.activeMinutes)
        assertEquals(10.0, legacy.reportedMinutes)
        val week = HistoricalProgressionPolicy.weeks(listOf(actual, legacy)).single()
        assertEquals(5.0, week.active)
        assertEquals(10.0, week.reported)
        assertEquals(2, week.rides)
        assertNull(HistoricalProgressionPolicy.training(start, end, null, 20.0, 0, zones))
        assertNull(HistoricalProgressionPolicy.training(start, end, 300000, 10.0, HistoryQuality.OVERLAPPING_SESSION, zones))
        assertNull(HistoricalProgressionPolicy.training(start, end, 300000, 10.0, HistoryQuality.LONG_SESSION, zones))
        assertNull(requireNotNull(HistoricalProgressionPolicy.training(start, end, 240000, 10.0, 0, zones)).zones)
        assertNull(requireNotNull(HistoricalProgressionPolicy.training(start, end, 300000, 10.0, HistoryQuality.UNVERIFIED_ZONES, zones)).zones)
    }

    @Test
    fun pairedWindowsRequireConstantReportedLoadAndIndependentFreshHeartRateCoverage() {
        val duration = 970L
        val load = (0L until duration).associateWith { HistoricalLoad(it, 70.0, 6, 87.0) }
        val hr = (0L until duration).associateWith { 135.0 }
        val windows = HistoricalProgressionPolicy.windows(day, "profile", duration, hr, load)
        assertTrue(windows.any { it.drift == null && it.hr == 135.0 && it.watts == 87.0 })
        assertTrue(windows.any { it.drift == 0.0 })
        assertTrue(HistoricalProgressionPolicy.windows(day, "profile", duration, emptyMap(), load).isEmpty())
        assertTrue(HistoricalProgressionPolicy.windows(day, "profile", duration, hr,
            load.mapValues { (_, value) -> value.copy(rpm = 65.0) }).isEmpty())
        assertTrue(HistoricalProgressionPolicy.windows(day, "profile", 370, hr.filterKeys { it < 345 }, load).isEmpty())
        val changed = load.mapValues { (second, value) -> if (second >= 335) value.copy(resistance = 7) else value }
        assertTrue(HistoricalProgressionPolicy.windows(day, "profile", 370, hr, changed).isEmpty())
    }

    @Test
    fun comparesOnlyIndependentDatesAndMatchingMachineAndWorkloadCohorts() {
        val first = HistoricalWindow(day, "profile-1", 6, 87.0, 135.0)
        val later = first.copy(date = day.plusDays(7), hr = 129.0)
        val different = later.copy(machine = "profile-2", hr = 110.0)
        val single = HistoricalProgressionPolicy.comparisons(listOf(first, first, different))
        assertNull(single.first)
        val result = HistoricalProgressionPolicy.comparisons(listOf(first, later, different, first))
        assertEquals(listOf(135.0, 129.0), result.first?.points?.map { it.value })
        assertNull(result.second)
        val equalHr = first.copy(date = day.plusDays(14), watts = 102.0, resistance = 8, hr = 134.5)
        val power = HistoricalProgressionPolicy.comparisons(listOf(first, equalHr)).second
        assertEquals(listOf(87.0, 102.0), power?.points?.map { it.value })
        assertNull(HistoricalProgressionPolicy.comparisons(listOf(first, equalHr.copy(machine = "other"))).second)
    }

    @Test
    fun historicalLoadRequiresOriginalIdentityFreshnessAndObservedFields() {
        val row = mapOf("session_id" to "ride", "athlete_id" to "phone", "active_sec" to 1L,
            "sample" to mapOf("schemaVersion" to 1L, "athleteId" to "phone", "sessionId" to "ride",
                "activeSec" to 1L, "availability" to "fresh", "sourceSampleId" to "poll",
                "observedAt" to java.time.Instant.ofEpochMilli(start + 1000).toString(), "freshnessMs" to 100,
                "cadenceRpm" to mapOf("value" to 70, "source" to "measured", "freshnessMs" to 100),
                "watts" to mapOf("value" to 87, "source" to "measured_watts", "freshnessMs" to 100),
                "observedResistance" to mapOf("value" to 6, "source" to "observed", "freshnessMs" to 100)))
        assertNotNull(HistoricalProgressionPolicy.load(row, "ride", "phone", 1, start, end))
        assertNull(HistoricalProgressionPolicy.load(row, "ride", "other", 1, start, end))
        val sample = row["sample"] as Map<*, *>
        val commandOnly = sample - "observedResistance" + ("commandedResistance" to 6)
        assertNull(HistoricalProgressionPolicy.load(row + ("sample" to commandOnly), "ride", "phone", 1, start, end))
        assertNull(HistoricalProgressionPolicy.load(row + ("sample" to (sample + ("freshnessMs" to 3000))), "ride", "phone", 1, start, end))
    }
}
