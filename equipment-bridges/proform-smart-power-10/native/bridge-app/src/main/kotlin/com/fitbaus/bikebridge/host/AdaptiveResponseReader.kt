// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.database.sqlite.SQLiteDatabase
import com.fitbaus.workout.AdaptiveEvidenceOrigin
import com.fitbaus.workout.AdaptiveResponseEvidence
import com.fitbaus.workout.AdaptiveResponseKind
import com.fitbaus.workout.NativePhaseResponse
import com.fitbaus.workout.AdaptiveTrainingAttempt
import com.fitbaus.workout.NativePhaseKind
import com.fitbaus.workout.ResponseScalar
import com.fitbaus.workout.WorkoutEvidenceSource
import com.fitbaus.workout.WorkoutMetric
import kotlin.math.abs

internal object AdaptiveResponsePolicy {
    const val MAX_PAUSE_MS = 5000L

    fun timingRejection(start: Long, end: Long, active: Long, paused: Long, unknownGap: Boolean,
        completed: Long): String? = when {
        unknownGap -> "Recording has an unknown gap"
        paused !in 0L..MAX_PAUSE_MS -> "Ride includes more than 5 sec of recorded pauses"
        completed < 180 || active < 180000 -> "Less than 3 min of sustained work"
        start < 0 || end <= start || active > 10800000L ||
            abs(end - start - active - paused) > 5000 -> "Active and wall-clock timing not reconciled"
        else -> null
    }

    fun observation(session: String, ended: Long, intensity: String, origin: AdaptiveEvidenceOrigin,
        duration: Long, hr: ResponseScalar?, rpm: ResponseScalar?, watts: ResponseScalar?,
        resistance: ResponseScalar?): AdaptiveResponseEvidence? {
        if (duration < 180 || intensity !in setOf("aerobic_base", "threshold") ||
            hr == null || rpm == null || watts == null || resistance == null) return null
        if (hr.coverageRatio < 0.6 || rpm.coverageRatio < 0.6 || watts.coverageRatio < 0.6 ||
            resistance.coverageRatio < 0.1 || resistance.sampleCount < 12) return null
        if (hr.median !in 80.0..200.0 || hr.max - hr.min > 30 ||
            abs(hr.end - hr.median) > 15 || rpm.median !in 68.0..72.0 || rpm.max - rpm.min > 8 ||
            watts.median !in 30.0..600.0 || watts.max - watts.min > watts.median * 0.25 ||
            resistance.min != resistance.max || resistance.median !in 1.0..15.0 ||
            resistance.median % 1.0 != 0.0) return null
        return runCatching { AdaptiveResponseEvidence(session, ended, intensity, origin, hr.median,
            resistance.median.toInt(), watts.median) }.getOrNull()
    }
    fun steadyNative(session: String, ended: Long, phase: NativePhaseResponse): AdaptiveResponseEvidence? {
        val sources = phase.sources
        val metrics = phase.metrics
        val actual = metrics[WorkoutMetric.ACTUAL_RESISTANCE] ?: return null
        val requested = metrics[WorkoutMetric.RESISTANCE] ?: return null
        if (sources[WorkoutMetric.HR] != setOf(WorkoutEvidenceSource.DIRECT_HR) ||
            sources[WorkoutMetric.RPM] != setOf(WorkoutEvidenceSource.CONTROLLER_CADENCE) ||
            sources[WorkoutMetric.WATTS] != setOf(WorkoutEvidenceSource.CONTROLLER_REPORTED_WATTS) ||
            sources[WorkoutMetric.ACTUAL_RESISTANCE] != setOf(WorkoutEvidenceSource.CONTROLLER_ACTUAL_LEVEL_READBACK) ||
            sources[WorkoutMetric.RESISTANCE] != setOf(WorkoutEvidenceSource.CONTROLLER_REQUESTED_LEVEL_READBACK) ||
            actual.coverageRatio < 0.1 || actual.sampleCount < 12 ||
            actual.min != actual.max || actual.median != actual.min ||
            actual.median !in 1.0..15.0 || actual.median % 1.0 != 0.0) return null
        return observation(session, ended, phase.phase.intensityId, AdaptiveEvidenceOrigin.NATIVE,
            phase.completedDurationSec, metrics[WorkoutMetric.HR], metrics[WorkoutMetric.RPM],
            metrics[WorkoutMetric.WATTS], requested)
    }

    data class ToleranceResult(val evidence: AdaptiveResponseEvidence?, val reason: String)

