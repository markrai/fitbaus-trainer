// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host.books

import org.json.JSONObject
import java.io.InterruptedIOException

internal enum class BooksStemRelevance(val key: String) {
    HIGH("high"),
    UNCERTAIN("uncertain"),
    VERY_LOW("very_low");

    companion object {
        const val MAX_BYTES = 4096
        private const val POLICY = "fitbaus.stem-relevance/v1"
        private val recognitionPolicy = listOf("explicit-notation-v9", "explicit-ast-latex-v8",
            "explicit-narration-v10", "known-neighbors-or-withhold-edge/v1")
        private val fields = ("schema policy recognition_policy job_id source_id item_id audio_revision profile " +
            "window_sha256 duration_ms classification observed_windows observed_ms negative_eligible_ms " +
            "strong_count weak_count math_windows strong_windows english_declared").split(' ').toSet()

        private fun number(json: JSONObject, key: String, max: Long): Long {
            val value = json.get(key)
            require(value is Int || value is Long)
            return (value as Number).toLong().also { require(it in 0..max) }
        }

        fun parse(body: String, source: BooksNotationSource): BooksStemRelevance {
            require(body.length in 1..MAX_BYTES && source.jobId != null)
            val json = JSONObject(body)
            require(json.keys().asSequence().toSet() == fields)
            require(json.opt("schema") == POLICY && json.opt("policy") == POLICY &&
                json.opt("job_id") == source.jobId && json.opt("source_id") == source.sourceId &&
                json.opt("item_id") == source.itemId && json.opt("audio_revision") == source.revision &&
                json.opt("profile") == source.profile && json.opt("window_sha256") == source.windowSha256 &&
                number(json, "duration_ms", 360_000_000L) == source.durationMs)
            val policies = json.getJSONArray("recognition_policy")
            require(policies.length() == recognitionPolicy.size &&
                recognitionPolicy.indices.all { policies.opt(it) == recognitionPolicy[it] })
            val maxWindows = (source.durationMs + RemoteBooksTranscript.WINDOW_MS - 1) / RemoteBooksTranscript.WINDOW_MS
            val observed = number(json, "observed_windows", maxWindows)
            val coverage = number(json, "observed_ms", source.durationMs)
            val negative = number(json, "negative_eligible_ms", coverage)
            val strong = number(json, "strong_count", observed * 1_048_576L)
            val weak = number(json, "weak_count", observed * 1_048_576L)
            val mathWindows = number(json, "math_windows", observed)
            val strongWindows = number(json, "strong_windows", mathWindows)
            val english = json.get("english_declared")
            require(english is Boolean && strong + weak <= observed * 1_048_576L &&
                mathWindows <= strong + weak && strongWindows <= strong &&
                (strong == 0L) == (strongWindows == 0L) &&
                (strong + weak == 0L) == (mathWindows == 0L) &&
                (observed == 0L) == (coverage == 0L) &&
                coverage <= observed * RemoteBooksTranscript.WINDOW_MS &&
                coverage >= (observed - 1).coerceAtLeast(0) * RemoteBooksTranscript.WINDOW_MS)
            val value = values().firstOrNull { it.key == json.opt("classification") }
                ?: throw IllegalArgumentException("Unknown STEM relevance")
            when (value) {
                HIGH -> require(strong + weak >= 8 && mathWindows >= 3 && strongWindows >= 2)
                VERY_LOW -> require(english && strong == 0L && weak <= 2 && observed >= 3 &&
                    negative * 100 >= source.durationMs * 80)
                UNCERTAIN -> Unit
            }
            return value
        }
    }
}

internal class RemoteBooksStemRelevance(
    private val transcriber: TranscriberConnection,
    private val books: BooksConnection,
    private val http: TranscriberHttp = TranscriberHttp { url, headers, _ ->
        BooksUrlConnectionHttp(readTimeoutMs = 2500, maxResponseBytes = BooksStemRelevance.MAX_BYTES,
            connectTimeoutMs = 1500).getWithHeaders(url, headers)
    },
    private val current: () -> Boolean,
) {
    init {
        require(books.server.isCleartext || !transcriber.address.startsWith("http://", ignoreCase = true))
    }

    private fun checkCurrent() {
        if (Thread.currentThread().isInterrupted || !current())
            throw InterruptedIOException("STEM relevance session changed")
    }

    fun load(window: RemoteBooksWindow): BooksStemRelevance? {
        val source = window.notationSource ?: return null
        val jobId = source.jobId ?: return null
        if (!window.stemRelevanceAvailable) return null
        checkCurrent()
        val headers = mapOf("Authorization" to "Bearer ${transcriber.token}",
            "X-Audiobookshelf-Token" to books.session.credentials().accessToken)
        val response = http.request(transcriber.address + "/v1/jobs/$jobId/stem-relevance/${source.windowSha256}",
            headers, null)
        checkCurrent()
        if (response.status != 200) return null
        return BooksStemRelevance.parse(response.body, source)
    }
}
