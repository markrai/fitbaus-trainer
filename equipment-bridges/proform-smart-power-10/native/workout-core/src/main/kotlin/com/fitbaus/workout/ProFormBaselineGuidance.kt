// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

public data class GuidanceHrSample(public val elapsedSeconds: Double, public val bpm: Double)
public data class GuidanceHrMedian(public val median: Double, public val sampleCount: Int, public val spanSeconds: Double)

public object GuidanceHrQuality {
    public fun qualifiedMedian(samples: List<GuidanceHrSample>): GuidanceHrMedian? {
        val byElapsed = mutableMapOf<Double, Double>()
        for (sample in samples) {
            if (!sample.bpm.isFinite() || sample.bpm <= 0 || !sample.elapsedSeconds.isFinite()) continue
            byElapsed[if (sample.elapsedSeconds == 0.0) 0.0 else sample.elapsedSeconds] = sample.bpm
        }
        if (byElapsed.size < 5) return null
        val times = byElapsed.keys.sorted()
        val span = times.last() - times.first()
        if (span < 4.0) return null
        val values = byElapsed.values.sorted()
        val mid = values.size / 2
        val median = if (values.size % 2 == 0) (values[mid - 1] + values[mid]) / 2.0 else values[mid]
        return GuidanceHrMedian(median, values.size, span)
    }
}

public enum class GuidanceAction { SET, HOLD, INCREASE, DECREASE }

public data class GuidanceClassification(
    public val assessment: String,
    public val decision: GuidanceAction,
    public val constraint: String,
    public val reason: String,
    public val before: Int,
    public val after: Int,
)

public data class GuidanceEvaluation(
    public val deferred: Boolean,
    public val median: GuidanceHrMedian? = null,
    public val classification: GuidanceClassification? = null,
)

public data class CompletedShortGuidanceWork(
    public val phaseId: String,
    public val durationSeconds: Int,
    public val resistance: Int,
    public val min: Int?,
    public val max: Int?,
    public val recentHeartRates: List<GuidanceHrSample>,
) {
    init {
        require(phaseId.isNotBlank() && durationSeconds in 1..75 && resistance in 1..15)
        validateTarget(min, max)
    }
}

private fun validateTarget(min: Int?, max: Int?) {
    require(min == null || min in 0..250)
    require(max == null || max in 0..250)
    require(min == null || max == null || min <= max)
}

public data class BaselineGuidanceInput(
    public val phaseId: String,
    public val kind: NativePhaseKind,
    public val elapsedSeconds: Int,
    public val durationSeconds: Int,
    public val intent: String?,
    public val targetMin: Int?,
    public val targetMax: Int?,
    public val recentHeartRates: List<GuidanceHrSample>,
    public val completedShortWork: CompletedShortGuidanceWork? = null,
    public val initialWorkResistance: Int? = null,
) {
    init {
        require(phaseId.isNotBlank() && elapsedSeconds >= 0 && durationSeconds in 1..86_400)
        validateTarget(targetMin, targetMax)
        require(initialWorkResistance == null || (kind == NativePhaseKind.WORK && durationSeconds >= 180 && initialWorkResistance in 1..9))
    }
}

public data class BaselineGuidanceState(
    public val phaseId: String? = null,
    public val phaseKind: NativePhaseKind? = null,
    public val currentResistance: Int? = null,
    public val currentCadenceRpm: Int? = null,
    public val nextWorkResistance: Int? = null,
    public val shortEvaluated: Boolean = false,
    public val mediumEvaluated: Boolean = false,
    public val lastEvaluationSeconds: Int? = null,
    public val evaluationCooldownSeconds: Int? = null,
    public val lastAdjustment: GuidanceAction? = null,
) {
    init {
        require(currentResistance == null || currentResistance in 1..15)
        require(nextWorkResistance == null || nextWorkResistance in 1..15)
    }
}

public data class BaselineGuidanceResult(
    public val resistance: Int,
    public val cadenceRpm: Int,
    public val estimatedWatts: Int?,
    public val action: GuidanceAction,
    public val reason: String,
    public val state: BaselineGuidanceState,
    public val initialEvaluationWaitSeconds: Int? = null,
    public val evaluation: GuidanceEvaluation? = null,
    public val priorEvaluation: GuidanceEvaluation? = null,
)

public object ProFormBaselineGuidance {
    public const val PROFILE_VERSION: Int = 1
    public const val MIN_RESISTANCE: Int = 1
    public const val MAX_RESISTANCE: Int = 15
    private val wattsAt70 = intArrayOf(66, 69, 70, 78, 82, 86, 97, 108, 114, 123, 134, 147, 156, 180, 201)

