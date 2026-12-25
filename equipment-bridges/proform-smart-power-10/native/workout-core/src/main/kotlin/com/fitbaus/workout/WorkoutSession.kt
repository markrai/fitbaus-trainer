// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

public enum class WorkoutStatus {
    RUNNING, PAUSED, INTERRUPTED, FINALIZING, SAVE_FAILED, COMPLETED, DISCARDED
}

public enum class FinishReason { USER_FINISHED, INTERRUPTED_FINISHED }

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
    }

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
) {
    public companion object {
        public const val SCHEMA_VERSION: Int = 1

        public fun from(session: WorkoutSession): WorkoutSummary {
            require(session.status == WorkoutStatus.COMPLETED)
            return WorkoutSummary(session.id, session.athleteId, session.startedWallMs,
                requireNotNull(session.endedWallMs), session.activeMs, session.pausedMs,
                session.unknownGap, requireNotNull(session.finishReason))
        }
    }
}

public object WorkoutTransitions {
    public fun start(id: String, athleteId: String, clock: WorkoutClock): WorkoutSession =
        WorkoutSession(id, athleteId, 0, WorkoutStatus.RUNNING, clock.wallMs, clock.wallMs,
            segmentElapsedMs = clock.elapsedMs)

    private fun advance(session: WorkoutSession, clock: WorkoutClock): WorkoutSession {
        val anchor = requireNotNull(session.segmentElapsedMs)
        require(clock.elapsedMs >= anchor) { "Monotonic clock moved backwards" }
        val delta = clock.elapsedMs - anchor
        val active = if (session.status == WorkoutStatus.RUNNING) addDuration(session.activeMs, delta) else session.activeMs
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
        return advance(session, clock).copy(revision = nextRevision(session))
    }

    public fun pause(session: WorkoutSession, clock: WorkoutClock): WorkoutSession {
        require(session.status == WorkoutStatus.RUNNING)
        return advance(session, clock).copy(status = WorkoutStatus.PAUSED, revision = nextRevision(session))
    }

    public fun resume(session: WorkoutSession, clock: WorkoutClock): WorkoutSession {
        require(session.status == WorkoutStatus.PAUSED || session.status == WorkoutStatus.INTERRUPTED)
        val settled = if (session.status == WorkoutStatus.PAUSED) advance(session, clock) else session
        return settled.copy(status = WorkoutStatus.RUNNING, checkpointWallMs = clock.wallMs,
            segmentElapsedMs = clock.elapsedMs, revision = nextRevision(session))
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
        return settled.copy(status = WorkoutStatus.FINALIZING, revision = nextRevision(session),
            segmentElapsedMs = null, endedWallMs = clock.wallMs, checkpointWallMs = clock.wallMs,
            finishReason = if (interrupted) FinishReason.INTERRUPTED_FINISHED else FinishReason.USER_FINISHED)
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
