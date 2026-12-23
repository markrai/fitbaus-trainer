package com.fitbaus.bikebridge.host.books

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import kotlin.math.abs

internal data class RemoteBooksWindow(
    val startMs: Long,
    val endMs: Long,
    val revision: String,
    val transcript: BooksTranscript,
    val summaryAvailable: Boolean = false,
    val sectionPlanAvailable: Boolean = false,
    val recapAvailable: Boolean = false,
    val cumulativeRecapMaxPositionMs: Long? = null,
    val diagramAvailable: Boolean = false,
    val conceptAvailable: Boolean = false,
    val narrationModel: BooksNarrationModel = BooksNarrationModel.UNKNOWN,
    val visualPreviewAvailable: Boolean = false,
    val notationSource: BooksNotationSource? = null,
    val stemRelevanceAvailable: Boolean = false,
    val sourceBinding: String? = null,
    val passageBounds: Map<BooksCue, BooksCue> = emptyMap(),
) {
    fun presentationCue(cue: BooksCue): BooksCue =
        if (sourceBinding != null) passageBounds[cue] ?: cue else cue
}

internal fun interface TranscriberHttp {
    fun request(url: String, headers: Map<String, String>, body: String?): BooksHttpResponse
}

internal class PublishedSourceUnavailable : IOException("Original EPUB source unavailable")
internal class BooksAudioRevisionChanged : IOException("Audiobook changed; reopen Read Along")

