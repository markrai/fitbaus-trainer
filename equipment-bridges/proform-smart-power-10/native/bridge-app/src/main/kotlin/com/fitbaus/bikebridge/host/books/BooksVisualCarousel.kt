package com.fitbaus.bikebridge.host.books

internal class BooksVisualCarousel {
    private val history = ArrayList<BooksVisualOccurrence>()
    private var end: Int? = null
    private var manual: BooksVisualOccurrence? = null
    private var live: BooksVisualOccurrence? = null

    val following: Boolean get() = end == null
    val size: Int get() = history.size

    fun clear() {
        history.clear()
        end = null
        manual = null
        live = null
    }

    fun update(occurrence: BooksVisualOccurrence?) {
        live = occurrence
        if (occurrence == null || occurrence in history) return
        if (history.size >= MAX_HISTORY) {
            history.removeAt(0)
            end = end?.let { (it - 1).coerceAtLeast(0) }
        }
        history.add(occurrence)
        if (following) manual = null
    }

    fun visible(): List<BooksVisualOccurrence> {
        if (history.isEmpty()) return emptyList()
        val last = end ?: history.lastIndex
        return history.subList((last - VISIBLE_COUNT + 1).coerceAtLeast(0), last + 1).toList()
    }

    fun selected(): BooksVisualOccurrence? = manual?.takeIf { it in visible() }
        ?: if (following) live?.takeIf { it in visible() } else visible().lastOrNull()

    fun select(occurrence: BooksVisualOccurrence) {
        if (occurrence in visible()) manual = occurrence
    }

    fun older() {
        if (history.size <= VISIBLE_COUNT) return
        val last = end ?: history.lastIndex
        if (last <= VISIBLE_COUNT - 1) return
        end = last - 1
        manual = null
    }

    fun newer() {
        val last = end ?: run { manual = null; return }
        end = (last + 1).takeIf { it < history.lastIndex }
        manual = null
    }

    companion object {
        const val VISIBLE_COUNT = 3
        const val MAX_HISTORY = 2048
    }
}
