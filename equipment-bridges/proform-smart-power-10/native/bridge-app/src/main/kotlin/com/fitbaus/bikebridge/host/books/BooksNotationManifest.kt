package com.fitbaus.bikebridge.host.books

import org.json.JSONObject
import java.security.MessageDigest
import java.util.Collections

internal class BooksNotationSource(
    val sourceId: String,
    val itemId: String,
    val revision: String,
    val profile: String,
    val durationMs: Long,
    val startMs: Long,
    val endMs: Long,
    transcript: BooksTranscript,
    val jobId: String? = null,
) {
    val cues: List<BooksCue> = Collections.unmodifiableList(transcript.overlappingCues(startMs, endMs))
    val windowSha256: String
    val stagedEligible = BooksNarrationModel.fromProfile(profile, true) == BooksNarrationModel.LARGE_V3

    init {
        require(BooksIdentifier.isValid(sourceId) && BooksIdentifier.isValid(itemId))
        require(BooksVisualManifest.DIGEST.matches(revision))
        require(jobId == null || BooksVisualManifest.DIGEST.matches(jobId))
        require(stagedEligible || (jobId != null && BooksNarrationModel.fromProfile(profile, true) in
            setOf(BooksNarrationModel.TINY, BooksNarrationModel.BASE, BooksNarrationModel.SMALL)))
        require(durationMs in 1..360_000_000L && startMs in 0 until durationMs &&
            startMs % RemoteBooksTranscript.WINDOW_MS == 0L &&
            endMs == minOf(startMs + RemoteBooksTranscript.WINDOW_MS, durationMs))
        require(cues.size <= 5000 && cues.all { it.startMs >= startMs && it.endMs <= endMs })
        windowSha256 = canonicalDigest()
    }

    private fun canonicalDigest(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun add(value: String) { digest.update(value.toByteArray(Charsets.US_ASCII)) }
        add("{\"audio_revision\":")
        add(quoted(revision))
        add(",\"coverage\":{\"end_ms\":$endMs,\"start_ms\":$startMs},\"cues\":[")
        for ((index, cue) in cues.withIndex()) {
            if (index != 0) add(",")
            add("{\"end_ms\":${cue.endMs},\"start_ms\":${cue.startMs},\"text\":")
            add(quoted(cue.text))
            add("}")
        }
        add("],\"item_id\":")
        add(quoted(itemId))
        add(",\"schema\":\"fitbaus.transcript/v1\",\"source_id\":")
        add(quoted(sourceId))
        add("}")
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    companion object {
        internal fun quoted(value: String): String = buildString {
            append('"')
            for ((index, ch) in value.withIndex()) {
                require(!Character.isLowSurrogate(ch) || index > 0 && Character.isHighSurrogate(value[index - 1]))
                require(!Character.isHighSurrogate(ch) || index + 1 < value.length && Character.isLowSurrogate(value[index + 1]))
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\b' -> append("\\b")
                    '\u000c' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (ch in ' '..'~') append(ch)
                        else append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                }
            }
            append('"')
        }
    }
}

internal data class BooksNotationSpan(val cueIndex: Int, val start: Int, val end: Int,
                                      val startMs: Long, val endMs: Long, val sourceText: String)
internal data class BooksNotationAnnotation(val index: Int, val pngSha256: String,
                                            val startMs: Long, val endMs: Long,
                                            val spans: List<BooksNotationSpan>)

