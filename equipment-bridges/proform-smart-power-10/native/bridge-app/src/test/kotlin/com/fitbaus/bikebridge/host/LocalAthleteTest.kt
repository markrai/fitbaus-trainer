// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LocalAthleteTest {
    private val host = File("src/main/kotlin/com/fitbaus/bikebridge/host")

    @Test
    fun namesAreTrimmedAndBoundedWithoutDefaultDemographics() {
        assertEquals("Rider two", LocalAthleteName.validate(" Rider two "))
        assertEquals("Élodie", LocalAthleteName.validate("Élodie"))
        for (name in listOf("", "  ", "a".repeat(41), "Rider\nTwo")) {
            assertThrows(IllegalArgumentException::class.java) { LocalAthleteName.validate(name) }
        }
    }

    @Test
    fun athleteChangesRunOnServiceWorkerWithDurableSessionGuard() {
        val runtime = host.resolve("NativeWorkoutRuntime.kt").readText()
        val change = runtime.substringAfter("fun changeAthlete(").substringBefore("fun historyImportStatus(")
        assertTrue(change.contains("worker.execute"))
        assertTrue(change.contains("current.session?.terminal != false"))
        assertTrue(change.contains("!importState.get().running"))
        assertTrue(change.contains("controllerWorkout.view().canStart"))
        assertTrue(change.contains("database.changeAthlete(expectedId, change)"))
        val db = host.resolve("NativeWorkoutDatabase.kt").readText()
        val transaction = db.substringAfter("fun changeAthlete(").substringBefore("fun claimUnassignedHistory(")
        assertTrue(transaction.contains("db.beginTransaction()"))
        assertTrue(transaction.contains("readCurrent(db)?.terminal != false"))
        assertTrue(transaction.contains("activeId(db) == expectedId"))
        assertTrue(transaction.contains("db.setTransactionSuccessful()"))
        assertTrue(transaction.contains("db.endTransaction()"))
        assertTrue(db.contains("check(activeId(db) == next.athleteId)"))
    }

    @Test
    fun selectedProfileChangesInvalidateEvidenceAndBindWritesToExpectedIdentity() {
        val activity = host.resolve("AthleteProfileActivity.kt").readText()
        val change = activity.substringAfter("private fun changeAthlete(").substringBefore("private fun saveProfile()")
        assertTrue(change.contains("evidenceGeneration++"))
        assertTrue(change.contains("evidenceTask?.cancel(true)"))
        assertTrue(change.contains("runtime.changeAthlete(current.id, change)"))
        assertTrue(change.contains("finish()"))
        assertTrue(activity.contains("it.saveAthleteProfile(values, owner)"))
        assertTrue(activity.contains("it.claimUnassignedHistory(count, owner)"))
        assertTrue(host.resolve("NativeWorkoutPanel.kt").readText().contains("selectedAthleteId != athlete?.id"))
    }
}
