// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

public enum class NativeHrvState {
    DISCONNECTED, COLLECTING, LIVE, STABLE, NOISY, UNAVAILABLE, STALE,
}

public data class NativeHrvSnapshot(
    public val state: NativeHrvState,
    public val rmssdMs: Double?,
    public val physiologicalDurationMs: Double,
    public val acceptedIntervals: Int,
    public val successivePairs: Int,
    public val rejectedIntervals: Int,
    public val suspectIntervals: Int,
    public val retransmittedIntervals: Int,
    public val continuityBreaks: Int,
    public val rrAdvertised: Boolean,
    public val meanHrBpm: Double? = null,
    public val lastAcceptedElapsedMs: Long? = null,
    public val generation: Long? = null,
) {
    public val displayValue: Int? get() =
        rmssdMs?.takeIf { state == NativeHrvState.LIVE || state == NativeHrvState.STABLE }?.roundToInt()
}

public class NativeHrvSession {
    private data class Beat(val rr: Double, val end: Double, val paired: Boolean, val suspect: Boolean)
    private enum class EventKind { REJECT, RETRANSMIT, BREAK }
    private data class Event(val at: Long, val kind: EventKind, val count: Int = 1)

    private val beats = ArrayList<Beat>()
    private val events = ArrayList<Event>()
    private var token: Long? = null
    private var connectedAt = 0L
    private var lastPacket: Long? = null
    private var lastAcceptedReceipt: Long? = null
    private var lastBeat: Beat? = null
    private var neighbor: Beat? = null
    private var previousBatch: List<Double>? = null
    private var previousBatchReceipt = 0L
    private var cleanBpmOnly = 0
    private var advertised = false
    private var signalIssue = false

    @Synchronized
    public fun connect(generation: Long, elapsedMs: Long) {
        reset()
        if (generation > 0 && elapsedMs >= 0) {
            token = generation
            connectedAt = elapsedMs
        }
    }

    @Synchronized
    public fun disconnect() {
        reset()
    }

    @Synchronized
    public fun receive(generation: Long, measurement: HeartRateMeasurement?, elapsedMs: Long) {
        if (generation != token || elapsedMs < connectedAt ||
            lastPacket?.let { elapsedMs < it } == true) return
        lastPacket = elapsedMs
        prune(elapsedMs)
        if (measurement == null || measurement.bpm !in 30..250) {
            signalIssue = true
            breakContinuity(elapsedMs)
            return
        }
        val hasRr = measurement.flags and 16 != 0 || measurement.rrIntervalsMs.isNotEmpty()
        advertised = advertised || hasRr
        val noContact = measurement.flags and 4 != 0 && measurement.flags and 2 == 0
        if (noContact || measurement.optionalFieldError != null) {
            signalIssue = true
            breakContinuity(elapsedMs)
            return
        }
        val intervals = measurement.rrIntervalsMs
        if (intervals.isEmpty()) {
            if (hasRr) {
                signalIssue = true
                breakContinuity(elapsedMs)
            } else {
                signalIssue = false
                if (cleanBpmOnly < 15) cleanBpmOnly++
                if (advertised) breakContinuity(elapsedMs)
            }
            return
        }
        if (intervals.size > 512 || intervals.any { !it.isFinite() || it < 0 || it > 64_000 }) {
            event(elapsedMs, EventKind.REJECT)
            signalIssue = true
            breakContinuity(elapsedMs)
            return
        }
        val duration = intervals.sum()
        if (previousBatch == intervals && elapsedMs - previousBatchReceipt >= 0 &&
            elapsedMs - previousBatchReceipt < duration * 0.75) {
            event(elapsedMs, EventKind.RETRANSMIT, intervals.size)
            return
        }
        val ends = DoubleArray(intervals.size)
        var end = elapsedMs.toDouble()
        for (i in intervals.indices.reversed()) {
            ends[i] = end
            end -= intervals[i]
        }
        var accepted = false
        signalIssue = false
        for (i in intervals.indices) {
            val rr = intervals[i]
            val at = ends[i]
            if (rr !in 272.0..2000.0 || at < connectedAt.toDouble()) {
                event(elapsedMs, EventKind.REJECT)
                breakContinuity(elapsedMs)
                signalIssue = true
                continue
            }
            val previous = lastBeat
            val delta = previous?.let { at - it.end }
            if (previous != null && delta != null) {
                if (abs(rr - previous.rr) < 0.5 && delta >= 0 && delta < previous.rr * 0.75) {
                    event(elapsedMs, EventKind.RETRANSMIT)
                    continue
                }
                if (delta <= 0) {
                    event(elapsedMs, EventKind.REJECT)
                    breakContinuity(elapsedMs)
                    signalIssue = true
                    continue
                }
            }
            val prior = neighbor
            if (prior != null) {
                val spacing = at - prior.end
                if (spacing > 3000 || abs(spacing - rr) > maxOf(250.0, rr * 0.5)) {
                    breakContinuity(elapsedMs)
                }
            }
            val adjacent = neighbor
            val suspect = adjacent != null && abs(rr - adjacent.rr) / adjacent.rr > 0.3
            val beat = Beat(rr, at, adjacent != null, suspect)
            beats.add(beat)
            lastBeat = beat
            neighbor = beat
            lastAcceptedReceipt = elapsedMs
            accepted = true
            if (beats.size > 512) beats.removeAt(0)
        }
        if (accepted) {
            previousBatch = intervals.toList()
            previousBatchReceipt = elapsedMs
        }
        prune(elapsedMs)
    }

