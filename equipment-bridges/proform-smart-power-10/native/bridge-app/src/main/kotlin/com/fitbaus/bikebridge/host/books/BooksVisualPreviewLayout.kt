package com.fitbaus.bikebridge.host.books

internal data class BooksVisualSize(val width: Int, val height: Int)

internal object BooksVisualPreviewLayout {
    fun fit(width: Int, height: Int, stageWidth: Int, stageHeight: Int, maxHeight: Int): BooksVisualSize? {
        if (width <= 0 || height <= 0 || stageWidth <= 0 || stageHeight <= 0 || maxHeight <= 0) return null
        val availableHeight = minOf(maxHeight, (stageHeight.toLong() * 38 / 100).toInt())
        if (availableHeight <= 0) return null
        val widthLimit = minOf(stageWidth, width)
        val heightLimit = minOf(availableHeight, height)
        return if (widthLimit.toLong() * height <= heightLimit.toLong() * width) {
            BooksVisualSize(widthLimit, (widthLimit.toLong() * height / width).toInt().coerceAtLeast(1))
        } else {
            BooksVisualSize((heightLimit.toLong() * width / height).toInt().coerceAtLeast(1), heightLimit)
        }
    }
}
