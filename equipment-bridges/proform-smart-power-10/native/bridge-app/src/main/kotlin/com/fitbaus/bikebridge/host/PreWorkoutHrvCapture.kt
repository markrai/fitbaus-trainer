// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.NativeHrvSnapshot
import com.fitbaus.workout.NativeHrvState

internal data class PreWorkoutHrv(
    val scope: AthleteScope,
    val endedWallMs: Long,
    val endedElapsedMs: Long,
    val rmssdMs: Double,
    val meanHrBpm: Double,
    val durationMs: Double,
    val intervals: Int,
    val pairs: Int,
    val retransmits: Int,
)

internal class PreWorkoutHrvCapture {
    private var scope: AthleteScope? = null
    private var generation: String? = null
    private var stationarySince = 0L
    private var lastPoll: Long? = null
    private var candidate: PreWorkoutHrv? = null

    @Synchronized
    fun reset() {
        scope = null
        generation = null
        stationarySince = 0
        lastPoll = null
        candidate = null
    }

    @Synchronized
    fun observe(owner: AthleteScope?, strapGeneration: String?, stationary: Boolean,
        now: Long, wall: Long, reading: NativeHrvSnapshot?) {
        if (!stationary || owner == null || strapGeneration == null || reading == null ||
            reading.generation == null || !strapGeneration.endsWith("-" + reading.generation) ||
            reading.state in setOf(NativeHrvState.DISCONNECTED, NativeHrvState.UNAVAILABLE, NativeHrvState.STALE) ||
            now < 0 || wall <= 0) {
            reset()
            return
        }
        val previous = lastPoll
        if (scope != owner || generation != strapGeneration || previous == null ||
            now < previous || now - previous > 3000) {
            reset()
            scope = owner
            generation = strapGeneration
            stationarySince = now
        }
        lastPoll = now
        candidate = null
        val ended = reading.lastAcceptedElapsedMs ?: return
        val value = reading.rmssdMs ?: return
        val meanHr = reading.meanHrBpm ?: return
        if (now - stationarySince < 150_000 || ended !in stationarySince + 150_000..now ||
            now - ended > 3000 || reading.state != NativeHrvState.STABLE ||
            reading.physiologicalDurationMs !in 59_000.0..62_000.0 ||
            reading.rejectedIntervals != 0 || reading.suspectIntervals != 0 ||
            reading.continuityBreaks != 0 || reading.successivePairs != reading.acceptedIntervals - 1 ||
            reading.successivePairs < 15 || !value.isFinite() || value < 0 ||
            !meanHr.isFinite() || meanHr !in 30.0..250.0) return
        val endedWall = wall - (now - ended)
        if (endedWall <= 0) return
        candidate = PreWorkoutHrv(owner, endedWall, ended, value, meanHr,
            reading.physiologicalDurationMs, reading.acceptedIntervals,
            reading.successivePairs, reading.retransmittedIntervals)
    }

    @Synchronized
    fun take(owner: AthleteScope?, now: Long): PreWorkoutHrv? {
        val result = candidate?.takeIf {
            owner == it.scope && now >= it.endedElapsedMs && now - it.endedElapsedMs <= 3000 &&
                lastPoll?.let { poll -> now >= poll && now - poll <= 3000 } == true
        }
        reset()
        return result
    }

    companion object {
        const val POST_WORKOUT_QUIET_MS = 30 * 60 * 1000L
        const val ALGORITHM = "stationary-preworkout-rmssd-v1"
    }
}

internal data class StoredPreWorkoutHrv(
    val endedWallMs: Long,
    val rmssdMs: Double,
    val meanHrBpm: Double,
    val durationMs: Double,
    val intervals: Int,
    val pairs: Int,
    val retransmits: Int,
    val algorithm: String,
)
