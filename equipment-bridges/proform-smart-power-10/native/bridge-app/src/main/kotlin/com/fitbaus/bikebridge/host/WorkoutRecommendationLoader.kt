// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.content.Context
import android.os.SystemClock
import com.fitbaus.workout.NativeWorkoutCatalog
import com.fitbaus.workout.FrozenWorkoutPlan
import com.fitbaus.workout.AdaptiveWorkoutPrescription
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

internal data class AdaptiveEvidencePublication(
    val scope: AthleteScope,
    val revision: Long,
    val computedElapsedMs: Long,
    val plans: Map<String, FrozenWorkoutPlan>,
    val failed: Boolean,
    val reasons: Map<String, String> = emptyMap(),
)

internal class WorkoutRecommendationLoader(context: Context) {
    private val app = context.applicationContext
    private val worker = Executors.newSingleThreadExecutor()
    private val revision = AtomicLong()
    private val inFlight = AtomicBoolean()
    @Volatile private var publication: RecommendationPublication? = null
    @Volatile private var adaptivePublication: AdaptiveEvidencePublication? = null
    @Volatile private var closed = false

    fun invalidate() {
        revision.incrementAndGet()
        publication = null
        adaptivePublication = null
    }

    fun current(scope: AthleteScope): RecommendationPublication? = publication?.takeIf {
        it.scope == scope && it.revision == revision.get() &&
            SystemClock.elapsedRealtime() - it.computedElapsedMs in 0L..300_000L
    }

    fun adaptive(scope: AthleteScope): AdaptiveEvidencePublication? = adaptivePublication?.takeIf {
        it.scope == scope && it.revision == revision.get() &&
            SystemClock.elapsedRealtime() - it.computedElapsedMs in 0L..300_000L
    }

    fun request(scope: AthleteScope, catalog: NativeWorkoutCatalog, adaptiveEnabled: Boolean, eligible: () -> Boolean) {
        if (closed || (current(scope) != null && (!adaptiveEnabled || adaptive(scope) != null)) ||
            !inFlight.compareAndSet(false, true)) return
        val requestedRevision = revision.get()
        try {
            worker.execute {
                try {
                    if (!eligible() || closed || revision.get() != requestedRevision) return@execute
                    val result = runCatching {
                        val now = System.currentTimeMillis()
                        val db = NativeWorkoutDatabase(app)
                        try {
                            WorkoutRecommendationPolicy.recommend(now, db.recommendationHistory(scope.athleteId, now), catalog.plans)
                        } finally { db.close() }
                    }
                    if (eligible() && !closed && revision.get() == requestedRevision) {
                        publication = RecommendationPublication(scope, requestedRevision, SystemClock.elapsedRealtime(),
                            result.getOrNull(), result.isFailure)
                    }
                    if (adaptiveEnabled && eligible() && !closed && revision.get() == requestedRevision) {
                        val adaptiveResult = runCatching {
                            val db = NativeWorkoutDatabase(app)
                            try {
                                val evidence = db.adaptiveResponses(scope.athleteId, System.currentTimeMillis())
                                catalog.plans.mapNotNull { plan ->
                                    val frozen = AdaptiveWorkoutPrescription.freeze(catalog.freeze(plan.id), evidence.responses, evidence.attempts)
                                    if (frozen.adaptiveReceipt == null) null else plan.id to frozen
                                }.toMap() to evidence.rejectionByPlan
                            } finally { db.close() }
                        }
                        if (eligible() && !closed && revision.get() == requestedRevision) {
                            adaptivePublication = AdaptiveEvidencePublication(scope, requestedRevision,
                                SystemClock.elapsedRealtime(), adaptiveResult.getOrNull()?.first.orEmpty(), adaptiveResult.isFailure,
                                adaptiveResult.getOrNull()?.second.orEmpty())
                        }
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
