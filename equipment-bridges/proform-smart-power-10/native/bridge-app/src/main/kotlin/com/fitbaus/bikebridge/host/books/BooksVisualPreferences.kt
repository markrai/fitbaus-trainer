package com.fitbaus.bikebridge.host.books

internal enum class BooksVisualMode(val key: String, val label: String, val visibleCount: Int) {
    CAROUSEL("carousel", "Carousel", 3),
    FOCUS("focus", "Focus", 1);

    companion object {
        fun fromKey(key: String?): BooksVisualMode = values().firstOrNull { it.key == key } ?: CAROUSEL
    }
}

internal enum class BooksVisualPreset(val key: String, val label: String, val stagePercent: Int, val maxHeightDp: Int) {
    SMALL("small", "Small", 34, 220),
    MEDIUM("medium", "Medium", 48, 300),
    LARGE("large", "Large", 60, 360);

    companion object {
        fun fromKey(key: String?): BooksVisualPreset = values().firstOrNull { it.key == key } ?: MEDIUM
    }
}

internal data class BooksVisualPreferences(
    val mode: BooksVisualMode = BooksVisualMode.CAROUSEL,
    val size: BooksVisualPreset = BooksVisualPreset.MEDIUM,
    val retain: Boolean = true,
)
