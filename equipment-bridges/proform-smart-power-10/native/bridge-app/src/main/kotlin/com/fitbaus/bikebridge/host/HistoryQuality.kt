// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import java.time.Instant
import java.time.OffsetDateTime

internal object HistoryQuality {
    const val ORPHAN = 1L
    const val INVALID_HR = 2L
    const val OUTSIDE_DURATION = 4L
    const val INVALID_TIMING = 8L
    const val LONG_SESSION = 16L
    const val UNKNOWN_ATHLETE = 32L
    const val UNVERIFIED_ZONES = 64L
    const val NO_VALID_HR = 128L
    const val UNKNOWN_ACTIVE_TIME = 256L
    const val UNAVAILABLE_BIKE = 512L
    const val INCOMPLETE_EVIDENCE = 1024L
    const val ATHLETE_MISMATCH = 2048L
    const val OVERLAPPING_SESSION = 4096L

    fun instant(value: Any?): Long? {
        if (value !is String) return null
        return runCatching { Instant.parse(value).toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(value).toInstant().toEpochMilli() }.getOrNull()
    }

    fun validHr(value: Any?): Boolean = value is Number && value.toDouble() in 30.0..250.0

    fun secondsMs(value: Any?): Long? {
        val sec = (value as? Number)?.toDouble() ?: return null
        if (!sec.isFinite() || sec < 0 || sec > 9007199254740.0) return null
        val ms = sec * 1000
        if (ms % 1.0 != 0.0) return null
        return ms.toLong()
    }

    fun outside(second: Long, limitMs: Long?): Boolean =
        limitMs != null && second >= limitMs / 1000 + if (limitMs % 1000 == 0L) 0 else 1

    fun string(value: Any?): String? = (value as? String)?.takeIf { it.isNotBlank() }
    fun nonnegative(value: Any?): Double? = (value as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0 }
}

internal class HistoryWorkoutProjection(row: HistoryBundleRow) {
    val sessionId = row.key.sessionId
    val athlete: String?
    val started: Long?
    val ended: Long?
    val duration: Double?
    val active: Long?
    val paused: Long?
    val intent: String?
    val activity: String?
    val day: String?
    val cancelled: Boolean?
    private val wall: Long?
    private val bound: Long?
    private val zoneClaim: Boolean
    private var validHr: Boolean
    var flags: Long = 0
        private set

