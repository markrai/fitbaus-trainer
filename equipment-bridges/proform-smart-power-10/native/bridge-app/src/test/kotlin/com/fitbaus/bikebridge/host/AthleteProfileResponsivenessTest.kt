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
        assertTrue(evidence.indexOf("if (!includeHistory || Thread.currentThread().isInterrupted)") <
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
            evidence.indexOf("if (!includeHistory || Thread.currentThread().isInterrupted)"))
        assertTrue(evidence.indexOf("db.profileEvidenceInventory()") >
            evidence.indexOf("if (!includeHistory || Thread.currentThread().isInterrupted)"))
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
    fun historicalProgressionIsOptInCancelableAndIndependentOfProfileWrites() {
        val progression = activity.substringAfter("private fun loadProgression()").substringBefore("private fun renderProgression(")
        val entry = activity.substringAfter("private fun loadProfile()").substringBefore("private fun saveProfile(")
        val save = activity.substringAfter("private fun saveProfile(").substringBefore("private fun confirmEquipment()")
        assertTrue(progression.contains("evidenceWorker.submit"))
        assertTrue(progression.contains("db.historicalProgression(detailed = true)"))
        assertTrue(progression.contains("generation != evidenceGeneration"))
        assertFalse(progression.contains("runDatabase("))
        assertFalse(entry.contains("loadProgression()"))
        assertFalse(save.contains("loadProgression()"))
        assertTrue(activity.contains("if (progressionLoading) resetProgression()"))
        assertTrue(activity.substringAfter("private fun confirmHistoryClaim()").substringBefore("private fun renderHistoricalOverview(")
            .contains("resetProgression()"))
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
