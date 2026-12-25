// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

internal enum class ConsoleStorageLevel { Unknown, Normal, Low, Critical }

internal data class ConsoleStorageReading(
    val level: ConsoleStorageLevel,
    val availableMiB: Long?,
    val changed: Boolean,
) {
    val warning: String get() = when (level) {
        ConsoleStorageLevel.Unknown -> "Internal storage status unavailable"
        ConsoleStorageLevel.Normal -> ""
        ConsoleStorageLevel.Low -> "Low internal storage: $availableMiB MiB free. Check crash logs."
        ConsoleStorageLevel.Critical -> "Critical internal storage: $availableMiB MiB free. Check crash logs now."
    }
}

internal class ConsoleStorageMonitor {
    private var lastSampleMs: Long? = null
    private var level = ConsoleStorageLevel.Unknown

    fun sample(nowMs: Long, force: Boolean = false, readAvailableBytes: () -> Long): ConsoleStorageReading? {
        val previous = lastSampleMs
        if (!force && previous != null && nowMs >= previous && nowMs - previous < INTERVAL_MS) return null
        lastSampleMs = nowMs
        val bytes = try { readAvailableBytes().takeIf { it >= 0 } } catch (_: RuntimeException) { null }
        val next = classify(bytes, level)
        return ConsoleStorageReading(next, bytes?.div(MIB), next != level).also { level = next }
    }

    companion object {
        const val MIB = 1024L * 1024L
        const val INTERVAL_MS = 60_000L
        const val LOW_BYTES = 512L * MIB
        const val CRITICAL_BYTES = 256L * MIB
        const val HYSTERESIS_BYTES = 64L * MIB

        fun classify(bytes: Long?, previous: ConsoleStorageLevel): ConsoleStorageLevel {
            if (bytes == null || bytes < 0) return ConsoleStorageLevel.Unknown
            if (bytes < CRITICAL_BYTES ||
                previous == ConsoleStorageLevel.Critical && bytes < CRITICAL_BYTES + HYSTERESIS_BYTES
            ) return ConsoleStorageLevel.Critical
            if (bytes < LOW_BYTES ||
                previous in setOf(ConsoleStorageLevel.Low, ConsoleStorageLevel.Critical) &&
                bytes < LOW_BYTES + HYSTERESIS_BYTES
            ) return ConsoleStorageLevel.Low
            return ConsoleStorageLevel.Normal
        }
    }
}
