package com.fitbaus.bikebridge.host.books

import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.IOException

class RemoteBooksTranscriptTest {
    private val revision = "a".repeat(64)
    private val jobId = "b".repeat(64)
    private val token = "c".repeat(43)
    private val paired = TranscriberConnection("http://192.168.1.193:8765", token)
    private val books = BooksConnection("http://192.168.1.193:13378", "source-token")
    private val playback = BooksPlaybackSession("session", listOf(
        BooksAudioTrack("http://192.168.1.193:13378/api/items/book/file/123", 0, 650000)
    ), emptyList(), 0)
    private val capabilities = """{"api_version":1,"transcript_schema":"fitbaus.transcript/v1","job_api":true,"source_configured":true,"source_id":"home","source_url":"http://192.168.1.193:13378","transcription":true,"engine_ready":true,"max_window_ms":300000}"""
    private val identity = JSONObject().put("source_id", "home").put("item_id", "book").put("audio_revision", revision)
    private val manifest = JSONObject(identity.toString()).put("duration_ms", 650000)
        .put("tracks", org.json.JSONArray().put(JSONObject().put("file_id", "123").put("offset_ms", 0).put("duration_ms", 650000)))
    private val job = JSONObject(identity.toString()).put("job_id", jobId).put("start_ms", 300000).put("end_ms", 600000)
    private val result = JSONObject(identity.toString()).put("schema", "fitbaus.transcript/v1")
        .put("coverage", JSONObject().put("start_ms", 300000).put("end_ms", 600000))
        .put("cues", org.json.JSONArray().put(JSONObject().put("start_ms", 301000).put("end_ms", 303000).put("text", "Narration")))

    private fun client(transcript: JSONObject = result, metadata: JSONObject = manifest, failed: Boolean = false,
                       capabilityBody: String = capabilities, jobMetadata: JSONObject = job): RemoteBooksTranscript =
        RemoteBooksTranscript(paired, books, TranscriberHttp { url, headers, body ->
            assertEquals("Bearer $token", headers["Authorization"])
            if (url.endsWith("/v1/capabilities")) {
                assertEquals(null, headers["X-Audiobookshelf-Token"])
                BooksHttpResponse(200, capabilityBody)
            } else {
                assertEquals("source-token", headers["X-Audiobookshelf-Token"])
                when {
                    url.endsWith("/manifest") -> BooksHttpResponse(200, metadata.toString())
                    url.endsWith("/v1/jobs") -> {
                        val submitted = JSONObject(requireNotNull(body))
                        assertEquals(300000L, submitted.getLong("start_ms"))
                        assertEquals(600000L, submitted.getLong("end_ms"))
                        assertEquals(revision, submitted.getString("audio_revision"))
                        BooksHttpResponse(202, JSONObject(jobMetadata.toString()).put("state", "queued").toString())
                    }
                    url.endsWith("/transcript") -> BooksHttpResponse(200, transcript.toString())
                    else -> {
                        assertEquals(paired.address + "/v1/jobs/" + jobId, url)
                        BooksHttpResponse(200, JSONObject(jobMetadata.toString()).put("state", if (failed) "failed" else "ready").toString())
                    }
                }
            }
        }, pause = {})

    @Test
    fun alignsWindowsAndUsesActualPlaybackPosition() {
        assertEquals(0L, RemoteBooksTranscript.windowStart(299999, 650000))
        assertEquals(300000L, RemoteBooksTranscript.windowStart(300000, 650000))
        assertEquals(600000L, RemoteBooksTranscript.windowStart(650000, 650000))
        val window = client().load("book", playback, 301500, null, false)
        assertEquals(revision, window.revision)
        assertEquals(BooksNarrationModel.UNKNOWN, window.narrationModel)
        assertEquals("Narration", window.transcript.cueAt(301500)?.text)
        assertNull(window.transcript.cueAt(303000))
    }

