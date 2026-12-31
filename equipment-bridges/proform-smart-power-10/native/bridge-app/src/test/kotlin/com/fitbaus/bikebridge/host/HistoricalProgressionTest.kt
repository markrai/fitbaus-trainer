// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import java.time.LocalDate
import java.io.File
import org.junit.jupiter.api.Assertions.assertFalse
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
    fun nativeAndImportedTrainingTimeShareCalendarWithoutInventingZones() {
        val native = requireNotNull(HistoricalProgressionPolicy.nativeTraining(start, end, 300001, 299999))
        val rounded = requireNotNull(HistoricalProgressionPolicy.nativeTraining(start, end, 600001, 0))
        val legacy = requireNotNull(HistoricalProgressionPolicy.training(start, end, null, 10.0,
            HistoryQuality.UNKNOWN_ACTIVE_TIME, zones))
        assertNull(native.zones)
        assertNull(native.reportedMinutes)
        assertEquals(10.0, legacy.reportedMinutes)
        val week = HistoricalProgressionPolicy.weeks(listOf(native, rounded, legacy)).single()
        assertEquals(15.000033333333334, week.active, 0.000001)
        assertEquals(10.0, week.reported)
        assertEquals(3, week.rides)
        assertEquals(1, week.trainingDays)
        assertEquals(600001 / 60000.0, week.longestActive)
        assertNull(HistoricalProgressionPolicy.nativeTraining(start, end, 610000, 0))
        assertNull(HistoricalProgressionPolicy.nativeTraining(start, end, 300000, 310000))
        assertNull(HistoricalProgressionPolicy.nativeTraining(start, end, 0, 0))
    }

    @Test
    fun ordinaryVariableLoadBandsRequirePairedTimeAndKeepContextsSeparate() {
        val ranges = ObservedProgression.trimmedWork(600)
        val pairs = (0L until 600).map { second ->
            ObservedPair(second, if (second % 2 == 0L) 134.0 else 136.0,
                if (second % 2 == 0L) 81.0 else 88.0)
        }
        val (hr, power) = ObservedProgression.points(day, "native", ranges, pairs.asSequence())
        assertEquals(1, hr.size)
        assertEquals(80, hr.single().band)
        assertEquals(135.0, hr.single().mean)
        assertEquals(180, hr.single().seconds)
        assertEquals(130, power.single().band)
        assertEquals(84.5, power.single().mean)
        assertTrue(ObservedProgression.points(day, "native", ranges,
            pairs.asSequence().filter { it.second in 300L..358L }).first.isEmpty())
        assertTrue(ObservedProgression.points(day, "native", ranges,
            List(100) { pairs[300] }.asSequence()).first.isEmpty())
        val later = hr.single().copy(date = day.plusDays(7), mean = 130.0, seconds = 60)
        val sameDay = hr.single().copy(mean = 120.0, seconds = 60)
        val separate = later.copy(context = "imported")
        val series = ObservedProgression.series(hr + listOf(later, sameDay, separate))
        assertEquals(2, series.size)
        assertEquals(listOf(131.25, 130.0), series.first().points.map { it.mean })
        assertEquals(240, series.first().points.first().seconds)
        assertEquals(1, series.last().points.size)
        assertTrue(ObservedProgression.trimmedWork(420).isEmpty())
    }

    @Test
    fun nativeWorkExcludesWarmupRecoveryAndEarlyCooldown() {
        val catalog = com.fitbaus.workout.NativeWorkoutCatalog.loadBundled()
        val plan = catalog.freeze("Tuesday:bike-aerobic-base-v1")
        val workStart = plan.plan.warmSec.toLong()
        assertEquals(listOf(workStart until workStart + 90),
            ObservedProgression.nativeWork(plan, workStart + 390, (workStart + 90) * 1000))
        assertEquals(emptyList<LongRange>(), ObservedProgression.nativeWork(plan, workStart, null))
        val intervals = catalog.plans.first { it.phases.any { phase ->
            phase.kind == com.fitbaus.workout.NativePhaseKind.RECOVERY && phase.activeStartSec != null
        } }
        val ranges = ObservedProgression.nativeWork(catalog.freeze(intervals.id), intervals.totalSec.toLong(), null)
        for (phase in intervals.phases.filter { it.kind == com.fitbaus.workout.NativePhaseKind.RECOVERY }) {
            val start = phase.activeStartSec?.toLong() ?: continue
            assertTrue(ranges.none { start in it })
        }
    }

    @Test
    fun nativeAndImportedWorkloadCohortsAndActualLevelsRemainSeparate() {
        val native = HistoricalWindow(day, "Native bike · current equipment period", 6, 87.0, 135.0,
            actualResistance = 9)
        val imported = native.copy(date = day.plusDays(1), machine = "imported profile", actualResistance = null)
        assertNull(HistoricalProgressionPolicy.comparisons(listOf(native, imported)).first)
        assertNull(HistoricalProgressionPolicy.comparisons(listOf(native, imported)).second)
        val differentActual = native.copy(date = day.plusDays(2), actualResistance = 10)
        assertNull(HistoricalProgressionPolicy.comparisons(listOf(native, differentActual)).first)
        val same = native.copy(date = day.plusDays(3), hr = 130.0)
        val result = HistoricalProgressionPolicy.comparisons(listOf(native, same, imported))
        assertEquals(listOf(135.0, 130.0), result.first?.points?.map { it.value })
        assertTrue(requireNotNull(result.first).context.contains("actual R9"))
    }

    @Test
    fun progressionReaderUsesAthleteWorkoutHistoryNotMachineAnalytics() {
        val source = File("src/main/kotlin/com/fitbaus/bikebridge/host/HistoricalProgressionReader.kt").readText()
        assertTrue(source.contains("JOIN athlete_identity a ON a.slot=1 AND a.athlete_id=s.athlete_id"))
        assertTrue(source.contains("JOIN athlete_identity a ON a.slot=1 AND a.athlete_id=o.native_athlete_id"))
        assertTrue(source.contains("WHERE w.status='COMPLETED'"))
        assertTrue(source.contains("snapshot.size + nativeSnapshot.size"))
        assertTrue(source.contains("nativeSnapshot == nativeRides()"))
        assertTrue(source.contains("HistoryRecoveryBoundary.native(summary)"))
        assertTrue(source.contains("sameBike.windows(summary.sessionId, summary.activeMs)"))
        assertFalse(source.contains("fitbaus-cycling-analytics"))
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
    fun sparseWindowEarlyExitPreservesMinimumAdmissibleEvidence() {
        val removed = setOf(2L, 6L, 10L, 14L, 18L, 22L, 26L)
        val paired = (310L until 370L).filter { (it - 310) % 30 !in removed }
        val hr = paired.associateWith { 135.0 }
        val load = (paired + listOf(300L, 301L, 303L, 304L, 306L, 308L, 309L))
            .associateWith { HistoricalLoad(it, 70.0, 6, 87.0) }
        assertEquals(46, hr.size)
        assertEquals(53, load.size)
        assertEquals(1, HistoricalProgressionPolicy.windows(day, "profile", 370, hr, load).size)
        assertTrue(HistoricalProgressionPolicy.windows(day, "profile", 370, hr - paired.first(), load).isEmpty())
        assertTrue(HistoricalProgressionPolicy.windows(day, "profile", 370, hr, load - 301L).isEmpty())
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
