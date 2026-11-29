package com.fitbaus.bikebridge.host.books

internal data class BooksVisualSize(val width: Int, val height: Int)

internal object BooksVisualPreviewLayout {
    fun carouselHeight(stageHeight: Int, maxHeight: Int): Int =
        illustrationHeight(stageHeight, maxHeight, BooksVisualPreset.MEDIUM)

    fun illustrationHeight(stageHeight: Int, maxHeight: Int, size: BooksVisualPreset): Int =
        minOf(maxHeight, (stageHeight.toLong() * size.stagePercent / 100).toInt()).coerceAtLeast(0)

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