internal class RemoteBooksTranscript(
    private val transcriber: TranscriberConnection,
    private val books: BooksConnection,
    private val http: TranscriberHttp = TranscriberHttp { url, headers, body ->
        val client = BooksUrlConnectionHttp(readConflictBody = true, readErrorBody = true)
        if (body == null) client.getWithHeaders(url, headers) else client.post(url, headers, body)
    },
    private val pause: () -> Unit = { Thread.sleep(2000) },
) {
    init {
        require(books.server.isCleartext || !transcriber.address.startsWith("http://", ignoreCase = true)) {
            "Use HTTPS for the transcriber when Audiobookshelf uses HTTPS."
        }
    }

    fun load(itemId: String, playback: BooksPlaybackSession, positionMs: Long, expectedRevision: String?, retry: Boolean,
             expectedSourceBinding: String? = null): RemoteBooksWindow =
        requireNotNull(loadWindow(itemId, playback, positionMs, expectedRevision, retry, expectedSourceBinding, false))

    fun probeSource(itemId: String, playback: BooksPlaybackSession, positionMs: Long, expectedRevision: String?,
                    expectedSourceBinding: String?): RemoteBooksWindow? =
        loadWindow(itemId, playback, positionMs, expectedRevision, false, expectedSourceBinding, true)

    private fun loadWindow(itemId: String, playback: BooksPlaybackSession, positionMs: Long,
                           expectedRevision: String?, retry: Boolean, expectedSourceBinding: String?,
                           sourceOnly: Boolean): RemoteBooksWindow? {
        require(BooksIdentifier.isValid(itemId))
        val capabilities = transcriber.test(BooksHttp { url, token ->
            http.request(url, mapOf("Authorization" to "Bearer $token"), null)
        })
        requireMatchingSource(capabilities.sourceUrl)
        if (capabilities.sourceId == null || capabilities.maxWindowMs < WINDOW_MS)
            throw IOException("Transcriber not ready or incompatible window size")
        if (!capabilities.narratorSourceApi) {
            if (expectedSourceBinding != null) throw PublishedSourceUnavailable()
            if (sourceOnly) return null
            if (!capabilities.ready) throw IOException("Transcriber not ready")
        }
        val sourceId = requireNotNull(capabilities.sourceId)
        val manifest = request("/v1/items/$itemId/manifest")
        require(manifest.getString("source_id") == sourceId && manifest.getString("item_id") == itemId)
        val revision = manifest.getString("audio_revision")
        require(revision.matches(Regex("[0-9a-f]{64}")))
        if (expectedRevision != null && expectedRevision != revision) throw BooksAudioRevisionChanged()
        val duration = integer(manifest, "duration_ms")
        require(duration in 1..BooksTranscript.MAX_TIME_MS && abs(duration - playback.durationMs) <= 1000)
        val tracks = manifest.getJSONArray("tracks")
        require(tracks.length() == playback.tracks.size)
        for (index in playback.tracks.indices) {
            val track = tracks.getJSONObject(index)
            val local = playback.tracks[index]
            require(track.getString("file_id") == local.url.substringAfterLast('/'))
            require(abs(integer(track, "offset_ms") - local.offsetMs) <= 1000)
            require(abs(integer(track, "duration_ms") - local.durationMs) <= 1000)
        }
        val start = windowStart(positionMs, playback.durationMs)
        require(start < duration)
        val end = minOf(start + WINDOW_MS, duration)
        if (capabilities.narratorSourceApi) {
            val published = try {
                request("/v1/items/$itemId/narrator-source/$revision/$start/$end")
            } catch (_: NarratorSourceUnavailable) {
                null
            }
            if (published != null) {
                require(published.opt("schema") == "fitbaus.narrator-published-source/v1" &&
                    published.opt("state") == "published" &&
                    published.opt("publication_authorized") == true &&
                    published.opt("text_basis") == "intended-source-text")
                val binding = published.opt("binding_sha256") as? String
                require(binding != null && binding.matches(Regex("[0-9a-f]{64}")))
                val transcript = parseWindow(published.getJSONObject("window"), sourceId, itemId, revision, start, end)
                val passageBounds = parsePassageBounds(published, transcript, start, end, duration)
                return RemoteBooksWindow(start, end, revision, transcript,
                    narrationModel = BooksNarrationModel.ORIGINAL_EPUB, sourceBinding = binding,
                    passageBounds = passageBounds)
            }
        }
        if (expectedSourceBinding != null) throw PublishedSourceUnavailable()
        if (sourceOnly) return null
        if (!capabilities.ready) throw IOException("Transcriber not ready")
        val body = JSONObject().put("source_id", sourceId).put("item_id", itemId)
            .put("audio_revision", revision).put("start_ms", start).put("end_ms", end).put("retry", retry)
        val submitted = request("/v1/jobs", body.toString())
        var jobId = submitted.getString("job_id")
        require(jobId.matches(Regex("[0-9a-f]{64}")))
        fun validateJob(job: JSONObject, expectedId: String = jobId) {
            require(job.getString("job_id") == expectedId && job.getString("source_id") == sourceId &&
                job.getString("item_id") == itemId && job.getString("audio_revision") == revision &&
                integer(job, "start_ms") == start && integer(job, "end_ms") == end)
        }
        val deadline = System.nanoTime() + 120_000_000_000L
        var job = submitted
        var resubmitted = false
        var supersessionRecoveries = 0
        val seenIds = mutableSetOf(jobId)
        lateinit var result: JSONObject
        while (true) {
            try {
                while (true) {
                    validateJob(job)
                    when (job.getString("state")) {
                        "ready" -> break
                        "failed" -> throw IOException("Transcription failed; tap Reload to retry")
                        "queued", "running" -> Unit
                        else -> throw IOException("Invalid transcription job state")
                    }
                    if (System.nanoTime() >= deadline) throw IOException("Transcription is taking longer than expected; tap Reload")
                    pause()
                    job = if (!resubmitted && job.optString("dispatch") == "awaiting_credentials") {
                        resubmitted = true
                        val replacement = request("/v1/jobs", body.toString())
                        val replacementId = replacement.getString("job_id")
                        if (replacementId != jobId) {
                            require(replacementId.matches(Regex("[0-9a-f]{64}")))
                            require(replacement.getString("state") == "ready" && replacement.opt("prepared") == true)
                            validateJob(replacement, replacementId)
                            require(seenIds.add(replacementId))
                            jobId = replacementId
                        }
                        replacement
                    } else request("/v1/jobs/$jobId")
                }
                result = request("/v1/jobs/$jobId/transcript")
                break
            } catch (_: TranscriptSuperseded) {
                if (supersessionRecoveries >= MAX_SUPERSESSION_RECOVERIES || System.nanoTime() >= deadline) {
                    throw IOException("Transcript changed repeatedly; tap Reload")
                }
                supersessionRecoveries++
                val replacement = request("/v1/jobs", JSONObject(body.toString()).put("retry", false).toString())
                val replacementId = replacement.getString("job_id")
                require(replacementId.matches(Regex("[0-9a-f]{64}")))
                validateJob(replacement, replacementId)
                require(replacement.getString("state") == "ready" && replacement.opt("prepared") == true)
                require(seenIds.add(replacementId))
                jobId = replacementId
                job = replacement
            }
        }
        val transcript = parseWindow(result, sourceId, itemId, revision, start, end)
        val profile = job.opt("profile") as? String
        val model = BooksNarrationModel.fromProfile(profile, job.opt("prepared") == true)
        val stagedNotation = capabilities.notationPreviewApi && model == BooksNarrationModel.LARGE_V3
        val jobNotation = capabilities.jobNotationPreviewApi && model in setOf(
            BooksNarrationModel.TINY, BooksNarrationModel.BASE, BooksNarrationModel.SMALL, BooksNarrationModel.LARGE_V3)
        val notation = if ((stagedNotation || jobNotation) && profile != null) {
            try {
                BooksNotationSource(sourceId, itemId, revision, profile, duration, start, end, transcript,
                    jobId = jobId.takeIf { jobNotation })
            } catch (error: IllegalArgumentException) {
                BooksNotationDiagnostics.report("source_rejected window=$start reason=${BooksNotationDiagnostics.failure(error)}")
                null
            }
        } else null
        BooksNotationDiagnostics.report("source window=$start model=${model.name} prepared=${job.opt("prepared") == true} " +
            "staged_api=${capabilities.notationPreviewApi} local_api=${capabilities.jobNotationPreviewApi} " +
            "bound=${notation != null} cues=${transcript.overlappingCues(start, end).size}")
        return RemoteBooksWindow(start, end, revision, transcript,
            capabilities.summaryApi && capabilities.summaryProvider != null, capabilities.sectionPlanApi,
            capabilities.recapApi && capabilities.summaryProvider != null,
            capabilities.cumulativeRecapMaxPositionMs.takeIf { capabilities.summaryProvider != null },
            capabilities.summaryDiagramApi && capabilities.summaryProvider != null && capabilities.summaryApi,
            capabilities.summaryConceptApi && capabilities.summaryProvider != null && capabilities.summaryApi,
            model, capabilities.visualPreviewApi, notation,
            capabilities.stemRelevanceApi && notation?.jobId != null)
    }

    private fun parsePassageBounds(published: JSONObject, transcript: BooksTranscript, start: Long, end: Long,
                                   duration: Long): Map<BooksCue, BooksCue> {
        if (!published.has("passage_bounds")) return emptyMap()
        val rows = published.opt("passage_bounds")
        require(rows is JSONArray && rows.length() <= 2)
        val cues = transcript.overlappingCues(start, end)
        val bounds = linkedMapOf<BooksCue, BooksCue>()
        var previousIndex = -1L
        for (index in 0 until rows.length()) {
            val row = rows.opt(index)
            require(row is JSONObject && row.length() == 3 &&
                row.has("cue_index") && row.has("start_ms") && row.has("end_ms"))
            val cueIndex = integer(row, "cue_index")
            require(cueIndex > previousIndex && cueIndex >= 0 && cueIndex < cues.size)
            val cue = cues[cueIndex.toInt()]
            val first = integer(row, "start_ms")
            val last = integer(row, "end_ms")
            require(first >= 0 && last <= duration && first < last &&
                (first < start || last > end) &&
                maxOf(first, start) == cue.startMs && minOf(last, end) == cue.endMs)
            bounds[cue] = BooksCue(first, last, cue.text)
            previousIndex = cueIndex
        }
        return bounds
    }

    private fun parseWindow(result: JSONObject, sourceId: String, itemId: String, revision: String,
                            start: Long, end: Long): BooksTranscript {
        require(result.getString("schema") == "fitbaus.transcript/v1" &&
            result.getString("source_id") == sourceId && result.getString("item_id") == itemId &&
            result.getString("audio_revision") == revision)
        val coverage = result.getJSONObject("coverage")
        require(integer(coverage, "start_ms") == start && integer(coverage, "end_ms") == end)
        val rows = result.getJSONArray("cues")
        require(rows.length() <= 5000)
        val cues = (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            val text = row.get("text")
            require(text is String)
            val cue = BooksCue(integer(row, "start_ms"), integer(row, "end_ms"), text)
            require(cue.startMs >= start && cue.endMs <= end)
            cue
        }
        return BooksTranscript(cues, allowEmpty = true)
    }

    private fun requireMatchingSource(sourceUrl: String?) {
        if (sourceUrl == null || sourceUrl.trimEnd('/') != books.address.trimEnd('/')) {
            throw IOException("Transcriber Audiobookshelf source differs or is not advertised; check server version and Settings")
        }
    }

    private class NarratorSourceUnavailable : IOException("Original EPUB unavailable")

    private class TranscriptSuperseded : IOException("Superior transcript available")

    private fun request(path: String, body: String? = null): JSONObject = books.session.authorized { sourceToken ->
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Transcript request cancelled")
        val headers = mapOf("Authorization" to "Bearer ${transcriber.token}", "X-Audiobookshelf-Token" to sourceToken)
        val response = http.request(transcriber.address + path, headers, body)
        if (response.status == 401) {
            val check = http.request(transcriber.address + "/v1/capabilities",
                mapOf("Authorization" to "Bearer ${transcriber.token}"), null)
            if (check.status != 200) throw IOException("Transcriber connection rejected; check Settings")
            requireMatchingSource(JSONObject(check.body).optString("source_url", "").takeIf { it.isNotBlank() })
            throw BooksHttpFailure(401)
        }
        if (response.status == 404 && path.contains("/narrator-source/") && response.body.length in 1..4096 &&
            runCatching { JSONObject(response.body).opt("error") == "narrator_source_unavailable" }.getOrDefault(false)) {
            throw NarratorSourceUnavailable()
        }
        if (response.status == 409 && path.startsWith("/v1/jobs/") && response.body.length in 1..4096 &&
            runCatching { JSONObject(response.body).opt("error") == "superior_transcript_available" }.getOrDefault(false)) {
            throw TranscriptSuperseded()
        }
        if (response.status !in 200..299) throw IOException("Transcriber request failed (HTTP ${response.status})")
        JSONObject(response.body)
    }

    companion object {
        const val WINDOW_MS = 300_000L
        private const val MAX_SUPERSESSION_RECOVERIES = 3

        fun windowStart(positionMs: Long, durationMs: Long): Long {
            require(durationMs > 0)
            return positionMs.coerceIn(0, durationMs - 1) / WINDOW_MS * WINDOW_MS
        }

        private fun integer(json: JSONObject, key: String): Long {
            val value = json.get(key)
            require(value is Int || value is Long)
            return (value as Number).toLong()
        }
    }
}