    @Synchronized
    public fun snapshot(elapsedMs: Long): NativeHrvSnapshot {
        prune(elapsedMs)
        val duration = beats.sumOf { it.rr }
        var sumSquares = 0.0
        var pairs = 0
        for (i in 1 until beats.size) {
            if (!beats[i].paired) continue
            val difference = beats[i].rr - beats[i - 1].rr
            sumSquares += difference * difference
            pairs++
        }
        val rejected = events.filter { it.kind == EventKind.REJECT }.sumOf { it.count }
        val retransmitted = events.filter { it.kind == EventKind.RETRANSMIT }.sumOf { it.count }
        val breaks = events.count { it.kind == EventKind.BREAK }
        val suspects = beats.count { it.suspect }
        val ready = duration >= 15_000 && pairs >= 8
        val noisy = signalIssue || rejected > (beats.size + rejected) * 0.25 || suspects > beats.size * 0.5
        val state = when {
            token == null -> NativeHrvState.DISCONNECTED
            elapsedMs < connectedAt || lastPacket?.let { elapsedMs < it || elapsedMs - it > 3000 } == true ->
                NativeHrvState.STALE
            !advertised && elapsedMs - connectedAt >= 20_000 && cleanBpmOnly >= 15 -> NativeHrvState.UNAVAILABLE
            noisy -> NativeHrvState.NOISY
            lastAcceptedReceipt?.let { elapsedMs - it > 3000 } == true -> NativeHrvState.STALE
            ready && duration >= 59_000 && pairs >= 15 -> NativeHrvState.STABLE
            ready -> NativeHrvState.LIVE
            else -> NativeHrvState.COLLECTING
        }
        val rmssd = if (ready && pairs > 0) sqrt(sumSquares / pairs) else null
        return NativeHrvSnapshot(state, rmssd, duration, beats.size, pairs, rejected, suspects,
            retransmitted, breaks, advertised,
            if (duration > 0) 60_000.0 * beats.size / duration else null,
            lastAcceptedReceipt, token)
    }

    private fun breakContinuity(at: Long) {
        neighbor = null
        event(at, EventKind.BREAK)
    }

    private fun event(at: Long, kind: EventKind, count: Int = 1) {
        events.add(Event(at, kind, count))
        if (events.size > 512) events.removeAt(0)
    }

    private fun prune(now: Long) {
        val cutoff = now - 60_000
        while (beats.isNotEmpty() && beats[0].end < cutoff) beats.removeAt(0)
        while (events.isNotEmpty() && events[0].at < cutoff) events.removeAt(0)
        if (neighbor?.end?.let { it < cutoff } == true) neighbor = null
    }

    private fun reset() {
        token = null
        connectedAt = 0
        lastPacket = null
        lastAcceptedReceipt = null
        lastBeat = null
        neighbor = null
        previousBatch = null
        previousBatchReceipt = 0
        cleanBpmOnly = 0
        advertised = false
        signalIssue = false
        beats.clear()
        events.clear()
    }
}
