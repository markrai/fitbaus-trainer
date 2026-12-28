// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import java.util.Locale

internal data class StoragePartition(val total: Long, val free: Long, val available: Long) {
    init {
        require(total > 0 && free in 0L..total && available in 0L..free)
    }

    val used: Long get() = total - free
}

internal data class PrivateStorageUsage(val data: Long, val cache: Long, val workouts: Long = 0L) {
    init {
        require(data >= 0 && cache >= 0 && workouts in 0L..data)
    }
}

internal data class StorageSegment(val label: String, val bytes: Long)

internal data class StorageBreakdown(val total: Long, val segments: List<StorageSegment>) {
    companion object {
        fun internal(partition: StoragePartition, privateUsage: PrivateStorageUsage?): StorageBreakdown {
            val used = partition.used
            val measured = privateUsage?.takeIf { it.data <= used && it.cache <= used - it.data }
            val data = measured?.data ?: 0L
            val cache = measured?.cache ?: 0L
            val segments = mutableListOf<StorageSegment>()
            if (measured != null) {
                segments.add(StorageSegment("FitBaus data", data - measured.workouts))
                segments.add(StorageSegment("Workouts", measured.workouts))
                segments.add(StorageSegment("FitBaus cache", cache))
            }
            segments.add(StorageSegment(if (measured == null) "Used space" else "Other used space", used - data - cache))
            val reserved = partition.free - partition.available
            if (reserved > 0) segments.add(StorageSegment("Reserved", reserved))
            segments.add(StorageSegment("Available", partition.available))
            return StorageBreakdown(partition.total, segments)
        }

        fun system(partition: StoragePartition): StorageBreakdown =
            StorageBreakdown(partition.total, listOf(
                StorageSegment("Used space", partition.used),
                StorageSegment("Unused", partition.free),
            ))

        fun formatBytes(bytes: Long): String {
            val mib = 1024.0 * 1024.0
            val gib = mib * 1024.0
            return if (bytes >= gib) String.format(Locale.US, "%.2f GiB", bytes / gib)
            else if (bytes >= mib) String.format(Locale.US, "%.1f MiB", bytes / mib)
            else if (bytes >= 1024) String.format(Locale.US, "%.1f KiB", bytes / 1024.0)
            else "$bytes B"
        }
    }
}
