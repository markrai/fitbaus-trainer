// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.NativeWorkoutCatalog
import com.fitbaus.workout.WorkoutClock
import com.fitbaus.workout.WorkoutTransitions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WorkoutTimelineTest {
    private val catalog = NativeWorkoutCatalog.loadBundled()

    @Test
    fun everyWorkoutCoversItsExactDurationWithCorrectPhaseTypes() {
        val expected = mapOf(
            "Monday" to Pair(37, 22),
            "Tuesday:bike-aerobic-base-v1" to Pair(73, 3),
            "Thursday" to Pair(35, 3),
            "Friday:A" to Pair(42, 9),
            "Friday:B" to Pair(39, 18),
            "Saturday:bike-aerobic-volume-v1" to Pair(105, 3),
            "Sunday" to Pair(36, 3),
        )
        assertEquals(expected.keys, catalog.plans.map { it.id }.toSet())
        for (plan in catalog.plans) {
            val (minutes, segments) = expected.getValue(plan.id)
            val timeline = WorkoutTimeline.project(plan, 0)
            assertEquals(minutes * 60_000L, timeline.totalMs)
            assertEquals(segments, timeline.segments.size)
            assertEquals(WorkoutTimelineKind.Warmup, timeline.segments.first().kind)
            assertEquals(WorkoutTimelineKind.Cooldown, timeline.segments.last().kind)
            var cursor = 0L
            for (segment in timeline.segments) {
                assertEquals(cursor, segment.startMs)
                assertTrue(segment.endMs > segment.startMs)
                assertEquals(0L, timeline.completedIn(segment))
                cursor = segment.endMs
            }
            assertEquals(timeline.totalMs, cursor)
            assertEquals(0L, timeline.completedMs)
            if (plan.id == "Sunday") assertEquals(WorkoutTimelineKind.Recovery, timeline.segments[1].kind)
            else if (plan.id in setOf("Monday", "Friday:A", "Friday:B")) {
                for ((index, segment) in timeline.segments.drop(1).dropLast(1).withIndex()) {
                    assertEquals(if (index % 2 == 0) WorkoutTimelineKind.Hard else WorkoutTimelineKind.Recovery, segment.kind)
                }
            } else assertEquals(WorkoutTimelineKind.Steady, timeline.segments[1].kind)
        }
    }

    @Test
    fun progressSplitsOnlyTheCurrentSegment() {
        val plan = catalog.freeze("Thursday").plan
        val timeline = WorkoutTimeline.project(plan, 724_000L)
        assertEquals(listOf(600_000L, 124_000L, 0L), timeline.segments.map(timeline::completedIn))
        assertEquals(listOf(WorkoutTimelineKind.Warmup, WorkoutTimelineKind.Steady, WorkoutTimelineKind.Cooldown), timeline.legend)
        val complete = WorkoutTimeline.project(plan, Long.MAX_VALUE)
        assertEquals(complete.totalMs, complete.segments.sumOf(complete::completedIn))
    }

    @Test
    fun earlyCooldownTruncatesUnperformedPhasesWithoutChangingElapsedProgress() {
        val timeline = WorkoutTimeline.project(catalog.freeze("Friday:A").plan, 925_000L, 900_000L)
        assertEquals(1_200_000L, timeline.totalMs)
        assertEquals(listOf(720_000L, 180_000L, 300_000L),
            timeline.segments.map { it.endMs - it.startMs })
        assertEquals(listOf(720_000L, 180_000L, 25_000L), timeline.segments.map(timeline::completedIn))
        assertEquals(listOf(WorkoutTimelineKind.Warmup, WorkoutTimelineKind.Hard, WorkoutTimelineKind.Cooldown), timeline.legend)
    }

    @Test
    fun pausedSessionUsesFrozenActiveTimeNotWallClock() {
        val frozen = catalog.freeze("Thursday")
        val start = WorkoutTransitions.start("ride", "athlete", WorkoutClock(0, 1_000), frozen)
        val paused = WorkoutTransitions.pause(start, WorkoutClock(240_000, 241_000))
        val before = WorkoutTimeline.project(frozen.plan, paused.activeAt(240_000))
        val after = WorkoutTimeline.project(frozen.plan, paused.activeAt(3_840_000))
        assertEquals(before, after)
    }
}