    fun tolerance(session: String, ended: Long, phase: NativePhaseResponse, targetMax: Int): ToleranceResult {
        fun reject(reason: String) = ToleranceResult(null, reason)
        if (phase.completedDurationSec < 180) return reject("Less than 3 min of sustained work")
        if (phase.phase.kind != NativePhaseKind.WORK || phase.phase.phaseId != "sustain" ||
            phase.phase.intensityId !in setOf("aerobic_base", "threshold")) return reject("Unsupported work phase")
        val sources = phase.sources
        val metrics = phase.metrics
        fun scalar(metric: WorkoutMetric, source: WorkoutEvidenceSource, minimum: Double): ResponseScalar? =
            metrics[metric]?.takeIf {
                sources[metric] == setOf(source) && it.coverageRatio >= minimum &&
                    it.sampleCount >= phase.completedDurationSec * minimum &&
                    it.mean.isFinite() && it.min.isFinite() && it.max.isFinite() && it.mean in it.min..it.max
            }
        val hr = scalar(WorkoutMetric.HR, WorkoutEvidenceSource.DIRECT_HR, 0.8)
            ?: return reject("Insufficient direct HR coverage (80% required)")
        val rpm = scalar(WorkoutMetric.RPM, WorkoutEvidenceSource.CONTROLLER_CADENCE, 0.8)
            ?: return reject("Insufficient cadence coverage (80% required)")
        val watts = scalar(WorkoutMetric.WATTS, WorkoutEvidenceSource.CONTROLLER_REPORTED_WATTS, 0.8)
            ?: return reject("Insufficient reported power coverage (80% required)")
        if (hr.mean !in 80.0..200.0 || rpm.mean !in 45.0..100.0 || watts.mean !in 30.0..600.0)
            return reject("Work-phase averages outside supported ranges")
        if (hr.mean < targetMax + 3) return reject("No settled window and no elevated average HR supporting a reduction")
        val requested = scalar(WorkoutMetric.RESISTANCE, WorkoutEvidenceSource.CONTROLLER_REQUESTED_LEVEL_READBACK, 0.5)
            ?: return reject("Insufficient requested-level readback (50% required)")
        if (requested.min < 1 || requested.max > 15 || requested.mean !in 1.0..15.0)
            return reject("Requested level outside supported R1–R15 range")
        val observation = runCatching { AdaptiveResponseEvidence(session, ended, phase.phase.intensityId,
            AdaptiveEvidenceOrigin.NATIVE, hr.mean, requested.mean.toInt(), watts.mean,
            AdaptiveResponseKind.REQUESTED_LEVEL_PHASE) }.getOrNull()
        return ToleranceResult(observation, if (observation != null) "Elevated HR in recorded work phase" else "Invalid response identity")
    }
}

internal data class AdaptiveResponseSet(
    val responses: List<AdaptiveResponseEvidence>,
    val attempts: List<AdaptiveTrainingAttempt>,
    val rejectionByPlan: Map<String, String> = emptyMap(),
)

