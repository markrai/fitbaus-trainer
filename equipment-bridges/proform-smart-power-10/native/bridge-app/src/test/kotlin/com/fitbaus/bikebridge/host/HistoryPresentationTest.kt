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
    fun extremaRetainExactObservationTimesRatherThanBucketMidpoints() {
        val builder = HistoryPlotBuilder(WorkoutMetric.HR, 600)
        builder.add(7, 130.0)
        builder.add(4, 130.0)
        builder.add(101, 80.0)
        builder.add(102, 95.0)
        builder.add(103, 0.0)
        builder.add(600, 250.0)
        val plot = builder.result()
        assertEquals(listOf(HistoryExtreme(4, 130.0), HistoryExtreme(101, 80.0)), plot.labeledExtrema())
        assertEquals("130 BPM", HistoryPresentation.observationLabel(plot.metric, 130.0))
        assertEquals("Average: 108.8 BPM", HistoryPresentation.averageLabel(plot))
        assertEquals(4L, plot.count)
    }

    @Test
    fun onlyHeartRateLabelsTheMinimumAndFlatSeriesLabelsOnce() {
        for (metric in listOf(WorkoutMetric.RPM, WorkoutMetric.WATTS, WorkoutMetric.RESISTANCE)) {
            val builder = HistoryPlotBuilder(metric, 60)
            builder.add(0, 2.0)
            builder.add(20, 10.0)
            assertEquals(listOf(HistoryExtreme(20, 10.0)), builder.result().labeledExtrema())
        }
        assertEquals("70 RPM", HistoryPresentation.observationLabel(WorkoutMetric.RPM, 70.0))
        assertEquals("125.5 W", HistoryPresentation.observationLabel(WorkoutMetric.WATTS, 125.5))
        assertEquals("R7", HistoryPresentation.observationLabel(WorkoutMetric.RESISTANCE, 7.0))
        val flat = HistoryPlotBuilder(WorkoutMetric.HR, 60)
        flat.add(0, 100.0)
        flat.add(1, 100.0)
        assertEquals(listOf(HistoryExtreme(0, 100.0)), flat.result().labeledExtrema())
        val empty = HistoryPlotBuilder(WorkoutMetric.HR, 60).result()
        assertTrue(empty.labeledExtrema().isEmpty())
        assertEquals("Unavailable", HistoryPresentation.averageLabel(empty))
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
    fun deleteUsesConfirmedNamespacedIdentityAndServiceWorker() {
        val host = File("src/main/kotlin/com/fitbaus/bikebridge/host")
        val activity = host.resolve("WorkoutHistoryActivity.kt").readText()
        assertTrue(activity.contains("text = \"×\""))
        assertTrue(activity.contains("setOnClickListener { confirmDelete(row) }"))
        assertTrue(activity.contains("setNegativeButton(\"Cancel\", null)"))
        assertTrue(activity.contains("setPositiveButton(\"Delete\") { _, _ -> deleteWorkout(entry.key) }"))
        assertTrue(activity.contains("target.deleteHistory(key, scope)"))
        val runtime = host.resolve("NativeWorkoutRuntime.kt").readText()
            .substringAfter("fun deleteHistory(").substringBefore("fun history(")
        assertTrue(runtime.contains("worker.execute"))
        assertTrue(runtime.contains("importState.get().running || current.session?.terminal == false"))
        assertTrue(runtime.contains("coordinator.deleteCompletedHistory(key.sessionId)"))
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
        assertTrue(activity.contains("runtime()?.importHistory(source, linkConfirmed, scope)"))
        assertFalse(activity.contains("database.importHistory("))
        assertTrue(activity.contains("importProgress"))
        assertTrue(panel.contains("!busy && !importing"))
    }
}
