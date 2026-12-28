// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.content.Context
import android.os.SystemClock
import com.fitbaus.workout.NativeWorkoutPlan
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal data class RecommendationPublication(
    val scope: AthleteScope,
    val revision: Long,
    val computedElapsedMs: Long,
    val recommendation: WorkoutRecommendation?,
    val failed: Boolean,
)

internal class WorkoutRecommendationLoader(context: Context) {
    private val app = context.applicationContext
    private val worker = Executors.newSingleThreadExecutor()
    private val revision = AtomicLong()
    private val inFlight = AtomicBoolean()
    @Volatile private var publication: RecommendationPublication? = null
    @Volatile private var closed = false

    fun invalidate() {
        revision.incrementAndGet()
        publication = null
    }

    fun current(scope: AthleteScope): RecommendationPublication? = publication?.takeIf {
        it.scope == scope && it.revision == revision.get() &&
            SystemClock.elapsedRealtime() - it.computedElapsedMs in 0L..300_000L
    }

    fun request(scope: AthleteScope, plans: List<NativeWorkoutPlan>, eligible: () -> Boolean) {
        if (closed || current(scope) != null || !inFlight.compareAndSet(false, true)) return
        val requestedRevision = revision.get()
        try {
            worker.execute {
                try {
                    if (!eligible() || closed || revision.get() != requestedRevision) return@execute
                    val result = runCatching {
                        val now = System.currentTimeMillis()
                        val db = NativeWorkoutDatabase(app)
                        try {
                            WorkoutRecommendationPolicy.recommend(now, db.recommendationHistory(scope.athleteId, now), plans)
                        } finally { db.close() }
                    }
                    if (eligible() && !closed && revision.get() == requestedRevision) {
                        publication = RecommendationPublication(scope, requestedRevision, SystemClock.elapsedRealtime(),
                            result.getOrNull(), result.isFailure)
                    }
                } finally { inFlight.set(false) }
            }
        } catch (_: RejectedExecutionException) {
            inFlight.set(false)
        }
    }

    fun close() {
        closed = true
        invalidate()
        worker.shutdownNow()
    }
}
