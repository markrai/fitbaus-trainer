package com.fitbaus.bikebridge.host.books

import org.json.JSONObject

internal data class BooksVisualImage(val sha256: String, val width: Int, val height: Int, val size: Int)
internal data class BooksVisualOccurrence(val index: Int, val pngSha256: String, val earliestMs: Long,
                                         val latestMs: Long, val method: String)

internal class BooksVisualManifest private constructor(
    val sourceId: String,
    val itemId: String,
    val revision: String,
    val candidateId: String,
    val durationMs: Long,
    val profile: String,
    val fileId: String,
    val epubSha256: String,
    val transcriptSha256: String,
    val timingPolicy: String,
    val withheldCount: Int,
    val occurrences: List<BooksVisualOccurrence>,
    val images: Map<String, BooksVisualImage>,
) {
    val playbackQualified: Boolean get() = false

    companion object {
        const val MAX_MANIFEST_BYTES = 1024 * 1024
        const val MAX_PNG_BYTES = 1024 * 1024
        private const val MAX_COUNT = 2048
        private const val MAX_TOTAL_BYTES = 16 * 1024 * 1024
        internal val DIGEST = Regex("[0-9a-f]{64}")

        private fun number(json: JSONObject, key: String, min: Long, max: Long): Long {
            val raw = json.get(key)
            require(raw is Int || raw is Long)
            return (raw as Number).toLong().also { require(it in min..max) }
        }

        private fun string(json: JSONObject, key: String): String =
            (json.get(key) as? String) ?: throw IllegalArgumentException("Invalid visual string")

        private fun digest(json: JSONObject, key: String): String =
            string(json, key).also { require(DIGEST.matches(it)) }

        fun parse(body: String, sourceId: String, itemId: String, revision: String,
                  durationMs: Long): BooksVisualManifest? {
            require(body.length <= MAX_MANIFEST_BYTES)
            val json = JSONObject(body)
            require(json.opt("schema") == "fitbaus.visual-manifest/v1" &&
                json.opt("source_id") == sourceId && json.opt("item_id") == itemId &&
                json.opt("audio_revision") == revision && json.opt("playback_qualified") == false)
            if (json.opt("state") == "unavailable") {
                require(json.opt("available") == false)
                return null
            }
            require(json.opt("state") == "staged_preview" && json.opt("available") == true &&
                json.opt("edition_verified") == false && json.opt("render_qualified") == false &&
                json.opt("render_policy") == "static-rgba-png/v2")
            require(number(json, "duration_ms", 1, BooksTranscript.MAX_TIME_MS) == durationMs)
            val policy = string(json, "timing_policy")
            require(policy in setOf("exact-anchor-bounds/v1", "exact-anchor-bounds/v2"))
            val methods = mutableSetOf("within_exact_cue", "between_adjacent_exact_cues")
            if (policy == "exact-anchor-bounds/v2") methods.add("between_bounded_exact_cues")
            val candidate = digest(json, "candidate_id")
            val fileId = string(json, "file_id").also { require(BooksIdentifier.isValid(it)) }
            val profile = string(json, "profile").also { require(it.length in 1..256 && it.all { ch -> ch in '!'..'~' }) }
            val epub = digest(json, "epub_sha256")
            val transcript = digest(json, "transcript_sha256")
            val imageRows = json.getJSONArray("images")
            val rows = json.getJSONArray("occurrences")
            require(imageRows.length() <= MAX_COUNT && rows.length() <= MAX_COUNT)
            val images = linkedMapOf<String, BooksVisualImage>()
            var total = 0L
            var previousDigest = ""
            for (i in 0 until imageRows.length()) {
                val row = imageRows.getJSONObject(i)
                val key = digest(row, "png_sha256")
                require(key > previousDigest && !row.has("payload_base64"))
                previousDigest = key
                val image = BooksVisualImage(key, number(row, "width", 1, 1024).toInt(),
                    number(row, "height", 1, 600).toInt(), number(row, "size", 1, MAX_PNG_BYTES.toLong()).toInt())
                total += image.size
                require(total <= MAX_TOTAL_BYTES)
                images[key] = image
            }
            val summary = json.getJSONObject("summary")
            require(number(summary, "candidate_count", 0, MAX_COUNT.toLong()) == rows.length().toLong())
            require(number(summary, "unique_png_count", 0, MAX_COUNT.toLong()) == images.size.toLong())
            val withheld = number(summary, "withheld_count", 0, (MAX_COUNT - rows.length()).toLong()).toInt()
            val reasons = summary.getJSONObject("withheld_reasons")
            val reasonKeys = reasons.keys()
            var withheldTotal = 0L
            while (reasonKeys.hasNext()) {
                val key = reasonKeys.next()
                require(key.matches(Regex("[a-z_]{1,64}")))
                withheldTotal += number(reasons, key, 1, MAX_COUNT.toLong())
                require(withheldTotal <= withheld)
            }
            require(withheldTotal == withheld.toLong())
            val occurrences = ArrayList<BooksVisualOccurrence>(rows.length())
            val referenced = HashSet<String>()
            var previous = -1
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val index = number(row, "occurrence_index", 0, (rows.length() + withheld - 1).toLong()).toInt()
                val key = digest(row, "png_sha256")
                val start = number(row, "earliest_ms", 0, durationMs - 1)
                val end = number(row, "latest_ms", start + 1, durationMs)
                val method = string(row, "method")
                require(index > previous && key in images && end - start <= 30_000 && method in methods)
                previous = index
                referenced.add(key)
                occurrences.add(BooksVisualOccurrence(index, key, start, end, method))
            }
            require(referenced == images.keys)
            return BooksVisualManifest(sourceId, itemId, revision, candidate, durationMs, profile, fileId,
                epub, transcript, policy, withheld, java.util.Collections.unmodifiableList(occurrences),
                java.util.Collections.unmodifiableMap(images))
        }
    }
}
