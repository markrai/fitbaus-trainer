// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

public enum class ManualHoldStatus { OFF, WAITING, LEARNING, HOLDING, SUSPENDED }
public enum class ManualHoldTrigger { LATCH, ZERO_RESTORE }

public data class ManualHoldDecision(
    public val generation: Long,
    public val sessionId: String,
    public val level: Int,
    public val trigger: ManualHoldTrigger,
)

public data class ManualHoldView(
    public val status: ManualHoldStatus,
    public val target: Int?,
    public val candidate: Int?,
    public val reason: String?,
) {
    public val armed: Boolean get() = status == ManualHoldStatus.WAITING ||
        status == ManualHoldStatus.LEARNING || status == ManualHoldStatus.HOLDING
}

public class ManualResistanceHold {
    private var generation = 0L
    private var owner: String? = null
    private var status = ManualHoldStatus.OFF
    private var reason: String? = null
    private var target: Int? = null
    private var baseline: Int? = null
    private var candidate: Int? = null
    private var candidateSince = 0L
    private var candidatePolls = 0
    private var zeros = 0
    private var corrections = 0
    private var lastPoll: Long? = null
    private var lastResistancePoll: Long? = null
    private var lastWrite: Long? = null
    private var awaitingSince: Long? = null
    private var pending: ManualHoldDecision? = null

    @Synchronized
    public fun view(): ManualHoldView = ManualHoldView(status, target, candidate, reason)

    @Synchronized
    public fun arm(sessionId: String) {
        require(sessionId.isNotBlank())
        reset(ManualHoldStatus.WAITING, "Waiting for fresh bike readings and pedaling")
        owner = sessionId
    }

    @Synchronized
    public fun release() {
        reset(ManualHoldStatus.OFF, null)
    }

    @Synchronized
    public fun suspend(reason: String) {
        if (owner != null) reset(ManualHoldStatus.SUSPENDED, reason)
    }

    private fun reset(next: ManualHoldStatus, why: String?) {
        generation += 1
        owner = null
        status = next
        reason = why
        target = null
        baseline = null
        candidate = null
        candidateSince = 0
        candidatePolls = 0
        zeros = 0
        corrections = 0
        lastPoll = null
        lastResistancePoll = null
        lastWrite = null
        awaitingSince = null
        pending = null
    }

    @Synchronized
    public fun authorized(decision: ManualHoldDecision): Boolean =
        owner == decision.sessionId && generation == decision.generation && pending == decision

    private fun issue(id: String, level: Int, trigger: ManualHoldTrigger, now: Long): ManualHoldDecision {
        val decision = ManualHoldDecision(generation, id, level, trigger)
        pending = decision
        lastWrite = now
        if (trigger == ManualHoldTrigger.ZERO_RESTORE) corrections += 1
        return decision
    }

    @Synchronized
    public fun complete(decision: ManualHoldDecision, accepted: Boolean, nowMs: Long) {
        if (!authorized(decision)) return
        pending = null
        if (!accepted) {
            suspend("Write not confirmed; re-arm manually")
            return
        }
        target = decision.level
        baseline = decision.level
        candidate = null
        candidatePolls = 0
        zeros = 0
        awaitingSince = nowMs
        reason = null
        status = ManualHoldStatus.LEARNING
    }

    @Synchronized
    public fun observe(sessionId: String, ready: Boolean, rpm: Int?, resistancePolled: Boolean,
        observed: Int?, nowMs: Long): ManualHoldDecision? {
        if (owner == null) return null
        if (owner != sessionId || nowMs < 0) {
            suspend("Workout changed; re-arm manually")
            return null
        }
        if (status == ManualHoldStatus.WAITING) {
            reason = when {
                !ready -> "Waiting for bike control and fresh telemetry"
                rpm == null || rpm !in 5..250 -> "Waiting for pedaling (5 RPM or more)"
                !resistancePolled || observed == null -> "Waiting for a fresh resistance reading"
                observed !in 0..15 -> {
                    suspend("Resistance outside hold range (0–15)")
                    return null
                }
                else -> {
                    baseline = observed
                    lastPoll = nowMs
                    lastResistancePoll = nowMs
                    status = ManualHoldStatus.LEARNING
                    if (observed != 0) {
                        candidate = observed
                        candidateSince = nowMs
                        candidatePolls = 1
                    }
                    null
                }
            }
            return null
        }
        val interruption = when {
            !ready -> "Bike control or telemetry unavailable"
            rpm == null -> "Cadence unavailable"
            rpm !in 5..250 -> "Bike reported cadence outside 5–250 RPM ($rpm)"
            lastPoll?.let { nowMs < it || nowMs - it > 2500L } == true -> "Bike polling gap exceeded 2.5 seconds"
            lastResistancePoll?.let { nowMs < it || nowMs - it > 2500L } == true -> "Resistance polling gap exceeded 2.5 seconds"
            else -> null
        }
        if (interruption != null) {
            suspend("$interruption; re-arm manually")
            return null
        }
        lastPoll = nowMs
        if (pending != null || !resistancePolled) return null
        if (lastResistancePoll == nowMs) return null
        lastResistancePoll = nowMs
        if (observed == null || observed !in 0..15) {
            suspend("Resistance unavailable or outside hold range")
            return null
        }
        val awaiting = awaitingSince
        if (awaiting != null) {
            if (observed == target) {
                awaitingSince = null
                status = ManualHoldStatus.HOLDING
                zeros = 0
                return null
            }
            if (nowMs - awaiting >= 3000L || observed != 0) {
                suspend("Observed load did not confirm write")
            }
            return null
        }
        if (baseline == null) {
            baseline = observed
            return null
        }
        if (observed == 0) {
            baseline = 0
            if (candidate != null) {
                candidate = null
                candidatePolls = 0
                target = null
                zeros = 0
                status = ManualHoldStatus.LEARNING
                reason = "Resistance returned to zero before latch; select a level again"
                return null
            }
            val retained = target ?: return null
            zeros += 1
            if (zeros < 2) return null
            val last = lastWrite ?: return null
            if (nowMs - last < 5000L) return null
            if (corrections >= 3) {
                suspend("Reset recovery limit reached")
                return null
            }
            zeros = 0
            return issue(sessionId, retained, ManualHoldTrigger.ZERO_RESTORE, nowMs)
        }
        zeros = 0
        if (observed == target) {
            candidate = null
            candidatePolls = 0
            baseline = observed
            status = ManualHoldStatus.HOLDING
            return null
        }
        if (candidate == null && observed == baseline) return null
        if (candidate != observed) {
            target = null
            status = ManualHoldStatus.LEARNING
            candidate = observed
            candidateSince = nowMs
            candidatePolls = 1
            reason = null
            baseline = observed
            return null
        }
        candidatePolls += 1
        if (candidatePolls < 2 || nowMs - candidateSince < 2000L ||
            lastWrite?.let { nowMs - it < 3000L } == true) return null
        return issue(sessionId, observed, ManualHoldTrigger.LATCH, nowMs)
    }
}
