// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

public interface WorkoutRepository {
    public fun athleteId(): String
    public fun current(): WorkoutSession?
    public fun commit(expected: WorkoutSession?, next: WorkoutSession, summary: WorkoutSummary? = null)
}

public enum class WorkoutResult { APPLIED, NO_OP, REJECTED, STORAGE_FAILED, SAVE_FAILED }

public data class WorkoutView(
    public val session: WorkoutSession?,
    public val storageError: Boolean,
    public val ready: Boolean,
)

public class WorkoutCoordinator(
    private val repository: WorkoutRepository,
    private val newId: () -> String,
    private val clock: () -> WorkoutClock,
    private val hasCapacity: () -> Boolean,
) {
    private var session: WorkoutSession? = null
    private var storageError: Boolean = false
    private var initialized: Boolean = false

    public fun view(): WorkoutView = WorkoutView(session, storageError, ready())

    public fun restore(): WorkoutResult {
        if (initialized && !storageError) return WorkoutResult.NO_OP
        return try {
            val durable = repository.current()
            val recovered = durable?.let(WorkoutTransitions::recover)
            if (durable != null && recovered != durable) repository.commit(durable, requireNotNull(recovered))
            session = recovered
            initialized = true
            storageError = false
            WorkoutResult.APPLIED
        } catch (_: Exception) {
            storageError = true
            WorkoutResult.STORAGE_FAILED
        }
    }

    public fun deleteCompletedHistory(id: String, delete: () -> Boolean): WorkoutResult {
        if (!ready()) return WorkoutResult.STORAGE_FAILED
        val current = session
        if (current?.terminal == false || (current?.id == id && current.status != WorkoutStatus.COMPLETED))
            return WorkoutResult.REJECTED
        return guarded {
            if (!delete()) return@guarded WorkoutResult.NO_OP
            if (current?.id == id) session = null
            WorkoutResult.APPLIED
        }
    }

    public fun start(plan: FrozenWorkoutPlan? = null): WorkoutResult {
        if (!ready()) return WorkoutResult.STORAGE_FAILED
        if (session?.terminal == false) return WorkoutResult.REJECTED
        return guarded {
            if (!hasCapacity()) return@guarded WorkoutResult.REJECTED
            persist(WorkoutTransitions.start(newId(), repository.athleteId(), clock(), plan))
        }
    }

    public fun checkpoint(id: String): WorkoutResult = change(id, setOf(WorkoutStatus.RUNNING, WorkoutStatus.PAUSED)) {
        WorkoutTransitions.checkpoint(it, clock())
    }

    public fun pause(id: String): WorkoutResult = change(id, setOf(WorkoutStatus.RUNNING)) {
        WorkoutTransitions.pause(it, clock())
    }

    public fun resume(id: String): WorkoutResult = change(id, setOf(WorkoutStatus.PAUSED, WorkoutStatus.INTERRUPTED)) {
        WorkoutTransitions.resume(it, clock())
    }

    public fun completeIfDue(id: String): WorkoutResult = transitionIfPresent(id) {
        WorkoutTransitions.completeIfDue(it, clock())
    }

    public fun earlyCooldown(id: String): WorkoutResult = transitionIfPresent(id) {
        WorkoutTransitions.earlyCooldown(it, clock())
    }

    private fun transitionIfPresent(id: String, transition: (WorkoutSession) -> WorkoutSession?): WorkoutResult {
        if (!ready()) return WorkoutResult.STORAGE_FAILED
        val current = session ?: return WorkoutResult.REJECTED
        if (current.id != id) return WorkoutResult.REJECTED
        val result = guarded {
            val next = transition(current) ?: return@guarded WorkoutResult.NO_OP
            persist(next)
        }
        return finalizeIfNeeded(id, result)
    }

    public fun discard(id: String): WorkoutResult = change(id, setOf(WorkoutStatus.RUNNING, WorkoutStatus.PAUSED,
        WorkoutStatus.INTERRUPTED, WorkoutStatus.FINALIZING, WorkoutStatus.SAVE_FAILED)) {
        WorkoutTransitions.discard(it, clock())
    }

    public fun finish(id: String): WorkoutResult {
        if (!ready()) return WorkoutResult.STORAGE_FAILED
        val current = session ?: return WorkoutResult.REJECTED
        if (current.id != id) return WorkoutResult.REJECTED
        if (current.status == WorkoutStatus.COMPLETED) return WorkoutResult.NO_OP
        if (current.status !in setOf(WorkoutStatus.RUNNING, WorkoutStatus.PAUSED, WorkoutStatus.INTERRUPTED)) {
            return WorkoutResult.REJECTED
        }
        val frozen = guarded { persist(WorkoutTransitions.finish(current, clock())) }
        return if (frozen == WorkoutResult.APPLIED) finalize(id) else frozen
    }

    public fun retrySave(id: String): WorkoutResult {
        if (!ready()) return WorkoutResult.STORAGE_FAILED
        return finalize(id)
    }

    private fun finalize(id: String): WorkoutResult {
        val current = session ?: return WorkoutResult.REJECTED
        if (current.id != id) return WorkoutResult.REJECTED
        if (current.status == WorkoutStatus.COMPLETED) return WorkoutResult.NO_OP
        if (current.status !in setOf(WorkoutStatus.FINALIZING, WorkoutStatus.SAVE_FAILED)) return WorkoutResult.REJECTED
        return try {
            val next = WorkoutTransitions.completed(current)
            persist(next, WorkoutSummary.from(next))
        } catch (_: Exception) {
            try {
                if (current.status == WorkoutStatus.FINALIZING) persist(WorkoutTransitions.saveFailed(current))
                WorkoutResult.SAVE_FAILED
            } catch (_: Exception) {
                storageError = true
                WorkoutResult.STORAGE_FAILED
            }
        }
    }

    private fun ready(): Boolean = initialized && !storageError

    private fun change(id: String, allowed: Set<WorkoutStatus>, transition: (WorkoutSession) -> WorkoutSession): WorkoutResult {
        if (!ready()) return WorkoutResult.STORAGE_FAILED
        val current = session ?: return WorkoutResult.REJECTED
        if (current.id != id || current.status !in allowed) return WorkoutResult.REJECTED
        return finalizeIfNeeded(id, guarded { persist(transition(current)) })
    }

    private fun finalizeIfNeeded(id: String, result: WorkoutResult): WorkoutResult =
        if (result == WorkoutResult.APPLIED && session?.status == WorkoutStatus.FINALIZING) finalize(id) else result

    private fun persist(next: WorkoutSession, summary: WorkoutSummary? = null): WorkoutResult {
        repository.commit(session, next, summary)
        session = next
        return WorkoutResult.APPLIED
    }

    private inline fun guarded(action: () -> WorkoutResult): WorkoutResult =
        try { action() } catch (_: Exception) {
            storageError = true
            WorkoutResult.STORAGE_FAILED
        }
}
