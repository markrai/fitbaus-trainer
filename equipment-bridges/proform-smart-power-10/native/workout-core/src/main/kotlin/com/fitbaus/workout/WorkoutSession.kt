// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

public enum class WorkoutStatus {
    RUNNING, PAUSED, INTERRUPTED, FINALIZING, SAVE_FAILED, COMPLETED, DISCARDED
}

public enum class FinishReason { USER_FINISHED, INTERRUPTED_FINISHED, PLAN_COMPLETED, EARLY_COOLDOWN_COMPLETED }

public data class WorkoutClock(public val elapsedMs: Long, public val wallMs: Long) {
    init { require(elapsedMs >= 0 && wallMs > 0) }
}

public data class WorkoutSession(
    public val id: String,
    public val athleteId: String,
    public val revision: Long,
    public val status: WorkoutStatus,
    public val startedWallMs: Long,
    public val checkpointWallMs: Long,
    public val activeMs: Long = 0,
    public val pausedMs: Long = 0,
    public val segmentElapsedMs: Long? = null,
    public val unknownGap: Boolean = false,
    public val endedWallMs: Long? = null,
    public val finishReason: FinishReason? = null,
    public val frozenPlan: FrozenWorkoutPlan? = null,
    public val earlyCooldownMs: Long? = null,
) {
    init {
        require(validId(id) && validId(athleteId))
        require(revision >= 0 && startedWallMs > 0 && checkpointWallMs > 0)
        require(activeMs >= 0 && pausedMs >= 0)
        require(segmentElapsedMs == null || segmentElapsedMs >= 0)
        require((status == WorkoutStatus.RUNNING || status == WorkoutStatus.PAUSED) == (segmentElapsedMs != null))
        val finishing = status in setOf(WorkoutStatus.FINALIZING, WorkoutStatus.SAVE_FAILED, WorkoutStatus.COMPLETED)
        require(finishing == (finishReason != null))
        require((finishing || status == WorkoutStatus.DISCARDED) == (endedWallMs != null))
        require(endedWallMs == null || endedWallMs > 0)
        require(frozenPlan != null || earlyCooldownMs == null)
        val end = plannedEndMs
        require(end == null || activeMs <= end)
        if (finishReason == FinishReason.PLAN_COMPLETED || finishReason == FinishReason.EARLY_COOLDOWN_COMPLETED) {
            require(end != null && activeMs == end)
            require((finishReason == FinishReason.EARLY_COOLDOWN_COMPLETED) == (earlyCooldownMs != null))
        }
        require(earlyCooldownMs == null || earlyCooldownMs <= activeMs)
    }

    public val plannedEndMs: Long? get() = frozenPlan?.endMs(earlyCooldownMs)

    public fun activeAt(elapsedMs: Long): Long {
        val anchor = segmentElapsedMs
        if (status != WorkoutStatus.RUNNING || anchor == null || elapsedMs <= anchor) return activeMs
        val delta = (elapsedMs - anchor).coerceAtMost(Long.MAX_VALUE - activeMs)
        return (activeMs + delta).coerceAtMost(plannedEndMs ?: Long.MAX_VALUE)
    }

    public fun phaseAt(activeMs: Long): NativeWorkoutPhaseState? = frozenPlan?.phaseAt(activeMs, earlyCooldownMs)

    public val terminal: Boolean get() = status == WorkoutStatus.COMPLETED || status == WorkoutStatus.DISCARDED

    public companion object {
        public fun validId(id: String): Boolean = id.matches(Regex("[A-Za-z0-9._:-]{1,128}"))
    }
}

public data class WorkoutSummary(
    public val sessionId: String,
    public val athleteId: String,
    public val startedWallMs: Long,
    public val endedWallMs: Long,
    public val activeMs: Long,
    public val pausedMs: Long,
    public val unknownGap: Boolean,
    public val finishReason: FinishReason,
    public val frozenPlan: FrozenWorkoutPlan? = null,
    public val earlyCooldownMs: Long? = null,
) {
    public companion object {
        public const val SCHEMA_VERSION: Int = 2

        public fun from(session: WorkoutSession): WorkoutSummary {
            require(session.status == WorkoutStatus.COMPLETED)
            return WorkoutSummary(session.id, session.athleteId, session.startedWallMs,
                requireNotNull(session.endedWallMs), session.activeMs, session.pausedMs,
                session.unknownGap, requireNotNull(session.finishReason), session.frozenPlan, session.earlyCooldownMs)
        }
    }
}

public object WorkoutTransitions {
    public fun start(id: String, athleteId: String, clock: WorkoutClock, plan: FrozenWorkoutPlan? = null): WorkoutSession =
        WorkoutSession(id, athleteId, 0, WorkoutStatus.RUNNING, clock.wallMs, clock.wallMs,
            segmentElapsedMs = clock.elapsedMs, frozenPlan = plan)

    private fun advance(session: WorkoutSession, clock: WorkoutClock): WorkoutSession {
        val anchor = requireNotNull(session.segmentElapsedMs)
        require(clock.elapsedMs >= anchor) { "Monotonic clock moved backwards" }
        val delta = clock.elapsedMs - anchor
        val active = if (session.status == WorkoutStatus.RUNNING) {
            val end = session.plannedEndMs
            if (end == null) addDuration(session.activeMs, delta)
            else session.activeMs + delta.coerceAtMost(end - session.activeMs)
        } else session.activeMs
        val paused = if (session.status == WorkoutStatus.PAUSED) addDuration(session.pausedMs, delta) else session.pausedMs
        return session.copy(activeMs = active, pausedMs = paused, checkpointWallMs = clock.wallMs,
            segmentElapsedMs = clock.elapsedMs)
    }