    public fun estimatedWatts(resistance: Int): Int? = wattsAt70.getOrNull(resistance - 1)

    public fun classify(median: Double, min: Int, max: Int, resistance: Int): GuidanceClassification {
        require(median.isFinite() && median > 0 && resistance in MIN_RESISTANCE..MAX_RESISTANCE)
        validateTarget(min, max)
        if (median >= max + 3) {
            val after = (resistance - 1).coerceAtLeast(MIN_RESISTANCE)
            val blocked = after == resistance
            return GuidanceClassification("high", if (blocked) GuidanceAction.HOLD else GuidanceAction.DECREASE,
                if (blocked) "r1_floor" else "none",
                if (blocked) "lower_resistance_bound" else "above_target", resistance, after)
        }
        val deficit = if (resistance >= 13) 5 else 3
        if (median <= min - deficit && resistance < MAX_RESISTANCE) {
            return GuidanceClassification("low", GuidanceAction.INCREASE, "none", "below_target", resistance, resistance + 1)
        }
        if (median <= min - 3 && resistance >= MAX_RESISTANCE) {
            return GuidanceClassification("low", GuidanceAction.HOLD, "r15_cap", "upper_resistance_bound", resistance, resistance)
        }
        if (median <= min - 3 && resistance >= 13) {
            return GuidanceClassification("low", GuidanceAction.HOLD, "r13_plus_deficit_guard", "increase_guarded", resistance, resistance)
        }
        return GuidanceClassification("target", GuidanceAction.HOLD, "target_hold", "within_target_policy", resistance, resistance)
    }

    private fun evaluate(samples: List<GuidanceHrSample>, min: Int?, max: Int?, resistance: Int): GuidanceEvaluation {
        val median = GuidanceHrQuality.qualifiedMedian(samples)
        if (median == null || min == null || max == null) return GuidanceEvaluation(true)
        return GuidanceEvaluation(false, median, classify(median.median, min, max, resistance))
    }

    private fun action(previous: Int?, next: Int, changed: Boolean): GuidanceAction = when {
        changed || previous == null -> GuidanceAction.SET
        next > previous -> GuidanceAction.INCREASE
        next < previous -> GuidanceAction.DECREASE
        else -> GuidanceAction.HOLD
    }

    private fun result(resistance: Int, cadence: Int, action: GuidanceAction, reason: String,
        state: BaselineGuidanceState, wait: Int? = null, evaluation: GuidanceEvaluation? = null,
        prior: GuidanceEvaluation? = null): BaselineGuidanceResult =
        BaselineGuidanceResult(resistance, cadence, if (cadence == 70) estimatedWatts(resistance) else null,
            action, reason, state.copy(currentResistance = resistance, currentCadenceRpm = cadence), wait, evaluation, prior)

    private fun rounded(bpm: Double): Long = kotlin.math.floor(bpm + 0.5).toLong()

