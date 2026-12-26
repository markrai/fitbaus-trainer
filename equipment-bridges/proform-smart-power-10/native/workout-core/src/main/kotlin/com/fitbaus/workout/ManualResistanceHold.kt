// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

public enum class ManualHoldStatus { OFF, WAITING, LEARNING, HOLDING, SUSPENDED }
public enum class ManualHoldTrigger { LATCH }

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
    private var candidate: Int? = null
    private var candidateSince = 0L
    private var candidatePolls = 0
    private var lastPoll: Long? = null
    private var lastResistancePoll: Long? = null
    private var lastWrite: Long? = null
    private var awaitingSince: Long? = null
    private var cadenceGapSince: Long? = null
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

    private fun clearCandidate() {
        candidate = null
        candidateSince = 0
        candidatePolls = 0
    }

    private fun reset(next: ManualHoldStatus, why: String?) {
        generation += 1
        owner = null
        status = next
        reason = why
        target = null
        clearCandidate()
        lastPoll = null
        lastResistancePoll = null
        lastWrite = null
        awaitingSince = null
        cadenceGapSince = null
        pending = null
    }

    @Synchronized
    public fun authorized(decision: ManualHoldDecision): Boolean =
        owner == decision.sessionId && generation == decision.generation && pending == decision

    private fun issue(id: String, level: Int, now: Long): ManualHoldDecision {
        generation += 1
        val decision = ManualHoldDecision(generation, id, level, ManualHoldTrigger.LATCH)
        pending = decision
        lastWrite = now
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
        clearCandidate()
        awaitingSince = nowMs
        reason = null
        status = ManualHoldStatus.LEARNING
    }

    @Synchronized
    public fun observe(sessionId: String, ready: Boolean, rpm: Int?, resistancePolled: Boolean,
        observed: Int?, nowMs: Long): ManualHoldDecision? {
        if (owner == null) return null
        if (owner != sessionId || nowMs < 0 || lastPoll?.let { nowMs < it } == true) {
            suspend("Workout or clock changed; re-arm manually")
            return null
        }
        val gap = cadenceGapSince
        if (gap != null) {
            if (!ready || rpm == null || rpm !in 0..250 || nowMs - gap >= 1000L ||
                lastPoll?.let { nowMs - it > 2500L } == true) {
                suspend("Cadence did not recover within one second; re-arm manually")
                return null
            }
            lastPoll = nowMs
            if (rpm < 5 || !resistancePolled) return null
            if (observed == null || observed !in 0..15) {
                suspend("Resistance unavailable after cadence interruption")
                return null
            }
            cadenceGapSince = null
            lastResistancePoll = null
            status = ManualHoldStatus.WAITING
            reason = null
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
            rpm !in 0..250 -> "Bike reported invalid cadence ($rpm)"
            lastPoll?.let { nowMs - it > 2500L } == true -> "Bike polling gap exceeded 2.5 seconds"
            lastResistancePoll?.let { nowMs < it || nowMs - it > 2500L } == true -> "Resistance polling gap exceeded 2.5 seconds"
            else -> null
        }
        if (interruption != null) {
            suspend("$interruption; re-arm manually")
            return null
        }
        if (requireNotNull(rpm) < 5) {
            if (lastWrite != null || pending != null || target != null) {
                suspend("Bike reported cadence outside 5–250 RPM ($rpm); re-arm manually")
                return null
            }
            clearCandidate()
            cadenceGapSince = nowMs
            lastPoll = nowMs
            status = ManualHoldStatus.WAITING
            reason = "Cadence interrupted; waiting for fresh pedaling and resistance"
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
            if (nowMs - awaiting >= 3000L) {
                suspend("Observed load did not confirm write within three seconds")
                return null
            }
            if (observed == target) {
                awaitingSince = null
                status = ManualHoldStatus.HOLDING
                return null
            }
            if (observed != 0) suspend("Observed load did not confirm write")
            return null
        }
        if (observed == 0) {
            if (target != null || lastWrite != null) {
                suspend("Resistance reset after latch; select and re-enable hold")
                return null
            }
            if (candidate != null) {
                clearCandidate()
                reason = "Resistance returned to zero before latch; select a level again"
            }
            return null
        }
        if (observed == target) {
            clearCandidate()
            status = ManualHoldStatus.HOLDING
            reason = null
            return null
        }
        if (candidate != observed) {
            target = null
            status = ManualHoldStatus.LEARNING
            candidate = observed
            candidateSince = nowMs
            candidatePolls = 1
            reason = null
            return null
        }
        candidatePolls += 1
        if (candidatePolls < 2 || nowMs - candidateSince < 500L ||
            lastWrite?.let { nowMs - it < 3000L } == true) return null
        return issue(sessionId, observed, nowMs)
    }
}