    private fun addDuration(value: Long, delta: Long): Long {
        require(delta <= Long.MAX_VALUE - value)
        return value + delta
    }

    private fun nextRevision(session: WorkoutSession): Long {
        require(session.revision < Long.MAX_VALUE)
        return session.revision + 1
    }

    public fun checkpoint(session: WorkoutSession, clock: WorkoutClock): WorkoutSession {
        require(session.status == WorkoutStatus.RUNNING || session.status == WorkoutStatus.PAUSED)
        val settled = advance(session, clock)
        return if (atPlanEnd(settled)) freezeEnd(settled, clock, planFinishReason(settled))
            else settled.copy(revision = nextRevision(session))
    }

    private fun atPlanEnd(session: WorkoutSession): Boolean =
        session.plannedEndMs?.let { session.activeMs >= it } == true

    private fun planFinishReason(session: WorkoutSession): FinishReason =
        if (session.earlyCooldownMs == null) FinishReason.PLAN_COMPLETED else FinishReason.EARLY_COOLDOWN_COMPLETED

    private fun freezeEnd(session: WorkoutSession, clock: WorkoutClock, reason: FinishReason): WorkoutSession =
        session.copy(status = WorkoutStatus.FINALIZING, revision = nextRevision(session), segmentElapsedMs = null,
            endedWallMs = clock.wallMs, checkpointWallMs = clock.wallMs, finishReason = reason)

    public fun completeIfDue(session: WorkoutSession, clock: WorkoutClock): WorkoutSession? {
        if (session.status != WorkoutStatus.RUNNING || session.plannedEndMs == null) return null
        require(clock.elapsedMs >= requireNotNull(session.segmentElapsedMs))
        if (session.activeAt(clock.elapsedMs) < requireNotNull(session.plannedEndMs)) return null
        return freezeEnd(advance(session, clock), clock, planFinishReason(session))
    }

    public fun pause(session: WorkoutSession, clock: WorkoutClock): WorkoutSession {
        require(session.status == WorkoutStatus.RUNNING)
        val settled = advance(session, clock)
        return if (atPlanEnd(settled)) freezeEnd(settled, clock, planFinishReason(settled))
            else settled.copy(status = WorkoutStatus.PAUSED, revision = nextRevision(session))
    }

    public fun resume(session: WorkoutSession, clock: WorkoutClock): WorkoutSession {
        require(session.status == WorkoutStatus.PAUSED || session.status == WorkoutStatus.INTERRUPTED)
        val settled = if (session.status == WorkoutStatus.PAUSED) advance(session, clock) else session
        return if (atPlanEnd(settled)) freezeEnd(settled, clock, planFinishReason(settled))
            else settled.copy(status = WorkoutStatus.RUNNING, checkpointWallMs = clock.wallMs,
                segmentElapsedMs = clock.elapsedMs, revision = nextRevision(session))
    }

    public fun earlyCooldown(session: WorkoutSession, clock: WorkoutClock): WorkoutSession? {
        val plan = session.frozenPlan ?: return null
        if (session.status != WorkoutStatus.RUNNING && session.status != WorkoutStatus.PAUSED) return null
        val settled = advance(session, clock)
        if (atPlanEnd(settled)) return freezeEnd(settled, clock, planFinishReason(settled))
        if (settled.earlyCooldownMs != null || settled.activeMs >= plan.scheduledCooldownMs) {
            return if (session.status == WorkoutStatus.PAUSED) resume(session, clock) else null
        }
        return settled.copy(status = WorkoutStatus.RUNNING, revision = nextRevision(session),
            segmentElapsedMs = clock.elapsedMs, earlyCooldownMs = settled.activeMs)
    }

    public fun recover(session: WorkoutSession): WorkoutSession {
        if (session.status != WorkoutStatus.RUNNING && session.status != WorkoutStatus.PAUSED) return session
        return session.copy(status = WorkoutStatus.INTERRUPTED, segmentElapsedMs = null,
            unknownGap = true, revision = nextRevision(session))
    }

    public fun finish(session: WorkoutSession, clock: WorkoutClock): WorkoutSession {
        require(session.status in setOf(WorkoutStatus.RUNNING, WorkoutStatus.PAUSED, WorkoutStatus.INTERRUPTED))
        val interrupted = session.status == WorkoutStatus.INTERRUPTED
        val settled = if (interrupted) session else advance(session, clock)
        val reason = when {
            atPlanEnd(settled) -> planFinishReason(settled)
            interrupted -> FinishReason.INTERRUPTED_FINISHED
            else -> FinishReason.USER_FINISHED
        }
        return freezeEnd(settled, clock, reason)
    }

    public fun completed(session: WorkoutSession): WorkoutSession {
        require(session.status == WorkoutStatus.FINALIZING || session.status == WorkoutStatus.SAVE_FAILED)
        return session.copy(status = WorkoutStatus.COMPLETED, revision = nextRevision(session))
    }

    public fun saveFailed(session: WorkoutSession): WorkoutSession {
        require(session.status == WorkoutStatus.FINALIZING)
        return session.copy(status = WorkoutStatus.SAVE_FAILED, revision = nextRevision(session))
    }

    public fun discard(session: WorkoutSession, clock: WorkoutClock): WorkoutSession {
        require(!session.terminal)
        val settled = if (session.segmentElapsedMs != null) advance(session, clock) else session
        return settled.copy(status = WorkoutStatus.DISCARDED, revision = nextRevision(session),
            checkpointWallMs = clock.wallMs, segmentElapsedMs = null, endedWallMs = clock.wallMs, finishReason = null)
    }
}
