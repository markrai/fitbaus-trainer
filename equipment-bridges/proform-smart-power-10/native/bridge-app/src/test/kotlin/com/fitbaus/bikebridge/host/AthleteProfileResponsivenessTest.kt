// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class AthleteProfileResponsivenessTest {
    private val activity = File("src/main/kotlin/com/fitbaus/bikebridge/host/AthleteProfileActivity.kt").readText()

    @Test
    fun loadingAndSavingDemographicsDoNotRequireHistoricalReplay() {
        val load = activity.substringAfter("private fun loadProfile()").substringBefore("private fun saveProfile(")
        val save = activity.substringAfter("private fun saveProfile(").substringBefore("private fun confirmEquipment()")
        assertTrue(load.contains("loadEvidence(includeHistory = false)"))
        assertTrue(save.contains("renderFitness()"))
        assertFalse(save.contains("loadEvidence("))
        assertFalse(save.contains("profileEvidenceInventory("))
        assertFalse(save.contains("historicalWorkloadComparison("))
    }

    @Test
    fun backgroundEvidenceDoesNotDisableEditingSavingOrLeaving() {
        val controls = activity.substringAfter("private fun controls()").substringBefore("private fun <T> runDatabase(")
        val evidence = activity.substringAfter("private fun loadEvidence(").substringBefore("override fun onDestroy()")
        assertTrue(controls.contains("val enabled = loaded && !busy"))
        assertTrue(controls.contains("listOf(age, mass, height, sex, vo2, avatar, equipment)"))
        assertTrue(controls.contains("refresh.isEnabled = enabled && !evidenceBusy"))
        assertTrue(controls.contains("progressionAction.isEnabled = enabled"))
        assertTrue(activity.contains("if (!busy) finish()"))
        assertTrue(evidence.contains("evidenceWorker.submit"))
        assertFalse(evidence.contains("runDatabase("))
        assertTrue(evidence.contains("generation != evidenceGeneration"))
        assertTrue(activity.substringAfter("override fun onDestroy()").contains("evidenceTask?.cancel(true)"))
    }

    @Test
    fun profileLoadsOnlyOwnershipAndEquipmentUntilExplicitHistoricalAnalysis() {
        assertTrue(activity.contains("card(fitnessRow, \"Fitness\", horizontal = true)"))
        assertTrue(activity.contains("card(fitnessRow, \"Same-bike progression\", horizontal = true)"))
        assertTrue(activity.contains("profileCard.addView(demographicsRow)"))
        assertTrue(activity.contains("diagnostics = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }"))
        val evidence = activity.substringAfter("private fun loadEvidence(").substringBefore("override fun onDestroy()")
        val lightweight = evidence.substringAfter("if (!includeHistory) {").substringBefore("val overviewResult")
        assertTrue(lightweight.contains("SELECT COUNT(*) FROM imported_workout_ownership"))
        assertTrue(lightweight.contains("SameBikeReader(db.readableDatabase).epoch()"))
        assertTrue(lightweight.contains("return@submit"))
        assertFalse(lightweight.contains("historicalProfileOverview()"))
        assertFalse(lightweight.contains("profileEvidenceInventory()"))
        assertFalse(activity.contains("runtime.readProgression(scope)"))
        assertFalse(activity.contains("runtime.requestProgression(scope)"))
        assertTrue(evidence.indexOf("db.historicalProfileOverview()") < evidence.indexOf("db.profileEvidenceInventory()"))
        assertTrue(activity.contains("startActivity(Intent(this@AthleteProfileActivity, AthleteProgressionActivity::class.java))"))
        assertTrue(activity.contains("card(content, \"My Progression\")"))
    }

    @Test
    fun ownershipClaimRequiresConfirmationAndRefreshesOnlySummary() {
        val claim = activity.substringAfter("private fun confirmHistoryClaim()").substringBefore("private fun renderHistoricalOverview(")
        assertTrue(claim.contains("val count = unassignedCount"))
        assertTrue(claim.indexOf(".setPositiveButton(\"Claim all\")") in 0 until claim.indexOf("it.claimUnassignedHistory(count, owner)"))
        assertTrue(claim.contains("historicalComparison = null"))
        assertTrue(claim.contains("historicalInventory = null"))
        assertTrue(claim.contains("loadEvidence(includeHistory = false)"))
        assertFalse(claim.contains("loadEvidence(includeHistory = true)"))
        assertTrue(activity.contains("claimHistory.visibility = if (count > 0) View.VISIBLE else View.GONE"))
    }

    @Test
    fun progressionScreenUsesSharedSnapshotAndStopsPollingWhenNotVisible() {
        val progression = File("src/main/kotlin/com/fitbaus/bikebridge/host/AthleteProgressionActivity.kt").readText()
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.substringAfter("android:name=\".AthleteProgressionActivity\"")
            .substringBefore("/>").contains("android:exported=\"false\""))
        assertTrue(progression.contains("runtime.requestProgression(scope)"))
        assertTrue(progression.contains("runtime.currentProgression(scope)"))
        assertTrue(progression.contains("runtime.currentProgression(scope) !== snapshot"))
        assertTrue(progression.contains("runtime.athleteScope() != scope"))
        assertTrue(progression.contains("renderProgression(snapshot.progression)"))
        assertTrue(progression.contains("displayed !== snapshot"))
        assertTrue(progression.contains("clearSnapshot()"))
        assertTrue(progression.substringAfter("override fun onPause()").substringBefore("override fun onDestroy()")
            .contains("handler.removeCallbacks(poll)"))
        assertFalse(progression.contains("NativeWorkoutDatabase("))
        assertFalse(progression.contains("AerobicPerformance.estimate("))
        assertTrue(progression.contains("panel(\"Evidence coverage\", diagnosticProgression)"))
        assertTrue(progression.contains("val item = panel(heading, diagnosticProgression)"))
        assertTrue(progression.contains("runtime.invalidateProgression()"))
    }

    @Test
    fun learningSummaryUsesCurrentRuntimePublicationWithoutIndependentPrescription() {
        val learning = activity.substringAfter("private fun renderLearning()").substringBefore("private fun controls()")
        assertTrue(learning.contains("runtime.athleteScope() != scope"))
        assertTrue(learning.contains("runtime.requestRecommendation()"))
        assertTrue(learning.contains("runtime.recommendation()"))
        assertTrue(learning.contains("publication?.failed == true"))
        assertTrue(learning.contains("Workout recommendation temporarily unavailable."))
        assertTrue(learning.contains("publication != null -> append(\"No workout recommendation available."))
        assertTrue(learning.contains("runtime.adaptivePreview(plan.id)"))
        assertTrue(learning.contains("runtime.adaptiveEvidenceReady()"))
        assertTrue(learning.contains("scopeCurrent() && learning.text.toString() != text"))
        assertFalse(learning.contains("AdaptiveWorkoutPrescription.freeze"))
        assertTrue(activity.substringAfter("override fun onPause()").substringBefore("private fun renderLearning()")
            .contains("learningHandler.removeCallbacks(learningRefresh)"))
        assertTrue(activity.substringAfter("override fun onDestroy()").contains("learningHandler.removeCallbacks(learningRefresh)"))
        assertTrue(activity.contains("?.invalidateRecommendation()"))
    }

    @Test
    fun keyboardIsNotOpenedAutomatically() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(activity.contains("isFocusableInTouchMode = true"))
        assertTrue(activity.contains("root.requestFocus()"))
        assertTrue(manifest.substringAfter("android:name=\".AthleteProfileActivity\"")
            .substringBefore("/>").contains("stateAlwaysHidden|adjustResize"))
    }
}
