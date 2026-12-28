// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.WorkoutMetric
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import java.io.File

class HistoryPresentationTest {
    @Test
    fun missingValuesRemainUnknownAndZoneWarningCoversPrimaryZoneOnly() {
        assertEquals("Unknown", HistoryPresentation.duration(null))
        assertEquals("00:00:00", HistoryPresentation.duration(0L))
        assertEquals("Unknown", HistoryPresentation.number(null))
        assertEquals("Unknown", HistoryPresentation.zone(emptyMap<String, Any>()))
        assertEquals("4", HistoryPresentation.zone(mapOf("primary_zone" to 4L)))
        assertEquals("Unknown", HistoryPresentation.zone(mapOf("primary_zone" to 0L)))
        val warnings = HistoryPresentation.warnings(HistoryQuality.UNVERIFIED_ZONES or HistoryQuality.UNKNOWN_ATHLETE)
        assertEquals(2, warnings.size)
        assertTrue(warnings.first().contains("Reported HR zones"))
        assertFalse(warnings.first().contains("zone minutes"))
    }

    @Test
    fun plotsKeepGapsAndRejectInvalidAndPostEndObservations() {
        val builder = HistoryPlotBuilder(WorkoutMetric.HR, 600)
        builder.add(0, 100.0)
        builder.add(1, 140.0)
        builder.add(100, 160.0)
        builder.add(101, 0.0)
        builder.add(600, 200.0)
        builder.add(-1, 200.0)
        builder.add(3, Double.NaN)
        val plot = builder.result()
        assertEquals(3L, plot.count)
        assertEquals(2, plot.points.size)
        assertEquals(0, plot.points.first().index)
        assertEquals(25, plot.points.last().index)
        assertEquals(100.0, plot.min)
        assertEquals(160.0, plot.max)
        assertEquals(120.0, plot.points.first().mean)
    }

    @Test
    fun longHistoryRemainsBoundedAndEmptyDataDoesNotBecomeZero() {
        val builder = HistoryPlotBuilder(WorkoutMetric.WATTS, 43200)
        for (second in 0L until 43200L) builder.add(second, 100.0)
        val plot = builder.result()
        assertEquals(43200L, plot.count)
        assertTrue(plot.points.size <= 180)
        val missing = HistoryPlotBuilder(WorkoutMetric.HR, 0).result()
        assertTrue(missing.points.isEmpty())
        assertNull(missing.mean)
    }

    @Test
    fun vo2ValuesAreExplicitlyHistoricalReports() {
        val estimated = mapOf("vo2_assessment" to mapOf("status" to "estimated", "estimate_ml_kg_min" to 40.0))
        assertEquals("Reported VO₂ estimate: 40.0 mL/kg/min", HistoryPresentation.reportedVo2(estimated))
        val insufficient = mapOf("vo2_assessment" to mapOf("status" to "insufficient_evidence"))
        assertEquals("Reported VO₂ assessment: Insufficient evidence", HistoryPresentation.reportedVo2(insufficient))
    }

    @Test
    fun compactPreviewRetainsReportedZoneStressAndVo2() {
        val summary = mapOf(
            "primary_zone" to 3L,
            "stress_profile" to "moderate",
            "vo2_assessment" to mapOf("status" to "estimated", "estimate_ml_kg_min" to 40.0),
        )
        assertEquals("Reported zone 3 · Stress: Moderate · Reported VO₂ estimate: 40.0 mL/kg/min",
            HistoryPresentation.importedSummarySubtitle(summary))
        assertEquals("Reported zone Unknown · Stress: Unknown",
            HistoryPresentation.importedSummarySubtitle(emptyMap<String, Any>()))
    }

    @Test
    fun historyPagesNeverReadRawImportedWorkoutJson() {
        val host = File("src/main/kotlin/com/fitbaus/bikebridge/host")
        val loader = host.resolve("HistoryDetailLoader.kt").readText()
        val listing = loader.substringAfter("fun list(").substringBefore("fun detail(")
        assertTrue(listing.contains("entry.importedSubtitle"))
        assertFalse(listing.contains("importedWorkout("))
        assertFalse(listing.contains("summary("))
        val repository = host.resolve("UnifiedHistoryRepository.kt").readText()
        val query = repository.substringAfter("fun list(").substringBefore("fun importedWorkout(")
        assertTrue(query.contains("imported_workout_preview"))
        assertFalse(query.contains("original_row_json"))
        val database = host.resolve("NativeWorkoutDatabase.kt").readText()
        assertTrue(database.contains("backfillHistoryPreviews(db)"))
        assertTrue(host.resolve("NativeHistoryImporter.kt").readText().contains("imported_workout_preview"))
    }

    @Test
    fun historyIsPrivateActivityWithBoundedBackgroundReads() {
        val host = File("src/main/kotlin/com/fitbaus/bikebridge/host")
        val panel = host.resolve("NativeWorkoutPanel.kt").readText()
        val activity = host.resolve("WorkoutHistoryActivity.kt").readText()
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(panel.contains("WorkoutHistoryActivity::class.java"))
        assertFalse(panel.contains("fun showHistory("))
        assertTrue(activity.contains("newSingleThreadExecutor()"))
        assertTrue(activity.contains("database.close()"))
        assertTrue(activity.contains("ListView(this)"))
        assertTrue(activity.contains("generation == token"))
        val registration = manifest.substringAfter("android:name=\".WorkoutHistoryActivity\"").substringBefore("/>")
        assertTrue(registration.contains("android:exported=\"false\""))
        assertTrue(activity.contains("runtime()?.importHistory(source, linkConfirmed)"))
        assertFalse(activity.contains("database.importHistory("))
        assertTrue(activity.contains("importProgress"))
        assertTrue(panel.contains("!busy && !importing"))
    }
}
