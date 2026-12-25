// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class CoreRetentionPolicyTest {
    private val now = 100_000L
    private val normal = 1024L * 1024 * 1024
    private val low = ConsoleStorageMonitor.LOW_BYTES - 1
    private fun core(name: String, age: Long = 3600, bytes: Long = 10, inode: Long = 1) =
        CoreFileObservation("crashlog1", name, bytes, now - age, now - age, 1, inode, 2, 3)

    private fun stable(files: List<CoreFileObservation>, available: Long = normal): List<CoreFileObservation> {
        val policy = CoreRetentionPolicy()
        assertTrue(policy.select(files, now, 0, available).isEmpty())
        return policy.select(files, now + 60, 60_000, available)
    }

    @Test
    fun keepsNewestSmallCoreAndRemovesOlderStableFiles() {
        val old = core("older.core", 4000)
        val newest = core("latest.core", 3000, inode = 2)
        assertEquals(listOf(old), stable(listOf(newest, old)))
    }

    @Test
    fun oversizedNewestCoreIsNotRetained() {
        val file = core("large.core", bytes = CoreRetentionPolicy.MAX_RETAINED_BYTES + 1)
        assertEquals(listOf(file), stable(listOf(file)))
        assertTrue(stable(listOf(file.copy(bytes = CoreRetentionPolicy.MAX_RETAINED_BYTES))).isEmpty())
    }

    @Test
    fun lowStorageRemovesAllEligibleEvenSmallNewest() {
        val file = core("small.core")
        assertEquals(listOf(file), stable(listOf(file), low))
        assertTrue(stable(listOf(file), ConsoleStorageMonitor.LOW_BYTES).isEmpty())
    }

    @Test
    fun ageAndObservationWindowAreBothRequired() {
        val policy = CoreRetentionPolicy()
        val file = core("recent.core", age = 1799)
        assertTrue(policy.select(listOf(file), now, 0, low).isEmpty())
        assertTrue(policy.select(listOf(file), now + 1, 59_999, low).isEmpty())
        assertEquals(listOf(file), policy.select(listOf(file), now + 1, 60_000, low))
        assertTrue(stable(listOf(core("fresh.core", age = 60)), low).isEmpty())
        assertTrue(stable(listOf(core("future.core", age = -3600)), low).isEmpty())
    }

    @Test
    fun growthTimestampOrIdentityChangeRestartsStabilityWindow() {
        val original = core("dump.core")
        val changes = listOf(original.copy(bytes = 11), original.copy(inode = 4),
            original.copy(parentInode = 9), original.copy(changedSeconds = now - 3500),
            original.copy(modifiedSeconds = now - 3500))
        for (changed in changes) {
            val policy = CoreRetentionPolicy()
            policy.select(listOf(original), now, 0, low)
            assertTrue(policy.select(listOf(changed), now + 60, 60_000, low).isEmpty())
            assertEquals(listOf(changed), policy.select(listOf(changed), now + 120, 120_000, low))
        }
    }

    @Test
    fun missingFileUnknownStorageAndResetInvalidateEvidence() {
        val policy = CoreRetentionPolicy()
        val file = core("dump.core")
        policy.select(listOf(file), now, 0, low)
        policy.select(emptyList(), now + 60, 60_000, low)
        assertTrue(policy.select(listOf(file), now + 120, 120_000, low).isEmpty())
        assertTrue(policy.select(listOf(file), now + 180, 180_000, null).isEmpty())
        assertTrue(policy.select(listOf(file), now + 240, 240_000, low).isEmpty())
        policy.reset()
        assertTrue(policy.select(listOf(file), now + 300, 300_000, low).isEmpty())
    }

    @Test
    fun onlyDirectNamedCoreFilesAreEligible() {
        assertTrue(CoreRetentionPolicy.validPath("crashlog123", "1480000000_FitbausHid_123.core"))
        for (directory in listOf("logs", "core", "../crashlog1", "crashlog", "crashlog1/sub", "/logs/core", "crashlog1x")) {
            assertFalse(CoreRetentionPolicy.validPath(directory, "dump.core"))
        }
        for (name in listOf("../dump.core", "sub/dump.core", "tombstone_00", "dump.core.gz", ".core", "other.txt", "dump.CORE")) {
            assertFalse(CoreRetentionPolicy.validPath("crashlog1", name))
        }
    }

    @Test
    fun duplicateInventoryFailsClosed() {
        val file = core("dump.core")
        assertTrue(stable(listOf(file, file), low).isEmpty())
    }

    @Test
    fun revalidationSkipsChangedAndMissingFiles() {
        val changed = core("changed.core")
        val missing = core("missing.core")
        val stable = core("stable.core")
        val deleted = mutableListOf<CoreFileObservation>()
        val result = CoreRetentionSweep.remove(listOf(changed, missing, stable), { true },
            { when (it) {
                changed -> it.copy(bytes = it.bytes + 1)
                missing -> null
                else -> it
            } }, { deleted.add(it) })
        assertEquals(listOf(stable), deleted)
        assertEquals(CoreRetentionSweepResult(1, false), result)
    }

    @Test
    fun permissionFailureStopsPassWithoutDeletingLaterFiles() {
        val first = core("first.core")
        val denied = core("denied.core")
        val later = core("later.core")
        val deleted = mutableListOf<CoreFileObservation>()
        val result = CoreRetentionSweep.remove(listOf(first, denied, later), { true }, { it }, {
            if (it == denied) throw SecurityException("permission denied")
            deleted.add(it)
        })
        assertEquals(listOf(first), deleted)
        assertEquals(CoreRetentionSweepResult(1, true), result)
    }

    @Test
    fun serviceStopBetweenInspectionAndUnlinkPreventsDeletion() {
        val file = core("dump.core")
        var running = true
        val result = CoreRetentionSweep.remove(listOf(file), { running }, {
            running = false
            it
        }, { error("unlink after shutdown") })
        assertEquals(CoreRetentionSweepResult(0, false), result)
    }

    @Test
    fun workerScopeAndLifecycleRemainNarrow() {
        val worker = File("src/main/kotlin/com/fitbaus/bikebridge/host/ConsoleCoreRetentionWorker.kt").readText()
        val service = File("src/main/kotlin/com/fitbaus/bikebridge/host/NativeBridgeService.kt").readText()
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(worker.contains("OsConstants.S_ISREG(stat.st_mode)"))
        assertTrue(worker.contains("file.canonicalFile != file"))
        assertTrue(worker.contains("CoreRetentionSweep.remove("))
        assertTrue(worker.contains("observe(root, directory, file)"))
        assertTrue(worker.contains("Os.remove(file.path)"))
        assertFalse(worker.contains("Os.unlink("))
        val removal = worker.substringAfter("unlink = { candidate ->").substringBefore("Os.remove(file.path)")
        assertTrue(removal.contains("observe(root, directory, file) != candidate"))
        assertTrue(removal.contains("sameRoot(root, rootStat)"))
        assertTrue(worker.contains("Build.VERSION.SDK_INT != 22"))
        assertFalse(worker.contains("deleteRecursively"))
        assertFalse(worker.contains("/data/tombstones"))
        assertFalse(worker.contains("/logs/core"))
        assertTrue(service.contains("ConsoleCoreRetentionWorker.start(this)"))
        assertTrue(service.contains("coreRetention?.close()"))
        assertTrue(manifest.contains("android.permission.WRITE_EXTERNAL_STORAGE\" android:maxSdkVersion=\"22\""))
    }
}
