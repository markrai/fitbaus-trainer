// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host.books

import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.InterruptedIOException

class RemoteBooksStemRelevanceTest {
    private val paired = TranscriberConnection("http://192.168.1.193:8765", "c".repeat(43))
    private val books = BooksConnection("http://192.168.1.193:13378", "source-token")
    private val profile = "faster-whisper-1.2.1-tiny-int8-${"a".repeat(40)}-segments-v1:en"
    private val transcript = BooksTranscript(listOf(BooksCue(1000, 3000, "Narration")))
    private val source = BooksNotationSource("home", "book", "a".repeat(64), profile, 1_200_000,
        0, 300_000, transcript, "b".repeat(64))
    private val window = RemoteBooksWindow(0, 300_000, source.revision, transcript,
        notationSource = source, stemRelevanceAvailable = true)

    private fun response(kind: String = "high"): JSONObject {
        val high = kind == "high"
        val low = kind == "very_low"
        return JSONObject()
            .put("schema", "fitbaus.stem-relevance/v1").put("policy", "fitbaus.stem-relevance/v1")
            .put("recognition_policy", JSONArray(listOf("explicit-notation-v9", "explicit-ast-latex-v8",
                "explicit-narration-v10", "known-neighbors-or-withhold-edge/v1")))
            .put("job_id", source.jobId).put("source_id", source.sourceId).put("item_id", source.itemId)
            .put("audio_revision", source.revision).put("profile", source.profile)
            .put("window_sha256", source.windowSha256).put("duration_ms", source.durationMs)
            .put("classification", kind).put("observed_windows", if (high || low) 4 else 0)
            .put("observed_ms", if (high || low) source.durationMs else 0)
            .put("negative_eligible_ms", if (low) source.durationMs else 0)
            .put("strong_count", if (high) 8 else 0).put("weak_count", 0)
            .put("math_windows", if (high) 3 else 0).put("strong_windows", if (high) 2 else 0)
            .put("english_declared", low)
    }

    @Test
    fun acceptsAllThreeStrictlyBoundRecommendations() {
        for (value in BooksStemRelevance.values()) {
            assertEquals(value, BooksStemRelevance.parse(response(value.key).toString(), source))
        }
    }

    @Test
    fun rejectsChangedIdentityUnknownPolicyAndMalformedEvidence() {
        val invalid = listOf(
            response().put("job_id", "d".repeat(64)), response().put("source_id", "other"),
            response().put("item_id", "other"), response().put("audio_revision", "d".repeat(64)),
            response().put("profile", "other"), response().put("window_sha256", "d".repeat(64)),
            response().put("duration_ms", source.durationMs + 1),
            response().put("schema", "future"), response().put("policy", "future"),
            response().put("recognition_policy", JSONArray(listOf("future"))),
            response().put("classification", "other"), response().put("strong_count", "8"),
            response().put("observed_windows", 5), response().put("strong_count", 7),
            response().put("strong_windows", 1), response().put("math_windows", 2),
            response("very_low").put("english_declared", false),
            response("very_low").put("negative_eligible_ms", 1000),
            response("very_low").put("weak_count", 3).put("math_windows", 1),
            response().put("extra", true),
        )
        for (value in invalid) {
            assertThrows(IllegalArgumentException::class.java) {
                BooksStemRelevance.parse(value.toString(), source)
            }
        }
    }

    @Test
    fun sendsBothCredentialsOnlyForSupportedJobAndDoesNotRetryErrors() {
        var calls = 0
        var status = 200
        val client = RemoteBooksStemRelevance(paired, books, TranscriberHttp { url, headers, body ->
            calls++
            assertEquals(paired.address + "/v1/jobs/${source.jobId}/stem-relevance/${source.windowSha256}", url)
            assertEquals(mapOf("Authorization" to "Bearer ${paired.token}",
                "X-Audiobookshelf-Token" to "source-token"), headers)
            assertNull(body)
            BooksHttpResponse(status, response().toString())
        }, current = { true })
        assertNull(client.load(window.copy(stemRelevanceAvailable = false)))
        assertNull(client.load(window.copy(notationSource = null)))
        assertEquals(0, calls)
        assertEquals(BooksStemRelevance.HIGH, client.load(window))
        for (failure in listOf(401, 403, 404, 409, 429, 503)) {
            status = failure
            assertNull(client.load(window))
        }
        assertEquals(7, calls)
    }

    @Test
    fun rejectsChangedSessionBeforeAndAfterRequestAndTransportDowngrade() {
        var current = false
        var calls = 0
        val client = RemoteBooksStemRelevance(paired, books, TranscriberHttp { _, _, _ ->
            calls++
            current = false
            BooksHttpResponse(200, response().toString())
        }, current = { current })
        assertThrows(InterruptedIOException::class.java) { client.load(window) }
        assertEquals(0, calls)
        current = true
        assertThrows(InterruptedIOException::class.java) { client.load(window) }
        assertEquals(1, calls)
        assertThrows(IllegalArgumentException::class.java) {
            RemoteBooksStemRelevance(paired, BooksConnection("https://books.example", "source-token"), current = { true })
        }
    }
}
