// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.BaselineGuidanceInput
import com.fitbaus.workout.BaselineGuidanceState
import com.fitbaus.workout.ProFormBaselineGuidance
import com.fitbaus.workout.WorkoutStatus
import com.fitbaus.workout.WorkoutView

internal enum class MetricDirection { Up, Down, None }

internal data class DashboardWorkoutTargets(val rpm: Int, val hrMin: Int, val hrMax: Int) {
    fun rpmDirection(value: Int?): MetricDirection = direction(value, rpm, rpm)

    fun hrDirection(value: Int?): MetricDirection = direction(value?.takeIf { it in 30..250 }, hrMin, hrMax)

    companion object {
        fun project(view: WorkoutView?, nowMs: Long): DashboardWorkoutTargets? {
            if (view?.ready != true || view.storageError) return null
            val session = view.session ?: return null
            if (session.status != WorkoutStatus.RUNNING) return null
            if (NativeVo2Workout.isAssessment(session.frozenPlan)) return DashboardWorkoutTargets(70, 30, 250)
            val plan = session.frozenPlan?.plan ?: return null
            val active = session.activeAt(nowMs)
            val state = session.phaseAt(active) ?: return null
            val phase = state.phase
            val guidance = ProFormBaselineGuidance.recommend(
                BaselineGuidanceInput(phase.phaseId, phase.kind,
                    ((active - state.startMs) / 1000L).toInt(),
                    ((state.endMs - state.startMs) / 1000L).toInt(),
                    plan.intent, phase.heartRate.min, phase.heartRate.max, emptyList()),
                BaselineGuidanceState(),
            )
            return DashboardWorkoutTargets(guidance.cadenceRpm, phase.heartRate.min, phase.heartRate.max)
        }

        private fun direction(value: Int?, min: Int, max: Int): MetricDirection = when {
            value == null -> MetricDirection.None
            value < min -> MetricDirection.Up
            value > max -> MetricDirection.Down
            else -> MetricDirection.None
        }
    }
}