internal class BooksNotationManifest private constructor(
    val source: BooksNotationSource,
    val candidateId: String,
    val transcriptSha256: String?,
    val annotations: List<BooksNotationAnnotation>,
    val images: Map<String, BooksVisualImage>,
    val local: Boolean,
) {
    fun forCue(cueIndex: Int): List<BooksNotationAnnotation> =
        annotations.filter { annotation -> annotation.spans.any { it.cueIndex == cueIndex } }

    companion object {
        const val MAX_BYTES = 1024 * 1024
        private const val MAX_COUNT = 2048
        private val NOTATION_POLICIES = listOf(
            Triple("explicit-notation-v1", "explicit-ast-latex-v1", "explicit-narration-v1"),
            Triple("explicit-notation-v2", "explicit-ast-latex-v1", "explicit-narration-v2"),
            Triple("explicit-notation-v3", "explicit-ast-latex-v2", "explicit-narration-v3"),
            Triple("explicit-notation-v4", "explicit-ast-latex-v3", "explicit-narration-v4"),
            Triple("explicit-notation-v5", "explicit-ast-latex-v4", "explicit-narration-v5"),
            Triple("explicit-notation-v6", "explicit-ast-latex-v5", "explicit-narration-v6"),
            Triple("explicit-notation-v7", "explicit-ast-latex-v6", "explicit-narration-v7"),
            Triple("explicit-notation-v8", "explicit-ast-latex-v7", "explicit-narration-v8"),
            Triple("explicit-notation-v8", "explicit-ast-latex-v7", "explicit-narration-v9"),
            Triple("explicit-notation-v9", "explicit-ast-latex-v8", "explicit-narration-v10"),
            Triple("explicit-notation-v10", "explicit-ast-latex-v8", "explicit-narration-v11"),
            Triple("explicit-notation-v11", "explicit-ast-latex-v9", "explicit-narration-v12"),
            Triple("explicit-notation-v12", "explicit-ast-latex-v10", "explicit-narration-v13"),
            Triple("explicit-notation-v12", "explicit-ast-latex-v10", "explicit-narration-v14"),
            Triple("explicit-notation-v13", "explicit-ast-latex-v11", "explicit-narration-v15"),
            Triple("explicit-notation-v14", "explicit-ast-latex-v11", "explicit-narration-v16"),
            Triple("explicit-notation-v15", "explicit-ast-latex-v12", "explicit-narration-v17"),
            Triple("explicit-notation-v16", "explicit-ast-latex-v12", "explicit-narration-v18"),
            Triple("explicit-notation-v16", "explicit-ast-latex-v12", "explicit-narration-v19"),
            Triple("explicit-notation-v17", "explicit-ast-latex-v12", "explicit-narration-v20"),
            Triple("explicit-notation-v18", "explicit-ast-latex-v12", "explicit-narration-v21"),
            Triple("explicit-notation-v19", "explicit-ast-latex-v12", "explicit-narration-v22"),
            Triple("explicit-notation-v20", "explicit-ast-latex-v12", "explicit-narration-v23"),
            Triple("explicit-notation-v21", "explicit-ast-latex-v12", "explicit-narration-v24"),
            Triple("explicit-notation-v22", "explicit-ast-latex-v12", "explicit-narration-v25"),
            Triple("explicit-notation-v23", "explicit-ast-latex-v12", "explicit-narration-v26")
        )

        private fun keys(json: JSONObject, expected: String) {
            require(json.keys().asSequence().toSet() == expected.split(' ').toSet()) { "notation_fields" }
        }

        private fun number(json: JSONObject, key: String, min: Long, max: Long): Long {
            val raw = json.get(key)
            require(raw is Int || raw is Long) { "notation_number" }
            return (raw as Number).toLong().also { require(it in min..max) { "notation_number" } }
        }

        private fun digest(json: JSONObject, key: String): String =
            (json.get(key) as? String ?: throw IllegalArgumentException("Invalid notation digest"))
                .also { require(BooksVisualManifest.DIGEST.matches(it)) { "notation_digest" } }

        fun parse(body: String, source: BooksNotationSource): BooksNotationManifest? =
            parseManifest(body, source, local = false)

        fun parseLocal(body: String, source: BooksNotationSource): BooksNotationManifest? =
            parseManifest(body, source, local = true)

        private fun parseManifest(body: String, source: BooksNotationSource, local: Boolean): BooksNotationManifest? {
            require(body.length <= MAX_BYTES)
            val json = JSONObject(body)
            require(if (local) source.jobId != null else source.stagedEligible)
            val schema = if (local) "fitbaus.job-notation-window/v1" else "fitbaus.notation-window/v1"
            require(json.opt("schema") == schema &&
                json.opt("source_id") == source.sourceId && json.opt("item_id") == source.itemId &&
                json.opt("audio_revision") == source.revision && json.opt("playback_qualified") == false &&
                number(json, "window_start_ms", 0, source.durationMs - 1) == source.startMs &&
                number(json, "window_end_ms", 1, source.durationMs) == source.endMs) { "notation_identity" }
            val common = "schema source_id item_id audio_revision window_start_ms window_end_ms playback_qualified state available"
            val provenance = "duration_ms profile window_sha256 cue_count"
            if (local) {
                require(json.opt("job_id") == source.jobId && json.opt("profile") == source.profile &&
                    number(json, "duration_ms", 1, 360_000_000L) == source.durationMs &&
                    digest(json, "window_sha256") == source.windowSha256 &&
                    number(json, "cue_count", 0, 5000) == source.cues.size.toLong()) { "notation_window_binding" }
                if (json.opt("state") == "pending") {
                    keys(json, "$common job_id $provenance")
                    require(json.opt("available") == false)
                    return null
                }
                keys(json, "$common job_id $provenance candidate_id policy render_qualified edition_verified annotations images")
            } else {
                if (json.opt("state") == "unavailable") {
                    keys(json, common)
                    require(json.opt("available") == false)
                    return null
                }
                keys(json, "$common candidate_id $provenance transcript_sha256 policy render_qualified edition_verified annotations images")
            }
            val state = if (local) "local_preview" else "staged_preview"
            require(json.opt("state") == state && json.opt("render_qualified") == false &&
                json.opt("edition_verified") == false && json.opt("profile") == source.profile &&
                number(json, "duration_ms", 1, 360_000_000L) == source.durationMs &&
                digest(json, "window_sha256") == source.windowSha256 &&
                number(json, "cue_count", 0, 5000) == source.cues.size.toLong()) { "notation_window_binding" }
            val policy = json.getJSONObject("policy")
            keys(policy, "recognition latex narration renderer")
            val version = Triple(policy.opt("recognition"), policy.opt("latex"), policy.opt("narration"))
            val policyIndex = NOTATION_POLICIES.indexOf(version)
            require(policyIndex >= 0 && (!local || policyIndex >= 9)) { "notation_policy" }
            val rules = setOf("literal_expression", "mass_energy_recitation") +
                if (policyIndex >= 1) setOf("named_math_symbol") else emptySet()
            val renderer = policy.getJSONObject("renderer")
            keys(renderer, "policy lock_sha256 worker_sha256")
            require(renderer.opt("policy") == "explicit-notation-transparent-f5f5f5/v1") { "notation_renderer" }
            digest(renderer, "lock_sha256")
            digest(renderer, "worker_sha256")
            val images = linkedMapOf<String, BooksVisualImage>()
            val imageRows = json.getJSONArray("images")
            val rows = json.getJSONArray("annotations")
            val countLimit = if (local) 128 else MAX_COUNT
            require(imageRows.length() <= countLimit && rows.length() <= countLimit &&
                json.opt("available") == (rows.length() > 0))
            var previousDigest = ""
            var total = 0L
            for (i in 0 until imageRows.length()) {
                val image = imageRows.getJSONObject(i)
                keys(image, "png_sha256 width height size")
                val key = digest(image, "png_sha256")
                require(key > previousDigest)
                previousDigest = key
                val metadata = BooksVisualImage(key, number(image, "width", 1, 1024).toInt(),
                    number(image, "height", 1, 600).toInt(),
                    number(image, "size", 1, BooksVisualManifest.MAX_PNG_BYTES.toLong()).toInt())
                total += metadata.size
                require(total <= 16L * 1024 * 1024)
                images[key] = metadata
            }
            val annotations = ArrayList<BooksNotationAnnotation>()
            val references = HashSet<String>()
            var previousIndex = -1
            var previousCue = -1
            var previousEnd = 0
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                keys(row, "annotation_index start_ms end_ms spans png_sha256 rule")
                val index = number(row, "annotation_index", 0, (MAX_COUNT - 1).toLong()).toInt()
                val key = digest(row, "png_sha256")
                require(index > previousIndex && (!local || index == i) && key in images &&
                    row.opt("rule") in rules) { "notation_annotation" }
                previousIndex = index
                references.add(key)
                val spanRows = row.getJSONArray("spans")
                require(spanRows.length() in 1..3)
                val spans = ArrayList<BooksNotationSpan>()
                for (j in 0 until spanRows.length()) {
                    val span = spanRows.getJSONObject(j)
                    keys(span, "cue_index start end start_ms end_ms source_text")
                    val cueIndex = number(span, "cue_index", 0, (source.cues.size - 1).toLong()).toInt()
                    val cue = source.cues[cueIndex]
                    val count = cue.text.codePointCount(0, cue.text.length).toLong()
                    val start = number(span, "start", 0, count - 1).toInt()
                    val end = number(span, "end", (start + 1).toLong(), count).toInt()
                    val from = cue.text.offsetByCodePoints(0, start)
                    val to = cue.text.offsetByCodePoints(0, end)
                    val text = span.get("source_text") as? String ?: throw IllegalArgumentException("Invalid notation source")
                    require(text == cue.text.substring(from, to) && text.trim(' ', '\t') == text &&
                        number(span, "start_ms", source.startMs, source.endMs - 1) == cue.startMs &&
                        number(span, "end_ms", cue.startMs + 1, source.endMs) == cue.endMs &&
                        (cueIndex > previousCue || cueIndex == previousCue && from >= previousEnd)) { "notation_span_binding" }
                    if (j > 0) {
                        val last = spans.last()
                        require(cueIndex == last.cueIndex + 1 && cue.startMs - last.endMs in 0L..1000L &&
                            cue.text.substring(0, from).trim(' ', '\t').isEmpty()) { "notation_span_join" }
                    }
                    if (j + 1 < spanRows.length()) {
                        require(cue.text.substring(to).trim(' ', '\t').isEmpty() &&
                            cue.text.trimEnd().last() !in ".!?;…") { "notation_span_join" }
                    }
                    previousCue = cueIndex
                    previousEnd = to
                    spans.add(BooksNotationSpan(cueIndex, from, to, cue.startMs, cue.endMs, text))
                }
                val start = number(row, "start_ms", source.startMs, source.endMs - 1)
                val end = number(row, "end_ms", start + 1, source.endMs)
                require(start == spans.first().startMs && end == spans.last().endMs &&
                    (spans.size == 1 || end - start <= 30_000))
                annotations.add(BooksNotationAnnotation(index, key, start, end, Collections.unmodifiableList(spans)))
            }
            require(references == images.keys) { "notation_image_refs" }
            return BooksNotationManifest(source, digest(json, "candidate_id"),
                if (local) null else digest(json, "transcript_sha256"),
                Collections.unmodifiableList(annotations), Collections.unmodifiableMap(images), local)
        }
    }
}
