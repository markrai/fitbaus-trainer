// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

public data class WorkoutPhaseKey(
    public val sessionId: String,
    public val phaseId: String,
    public val detailName: String?,
    public val startMs: Long,
)

public data class WorkoutPhasePresentation(
    public val current: NativeWorkoutPhaseState,
    public val key: WorkoutPhaseKey,
    public val next: NativeWorkoutPhaseState?,
    public val nextBoundaryMs: Long,
    public val activeMs: Long,
    public val plannedEndMs: Long,
) {
    public val untilNextMs: Long get() = nextBoundaryMs - activeMs
    public val progressPermille: Int get() = ((activeMs * 1000L) / plannedEndMs).toInt()
    public val phaseProgressPermille: Int get() =
        (((activeMs - key.startMs) * 1000L) / (nextBoundaryMs - key.startMs)).toInt()
}

public object WorkoutPhaseProjection {
    public fun project(session: WorkoutSession, activeMs: Long): WorkoutPhasePresentation? {
        if (session.terminal) return null
        val end = session.plannedEndMs ?: return null
        val current = session.phaseAt(activeMs) ?: return null
        val p = current.phase
        val start = if (p.kind == NativePhaseKind.WARMUP) p.activeStartSec?.times(1000L) ?: current.startMs
            else current.startMs
        val boundary = if (p.kind == NativePhaseKind.WARMUP) p.activeEndSec?.times(1000L) ?: current.endMs
            else current.endMs
        check(start <= activeMs && activeMs < boundary && boundary <= end)
        return WorkoutPhasePresentation(current, WorkoutPhaseKey(session.id, p.phaseId, p.detailName, start),
            session.phaseAt(boundary), boundary, activeMs, end)
    }
}

public data class WorkoutPhaseCue(
    public val key: WorkoutPhaseKey,
    public val issuedElapsedMs: Long,
) {
    public fun visibleFor(key: WorkoutPhaseKey, nowMs: Long): Boolean =
        this.key == key && nowMs >= issuedElapsedMs && nowMs - issuedElapsedMs < 4000L
}

public class WorkoutPhaseCueTracker {
    private var previous: WorkoutPhaseKey? = null
    private var cue: WorkoutPhaseCue? = null

    public fun update(view: WorkoutView, nowMs: Long): WorkoutPhaseCue? {
        val session = view.session
        if (!view.ready || session == null || session.status != WorkoutStatus.RUNNING) {
            previous = null
            cue = null
            return null
        }
        val current = WorkoutPhaseProjection.project(session, session.activeAt(nowMs))
        val key = current?.key
        val old = previous
        previous = key
        if (key == null || old == null || old.sessionId != key.sessionId) {
            cue = null
        } else if (old != key) {
            cue = WorkoutPhaseCue(key, nowMs)
        }
        val activeCue = cue
        if (activeCue != null && (key == null || !activeCue.visibleFor(key, nowMs))) cue = null
        return cue
    }
}
