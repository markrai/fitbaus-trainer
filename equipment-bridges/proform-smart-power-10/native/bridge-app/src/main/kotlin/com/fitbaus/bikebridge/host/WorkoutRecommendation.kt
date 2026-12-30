// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.NativeWorkoutPlan
import com.fitbaus.workout.FrozenWorkoutPlan
import com.fitbaus.workout.NativePhaseKind

internal data class RecommendationRide(
    val startedMs: Long,
    val endedMs: Long,
    val minutes: Double,
    val intent: String?,
    val reportedDuration: Boolean,
    val activity: String = "bike",
    val demandingMinutes: Double = 0.0,
)

internal data class WorkoutRecommendation(
    val planId: String,
    val reason: String,
    val recentRides: Int,
    val recentMinutes: Int,
    val reportedMinutes: Int,
    val recentDays: Int,
) {
    val algorithm: String get() = "training-balance-v2"
}

internal object WorkoutRecommendationPolicy {
    const val DAY_MS = 86_400_000L
    private val demandingIntensities = setOf("threshold", "vo2_short", "vo2_long")
    private val aerobic = setOf("aerobic_base", "aerobic_volume")

    fun completedDemandingMinutes(frozen: FrozenWorkoutPlan, activeMs: Long, earlyCooldownMs: Long?): Double {
        val workEnd = minOf(activeMs, earlyCooldownMs ?: frozen.scheduledCooldownMs, frozen.scheduledCooldownMs)
        val plan = frozen.plan
        return plan.phases.filter { it.kind == NativePhaseKind.WORK && it.intensityId in demandingIntensities }
            .sumOf { phase ->
                val start = (phase.activeStartSec ?: plan.warmSec) * 1000L
                val end = (phase.activeEndSec ?: (plan.warmSec + plan.sustainSec)) * 1000L
                (minOf(workEnd, end) - start).coerceAtLeast(0L)
            } / 60000.0
    }

    fun importedDemandingMinutes(summary: Map<*, *>, session: String, owner: String?, activeMs: Long?): Double {
        if (owner == null || activeMs == null || summary["external_session_id"] != session ||
            summary["athlete_id"] != owner) return 0.0
        val response = summary["workout_response"]
        if (!HistoricalResponseReader.valid(response, owner, session)) return 0.0
        val row = response.historyObject()
        if (HistoricalPassiveEvidence.responseSecond(row["completion"].historyObject()["completedActiveSec"]) != activeMs / 1000)
            return 0.0
        return row["phases"].historyArray().sumOf { item ->
            val phase = item.historyObject()
            if (phase["kind"] == "work" && phase["intensityId"] in demandingIntensities)
                HistoricalPassiveEvidence.responseSecond(phase["completedDurationSec"]).toDouble() else 0.0
        }.div(60.0)
    }

    private fun isDemanding(ride: RecommendationRide): Boolean =
        !ride.reportedDuration && ride.minutes >= 10 && ride.demandingMinutes >= 5

    fun recommend(now: Long, history: List<RecommendationRide>, plans: List<NativeWorkoutPlan>): WorkoutRecommendation? {
        val valid = history.filter {
            it.startedMs >= maxOf(0L, now - 28 * DAY_MS) && it.startedMs < it.endedMs && it.endedMs <= now &&
                it.activity in setOf("bike", "elliptical") &&
                it.minutes.isFinite() && it.minutes > 0 && it.minutes < 180 &&
                it.demandingMinutes.isFinite() && it.demandingMinutes in 0.0..it.minutes &&
                it.minutes <= (it.endedMs - it.startedMs) / 60000.0 + 0.05
        }.sortedBy { it.startedMs }
        val nonoverlapping = valid.filterIndexed { index, ride ->
            (index == 0 || valid.subList(0, index).none { it.endedMs > ride.startedMs }) &&
                (index == valid.lastIndex || valid[index + 1].startedMs >= ride.endedMs)
        }
        val recent = nonoverlapping.filter { it.endedMs >= now - 7 * DAY_MS }
        val meaningful = recent.filter { it.minutes >= 10 }
        val dates = meaningful.map { it.startedMs / DAY_MS }.distinct().size
        val minutes = recent.sumOf { it.minutes }
        val reported = recent.filter { it.reportedDuration }.sumOf { it.minutes }
        val hard = meaningful.filter(::isDemanding)
        val lastHard = nonoverlapping.lastOrNull(::isDemanding)
        val lastRide = nonoverlapping.lastOrNull()
        val recentAerobic = meaningful.filter { it.activity == "bike" && it.intent in aerobic }
        val bikeDates = meaningful.filter { it.activity == "bike" }.map { it.startedMs / DAY_MS }.distinct().size
        val priorHard = nonoverlapping.any { it.activity == "bike" && isDemanding(it) && it.minutes >= 20 }
        val priorVolume = nonoverlapping.any { it.activity == "bike" && it.intent == "aerobic_volume" && it.minutes >= 75 && !it.reportedDuration }
        val priorBase = nonoverlapping.any { it.intent in aerobic && it.minutes >= 45 }
        val recentLong = meaningful.any { it.minutes >= 75 && now - it.endedMs < DAY_MS }

        val (intent, reason) = when {
            lastHard != null && now - lastHard.endedMs < 2 * DAY_MS ->
                "recovery" to "A demanding workout was recorded within the last 48 hours. Favor an easier session."
            recentLong ->
                "recovery" to "A long session was recorded within the last 24 hours. Favor an easier session."
            hard.size >= 2 ->
                (if (priorBase) "aerobic_base" else "recovery") to
                    "At least two demanding sessions were recorded in the last seven days. Balance them with easier work."
            lastRide == null || now - lastRide.endedMs >= 7 * DAY_MS ->
                "recovery" to "No recent cardio evidence. Use an easy session to restart and collect fresh observations."
            bikeDates >= 3 && recentAerobic.size >= 2 && priorHard && hard.isEmpty() &&
                recentAerobic.count { !it.reportedDuration && it.minutes >= 30 } >= 2 ->
                "threshold" to "Recent recorded training includes several riding days and aerobic sessions, plus prior demanding-workout experience."
            bikeDates >= 3 && recentAerobic.size >= 2 && priorVolume && hard.isEmpty() ->
                "aerobic_volume" to "Recent training is consistent and your history includes sustained aerobic volume."
            priorBase ->
                "aerobic_base" to "Build on your previous sustained aerobic training with an aerobic bike session."
            else ->
                "recovery" to "Recent history does not yet establish sustained aerobic training. Start with an easier catalog session."
        }
        val chosen = plans.filter { it.intent == intent }.minWithOrNull(compareBy<NativeWorkoutPlan> { it.totalSec }.thenBy { it.id })
            ?: plans.filter { it.intent == "recovery" }.minWithOrNull(compareBy<NativeWorkoutPlan> { it.totalSec }.thenBy { it.id })
            ?: return null
        val explanation = if (chosen.intent == intent) reason else "The preferred workout type is unavailable. An easier catalog session is offered instead."
        return WorkoutRecommendation(chosen.id, explanation, recent.size, minutes.toInt(), reported.toInt(), dates)
    }
}
