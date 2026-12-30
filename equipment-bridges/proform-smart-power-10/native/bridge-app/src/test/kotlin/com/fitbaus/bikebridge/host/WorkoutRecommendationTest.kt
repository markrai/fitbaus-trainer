// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.NativeWorkoutCatalog
import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WorkoutRecommendationTest {
    private val plans = NativeWorkoutCatalog.loadBundled().plans
    private val now = 1_798_459_200_000L
    private val day = WorkoutRecommendationPolicy.DAY_MS

    private fun ride(daysAgo: Long, minutes: Int, intent: String?, reported: Boolean = false): RecommendationRide {
        val end = now - daysAgo * day - 60_000L
        val hard = if (!reported && intent in setOf("threshold", "vo2_primer", "vo2_priority", "vo2_estimation"))
            (minutes - 10).coerceAtLeast(0).toDouble() else 0.0
        return RecommendationRide(end - minutes * 60_000L, end, minutes.toDouble(), intent, reported,
            demandingMinutes = hard)
    }

    private fun recommend(vararg rides: RecommendationRide): WorkoutRecommendation =
        requireNotNull(WorkoutRecommendationPolicy.recommend(now, rides.toList(), plans))

    private fun intent(value: WorkoutRecommendation): String = plans.single { it.id == value.planId }.intent

    @Test
    fun noRecentEvidenceUsesExistingRecoveryPlan() {
        assertEquals("recovery", intent(recommend()))
        assertEquals("recovery", intent(recommend(ride(9, 60, "aerobic_base"))))
        assertNull(WorkoutRecommendationPolicy.recommend(now, emptyList(), emptyList()))
    }

    @Test
    fun recentDemandingOrLongRidesFavorRecovery() {
        assertEquals("recovery", intent(recommend(ride(0, 30, "threshold"), ride(3, 60, "aerobic_base"))))
        assertEquals("recovery", intent(recommend(ride(0, 90, "aerobic_volume"))))
    }

    @Test
    fun recentDemandingSessionsFavorFamiliarAerobicWork() {
        val result = recommend(ride(3, 30, "threshold"), ride(5, 35, "vo2_primer"),
            ride(6, 55, "aerobic_base"))
        assertEquals("aerobic_base", intent(result))
        assertEquals(3, result.recentRides)
        assertEquals(120, result.recentMinutes)
        assertTrue(result.reason.contains("two demanding"))
        assertEquals("recovery", intent(recommend(ride(3, 30, "threshold"), ride(5, 35, "vo2_primer"))))
    }

    @Test
    fun consistentAerobicTrainingAndPriorExperienceCanRecommendThreshold() {
        val history = listOf(ride(1, 45, "aerobic_base"), ride(3, 50, "aerobic_base"),
            ride(5, 40, "aerobic_base"), ride(10, 30, "threshold"))
        val result = requireNotNull(WorkoutRecommendationPolicy.recommend(now, history, plans))
        assertEquals("threshold", intent(result))
        assertEquals(result, WorkoutRecommendationPolicy.recommend(now, history.reversed(), plans.reversed()))
        assertEquals(3, result.recentDays)
        val legacy = history.map { it.copy(reportedDuration = true) }
        val legacyResult = requireNotNull(WorkoutRecommendationPolicy.recommend(now, legacy, plans))
        assertEquals("aerobic_base", intent(legacyResult))
        assertEquals(135, legacyResult.reportedMinutes)
    }

    @Test
    fun longAerobicVolumeRequiresPriorRecordedExperience() {
        val history = listOf(ride(1, 45, "aerobic_base"), ride(3, 50, "aerobic_base"),
            ride(5, 40, "aerobic_base"), ride(10, 90, "aerobic_volume"))
        assertEquals("aerobic_volume", intent(requireNotNull(WorkoutRecommendationPolicy.recommend(now, history, plans))))
        assertEquals("aerobic_base", intent(requireNotNull(WorkoutRecommendationPolicy.recommend(now,
            history.dropLast(1), plans))))
    }

    @Test
    fun futureInvalidOverlappingAndOldRidesDoNotInflateEvidence() {
        val duplicated = ride(1, 45, "threshold")
        val result = recommend(duplicated, duplicated, ride(-1, 90, "aerobic_volume"),
            ride(30, 60, "aerobic_base"), ride(2, 200, "threshold"),
            ride(3, 20, "recovery").copy(minutes = 100.0))
        assertEquals(0, result.recentRides)
        assertEquals(0, result.recentMinutes)
        assertEquals("recovery", intent(result))
    }

    @Test
    fun recommendationOnlyUsesAvailableCatalogPlans() {
        val recovery = plans.filter { it.intent == "recovery" }
        val result = requireNotNull(WorkoutRecommendationPolicy.recommend(now,
            listOf(ride(2, 60, "aerobic_base")), recovery))
        assertEquals(recovery.single().id, result.planId)
        assertTrue(result.reason.contains("unavailable"))
    }

    @Test
    fun earlyCooldownAndEllipticalTrainingChangeRecommendationWithoutBikeSpecificPromotion() {
        val earlyThreshold = ride(0, 16, "threshold").copy(demandingMinutes = 92.0 / 60)
        val elliptical = ride(14, 54, "aerobic_base").copy(activity = "elliptical")
        val result = recommend(earlyThreshold, elliptical)
        assertEquals("aerobic_base", intent(result))
        assertEquals(1, result.recentRides)
        assertEquals(16, result.recentMinutes)
        assertEquals("recovery", intent(recommend(earlyThreshold.copy(demandingMinutes = 5.0), elliptical)))
        val aerobic = listOf(ride(1, 45, "aerobic_base"), ride(3, 50, "aerobic_base"), ride(5, 40, "aerobic_base"))
            .map { it.copy(activity = "elliptical") }
        assertEquals("aerobic_base", intent(recommend(*(aerobic + ride(10, 30, "threshold")).toTypedArray())))
        assertEquals("recovery", intent(recommend(earlyThreshold, elliptical.copy(activity = "strength"))))
        val plan = NativeWorkoutCatalog.loadBundled().plans.first { it.intent == "threshold" }
        val frozen = NativeWorkoutCatalog.loadBundled().freeze(plan.id)
        val workStart = plan.warmSec * 1000L
        assertEquals(0.0, WorkoutRecommendationPolicy.completedDemandingMinutes(frozen, workStart, null))
        assertEquals(92.0 / 60, WorkoutRecommendationPolicy.completedDemandingMinutes(frozen,
            workStart + 392000, workStart + 92000), 0.000001)
        assertEquals(0.0, WorkoutRecommendationPolicy.importedDemandingMinutes(emptyMap<String, Any>(), "ride", "owner", 600000))
    }

    @Test
    fun recommendationReaderUsesAssignedHistoryAndNoSampleScan() {
        val host = File("src/main/kotlin/com/fitbaus/bikebridge/host")
        val reader = host.resolve("RecommendationHistoryReader.kt").readText()
        assertTrue(reader.contains("s.athlete_id=?"))
        assertTrue(reader.contains("o.native_athlete_id=?"))
        assertTrue(reader.contains("w.activity IN ('bike','elliptical')"))
        assertTrue(reader.contains("HistoricalProgressionPolicy.nativeTraining"))
        assertTrue(reader.contains("completedDemandingMinutes"))
        assertTrue(reader.contains("importedDemandingMinutes"))
        assertTrue(reader.contains("idleReader.exclusionReason("))
        assertTrue(reader.contains("LIMIT 1001"))
        assertTrue(reader.contains("THEN w.original_row_json ELSE NULL END"))
        assertFalse(reader.contains("workout_sample"))
        val loader = host.resolve("WorkoutRecommendationLoader.kt").readText()
        assertTrue(loader.contains("Executors.newSingleThreadExecutor()"))
        assertTrue(loader.contains("it.scope == scope && it.revision == revision.get()"))
        assertTrue(loader.contains("eligible() && !closed && revision.get() == requestedRevision"))
        val panel = host.resolve("NativeWorkoutPanel.kt").readText()
        val review = panel.substringAfter("private fun reviewRecommendation()").substringBefore("private fun chooseWorkout()")
        val accept = review.substringAfter(".setPositiveButton(\"Proceed\")")
        assertTrue(accept.contains("target.choosePreferredWorkout("))
        assertTrue(panel.contains("iconButton(R.drawable.workout_wand_sparkles,"))
        assertTrue(panel.contains("listOf(useRecommendation, start,"))
        assertFalse(panel.contains("addView(useRecommendation"))
        assertTrue(panel.contains("useRecommendation.visibility = if (recommendedPlan != null) View.VISIBLE else View.GONE"))
        assertTrue(panel.contains("useRecommendation.setOnClickListener { reviewRecommendation() }"))
        assertTrue(review.contains(".setNegativeButton(\"Cancel\", null)"))
        assertTrue(review.contains(".setPositiveButton(\"Proceed\")"))
        assertFalse(review.substringBefore(".setPositiveButton").contains("choosePreferredWorkout("))
        assertTrue(accept.contains("target.recommendation() != publication"))
        assertTrue(accept.contains("target.athleteScope() != publication.scope"))
        assertTrue(review.contains("adaptiveDescription(target, plan, preview)"))
        assertTrue(review.contains("Currently selected:"))
        assertFalse(panel.contains("addView(adaptiveLine"))
        assertFalse(panel.contains("addView(recommendationLine"))
        assertFalse(panel.contains("!alreadySelected"))
        assertFalse(accept.contains("target.start("))
        assertFalse(accept.contains("target.startStructured("))
        val runtime = host.resolve("NativeWorkoutRuntime.kt").readText()
        assertTrue(runtime.contains("expectedScope != null && athleteScope() != expectedScope"))
        assertTrue(runtime.contains("if (result == WorkoutResult.APPLIED) invalidateRecommendation()"))
    }
}