    init {
        val summary = row.value["summary"].historyObject()
        athlete = HistoryQuality.string(summary["athlete_id"])
        started = HistoryQuality.instant(summary["startedAt"])
        ended = HistoryQuality.instant(summary["endedAt"])
        duration = HistoryQuality.nonnegative(summary["duration_minutes"])
        val timing = summary["open_ended_timing"] as? Map<*, *>
        val vo2 = (summary["vo2_evidence"] as? Map<*, *>)?.takeIf {
            it["schema_version"] in setOf(1L, 2L)
        }
        val response = (summary["workout_response"] as? Map<*, *>)?.takeIf {
            it["schemaVersion"] == 1L && it["sessionId"] == sessionId &&
                athlete != null && it["athleteId"] == athlete
        }
        val completion = response?.get("completion") as? Map<*, *>
        val activeCandidates = listOfNotNull(
            HistoryQuality.secondsMs(timing?.get("active_sec")),
            HistoryQuality.secondsMs(vo2?.get("active_duration_sec")),
            HistoryQuality.secondsMs(completion?.get("completedActiveSec")),
        ).distinct()
        val pausedCandidates = listOfNotNull(
            HistoryQuality.secondsMs(timing?.get("paused_sec")),
            HistoryQuality.secondsMs(vo2?.get("paused_duration_sec")),
        ).distinct()
        active = activeCandidates.singleOrNull()
        paused = pausedCandidates.singleOrNull()
        intent = HistoryQuality.string(summary["intent"])
        activity = HistoryQuality.string(summary["activity"])
        day = HistoryQuality.string(summary["day"]) ?: HistoryQuality.string(row.value["day"])
        cancelled = summary["cancelled"] as? Boolean
        wall = if (started != null && ended != null && ended >= started &&
            started >= 0) ended - started else null
        bound = listOfNotNull(active, wall).minOrNull()
        zoneClaim = (summary["zone_minutes"] as? Map<*, *>)?.values?.any {
            (it as? Number)?.toDouble()?.let { number -> number > 0 } == true
        } == true || ((summary["primary_zone"] as? Number)?.toDouble() ?: 0.0) > 0
        if (athlete == null) add(HistoryQuality.UNKNOWN_ATHLETE)
        if (active == null) add(HistoryQuality.UNKNOWN_ACTIVE_TIME)
        if (wall == null || (active != null && active > wall) ||
            activeCandidates.size > 1 || pausedCandidates.size > 1) add(HistoryQuality.INVALID_TIMING)
        if ((duration ?: 0.0) >= 180 || (wall ?: 0L) >= 10_800_000) add(HistoryQuality.LONG_SESSION)
        if (summary["evidence_incomplete"] == true) add(HistoryQuality.INCOMPLETE_EVIDENCE)
        val samples = (summary["hr_trace"] as? Map<*, *>)?.get("samples") as? List<*>
        validHr = samples?.any {
            val sample = it as? Map<*, *>
            val sec = (sample?.get("t") as? Number)?.toDouble()
            HistoryQuality.validHr(sample?.get("hr")) && sec != null && sec >= 0 &&
                (bound == null || sec * 1000 < bound)
        } == true
    }

    fun add(flag: Long) { flags = flags or flag }

    fun sampleFlags(row: HistoryBundleRow): Long {
        val sec = requireNotNull(row.key.second)
        var result = if (HistoryQuality.outside(sec, bound)) HistoryQuality.OUTSIDE_DURATION else 0L
        if (row.store == HistoryStore.HR) {
            if (!HistoryQuality.validHr(row.value["hr"])) result = result or HistoryQuality.INVALID_HR
            if (result == 0L && wall != null) validHr = true
        } else {
            val sample = row.value["sample"].historyObject()
            val observed = HistoryQuality.instant(sample["observedAt"])
            if (observed == null || ended == null || started == null) result = result or HistoryQuality.INVALID_TIMING
            else if (observed >= ended || observed < started) result = result or HistoryQuality.OUTSIDE_DURATION
            if (sample["availability"] != "fresh") result = result or HistoryQuality.UNAVAILABLE_BIKE
            if (athlete != null && row.value["athlete_id"] != athlete) result = result or HistoryQuality.ATHLETE_MISMATCH
        }
        add(result)
        return result
    }

    fun finishFlags(): Long {
        if (!validHr) {
            add(HistoryQuality.NO_VALID_HR)
            if (zoneClaim) add(HistoryQuality.UNVERIFIED_ZONES)
        }
        return flags
    }

    companion object {
        fun flagOverlaps(workouts: Collection<HistoryWorkoutProjection>) {
            val sorted = workouts.filter { it.started != null && it.ended != null && it.ended > it.started }
                .sortedBy { it.started }
            var latest: HistoryWorkoutProjection? = null
            for (workout in sorted) {
                val prior = latest
                if (prior != null && requireNotNull(workout.started) < requireNotNull(prior.ended)) {
                    workout.add(HistoryQuality.OVERLAPPING_SESSION)
                    prior.add(HistoryQuality.OVERLAPPING_SESSION)
                }
                if (prior == null || requireNotNull(workout.ended) > requireNotNull(prior.ended)) latest = workout
            }
        }

        fun orphanFlags(row: HistoryBundleRow): Long =
            HistoryQuality.ORPHAN or if (row.store == HistoryStore.HR && !HistoryQuality.validHr(row.value["hr"]))
                HistoryQuality.INVALID_HR else 0L
    }
}
