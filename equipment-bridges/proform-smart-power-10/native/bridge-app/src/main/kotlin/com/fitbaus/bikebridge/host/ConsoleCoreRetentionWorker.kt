// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class ConsoleCoreRetentionWorker private constructor(private val app: Context) : AutoCloseable {
    private val policy = CoreRetentionPolicy()
    private val executor = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "FitBausCoreRetention").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }
    @Volatile private var closed = false
    private var lastStatus: String? = null

    private fun start() {
        executor.scheduleWithFixedDelay({
            synchronized(sweepLock) {
                if (!closed) {
                    try {
                        sweep()
                    } catch (_: Exception) {
                        policy.reset()
                        report("unavailable; check storage permissions and crash-log path")
                    }
                }
            }
        }, 0, 60, TimeUnit.SECONDS)
    }

    private fun sweep() {
        if (app.checkCallingOrSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            policy.reset()
            report("permission denied; manual cleanup required")
            return
        }
        if (Environment.getExternalStorageState() != Environment.MEDIA_MOUNTED) {
            policy.reset()
            report("shared storage not mounted writable")
            return
        }
        val root = crashRoot()
        if (root == null) {
            policy.reset()
            report("no retained crash-log directory")
            return
        }
        val rootStat = Os.lstat(root.path)
        if (!OsConstants.S_ISDIR(rootStat.st_mode)) throw IOException("Invalid root")
        val files = inventory(root, rootStat)
        val available = StatFs(app.filesDir.absolutePath).availableBytes
        val victims = policy.select(files, System.currentTimeMillis() / 1000, SystemClock.elapsedRealtime(), available)
        val result = CoreRetentionSweep.remove(
            candidates = victims,
            running = { !closed && !Thread.currentThread().isInterrupted },
            inspect = { candidate ->
                if (!sameRoot(root, rootStat)) throw IOException("Root changed")
                val directory = File(root, candidate.directory)
                val file = File(directory, candidate.name)
                val observed = observe(root, directory, file)
                if (!sameRoot(root, rootStat)) throw IOException("Root changed")
                observed
            },
            unlink = { candidate ->
                val directory = File(root, candidate.directory)
                val file = File(directory, candidate.name)
                if (!sameRoot(root, rootStat) || observe(root, directory, file) != candidate ||
                    closed || Thread.currentThread().isInterrupted) throw IOException("Core changed before removal")
                Os.remove(file.path)
                Log.i(TAG, "Removed retained core ${candidate.directory}/${candidate.name}; bytes=${candidate.bytes}")
            },
        )
        if (result.failed) {
            policy.reset()
            report("cleanup incomplete; removal failed, manual cleanup may be required")
        } else {
            report("active; retention policy enabled")
        }
        if (result.removed > 0) {
            val remaining = StatFs(app.filesDir.absolutePath).availableBytes
            Log.i(TAG, "Removed ${result.removed} core(s); internal available bytes=$remaining")
        }
    }

    private fun crashRoot(): File? {
        val external = File("/sdcard").canonicalFile
        val logs = File(external, "logs")
        val stat = try {
            Os.lstat(logs.path)
        } catch (error: ErrnoException) {
            if (error.errno == OsConstants.ENOENT) return null
            throw error
        }
        if (!OsConstants.S_ISDIR(stat.st_mode) || logs.canonicalFile != logs) throw IOException("Unsafe crash-log root")
        return logs
    }

    private fun sameRoot(root: File, expected: StructStat): Boolean {
        if (crashRoot() != root) return false
        val current = Os.lstat(root.path)
        return OsConstants.S_ISDIR(current.st_mode) && current.st_dev == expected.st_dev && current.st_ino == expected.st_ino
    }

    private fun inventory(root: File, rootStat: StructStat): List<CoreFileObservation> {
        val files = ArrayList<CoreFileObservation>()
        val directories = root.listFiles() ?: throw IOException("Cannot list crash-log root")
        for (directory in directories) {
            if (!CoreRetentionPolicy.validDirectory(directory.name)) continue
            if (!OsConstants.S_ISDIR(Os.lstat(directory.path).st_mode) || directory.canonicalFile != directory) continue
            val children = directory.listFiles() ?: throw IOException("Cannot list retained crash-log directory")
            for (file in children) {
                if (!CoreRetentionPolicy.validPath(directory.name, file.name)) continue
                observe(root, directory, file)?.let { files.add(it) }
            }
        }
        if (!sameRoot(root, rootStat)) throw IOException("Root changed during inventory")
        return files
    }

    private fun observe(root: File, directory: File, file: File): CoreFileObservation? {
        if (directory.parentFile != root || file.parentFile != directory ||
            !CoreRetentionPolicy.validPath(directory.name, file.name)) return null
        val parent = Os.lstat(directory.path)
        if (!OsConstants.S_ISDIR(parent.st_mode) || directory.canonicalFile != directory) return null
        val stat = Os.lstat(file.path)
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_nlink != 1L || file.canonicalFile != file) return null
        val parentAfter = Os.lstat(directory.path)
        if (!OsConstants.S_ISDIR(parentAfter.st_mode) ||
            parentAfter.st_dev != parent.st_dev || parentAfter.st_ino != parent.st_ino) return null
        return CoreFileObservation(directory.name, file.name, stat.st_size, stat.st_mtime, stat.st_ctime,
            stat.st_dev, stat.st_ino, parent.st_dev, parent.st_ino)
    }

    private fun report(status: String) {
        if (lastStatus == status) return
        lastStatus = status
        if (status.startsWith("active") || status.startsWith("no retained")) Log.i(TAG, status)
        else Log.w(TAG, status)
    }

    override fun close() {
        closed = true
        executor.shutdownNow()
    }

    companion object {
        private const val TAG = "FitBausCoreRetention"
        private const val FINGERPRINT = "intel/byt_t_crv2_64/byt_t_crv2:5.1.1/LMY47Z/BCX10A51-V0.0.169:eng/release-keys"
        private val sweepLock = Any()

        fun start(context: Context): ConsoleCoreRetentionWorker? {
            if (Build.VERSION.SDK_INT != 22 || Build.FINGERPRINT != FINGERPRINT ||
                context.packageName != "com.fitbaus.bikebridge") {
                Log.i(TAG, "Disabled outside qualified production console identity")
                return null
            }
            return ConsoleCoreRetentionWorker(context.applicationContext).also { it.start() }
        }
    }
}
