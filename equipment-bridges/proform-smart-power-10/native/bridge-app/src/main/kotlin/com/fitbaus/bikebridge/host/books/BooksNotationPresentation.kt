package com.fitbaus.bikebridge.host.books

internal data class BooksNotationPlan(val cueIndex: Int?, val targets: List<String>)

internal object BooksNotationPresentation {
    private const val LOOK_AHEAD_MS = 10_000L

    fun plan(manifest: BooksNotationManifest, positionMs: Long): BooksNotationPlan {
        val cues = manifest.source.cues
        if (positionMs !in manifest.source.startMs until manifest.source.endMs) return BooksNotationPlan(null, emptyList())
        val found = cues.binarySearchBy(positionMs) { it.startMs }
        val previous = if (found >= 0) found else -found - 2
        val current = previous.takeIf { it >= 0 && positionMs < cues[it].endMs }
        val upcoming = (previous + 1).takeIf {
            it in cues.indices && cues[it].startMs - positionMs in 0L..LOOK_AHEAD_MS
        }
        val keys = listOfNotNull(current, upcoming).flatMap { manifest.forCue(it) }
            .map { it.pngSha256 }.distinct().take(BooksNotationCache.MAX_ENTRIES)
        return BooksNotationPlan(current, keys)
    }

    fun spans(manifest: BooksNotationManifest, cueIndex: Int?, available: Set<String>): List<Pair<BooksNotationSpan, String>> {
        if (cueIndex == null) return emptyList()
        return manifest.forCue(cueIndex).mapNotNull { annotation ->
            if (annotation.pngSha256 !in available) null
            else annotation.spans.firstOrNull { it.cueIndex == cueIndex }?.let { it to annotation.pngSha256 }
        }
    }
}
