package com.fitbaus.bikebridge.host.books

internal data class ReadAlongWindowRequest(val startMs: Long, val retry: Boolean, val sourceOnly: Boolean = false)

internal class ReadAlongWindowBuffer {
    private val windows = mutableMapOf<Long, RemoteBooksWindow>()
    private val failures = mutableMapOf<Long, Boolean>()
    private var nextSourceCheck: Long? = null
    var pendingStart: Long? = null
        private set
    var revision: String? = null
        private set
    var sourceBinding: String? = null
        private set
    var diagramAvailable = false
        private set
    var conceptAvailable = false
        private set
    val visualizationAvailable: Boolean get() = diagramAvailable || conceptAvailable
    var summaryAvailable = false
        private set
    var sectionPlanAvailable = false
        private set
    var recapAvailable = false
        private set
    var cumulativeRecapMaxPositionMs: Long? = null
        private set

    fun current(positionMs: Long, durationMs: Long): RemoteBooksWindow? =
        windows[RemoteBooksTranscript.windowStart(positionMs, durationMs)]

    fun timedCues(expectedRevision: String, startMs: Long, endMs: Long, durationMs: Long): List<BooksCue> {
        if (revision != expectedRevision || startMs < 0 || endMs <= startMs || endMs > durationMs) return emptyList()
        val first = RemoteBooksTranscript.windowStart(startMs, durationMs)
        val last = RemoteBooksTranscript.windowStart(endMs - 1, durationMs)
        val fragments = (first..last step RemoteBooksTranscript.WINDOW_MS).flatMap { position ->
            val window = windows[position]
            if (window?.revision == expectedRevision && window.sourceBinding == sourceBinding) {
                window.transcript.overlappingCues(startMs, endMs).map { cue -> cue to window.presentationCue(cue) }
            } else emptyList()
        }
        val presentation = fragments.map { it.second }.distinct().sortedBy { it.startMs }
        if (presentation.zipWithNext().all { (left, right) -> left.endMs <= right.startMs }) return presentation
        return fragments.map { it.first }
    }

    fun sectionTranscript(section: BooksSection): BooksSectionTranscript =
        BooksSectionResolver.remote(section, windows, revision)

    fun failed(positionMs: Long, durationMs: Long): Boolean =
        failures[RemoteBooksTranscript.windowStart(positionMs, durationMs)] == true

    fun plan(positionMs: Long, durationMs: Long, wantsPlay: Boolean): ReadAlongWindowRequest? {
        val current = RemoteBooksTranscript.windowStart(positionMs, durationMs)
        retain(current)
        if (!windows.containsKey(current)) {
            if (pendingStart == current || failures[current] == true) return null
            return ReadAlongWindowRequest(current, failures.containsKey(current))
        }
        val next = current + RemoteBooksTranscript.WINDOW_MS
        if (!wantsPlay || next >= durationMs || pendingStart != null ||
            windows.containsKey(next) || failures.containsKey(next)) return null
        return ReadAlongWindowRequest(next, false)
    }

    fun planSourceCheck(positionMs: Long, durationMs: Long, nowMs: Long): ReadAlongWindowRequest? {
        val current = RemoteBooksTranscript.windowStart(positionMs, durationMs)
        if (pendingStart != null || (!windows.containsKey(current) && sourceBinding == null)) return null
        val due = nextSourceCheck
        if (due == null) {
            nextSourceCheck = nowMs + SOURCE_CHECK_INTERVAL_MS
            return null
        }
        if (nowMs < due) return null
        nextSourceCheck = nowMs + SOURCE_CHECK_INTERVAL_MS
        return ReadAlongWindowRequest(current, false, sourceOnly = true)
    }

    fun finishSourceCheck() {
        pendingStart = null
    }

    fun invalidateTimeline(positionMs: Long, durationMs: Long) {
        windows.clear()
        failures.clear()
        pendingStart = null
        resetCapabilities()
        failures[RemoteBooksTranscript.windowStart(positionMs, durationMs)] = true
    }

    fun begin(request: ReadAlongWindowRequest) {
        pendingStart = request.startMs
    }

    fun complete(window: RemoteBooksWindow, positionMs: Long, durationMs: Long) {
        require(pendingStart == window.startMs)
        require(revision == null || revision == window.revision)
        require(sourceBinding == null || window.sourceBinding != null)
        if (window.sourceBinding != null && sourceBinding != window.sourceBinding) {
            windows.clear()
            failures.clear()
            sourceBinding = window.sourceBinding
        }
        revision = window.revision
        summaryAvailable = window.summaryAvailable
        diagramAvailable = window.diagramAvailable
        conceptAvailable = window.conceptAvailable
        sectionPlanAvailable = window.sectionPlanAvailable
        recapAvailable = window.recapAvailable
        cumulativeRecapMaxPositionMs = window.cumulativeRecapMaxPositionMs
        pendingStart = null
        windows[window.startMs] = window
        failures.remove(window.startMs)
        retain(RemoteBooksTranscript.windowStart(positionMs, durationMs))
    }

    fun fail(positionMs: Long, durationMs: Long) {
        val start = pendingStart ?: return
        val current = RemoteBooksTranscript.windowStart(positionMs, durationMs)
        pendingStart = null
        failures[start] = start == current
        retain(current)
    }

    fun reload(positionMs: Long, durationMs: Long): ReadAlongWindowRequest {
        val start = RemoteBooksTranscript.windowStart(positionMs, durationMs)
        pendingStart = null
        windows.remove(start)
        failures.remove(start)
        retain(start)
        return ReadAlongWindowRequest(start, true)
    }

    fun clear() {
        windows.clear()
        failures.clear()
        pendingStart = null
        revision = null
        sourceBinding = null
        nextSourceCheck = null
        resetCapabilities()
    }

    private fun resetCapabilities() {
        summaryAvailable = false
        diagramAvailable = false
        conceptAvailable = false
        sectionPlanAvailable = false
        recapAvailable = false
        cumulativeRecapMaxPositionMs = null
    }

    private companion object {
        const val SOURCE_CHECK_INTERVAL_MS = 30_000L
    }

    private fun retain(current: Long) {
        val span = RemoteBooksTranscript.WINDOW_MS
        val keep = setOf(current - span, current, current + span)
        windows.keys.retainAll(keep)
        failures.keys.retainAll(keep)
    }
}
