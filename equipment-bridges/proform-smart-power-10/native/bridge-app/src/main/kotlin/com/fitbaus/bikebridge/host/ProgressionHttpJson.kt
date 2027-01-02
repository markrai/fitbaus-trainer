// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import org.json.JSONArray
import org.json.JSONObject

internal object ProgressionHttpJson {
    private fun points(values: List<HistoricalPoint>) = JSONArray(values.map {
        JSONObject().put("date", it.date.toString()).put("value", it.value)
    })

    private fun series(value: HistoricalSeries?): Any = value?.let {
        JSONObject().put("context", it.context).put("points", points(it.points))
    } ?: JSONObject.NULL

    private fun observed(values: List<ObservedBandSeries>) = JSONArray(values.map { series ->
        JSONObject().put("context", series.context).put("band", series.band)
            .put("points", JSONArray(series.points.map {
                JSONObject().put("date", it.date.toString()).put("mean", it.mean).put("seconds", it.seconds)
            }))
    })

    private fun aerobic(pilot: AerobicPilot) = JSONObject()
        .put("algorithm", AerobicPerformance.algorithm)
        .put("referenceHr", AerobicPerformance.referenceHr)
        .put("lagSeconds", AerobicPerformance.lagSeconds)
        .put("startSecond", AerobicPerformance.startSecond)
        .put("endSecond", AerobicPerformance.endSecond)
        .put("maxPausedSeconds", ProgressionContinuity.MAX_PAUSED_MS / 1000)
        .put("resumeSettleSeconds", ProgressionContinuity.RESUME_SETTLE_SECONDS)
        .put("feasibilityRides", AerobicPerformance.feasibilityRides)
        .put("equipmentConfirmed", pilot.equipmentConfirmed)
        .put("status", "experimental")
        .put("rides", JSONArray(pilot.rides.map {
            JSONObject().put("date", it.date.toString()).put("freestyle", it.freestyle)
                .put("watts", it.watts).put("meanCadence", it.meanCadence).put("minutes", it.minutes)
                .put("pairedSeconds", it.pairedSeconds).put("hrMin", it.hrMin).put("hrMax", it.hrMax)
                .put("fitR2", it.fitR2).put("rmseWatts", it.rmseWatts)
        }))
        .put("reasons", JSONObject(pilot.rejected))

    private fun hrvObservation(row: StoredPreWorkoutHrv) = JSONObject()
        .put("endedMs", row.endedWallMs).put("date", HistoricalProgressionPolicy.date(row.endedWallMs).toString())
        .put("rmssdMs", row.rmssdMs).put("meanHrBpm", row.meanHrBpm)
        .put("durationMs", row.durationMs).put("intervals", row.intervals).put("pairs", row.pairs)
        .put("retransmits", row.retransmits).put("algorithm", row.algorithm)

    private fun hrv(value: HrvProgression) = JSONObject()
        .put("context", "Stationary pre-workout")
        .put("baselineDays", HrvProgression.baselineDays).put("minimumBaselineDays", HrvProgression.minimumBaselineDays)
        .put("trendDays", HrvProgression.trendDays).put("minimumTrendDays", HrvProgression.minimumTrendDays)
        .put("baselineMethod", "prior log RMSSD mean ± sample standard deviation")
        .put("baseline", JSONObject().put("days", value.baseline.days)
            .put("lowerMs", value.baseline.lowerMs ?: JSONObject.NULL)
            .put("upperMs", value.baseline.upperMs ?: JSONObject.NULL)
            .put("comparison", value.baseline.comparison))
        .put("daily", JSONArray(value.daily.map {
            hrvObservation(it.observation).put("rollingMs", it.rollingMs ?: JSONObject.NULL)
                .put("rollingDays", it.rollingDays)
        }))
        .put("observations", JSONArray(value.observations.map(::hrvObservation)))

    private fun vo2(value: Vo2Progression) = JSONObject()
        .put("manual", value.manual?.let {
            JSONObject().put("value", it.value).put("observedMs", it.observedMs)
                .put("source", "user_entered")
        } ?: JSONObject.NULL)
        .put("historical", JSONArray(value.historical.map {
            JSONObject().put("endedMs", it.endedMs)
                .put("date", HistoricalProgressionPolicy.date(it.endedMs).toString())
                .put("reportedEstimate", it.reportedEstimate ?: JSONObject.NULL)
                .put("estimatorVersion", it.estimatorVersion ?: JSONObject.NULL)
                .put("protocolVersion", it.protocolVersion ?: JSONObject.NULL)
                .put("fitQuality", it.fitQuality ?: JSONObject.NULL)
                .put("eligibleStages", it.eligibleStages ?: JSONObject.NULL)
                .put("replay", it.replay.name)
                .put("source", "historical_report")
        }))
        .put("absent", value.absent).put("rejected", value.rejected)

