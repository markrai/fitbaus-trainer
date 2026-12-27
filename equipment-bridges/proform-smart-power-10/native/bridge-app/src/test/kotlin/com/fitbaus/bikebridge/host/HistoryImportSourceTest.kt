// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import java.io.File
import java.nio.file.Files
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HistoryImportSourceTest {
    @Test
    fun privateCopyVerifiesDigestAndDoesNotModifyStagedArchive() {
        val directory = Files.createTempDirectory("history-source-test").toFile()
        try {
            val archive = File(directory, "staged.zip")
            val bytes = "synthetic archive bytes".toByteArray()
            archive.writeBytes(bytes)
            val source = HistoryImportSource(archive, HistoryBundleReader.sha256(bytes))
            val copy = source.privateCopy(directory)
            assertFalse(copy == archive)
            assertArrayEquals(bytes, copy.readBytes())
            assertArrayEquals(bytes, archive.readBytes())
            assertTrue(copy.delete())
            assertEquals(setOf("staged.zip"), directory.list()?.toSet())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun mismatchRejectsAndDeletesPrivateCopy() {
        val directory = Files.createTempDirectory("history-source-test").toFile()
        try {
            val archive = File(directory, "staged.zip").apply { writeText("changed") }
            val source = HistoryImportSource(archive, "0".repeat(64))
            assertThrows(HistoryFormatException::class.java) { source.privateCopy(directory) }
            assertEquals(setOf("staged.zip"), directory.list()?.toSet())
            assertEquals("changed", archive.readText())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun importGuardCoversAdmissionAndWorkerExecution() {
        val host = File("src/main/kotlin/com/fitbaus/bikebridge/host")
        val runtime = host.resolve("NativeWorkoutRuntime.kt").readText()
        val importer = host.resolve("NativeHistoryImporter.kt").readText()
        assertTrue(runtime.contains("importState.compareAndSet"))
        assertTrue(runtime.contains("durable.session?.terminal != false"))
        assertTrue(runtime.contains("if (importState.get().running) return WorkoutResult.REJECTED"))
        assertTrue(runtime.substringAfter("private fun submit(").contains("if (importState.get().running)"))
        assertTrue(runtime.contains("copy?.delete()"))
        assertTrue(importer.contains("if (linkConfirmed)"))
        assertTrue(importer.contains("athletes.size == 1"))
        assertTrue(importer.indexOf("linkAthlete(athletes.single())") < importer.indexOf("db.setTransactionSuccessful()"))
        assertFalse(importer.contains("UPDATE imported_workout SET source_athlete_id"))
    }
}