    @Test
    fun readyJobDeterminesNarrationModel() {
        val revisionHash = "a".repeat(40)
        val heavy = "faster-whisper-1.2.1-large-v3-fp16-$revisionHash-beam5-segments-v1:auto"
        val metadata = JSONObject(job.toString()).put("profile", heavy).put("prepared", true)
        assertEquals(BooksNarrationModel.LARGE_V3,
            client(jobMetadata = metadata).load("book", playback, 301500, null, false).narrationModel)
        metadata.put("prepared", false)
        assertEquals(BooksNarrationModel.UNKNOWN,
            client(jobMetadata = metadata).load("book", playback, 301500, null, false).narrationModel)
        for ((name, model) in listOf("tiny" to BooksNarrationModel.TINY, "base" to BooksNarrationModel.BASE,
            "small" to BooksNarrationModel.SMALL)) {
            metadata.put("profile", "faster-whisper-1.2.1-$name-int8-$revisionHash-segments-v1:en")
            assertEquals(model, client(jobMetadata = metadata).load("book", playback, 301500, null, false).narrationModel)
        }
        metadata.put("profile", "future-model")
        assertEquals(BooksNarrationModel.UNKNOWN,
            client(jobMetadata = metadata).load("book", playback, 301500, null, false).narrationModel)
    }

    @Test
    fun notationSourceRequiresAdvertisedJobSupportForCpuModels() {
        val caps = JSONObject(capabilities).put("job_notation_preview_api", true).toString()
        val legacy = JSONObject(capabilities).put("notation_preview_api", true).toString()
        for (name in listOf("tiny", "base", "small")) {
            val profile = "faster-whisper-1.2.1-$name-int8-${"a".repeat(40)}-segments-v1:en"
            val metadata = JSONObject(job.toString()).put("profile", profile).put("prepared", name != "tiny")
            val source = requireNotNull(client(capabilityBody = caps, jobMetadata = metadata)
                .load("book", playback, 301500, null, false).notationSource)
            assertEquals(jobId, source.jobId)
            assertEquals(profile, source.profile)
            assertFalse(source.stagedEligible)
            assertNull(client(capabilityBody = legacy, jobMetadata = metadata)
                .load("book", playback, 301500, null, false).notationSource)
        }
        val heavy = JSONObject(job.toString()).put("prepared", true)
            .put("profile", "faster-whisper-1.2.1-large-v3-fp16-${"a".repeat(40)}-beam5-segments-v1:auto")
        val old = requireNotNull(client(capabilityBody = legacy, jobMetadata = heavy)
            .load("book", playback, 301500, null, false).notationSource)
        assertTrue(old.stagedEligible)
        assertNull(old.jobId)
    }

    @Test
    fun summaryAvailabilityRequiresBothApiAndSupportedProvider() {
        val configured = JSONObject(capabilities).put("summary_api", true).put("summary_provider",
            JSONObject().put("configured", true).put("protocol", "openai-chat/v1").put("model", "test-model"))
        assertTrue(client(capabilityBody = configured.toString()).load("book", playback, 301500, null, false).summaryAvailable)
        for (caps in listOf(
            JSONObject(capabilities),
            JSONObject(configured.toString()).put("summary_api", false),
            JSONObject(configured.toString()).put("summary_provider", JSONObject().put("configured", false)),
            JSONObject(configured.toString()).put("summary_provider", JSONObject().put("configured", true)
                .put("protocol", "unknown/v1").put("model", "test-model"))
        )) {
            val window = client(capabilityBody = caps.toString()).load("book", playback, 301500, null, false)
            assertFalse(window.summaryAvailable)
            assertEquals("Narration", window.transcript.cueAt(301500)?.text)
        }
    }

    @Test
    fun silenceIsAValidWindow() {
        val silent = JSONObject(result.toString()).put("cues", org.json.JSONArray())
        assertNull(client(silent).load("book", playback, 301500, null, false).transcript.cueAt(301500))
    }

