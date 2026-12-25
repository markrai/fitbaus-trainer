// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

internal data class CoreFileObservation(
    val directory: String,
    val name: String,
    val bytes: Long,
    val modifiedSeconds: Long,
    val changedSeconds: Long,
    val device: Long,
    val inode: Long,
    val parentDevice: Long,
    val parentInode: Long,
)

internal class CoreRetentionPolicy {
    private data class Seen(val file: CoreFileObservation, val sinceMs: Long)
    private var seen = emptyMap<Pair<String, String>, Seen>()

    fun reset() {
        seen = emptyMap()
    }

    fun select(
        files: List<CoreFileObservation>,
        nowSeconds: Long,
        elapsedMs: Long,
        availableBytes: Long?,
    ): List<CoreFileObservation> {
        if (nowSeconds <= 0 || elapsedMs < 0 || availableBytes == null || availableBytes < 0) {
            reset()
            return emptyList()
        }
        val candidates = files.filter {
            validPath(it.directory, it.name) && it.bytes >= 0 &&
                it.modifiedSeconds > 0 && it.changedSeconds > 0
        }
        val groups = candidates.groupBy { it.directory to it.name }
        if (groups.values.any { it.size != 1 }) {
            reset()
            return emptyList()
        }
        val previous = seen
        seen = candidates.associate { file ->
            val key = file.directory to file.name
            val old = previous[key]
            key to if (old != null && old.file == file && elapsedMs >= old.sinceMs) old
                else Seen(file, elapsedMs)
        }
        val newest = candidates.maxWithOrNull(compareBy<CoreFileObservation> { it.modifiedSeconds }
            .thenBy { it.changedSeconds }.thenBy { it.directory }.thenBy { it.name })
        val keep = newest?.takeIf { availableBytes >= ConsoleStorageMonitor.LOW_BYTES && it.bytes <= MAX_RETAINED_BYTES }
        return candidates.filter { file ->
            val observation = seen.getValue(file.directory to file.name)
            val latest = maxOf(file.modifiedSeconds, file.changedSeconds)
            file != keep && latest <= nowSeconds && nowSeconds - latest >= MIN_AGE_SECONDS &&
                elapsedMs - observation.sinceMs >= STABLE_MS
        }.sortedWith(compareBy<CoreFileObservation> { it.modifiedSeconds }.thenBy { it.directory }.thenBy { it.name })
    }

    companion object {
        const val MIN_AGE_SECONDS = 30L * 60
        const val STABLE_MS = 60_000L
        const val MAX_RETAINED_BYTES = 128L * 1024 * 1024
        private val directoryPattern = Regex("crashlog[0-9]{1,10}")
        private val filePattern = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,199}\\.core")

        fun validDirectory(name: String): Boolean = directoryPattern.matches(name)
        fun validPath(directory: String, name: String): Boolean =
            validDirectory(directory) && filePattern.matches(name)
    }
}

internal data class CoreRetentionSweepResult(val removed: Int, val failed: Boolean)

internal object CoreRetentionSweep {
    fun remove(
        candidates: List<CoreFileObservation>,
        running: () -> Boolean,
        inspect: (CoreFileObservation) -> CoreFileObservation?,
        unlink: (CoreFileObservation) -> Unit,
    ): CoreRetentionSweepResult {
        var removed = 0
        for (candidate in candidates) {
            if (!running()) break
            if (!CoreRetentionPolicy.validPath(candidate.directory, candidate.name)) continue
            try {
                if (inspect(candidate) != candidate) continue
                if (!running()) break
                unlink(candidate)
                removed++
            } catch (_: Exception) {
                return CoreRetentionSweepResult(removed, true)
            }
        }
        return CoreRetentionSweepResult(removed, false)
    }
}
