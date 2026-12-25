// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

public data class HeartRateMeasurement(
    public val bpm: Int,
    public val flags: Int,
    public val rrIntervalsMs: List<Double>,
    public val energyExpendedKj: Int? = null,
    public val optionalFieldError: String? = null,
)

public object HeartRateMeasurementParser {
    public fun parse(bytes: ByteArray): HeartRateMeasurement {
        require(bytes.size >= 2) { "Invalid Heart Rate Measurement value" }
        fun unsigned(index: Int): Int = bytes[index].toInt() and 255
        fun u16(index: Int): Int = unsigned(index) or (unsigned(index + 1) shl 8)
        val flags = unsigned(0)
        var offset = 1
        val bpm = if (flags and 1 != 0) {
            require(bytes.size >= 3) { "Invalid 16-bit Heart Rate Measurement value" }
            u16(offset).also { offset += 2 }
        } else unsigned(offset++)
        var energy: Int? = null
        if (flags and 8 != 0) {
            if (bytes.size - offset < 2) return HeartRateMeasurement(bpm, flags, emptyList(),
                optionalFieldError = "Truncated Heart Rate Measurement: Energy Expended missing")
            energy = u16(offset)
            offset += 2
        }
        if (flags and 16 == 0) return HeartRateMeasurement(bpm, flags, emptyList(), energy)
        val remaining = bytes.size - offset
        if (remaining <= 0 || remaining % 2 != 0) return HeartRateMeasurement(bpm, flags, emptyList(), energy,
            "Truncated Heart Rate Measurement: RR-Interval field incomplete")
        val rr = ArrayList<Double>(remaining / 2)
        while (offset + 1 < bytes.size) {
            rr.add(u16(offset) * 1000.0 / 1024.0)
            offset += 2
        }
        return HeartRateMeasurement(bpm, flags, rr, energy)
    }
}

public data class NativeHeartRateObservation(
    public val bpm: Int,
    public val sourceSampleId: String,
    public val receivedElapsedMs: Long,
)

public class NativeHeartRateEvidence(private val sourceId: () -> String) {
    private var current: NativeHeartRateObservation? = null
    private var generation: Long = 0
    private var sequence: Long = 0

    @Synchronized
    public fun begin(): Long {
        generation += 1
        current = null
        sequence = 0
        return generation
    }

    @Synchronized
    public fun accept(token: Long, bpm: Int, elapsedMs: Long): Boolean {
        if (token != generation || token <= 0 || bpm !in 30..250 || elapsedMs < 0) return false
        if (current?.receivedElapsedMs?.let { elapsedMs < it } == true) return false
        sequence += 1
        current = NativeHeartRateObservation(bpm, "${sourceId()}-$generation-$sequence", elapsedMs)
        return true
    }

    @Synchronized
    public fun fresh(elapsedMs: Long): NativeHeartRateObservation? {
        val reading = current ?: return null
        if (elapsedMs < reading.receivedElapsedMs || elapsedMs - reading.receivedElapsedMs > 3000L) return null
        return reading
    }
}

public class HeartRateReconnectBudget {
    private var attempts: Int = 0

    public fun nextDelayMs(): Long? {
        if (attempts >= DELAYS.size) return null
        return DELAYS[attempts++]
    }

    public fun reset() { attempts = 0 }

    private companion object {
        val DELAYS: LongArray = longArrayOf(2000, 5000, 10_000, 20_000, 30_000, 30_000)
    }
}