    public fun recommend(input: BaselineGuidanceInput, state: BaselineGuidanceState): BaselineGuidanceResult {
        var previous = state
        var prior: GuidanceEvaluation? = null
        val completed = input.completedShortWork
        if (completed != null && !state.shortEvaluated) {
            val evaluation = evaluate(completed.recentHeartRates, completed.min, completed.max, completed.resistance)
            prior = evaluation.takeUnless { it.deferred }
            previous = state.copy(shortEvaluated = true, nextWorkResistance = evaluation.classification?.after ?: completed.resistance)
        }
        val changed = previous.phaseId != input.phaseId
        val phaseState = if (changed) previous.copy(phaseId = input.phaseId, phaseKind = input.kind,
            shortEvaluated = false, mediumEvaluated = false, lastEvaluationSeconds = null,
            evaluationCooldownSeconds = null, lastAdjustment = null) else previous
        val elapsed = input.elapsedSeconds
        val duration = input.durationSeconds
        if (input.kind == NativePhaseKind.WARMUP) {
            val fraction = (elapsed.toDouble() / duration).coerceIn(0.0, 1.0)
            val (resistance, cadence, reason) = when {
                fraction < 1.0 / 3.0 -> Triple(3, 60, "Progressive warm-up, first third")
                fraction < 2.0 / 3.0 -> Triple(5, 65, "Progressive warm-up, middle third")
                else -> Triple(6, 70, "Progressive warm-up, final third")
            }
            return result(resistance, cadence, action(phaseState.currentResistance, resistance, changed), reason, phaseState, prior = prior)
        }
        if (input.kind == NativePhaseKind.RECOVERY || input.kind == NativePhaseKind.COOLDOWN) {
            var resistance = if (changed) 2 else phaseState.currentResistance ?: 2
            val cooldown = input.kind == NativePhaseKind.COOLDOWN
            var reason = if (cooldown) "Conservative cooldown" else "Easy recovery"
            val median = if (!cooldown && elapsed >= 30) GuidanceHrQuality.qualifiedMedian(input.recentHeartRates)?.median else null
            val max = input.targetMax
            if (median != null && max != null && median >= max + 3 && resistance > MIN_RESISTANCE) {
                resistance -= 1
                reason = "Recovery heart rate remains high at ${rounded(median)} bpm"
            }
            return result(resistance, 63, action(phaseState.currentResistance, resistance, changed), reason, phaseState, prior = prior)
        }
        val fallback = input.initialWorkResistance ?: if (duration <= 75) 11 else if (duration <= 150) 10 else 8
        var resistance = if (changed) phaseState.nextWorkResistance ?: fallback
            else phaseState.currentResistance ?: phaseState.nextWorkResistance ?: fallback
        var direction = action(phaseState.currentResistance, resistance, changed)
        var next = phaseState.copy(currentResistance = resistance, currentCadenceRpm = 70,
            nextWorkResistance = if (duration <= 75 && phaseState.shortEvaluated) phaseState.nextWorkResistance ?: resistance else resistance)
        val wait = when {
            duration <= 75 -> (duration - 1).coerceAtLeast(0)
            duration <= 150 -> 60
            input.intent == "vo2_priority" && duration <= 240 -> 60
            else -> 90
        }
        var evaluation: GuidanceEvaluation? = null
        val reason: String
        if (duration <= 75) {
            reason = if (!next.shortEvaluated && elapsed >= wait) {
                val evaluated = evaluate(input.recentHeartRates, input.targetMin, input.targetMax, resistance)
                evaluation = evaluated
                val adapted = evaluated.classification?.after
                if (adapted == null) "Short interval resistance is held for the full repetition"
                else {
                    next = next.copy(shortEvaluated = true, nextWorkResistance = adapted)
                    when {
                        adapted > resistance -> "Hold this repetition; increase the next repetition after the final heart-rate response"
                        adapted < resistance -> "Hold this repetition; reduce the next repetition after the final heart-rate response"
                        else -> "Hold this repetition; final heart-rate response supports the current resistance"
                    }
                }
            } else "Short interval resistance is held for the full repetition"
        } else if (duration <= 150) {
            val waiting = "Waiting 60 seconds for heart-rate response"
            reason = if (!next.mediumEvaluated && elapsed >= wait) {
                val evaluated = evaluate(input.recentHeartRates, input.targetMin, input.targetMax, resistance)
                evaluation = evaluated
                val adapted = evaluated.classification?.after
                if (adapted == null) waiting
                else {
                    direction = action(resistance, adapted, false)
                    resistance = adapted
                    next = next.copy(mediumEvaluated = true, nextWorkResistance = resistance)
                    if (direction == GuidanceAction.HOLD) "Heart-rate response supports the current resistance"
                    else "Adjusted after ${rounded(requireNotNull(evaluated.median).median)} bpm rolling heart rate"
                }
            } else if (next.mediumEvaluated) "Medium interval adjustment limit reached" else waiting
        } else {
            val last = next.lastEvaluationSeconds
            val cooldown = next.evaluationCooldownSeconds ?: 60
            val initialReason = if (wait < 90) "Waiting for your observed heart-rate response"
                else "Waiting 90 seconds for heart-rate stabilization"
            val cooldownReason = "Holding during the 60-second adjustment cooldown"
            reason = if (elapsed >= wait && (last == null || elapsed - last >= cooldown)) {
                val evaluated = evaluate(input.recentHeartRates, input.targetMin, input.targetMax, resistance)
                evaluation = evaluated
                val adapted = evaluated.classification?.after
                if (adapted == null) {
                    if (last == null) initialReason else cooldownReason
                } else {
                    direction = action(resistance, adapted, false)
                    resistance = adapted
                    next = next.copy(nextWorkResistance = resistance, lastEvaluationSeconds = elapsed,
                        evaluationCooldownSeconds = 60,
                        lastAdjustment = if (direction == GuidanceAction.HOLD) next.lastAdjustment else direction)
                    if (direction == GuidanceAction.HOLD) "Rolling heart rate is within the target range"
                    else "Adjusted after ${rounded(requireNotNull(evaluated.median).median)} bpm rolling heart rate"
                }
            } else if (elapsed < wait) initialReason else cooldownReason
        }
        return result(resistance, 70, direction, reason, next, if (changed) wait else null, evaluation, prior)
    }
}
