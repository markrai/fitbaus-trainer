// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal data class AthleteProgressionSnapshot(
    val scope: AthleteScope,
    val revision: Long,
    val generatedWallMs: Long,
    val progression: HistoricalProgression,
) {
    val schemaVersion: Int get() = 1
    val algorithm: String get() = HistoricalProgressionPolicy.algorithm
}

internal class AthleteProgressionService(
    private val available: (AthleteScope) -> Boolean,
    private val load: (AthleteScope) -> HistoricalProgression,
    private val now: () -> Long = System::currentTimeMillis,
) : AutoCloseable {
    private val worker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
        LinkedBlockingQueue<Runnable>()) { task ->
        Thread(task, "fitbaus-progression").apply { isDaemon = true }
    }
    private var revision = 0L
    private var closed = false
    private var cached: AthleteProgressionSnapshot? = null
    private data class Pending(val scope: AthleteScope, val revision: Long,
        val task: FutureTask<AthleteProgressionSnapshot>)
    private var pending: Pending? = null

    @Synchronized
    fun current(scope: AthleteScope): AthleteProgressionSnapshot? =
        cached?.takeIf { !closed && available(scope) && it.scope == scope && it.revision == revision }

    fun read(scope: AthleteScope): AthleteProgressionSnapshot {
        val task = synchronized(this) {
            check(!closed && available(scope)) { "Athlete progression unavailable" }
            current(scope)?.let { return it }
            val existing = pending
            if (existing != null && existing.scope == scope && existing.revision == revision) existing.task
            else {
                if (existing != null) invalidate()
                val requestedRevision = revision
                val created = FutureTask {
                    try {
                        check(available(scope)) { "Athlete progression unavailable" }
                        val value = load(scope)
                        synchronized(this) {
                            check(!closed && available(scope) && revision == requestedRevision) {
                                "Athlete progression changed; refresh required"
                            }
                            AthleteProgressionSnapshot(scope, requestedRevision, now(), value).also { cached = it }
                        }
                    } finally {
                        synchronized(this) {
                            if (pending?.scope == scope && pending?.revision == requestedRevision) pending = null
                        }
                    }
                }
                pending = Pending(scope, requestedRevision, created)
                worker.execute(created)
                created
            }
        }
        val result = try { task.get() } catch (error: ExecutionException) {
            throw error.cause ?: error
        }
        check(current(scope) === result) { "Athlete progression changed; refresh required" }
        return result
    }

    @Synchronized
    fun invalidate() {
        revision++
        cached = null
        pending?.task?.let { task ->
            task.cancel(true)
            worker.remove(task)
        }
        pending = null
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        invalidate()
        worker.shutdownNow()
    }
}
