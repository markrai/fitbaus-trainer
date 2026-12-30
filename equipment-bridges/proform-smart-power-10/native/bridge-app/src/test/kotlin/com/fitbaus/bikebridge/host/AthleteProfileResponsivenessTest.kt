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
        assertTrue(activity.contains("if (!busy) finish()"))
        assertTrue(evidence.contains("evidenceWorker.submit"))
        assertFalse(evidence.contains("runDatabase("))
        assertTrue(evidence.indexOf("if (!includeHistory) {\n                val result = runCatching") in 0 until
            evidence.indexOf("db.profileEvidenceInventory()"))
        assertTrue(evidence.contains("generation != evidenceGeneration"))
        assertTrue(activity.substringAfter("override fun onDestroy()").contains("evidenceTask?.cancel(true)"))
    }

    @Test
    fun dashboardKeepsDemographicsCompactAndDiagnosticsCollapsedAndLoadsSummaryBeforeDeepAnalysis() {
        assertTrue(activity.contains("card(fitnessRow, \"Fitness\", horizontal = true)"))
        assertTrue(activity.contains("card(fitnessRow, \"Same-bike progression\", horizontal = true)"))
        assertTrue(activity.contains("profileCard.addView(demographicsRow)"))
        assertFalse(activity.contains("profileCard.addView(editor)"))
        assertTrue(activity.contains("diagnostics = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }"))
        assertTrue(activity.contains("Qualifying rides this equipment period:"))
        val evidence = activity.substringAfter("private fun loadEvidence(").substringBefore("override fun onDestroy()")
        assertTrue(evidence.indexOf("db.historicalProfileOverview()") in 0 until
            evidence.indexOf("runtime.readProgression(scope)"))
        assertTrue(evidence.indexOf("db.profileEvidenceInventory()") >
            evidence.indexOf("runtime.readProgression(scope)"))
        assertTrue(activity.indexOf("card(content, \"Your training & progression\")") in 0 until
            activity.indexOf("diagnostics = LinearLayout"))
        assertTrue(activity.indexOf("diagnostics.addView(fitnessRow)") >
            activity.indexOf("diagnostics = LinearLayout"))
        assertTrue(activity.contains("card(diagnostics, \"Historical evidence\")"))
        assertTrue(activity.contains("panel(\"Evidence coverage\", diagnosticProgression)"))
    }

    @Test
    fun ownershipClaimRequiresConfirmationAndRefreshesOnlySummary() {
        val claim = activity.substringAfter("private fun confirmHistoryClaim()").substringBefore("private fun renderHistoricalOverview(")
        assertTrue(claim.contains("historicalOverview?.unassigned"))
        assertTrue(claim.indexOf(".setPositiveButton(\"Claim all\")") in 0 until claim.indexOf("it.claimUnassignedHistory(count, owner)"))
        assertTrue(claim.contains("historicalComparison = null"))
        assertTrue(claim.contains("historicalInventory = null"))
        assertTrue(claim.contains("loadEvidence(includeHistory = false)"))
        assertFalse(claim.contains("loadEvidence(includeHistory = true)"))
        assertTrue(activity.contains("claimHistory.visibility = if (value.unassigned > 0) View.VISIBLE else View.GONE"))
    }

    @Test
    fun historicalProgressionIsAutomaticCancelableAndIndependentOfProfileWrites() {
        val evidence = activity.substringAfter("private fun loadEvidence(").substringBefore("override fun onDestroy()")
        val entry = activity.substringAfter("private fun loadProfile()").substringBefore("private fun saveProfile(")
        val save = activity.substringAfter("private fun saveProfile(").substringBefore("private fun confirmEquipment()")
        assertTrue(evidence.contains("evidenceWorker.submit"))
        assertTrue(evidence.contains("runtime.readProgression(scope)"))
        assertTrue(evidence.contains("runtime.currentProgression(scope) === snapshot"))
        assertTrue(evidence.contains("renderProgression(snapshot.progression)"))
        assertTrue(evidence.contains("generation != evidenceGeneration"))
        assertFalse(evidence.contains("runDatabase("))
        assertTrue(entry.contains("loadEvidence(includeHistory = false)"))
        assertFalse(save.contains("loadProgression()"))
        assertFalse(save.contains("loadEvidence("))
        assertTrue(activity.substringAfter("private fun loadProgression()").substringBefore("private fun renderProgression(")
            .contains("loadEvidence(includeHistory = false)"))
        assertTrue(activity.substringAfter("private fun confirmHistoryClaim()").substringBefore("private fun renderHistoricalOverview(")
            .contains("resetProgression()"))
        assertTrue(evidence.indexOf("return@submit\n            }\n            val sameBikeResult") in 0 until
            evidence.indexOf("db.sameBikeComparison()"))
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
