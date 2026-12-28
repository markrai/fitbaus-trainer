// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.NativeWorkoutPlan

internal data class RecommendationRide(
    val startedMs: Long,
    val endedMs: Long,
    val minutes: Double,
    val intent: String?,
    val reportedDuration: Boolean,
)

internal data class WorkoutRecommendation(
    val planId: String,
    val reason: String,
    val recentRides: Int,
    val recentMinutes: Int,
    val reportedMinutes: Int,
    val recentDays: Int,
) {
    val algorithm: String get() = "training-balance-v1"
}

internal object WorkoutRecommendationPolicy {
    const val DAY_MS = 86_400_000L
    private val demanding = setOf("threshold", "vo2_primer", "vo2_priority", "vo2_estimation")
    private val aerobic = setOf("aerobic_base", "aerobic_volume")

    fun recommend(now: Long, history: List<RecommendationRide>, plans: List<NativeWorkoutPlan>): WorkoutRecommendation? {
        val valid = history.filter {
            it.startedMs >= maxOf(0L, now - 28 * DAY_MS) && it.startedMs < it.endedMs && it.endedMs <= now &&
                it.minutes.isFinite() && it.minutes > 0 && it.minutes < 180 &&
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
        val hard = meaningful.filter { it.intent in demanding }
        val lastHard = nonoverlapping.lastOrNull { it.intent in demanding && it.minutes >= 10 }
        val lastRide = nonoverlapping.lastOrNull()
        val recentAerobic = meaningful.filter { it.intent in aerobic }
        val priorHard = nonoverlapping.any { it.intent in demanding && it.minutes >= 20 && !it.reportedDuration }
        val priorVolume = nonoverlapping.any { it.intent == "aerobic_volume" && it.minutes >= 75 && !it.reportedDuration }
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
                "recovery" to "No recent riding evidence. Use an easy session to restart and collect fresh observations."
            dates >= 3 && recentAerobic.size >= 2 && priorHard && hard.isEmpty() &&
                recentAerobic.count { !it.reportedDuration && it.minutes >= 30 } >= 2 ->
                "threshold" to "Recent recorded training includes several riding days and aerobic sessions, plus prior demanding-workout experience."
            dates >= 3 && recentAerobic.size >= 2 && priorVolume && hard.isEmpty() ->
                "aerobic_volume" to "Recent training is consistent and your history includes sustained aerobic volume."
            priorBase ->
                "aerobic_base" to "Build on your previous sustained aerobic sessions with a familiar workload."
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
