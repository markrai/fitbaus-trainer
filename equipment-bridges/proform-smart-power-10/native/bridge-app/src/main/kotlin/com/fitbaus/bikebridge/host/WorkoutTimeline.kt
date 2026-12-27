// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.NativePhaseKind
import com.fitbaus.workout.NativeWorkoutPlan

internal enum class WorkoutTimelineKind(val caption: String, val color: Int) {
    Warmup("Warm-up", 0xffeab308.toInt()),
    Steady("Steady work", 0xff36a16b.toInt()),
    Hard("Hard interval", 0xffe87949.toInt()),
    Recovery("Recovery", 0xff60a5fa.toInt()),
    Cooldown("Cooldown", 0xff94a3b8.toInt()),
}

internal data class WorkoutTimelineSegment(
    val kind: WorkoutTimelineKind,
    val startMs: Long,
    val endMs: Long,
)

internal data class WorkoutTimeline(
    val segments: List<WorkoutTimelineSegment>,
    val totalMs: Long,
    val completedMs: Long,
) {
    fun completedIn(segment: WorkoutTimelineSegment): Long =
        completedMs.coerceIn(segment.startMs, segment.endMs) - segment.startMs

    val legend: List<WorkoutTimelineKind>
        get() = WorkoutTimelineKind.values().filter { kind -> segments.any { it.kind == kind } }

    companion object {
        fun project(plan: NativeWorkoutPlan, activeMs: Long, earlyCooldownMs: Long? = null): WorkoutTimeline {
            val scheduledCooldown = (plan.warmSec + plan.sustainSec) * 1000L
            val cooldownStart = earlyCooldownMs ?: scheduledCooldown
            require(cooldownStart in 0L..scheduledCooldown)
            val total = cooldownStart + plan.coolSec * 1000L
            val segments = mutableListOf<WorkoutTimelineSegment>()
            var cursor = 0L
            while (cursor < cooldownStart) {
                val state = requireNotNull(plan.phaseAt(cursor))
                val kind = when (state.phase.kind) {
                    NativePhaseKind.WARMUP -> WorkoutTimelineKind.Warmup
                    NativePhaseKind.WORK -> if (state.phase.intervalIndex != null)
                        WorkoutTimelineKind.Hard else WorkoutTimelineKind.Steady
                    NativePhaseKind.RECOVERY -> WorkoutTimelineKind.Recovery
                    NativePhaseKind.COOLDOWN -> WorkoutTimelineKind.Cooldown
                }
                val end = state.endMs.coerceAtMost(cooldownStart)
                segments.add(WorkoutTimelineSegment(kind, cursor, end))
                cursor = end
            }
            segments.add(WorkoutTimelineSegment(WorkoutTimelineKind.Cooldown, cooldownStart, total))
            return WorkoutTimeline(segments, total, activeMs.coerceIn(0L, total))
        }
    }
}
