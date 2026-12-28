// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StorageBreakdownTest {
    @Test
    fun internalSegmentsAccountForUsedReservedAndAvailableBytesExactly() {
        val reading = StorageBreakdown.internal(StoragePartition(1000, 600, 550),
            PrivateStorageUsage(100, 50))
        assertEquals(listOf(
            StorageSegment("FitBaus data", 100),
            StorageSegment("Workouts", 0),
            StorageSegment("FitBaus cache", 50),
            StorageSegment("Other used space", 250),
            StorageSegment("Reserved", 50),
            StorageSegment("Available", 550),
        ), reading.segments)
        assertEquals(reading.total, reading.segments.sumOf { it.bytes })
    }

    @Test
    fun workoutsAreAnExclusivePartOfFitBausData() {
        val reading = StorageBreakdown.internal(StoragePartition(1000, 600, 550),
            PrivateStorageUsage(100, 50, 40))
        assertEquals(listOf(
            StorageSegment("FitBaus data", 60),
            StorageSegment("Workouts", 40),
            StorageSegment("FitBaus cache", 50),
            StorageSegment("Other used space", 250),
            StorageSegment("Reserved", 50),
            StorageSegment("Available", 550),
        ), reading.segments)
        assertEquals(reading.total, reading.segments.sumOf { it.bytes })
    }

    @Test
    fun incompleteOrInconsistentBreakdownFallsBackToMeasuredPartitionUsage() {
        for (privateUsage in listOf(null, PrivateStorageUsage(401, 0), PrivateStorageUsage(200, 201),
            PrivateStorageUsage(Long.MAX_VALUE, Long.MAX_VALUE))) {
            val reading = StorageBreakdown.internal(StoragePartition(1000, 600, 600), privateUsage)
            assertEquals(listOf(StorageSegment("Used space", 400), StorageSegment("Available", 600)),
                reading.segments)
        }
    }

    @Test
    fun zeroAvailableAndEmptyPrivateDirectoriesAreRepresentedHonestly() {
        val reading = StorageBreakdown.internal(StoragePartition(1000, 0, 0), PrivateStorageUsage(0, 0))
        assertEquals(1000L, reading.segments.sumOf { it.bytes })
        assertEquals(0L, reading.segments.last().bytes)
        assertTrue(reading.segments.all { it.bytes >= 0L })
        assertFalse(reading.segments.any { it.label == "Reserved" })
    }

    @Test
    fun systemVolumeReportsUnusedRatherThanWritableCapacity() {
        val reading = StorageBreakdown.system(StoragePartition(2000, 1200, 1000))
        assertEquals(listOf(StorageSegment("Used space", 800), StorageSegment("Unused", 1200)), reading.segments)
        assertEquals(2000L, reading.segments.sumOf { it.bytes })
    }

    @Test
    fun binaryUnitsAreExplicit() {
        assertEquals("0 B", StorageBreakdown.formatBytes(0))
        assertEquals("1.0 KiB", StorageBreakdown.formatBytes(1024))
        assertEquals("1.0 MiB", StorageBreakdown.formatBytes(1024L * 1024))
        assertEquals("1.00 GiB", StorageBreakdown.formatBytes(1024L * 1024 * 1024))
    }

    @Test
    fun storageIsAppendedToDiagnosticsAndUsesBoundedReadOnlySampling() {
        val root = File("src/main/kotlin/com/fitbaus/bikebridge/host")
        val diagnostics = root.resolve("BridgeDiagnosticsView.kt").readText()
        val storage = root.resolve("ConsoleStoragePanel.kt").readText()
        assertTrue(diagnostics.contains("addView(buildDiagnostics())\n        addView(storagePanel)"))
        assertTrue(diagnostics.contains("storagePanel.refresh(force)"))
        assertTrue(storage.contains("StatFs(path.absolutePath)"))
        assertTrue(storage.contains("context.applicationInfo.dataDir"))
        assertTrue(storage.contains("OsConstants.S_ISLNK"))
        assertTrue(storage.contains("MAX_ENTRIES"))
        assertTrue(storage.contains("fitbaus-workouts.db"))
        assertTrue(storage.contains("workoutDatabase.parentFile"))
        assertTrue(storage.contains("workoutDatabase.name + \"-wal\""))
        assertTrue(storage.contains("SCAN_MS"))
        assertTrue(storage.contains("executor.execute"))
        assertTrue(storage.contains("REFRESH_MS = 60_000L"))
        assertFalse(storage.contains("delete("))
        assertFalse(storage.contains("Runtime.getRuntime()"))
    }
}
