package com.fitbaus.bikebridge.host.books

internal data class BooksSourcePassage(val binding: String, val cue: BooksCue) {
    companion object {
        fun from(binding: String?, cue: BooksCue?): BooksSourcePassage? =
            if (binding == null || cue == null) null else BooksSourcePassage(binding, cue)
    }
}

internal object BooksPassagePaging {
    fun needsControls(contentHeight: Int, viewport: Int): Boolean =
        viewport > 0 && contentHeight > viewport

    fun maxScroll(contentHeight: Int, viewport: Int): Int =
        (contentHeight.coerceAtLeast(0) - viewport.coerceAtLeast(0)).coerceAtLeast(0)

    fun target(current: Int, contentHeight: Int, viewport: Int, lineHeight: Int, direction: Int): Int {
        require(direction == -1 || direction == 1)
        val limit = maxScroll(contentHeight, viewport)
        val position = current.coerceIn(0, limit)
        if (viewport <= 0) return position
        val step = (viewport - lineHeight.coerceIn(0, viewport - 1)).coerceAtLeast(1)
        return (position.toLong() + direction.toLong() * step).coerceIn(0L, limit.toLong()).toInt()
    }
}