    @Test
    fun mismatchesAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            client(JSONObject(result.toString()).put("item_id", "wrong")).load("book", playback, 301500, null, false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            client(metadata = JSONObject(manifest.toString()).put("duration_ms", 900000)).load("book", playback, 301500, null, false)
        }
        assertThrows(IOException::class.java) {
            client().load("book", playback, 301500, "d".repeat(64), false)
        }
        assertThrows(IOException::class.java) {
            client(failed = true).load("book", playback, 301500, null, false)
        }
    }

    @Test
    fun missingOrMismatchedSourceNeverReceivesSourceCredential() {
        for (caps in listOf(
            JSONObject(capabilities).apply { remove("source_url") },
            JSONObject(capabilities).put("source_url", "http://192.168.1.55:13378")
        )) {
            var calls = 0
            val client = RemoteBooksTranscript(paired, books, TranscriberHttp { url, headers, _ ->
                calls++
                assertEquals(paired.address + "/v1/capabilities", url)
                assertNull(headers["X-Audiobookshelf-Token"])
                BooksHttpResponse(200, caps.toString())
            }, pause = {})
            assertThrows(IOException::class.java) { client.load("book", playback, 301500, null, false) }
            assertEquals(1, calls)
        }
    }

    @Test
    fun recoveryAcceptsOnlyMatchingReadyPreparedReplacement() {
        val preparedId = "d".repeat(64)
        val prepared = JSONObject(job.toString()).put("job_id", preparedId).put("state", "ready").put("prepared", true)
        fun recovering(replacement: JSONObject): RemoteBooksTranscript {
            var submitted = false
            return RemoteBooksTranscript(paired, books, TranscriberHttp { url, _, _ ->
                when {
                    url.endsWith("/v1/capabilities") -> BooksHttpResponse(200, capabilities)
                    url.endsWith("/manifest") -> BooksHttpResponse(200, manifest.toString())
                    url.endsWith("/v1/jobs") -> {
                        if (submitted) BooksHttpResponse(200, replacement.toString())
                        else {
                            submitted = true
                            BooksHttpResponse(202, JSONObject(job.toString()).put("state", "queued").put("dispatch", "awaiting_credentials").toString())
                        }
                    }
                    url == paired.address + "/v1/jobs/$preparedId/transcript" -> BooksHttpResponse(200, result.toString())
                    else -> error("Unexpected recovery URL: $url")
                }
            }, pause = {})
        }
        assertEquals("Narration", recovering(prepared).load("book", playback, 301500, null, false).transcript.cueAt(301500)?.text)
        for (invalid in listOf(
            JSONObject(prepared.toString()).put("prepared", false),
            JSONObject(prepared.toString()).put("state", "queued"),
            JSONObject(prepared.toString()).put("item_id", "other"),
            JSONObject(prepared.toString()).put("audio_revision", "f".repeat(64)),
            JSONObject(prepared.toString()).put("end_ms", 599999),
            JSONObject(prepared.toString()).put("job_id", "not-an-id")
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                recovering(invalid).load("book", playback, 301500, null, false)
            }
        }
    }

    @Test
    fun preventsDowngradingSourceCredentialsToHttp() {
        assertThrows(IllegalArgumentException::class.java) {
            RemoteBooksTranscript(paired, BooksConnection("https://books.example", "source-token"))
        }
    }

    @Test
    fun relevanceAvailabilityRequiresNegotiatedCapabilityAndExactJobBoundNotationSource() {
        val metadata = JSONObject(job.toString()).put("profile",
            "faster-whisper-1.2.1-tiny-int8-${"a".repeat(40)}-segments-v1:en")
        val supported = JSONObject(capabilities).put("job_notation_preview_api", true).put("stem_relevance_api", true)
        assertTrue(client(capabilityBody = supported.toString(), jobMetadata = metadata)
            .load("book", playback, 301500, null, false).stemRelevanceAvailable)
        for (caps in listOf(JSONObject(supported.toString()).put("stem_relevance_api", false),
            JSONObject(supported.toString()).put("job_notation_preview_api", false),
            JSONObject(supported.toString()).put("stem_relevance_api", "true"))) {
            assertFalse(client(capabilityBody = caps.toString(), jobMetadata = metadata)
                .load("book", playback, 301500, null, false).stemRelevanceAvailable)
        }
        assertFalse(client(capabilityBody = supported.toString(), jobMetadata = JSONObject(job.toString()))
            .load("book", playback, 301500, null, false).stemRelevanceAvailable)
    }


    private val superiorId = "d".repeat(64)
    private val superiorProfile = "faster-whisper-1.2.1-large-v3-fp16-${"a".repeat(40)}-beam5-segments-v1:auto"

    private fun superiorJob(): JSONObject = JSONObject(job.toString()).put("job_id", superiorId)
        .put("state", "ready").put("prepared", true).put("profile", superiorProfile)

    private fun supersedingClient(
        conflictAtResult: Boolean,
        replacement: JSONObject = superiorJob(),
        conflict: String = """{"error":"superior_transcript_available"}""",
        requests: MutableList<String> = mutableListOf(),
        repeatConflict: Boolean = false,
    ): RemoteBooksTranscript {
        var submissions = 0
        return RemoteBooksTranscript(paired, books, TranscriberHttp { url, _, body ->
            val path = url.removePrefix(paired.address)
            requests.add(path)
            when (path) {
                "/v1/capabilities" -> BooksHttpResponse(200,
                    JSONObject(capabilities).put("job_notation_preview_api", true).toString())
                "/v1/items/book/manifest" -> BooksHttpResponse(200, manifest.toString())
                "/v1/jobs" -> {
                    val sent = JSONObject(requireNotNull(body))
                    assertEquals(identity.getString("source_id"), sent.getString("source_id"))
                    assertEquals("book", sent.getString("item_id"))
                    assertEquals(revision, sent.getString("audio_revision"))
                    assertEquals(300000L, sent.getLong("start_ms"))
                    assertEquals(600000L, sent.getLong("end_ms"))
                    assertEquals(submissions == 0, sent.getBoolean("retry"))
                    submissions++
                    if (submissions == 1) {
                        BooksHttpResponse(202, JSONObject(job.toString())
                            .put("state", if (conflictAtResult) "ready" else "running").toString())
                    } else BooksHttpResponse(200, replacement.toString())
                }
                "/v1/jobs/$jobId", "/v1/jobs/$jobId/transcript" -> BooksHttpResponse(409, conflict)
                "/v1/jobs/$superiorId/transcript" -> if (repeatConflict) BooksHttpResponse(409, conflict)
                    else BooksHttpResponse(200, JSONObject(result.toString()).put("cues",
                        org.json.JSONArray().put(JSONObject().put("start_ms", 301000)
                            .put("end_ms", 303000).put("text", "Superior narration"))).toString())
                else -> error("Unexpected request: $path")
            }
        }, pause = {})
    }

    @Test
    fun supersessionDuringPollingOrResultRetrievalReacquiresExactWindowWithoutRetryingOldModel() {
        for (conflictAtResult in listOf(false, true)) {
            val requests = mutableListOf<String>()
            val window = supersedingClient(conflictAtResult, requests = requests)
                .load("book", playback, 301500, revision, true)
            assertEquals("Superior narration", window.transcript.cueAt(301500)?.text)
            assertEquals(BooksNarrationModel.LARGE_V3, window.narrationModel)
            assertEquals(superiorId, window.notationSource?.jobId)
            assertEquals(superiorProfile, window.notationSource?.profile)
            assertEquals(2, requests.count { it == "/v1/jobs" })
            assertEquals(1, requests.count { it == if (conflictAtResult)
                "/v1/jobs/$jobId/transcript" else "/v1/jobs/$jobId" })
        }
    }

    @Test
    fun supersessionRejectsUnreadyMismatchedOrPreviouslySeenReplacement() {
        for (invalid in listOf(
            superiorJob().put("prepared", "true"),
            superiorJob().put("prepared", false),
            superiorJob().put("state", "queued"),
            superiorJob().put("source_id", "other"),
            superiorJob().put("item_id", "other"),
            superiorJob().put("audio_revision", "f".repeat(64)),
            superiorJob().put("start_ms", 300001),
            superiorJob().put("end_ms", 599999),
            superiorJob().put("job_id", jobId),
            superiorJob().put("job_id", "invalid")
        )) {
            val requests = mutableListOf<String>()
            assertThrows(IllegalArgumentException::class.java) {
                supersedingClient(true, invalid, requests = requests).load("book", playback, 301500, revision, true)
            }
            assertFalse(requests.contains("/v1/jobs/$superiorId/transcript"))
        }
    }

    @Test
    fun unrelatedOrMalformedConflictsNeverTriggerSupersessionRecovery() {
        for (body in listOf("""{"error":"stale_revision"}""", """{"error":"profile_changed"}""",
            """{"error":"job_not_ready"}""", """{"error":true}""", "", "invalid")) {
            val requests = mutableListOf<String>()
            assertThrows(IOException::class.java) {
                supersedingClient(true, conflict = body, requests = requests)
                    .load("book", playback, 301500, revision, true)
            }
            assertEquals(1, requests.count { it == "/v1/jobs" })
        }
    }

    @Test
    fun repeatedConflictCannotCycleBackToPreviouslySeenPreparedId() {
        val requests = mutableListOf<String>()
        assertThrows(IllegalArgumentException::class.java) {
            supersedingClient(true, requests = requests, repeatConflict = true)
                .load("book", playback, 301500, revision, true)
        }
        assertEquals(3, requests.count { it == "/v1/jobs" })
        assertEquals(1, requests.count { it == "/v1/jobs/$superiorId/transcript" })
    }

    @Test
    fun distinctSupersessionsShareFiniteRecoveryBudget() {
        val ids = listOf(jobId, "d".repeat(64), "e".repeat(64), "f".repeat(64))
        var submissions = 0
        var reads = 0
        val client = RemoteBooksTranscript(paired, books, TranscriberHttp { url, _, body ->
            when {
                url.endsWith("/v1/capabilities") -> BooksHttpResponse(200, capabilities)
                url.endsWith("/manifest") -> BooksHttpResponse(200, manifest.toString())
                url.endsWith("/v1/jobs") -> {
                    assertEquals(false, JSONObject(requireNotNull(body)).getBoolean("retry"))
                    val id = ids[submissions++]
                    BooksHttpResponse(200, superiorJob().put("job_id", id).toString())
                }
                url.endsWith("/transcript") -> {
                    reads++
                    BooksHttpResponse(409, """{"error":"superior_transcript_available"}""")
                }
                else -> error("Unexpected request: $url")
            }
        }, pause = {})
        assertThrows(IOException::class.java) { client.load("book", playback, 301500, revision, false) }
        assertEquals(4, submissions)
        assertEquals(4, reads)
    }


    private val binding = "e".repeat(64)
    private fun sourceEnvelope() = JSONObject().put("schema", "fitbaus.narrator-published-source/v1")
        .put("state", "published").put("publication_authorized", true)
        .put("text_basis", "intended-source-text").put("binding_sha256", binding)
        .put("window", JSONObject(result.toString()))

    private fun sourceClient(response: BooksHttpResponse, engineReady: Boolean = true,
                             allowJobs: Boolean = false): RemoteBooksTranscript {
        val caps = JSONObject(capabilities).put("narrator_source_api", true)
            .put("engine_ready", engineReady).put("summary_api", true)
            .put("summary_provider", JSONObject().put("configured", true)
                .put("protocol", "openai-chat/v1").put("model", "fixture"))
        return RemoteBooksTranscript(paired, books, TranscriberHttp { url, headers, body ->
            when {
                url.endsWith("/v1/capabilities") -> BooksHttpResponse(200, caps.toString())
                url.endsWith("/manifest") -> BooksHttpResponse(200, manifest.toString())
                url.contains("/narrator-source/") -> {
                    assertEquals(paired.address + "/v1/items/book/narrator-source/$revision/300000/600000", url)
                    assertEquals("source-token", headers["X-Audiobookshelf-Token"])
                    assertEquals("Bearer $token", headers["Authorization"])
                    assertNull(body)
                    response
                }
                allowJobs && url.endsWith("/v1/jobs") -> BooksHttpResponse(200,
                    JSONObject(job.toString()).put("state", "ready").put("prepared", true)
                        .put("profile", "faster-whisper-1.2.1-large-v3-fp16-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa-beam5-segments-v1:auto").toString())
                allowJobs && url.endsWith("/transcript") -> BooksHttpResponse(200, result.toString())
                else -> error("Unexpected transcription request: $url")
            }
        }, pause = {})
    }

    @Test
    fun publishedOriginalTextWinsEvenWithoutWhisper() {
        for (ready in listOf(true, false)) {
            val window = sourceClient(BooksHttpResponse(200, sourceEnvelope().toString()), ready)
                .load("book", playback, 301500, revision, true)
            assertEquals(BooksNarrationModel.ORIGINAL_EPUB, window.narrationModel)
            assertEquals(binding, window.sourceBinding)
            assertEquals("Narration", window.transcript.cueAt(301500)?.text)
            assertNull(window.transcript.cueAt(303000))
            assertFalse(window.summaryAvailable)
            assertFalse(window.visualPreviewAvailable)
            assertNull(window.notationSource)
        }
    }

    @Test
    fun onlyExplicitAbsenceAllowsPreparedTranscriptFallback() {
        val absent = BooksHttpResponse(404, """{"error":"narrator_source_unavailable"}""")
        assertEquals(BooksNarrationModel.LARGE_V3,
            sourceClient(absent, allowJobs = true).load("book", playback, 301500, revision, false).narrationModel)
        for (response in listOf(
            BooksHttpResponse(404, """{"error":"not_found"}"""),
            BooksHttpResponse(403, ""), BooksHttpResponse(409, ""), BooksHttpResponse(429, ""),
            BooksHttpResponse(503, ""), BooksHttpResponse(404, ""))) {
            assertThrows(IOException::class.java) {
                sourceClient(response).load("book", playback, 301500, revision, false)
            }
        }
        assertThrows(IOException::class.java) {
            sourceClient(absent, false).load("book", playback, 301500, revision, false)
        }
        assertThrows(IOException::class.java) {
            sourceClient(absent).load("book", playback, 301500, revision, false, binding)
        }
    }

    @Test
    fun rejectsUnpublishedMalformedOrMismatchedSourceWindows() {
        for (envelope in listOf(
            sourceEnvelope().put("publication_authorized", false),
            sourceEnvelope().put("binding_sha256", "invalid"),
            sourceEnvelope().put("text_basis", "unknown"),
            sourceEnvelope().apply { getJSONObject("window").put("audio_revision", "d".repeat(64)) },
            sourceEnvelope().apply { getJSONObject("window").getJSONObject("coverage").put("end_ms", 599999) }
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                sourceClient(BooksHttpResponse(200, envelope.toString()))
                    .load("book", playback, 301500, revision, false)
            }
        }
    }

    private fun crossingEnvelope(): JSONObject = sourceEnvelope().apply {
        getJSONObject("window").getJSONArray("cues").getJSONObject(0).put("start_ms", 300000)
        put("passage_bounds", JSONArray().put(JSONObject().put("cue_index", 0)
            .put("start_ms", 290000).put("end_ms", 303000)))
    }

    @Test
    fun crossingProvenanceKeepsTranscriptClippedAndRestoresOnlyPresentationBounds() {
        val window = sourceClient(BooksHttpResponse(200, crossingEnvelope().toString()))
            .load("book", playback, 301500, revision, false)
        val fragment = requireNotNull(window.transcript.cueAt(301500))
        assertEquals(BooksCue(300000, 303000, "Narration"), fragment)
        assertEquals(BooksCue(290000, 303000, "Narration"), window.presentationCue(fragment))
        assertNull(window.transcript.cueAt(299999))
        assertEquals(binding, window.sourceBinding)
        val legacyEnvelope = crossingEnvelope().apply { remove("passage_bounds") }
        val legacy = sourceClient(BooksHttpResponse(200, legacyEnvelope.toString()))
            .load("book", playback, 301500, revision, false)
        assertEquals(fragment, legacy.presentationCue(fragment))
        assertTrue(legacy.passageBounds.isEmpty())
    }

    @Test
    fun invalidCrossingProvenanceCannotExtendOrJoinUnrelatedCues() {
        val valid = crossingEnvelope().getJSONArray("passage_bounds").getJSONObject(0)
        val malformed = listOf(
            JSONArray().put(JSONObject(valid.toString()).put("cue_index", 1)),
            JSONArray().put(JSONObject(valid.toString()).put("start_ms", -1)),
            JSONArray().put(JSONObject(valid.toString()).put("start_ms", 300000)),
            JSONArray().put(JSONObject(valid.toString()).put("end_ms", 303001)),
            JSONArray().put(JSONObject(valid.toString()).put("end_ms", 650001)),
            JSONArray().put(JSONObject(valid.toString()).put("start_ms", "290000")),
            JSONArray().put(valid).put(valid),
            JSONArray().put(valid).put(valid).put(valid),
            JSONObject(valid.toString())
        )
        for (bounds in malformed) {
            val envelope = crossingEnvelope().put("passage_bounds", bounds)
            assertThrows(IllegalArgumentException::class.java) {
                sourceClient(BooksHttpResponse(200, envelope.toString()))
                    .load("book", playback, 301500, revision, false)
            }
        }
    }

    @Test
    fun validatedReplacementForSameAudioRevisionIsAcceptedWithoutWhisper() {
        val window = sourceClient(BooksHttpResponse(200, sourceEnvelope().toString()), false)
            .load("book", playback, 301500, revision, false, "f".repeat(64))
        assertEquals(binding, window.sourceBinding)
        assertEquals("Narration", window.transcript.cueAt(301500)?.text)
        assertEquals(revision, window.revision)
    }

    @Test
    fun sourceOnlyProbeNeverSubmitsTranscriptionAndCanFindReplacement() {
        val absent = BooksHttpResponse(404, """{"error":"narrator_source_unavailable"}""")
        assertNull(sourceClient(absent, false).probeSource("book", playback, 301500, revision, null))
        assertThrows(PublishedSourceUnavailable::class.java) {
            sourceClient(absent).probeSource("book", playback, 301500, revision, binding)
        }
        val replacement = sourceClient(BooksHttpResponse(200, sourceEnvelope().toString()), false)
            .probeSource("book", playback, 301500, revision, "f".repeat(64))
        assertEquals(binding, replacement?.sourceBinding)
        assertThrows(IOException::class.java) {
            sourceClient(BooksHttpResponse(503, "")).probeSource("book", playback, 301500, revision, binding)
        }
    }

    @Test
    fun sourceOnlyProbeOnLegacyServerDoesNotRequestJobsOrManifest() {
        var calls = 0
        val legacy = RemoteBooksTranscript(paired, books, TranscriberHttp { url, _, body ->
            calls++
            assertEquals(paired.address + "/v1/capabilities", url)
            assertNull(body)
            BooksHttpResponse(200, capabilities)
        }, pause = {})
        assertNull(legacy.probeSource("book", playback, 301500, revision, null))
        assertThrows(PublishedSourceUnavailable::class.java) {
            legacy.probeSource("book", playback, 301500, revision, binding)
        }
        assertEquals(2, calls)
    }

}