internal class AdaptiveResponseReader(private val database: NativeWorkoutDatabase, private val db: SQLiteDatabase) {
    fun read(owner: String, now: Long): AdaptiveResponseSet {
        val since = maxOf(0L, now - 90L * WorkoutRecommendationPolicy.DAY_MS)
        val args = arrayOf(owner, since.toString(), now.toString())
        val evidence = mutableListOf<AdaptiveResponseEvidence>()
        val attempts = mutableListOf<AdaptiveTrainingAttempt>()
        val rejectionByPlan = linkedMapOf<String, String>()
        val nativeKeys = db.rawQuery("SELECT s.session_id FROM workout_summary s JOIN workout_session w ON w.id=s.session_id " +
            "WHERE s.athlete_id=? AND s.ended_ms>=? AND s.ended_ms<=? AND w.status='COMPLETED' " +
            "AND w.frozen_plan IS NOT NULL AND w.same_bike_epoch=(SELECT epoch_id FROM same_bike_epoch WHERE slot=1) " +
            "ORDER BY s.ended_ms DESC,s.session_id", args).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
        for (key in nativeKeys) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val summary = database.nativeWorkout(HistoryKey(HistoryOrigin.NATIVE, key))?.summary ?: continue
            val frozen = summary.frozenPlan ?: continue
            val plan = frozen.plan
            val target = com.fitbaus.workout.AdaptiveWorkoutPrescription.phase(plan) ?: continue
            val completed = (minOf(summary.activeMs, summary.earlyCooldownMs ?: summary.activeMs) / 1000 -
                plan.warmSec).coerceIn(0L, plan.sustainSec.toLong())
            val timingRejection = AdaptiveResponsePolicy.timingRejection(summary.startedWallMs, summary.endedWallMs,
                summary.activeMs, summary.pausedMs, summary.unknownGap, completed)
            val timingValid = timingRejection == null
            var observed: AdaptiveResponseEvidence? = null
            var reason = timingRejection ?: "No usable sustained-phase response"
            val response = if (timingValid) database.nativeWorkoutResponse(summary) else null
            for (phase in response?.phases.orEmpty()) {
                if (phase.phase.kind != NativePhaseKind.WORK || phase.phase.phaseId != "sustain") continue
                if (phase.phase.intensityId !in setOf("aerobic_base", "threshold") || phase.completedDurationSec < 180) continue
                val phaseObservation = AdaptiveResponsePolicy.steadyNative(key, summary.endedWallMs, phase)
                val tolerance = AdaptiveResponsePolicy.tolerance(key, summary.endedWallMs, phase, target.heartRate.max)
                reason = tolerance.reason
                val lowerLoad = tolerance.evidence?.takeIf { it.resistance < 7 }
                val observation = lowerLoad ?: phaseObservation ?: SameBikeReader(db).windows(key, summary.activeMs)
                    .lastOrNull { it.startSecond >= phase.activeStartSec + 10 &&
                        it.startSecond + 120 <= phase.activeStartSec + phase.completedDurationSec &&
                        it.reportedWatts in 30..600 }?.let {
                        AdaptiveResponseEvidence(key, summary.endedWallMs, phase.phase.intensityId,
                            AdaptiveEvidenceOrigin.NATIVE, it.steadyHr, it.resistance, it.reportedWatts.toDouble())
                    } ?: tolerance.evidence
                observed = observation
                observation?.let(evidence::add)
            }
            if (attempts.none { it.planId == plan.id }) {
                rejectionByPlan[plan.id] = if (observed != null) "Latest response admitted; no applicable adjustment" else reason
            }
            attempts.add(AdaptiveTrainingAttempt(plan.id, key, summary.endedWallMs, plan.sustainSec, completed,
                target.heartRate.min, target.heartRate.max, frozen.adaptiveReceipt?.initialResistance ?: 8, observed))
        }
        val disallowed = HistoryQuality.INVALID_TIMING or HistoryQuality.LONG_SESSION or HistoryQuality.OVERLAPPING_SESSION or
            HistoryQuality.INCOMPLETE_EVIDENCE or HistoryQuality.ATHLETE_MISMATCH
        db.rawQuery("SELECT w.session_id,w.source_athlete_id,w.ended_ms,w.active_ms,w.original_row_json " +
            "FROM imported_workout w JOIN imported_workout_ownership o ON o.session_id=w.session_id " +
            "WHERE o.native_athlete_id=? AND w.ended_ms>=? AND w.ended_ms<=? AND w.activity='bike' " +
            "AND w.intent IN ('aerobic_base','aerobic_volume','threshold') AND w.source_athlete_id IS NOT NULL AND w.active_ms BETWEEN 180000 AND 10800000 " +
            "AND w.started_ms>=0 AND w.ended_ms>w.started_ms " +
            "AND ABS(w.ended_ms-w.started_ms-w.active_ms-COALESCE(w.paused_ms,0))<=5000 " +
            "AND COALESCE(w.paused_ms,0) BETWEEN 0 AND ${AdaptiveResponsePolicy.MAX_PAUSE_MS} AND (w.quality_flags & $disallowed)=0 " +
            "ORDER BY w.ended_ms DESC,w.session_id LIMIT 16", args).use { cursor ->
            while (cursor.moveToNext()) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val id = cursor.getString(0)
                val originalOwner = cursor.getString(1)
                val ended = cursor.getLong(2)
                try {
                    val summary = HistoryJson.parse(cursor.getBlob(4)).historyObject()["summary"].historyObject()
                    if (summary["athlete_id"] != originalOwner || summary["external_session_id"] != id ||
                        HistoryQuality.instant(summary["endedAt"]) != ended ||
                        HistoricalProgressionPolicy.machine(summary, id) == null) continue
                    val response = summary["workout_response"]
                    if (!HistoricalResponseReader.valid(response, originalOwner, id)) continue
                    val row = response.historyObject()
                    val completion = row["completion"].historyObject()
                    if (HistoricalPassiveEvidence.responseSecond(completion["completedActiveSec"]) != cursor.getLong(3) / 1000) continue
                    for (item in row["phases"].historyArray()) {
                        val phase = item.historyObject()
                        if (phase["kind"] != "work" || phase["phaseId"] != "sustain" ||
                            (phase["watts"] as? Map<*, *>)?.get("provenance") != "measured_watts") continue
                        val intensity = phase["intensityId"] as? String ?: continue
                        AdaptiveResponsePolicy.observation(id, ended, intensity, AdaptiveEvidenceOrigin.HISTORICAL_REPORTED,
                            HistoricalPassiveEvidence.responseSecond(phase["completedDurationSec"]),
                            HistoricalPassiveEvidence.scalar(phase["hr"]), HistoricalPassiveEvidence.scalar(phase["cadenceRpm"]),
                            HistoricalPassiveEvidence.scalar(phase["watts"]), HistoricalPassiveEvidence.scalar(phase["observedResistance"]))
                            ?.let(evidence::add)
                    }
                } catch (_: HistoryFormatException) {
                    continue
                }
            }
        }
        return AdaptiveResponseSet(evidence, attempts, rejectionByPlan)
    }
}