    fun snapshot(snapshot: AthleteProgressionSnapshot, athleteName: String, learning: JSONObject): String {
        val p = snapshot.progression
        return JSONObject().put("schemaVersion", snapshot.schemaVersion).put("algorithm", snapshot.algorithm)
            .put("revision", snapshot.revision).put("generatedWallMs", snapshot.generatedWallMs)
            .put("athleteName", athleteName).put("status", "ready")
            .put("rides", p.rides).put("nativeRides", p.nativeRides).put("importedRides", p.importedRides)
            .put("weeks", JSONArray(p.weeks.map {
                JSONObject().put("date", it.date.toString()).put("activeMinutes", it.active)
                    .put("reportedMinutes", it.reported).put("rides", it.rides).put("trainingDays", it.trainingDays)
                    .put("longestActiveMinutes", it.longestActive ?: JSONObject.NULL)
            }))
            .put("zoneMinutes", JSONArray(p.zoneMinutes)).put("zoneRides", p.zoneRides)
            .put("hrAtLoad", series(p.hrAtLoad)).put("loadAtHr", series(p.loadAtHr)).put("drift", series(p.drift))
            .put("recovery", JSONObject().apply { p.recovery.forEach { (key, value) -> put(key, points(value)) } })
            .put("matchedWindows", p.matchedWindows).put("reasons", JSONObject(p.reasons))
            .put("detailed", p.detailed)
            .put("observed", JSONObject().put("heartRate", observed(p.observed.heartRate))
                .put("power", observed(p.observed.power)))
            .put("aerobicPerformance", aerobic(p.aerobic))
            .put("hrv", hrv(p.hrv))
            .put("vo2", vo2(p.vo2))
            .put("learning", learning).toString()
    }

    fun learning(runtime: NativeWorkoutRuntime, scope: AthleteScope): JSONObject {
        val publication = runtime.recommendation()?.takeIf { it.scope == scope }
        val recommendation = publication?.recommendation
        val plans = runtime.plans()
        val enabled = runtime.adaptiveEnabled()
        val state = when {
            publication == null -> "loading"
            publication.failed -> "failed"
            recommendation == null -> "empty"
            else -> "ready"
        }
        val result = JSONObject().put("recommendationStatus", state).put("adaptiveEnabled", enabled)
            .put("adaptiveStatus", when {
                !enabled -> "disabled"
                runtime.adaptiveEvidenceFailed() -> "failed"
                !runtime.adaptiveEvidenceReady() -> "loading"
                else -> "ready"
            })
        if (recommendation != null && state == "ready") result.put("recommendation", JSONObject()
            .put("planId", recommendation.planId)
            .put("name", plans.firstOrNull { it.id == recommendation.planId }?.name ?: JSONObject.NULL)
            .put("reason", recommendation.reason).put("algorithm", recommendation.algorithm)
            .put("recentRides", recommendation.recentRides).put("recentMinutes", recommendation.recentMinutes)
            .put("reportedMinutes", recommendation.reportedMinutes).put("recentDays", recommendation.recentDays))
        result.put("adjustments", JSONArray(if (!enabled) emptyList<JSONObject>() else plans.mapNotNull { plan ->
            val preview = runtime.adaptivePreview(plan.id) ?: return@mapNotNull null
            val receipt = preview.adaptiveReceipt ?: return@mapNotNull null
            JSONObject().put("planId", plan.id).put("name", plan.name)
                .put("catalogTotalSec", plan.totalSec).put("totalSec", preview.plan.totalSec)
                .put("catalogSustainSec", plan.sustainSec).put("sustainSec", preview.plan.sustainSec)
                .put("catalogInitialResistance", 8).put("initialResistance", receipt.initialResistance)
                .put("originalMin", receipt.originalMin).put("originalMax", receipt.originalMax)
                .put("min", receipt.min).put("max", receipt.max).put("algorithm", receipt.algorithm)
                .put("origin", receipt.evidence.origin.name).put("evidenceEndedMs", receipt.evidence.endedMs)
                .put("explanation", receipt.explanation)
        }))
        return result
    }
}
