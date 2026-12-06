package com.fitbaus.bikebridge.host.books

import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.InterruptedIOException

class BooksNotationTest {
    private val fixture = BooksVisualTestFixture()
    private val revision = "a".repeat(64)
    private val candidate = "b".repeat(64)
    private val profile = "faster-whisper-1.2.1-large-v3-fp16-edaa852ec7e145841d8ffdb056a99866b5f0a478-beam5-segments-v1:auto"
    private val source = BooksNotationSource("home", "book", revision, profile, 3000, 0, 3000,
        BooksTranscript(listOf(BooksCue(0, 1000, "📘 E equals"), BooksCue(1100, 2000, "M C square."),
            BooksCue(2100, 3000, "x squared"))))
    private val hash = fixture.keys[0]
    private val png = fixture.payloads[0]

    private fun manifest(): JSONObject = JSONObject()
        .put("schema", "fitbaus.notation-window/v1").put("source_id", "home").put("item_id", "book")
        .put("audio_revision", revision).put("window_start_ms", 0).put("window_end_ms", 3000)
        .put("playback_qualified", false).put("state", "staged_preview").put("available", true)
        .put("candidate_id", candidate).put("duration_ms", 3000).put("profile", profile)
        .put("transcript_sha256", "c".repeat(64)).put("window_sha256", source.windowSha256).put("cue_count", 3)
        .put("render_qualified", false).put("edition_verified", false)
        .put("policy", JSONObject().put("recognition", "explicit-notation-v1").put("latex", "explicit-ast-latex-v1")
            .put("narration", "explicit-narration-v1").put("renderer", JSONObject()
                .put("policy", "explicit-notation-transparent-f5f5f5/v1").put("lock_sha256", "d".repeat(64))
                .put("worker_sha256", "e".repeat(64))))
        .put("annotations", JSONArray().put(JSONObject().put("annotation_index", 7).put("start_ms", 0)
            .put("end_ms", 2000).put("png_sha256", hash).put("rule", "mass_energy_recitation")
            .put("spans", JSONArray().put(JSONObject().put("cue_index", 0).put("start", 2).put("end", 10)
                .put("start_ms", 0).put("end_ms", 1000).put("source_text", "E equals"))
                .put(JSONObject().put("cue_index", 1).put("start", 0).put("end", 10)
                    .put("start_ms", 1100).put("end_ms", 2000).put("source_text", "M C square")))))
        .put("images", JSONArray().put(JSONObject().put("png_sha256", hash).put("width", 1)
            .put("height", 1).put("size", png.size)))

    private fun parse(json: JSONObject = manifest()) = requireNotNull(BooksNotationManifest.parse(json.toString(), source))

    @Test
    fun diagnosticReasonsNeverExposeExceptionMessages() {
        assertEquals("validation", BooksNotationDiagnostics.failure(IllegalArgumentException("private narration")))
        assertEquals("io", BooksNotationDiagnostics.failure(java.io.IOException("private credential")))
        assertEquals("http_403", BooksNotationDiagnostics.failure(BooksHttpFailure(403)))
        assertEquals("timeout", BooksNotationDiagnostics.failure(java.net.SocketTimeoutException("private address")))
        assertEquals("interrupted", BooksNotationDiagnostics.failure(InterruptedIOException("private detail")))
        val wrongWindow = assertThrows(IllegalArgumentException::class.java) {
            parse(manifest().put("window_sha256", "f".repeat(64)))
        }
        assertEquals("notation_window_binding", BooksNotationDiagnostics.failure(wrongWindow))
        val wrongPolicy = manifest()
        wrongPolicy.getJSONObject("policy").put("narration", "unknown")
        val policyFailure = assertThrows(IllegalArgumentException::class.java) { parse(wrongPolicy) }
        assertEquals("notation_policy", BooksNotationDiagnostics.failure(policyFailure))
        val wrongSpan = manifest()
        wrongSpan.getJSONArray("annotations").getJSONObject(0).getJSONArray("spans")
            .getJSONObject(0).put("source_text", "private narration")
        val spanFailure = assertThrows(IllegalArgumentException::class.java) { parse(wrongSpan) }
        assertEquals("notation_span_binding", BooksNotationDiagnostics.failure(spanFailure))
    }

    @Test
    fun canonicalPythonDigestAndCodePointOffsetsMatch() {
        assertEquals("ea6833a11603cc7fd4ea29b655373f79e68ae2b7da159926b3f0856100cb7a7d", source.windowSha256)
        val value = parse()
        val span = value.forCue(0).single().spans.first()
        assertEquals(3, span.start)
        assertEquals(11, span.end)
        assertEquals("E equals", source.cues[0].text.substring(span.start, span.end))
        assertEquals(value.forCue(0), value.forCue(1))
        assertTrue(value.forCue(2).isEmpty())
        assertEquals("\"\\u007f\\ud83d\\udcd8\\n\\\"\\\\/\"", BooksNotationSource.quoted("\u007f📘\n\"\\/"))
    }

    @Test
    fun rejectsMismatchedRevisionDigestSpansAndImages() {
        val changes: List<(JSONObject) -> Unit> = listOf(
            { it.put("audio_revision", "f".repeat(64)) },
            { it.put("window_sha256", "f".repeat(64)) },
            { it.put("playback_qualified", true) },
            { it.put("available", "true") },
            { it.put("cue_count", 4) },
            { it.getJSONArray("annotations").getJSONObject(0).getJSONArray("spans").getJSONObject(0).put("start", 3) },
            { it.getJSONArray("annotations").getJSONObject(0).getJSONArray("spans").getJSONObject(1).put("start_ms", 1101) },
            { it.getJSONArray("annotations").getJSONObject(0).getJSONArray("spans").getJSONObject(1).put("source_text", "N C square") },
            { it.getJSONArray("images").getJSONObject(0).put("width", true) },
            { it.getJSONArray("images").getJSONObject(0).put("payload_base64", "AAAA") }
        )
        for (change in changes) assertThrows(IllegalArgumentException::class.java) { parse(manifest().also(change)) }
    }

    @Test
    fun namedSymbolPolicyRequiresExactVersionPairAndKeepsLegacySupport() {
        assertEquals(1, parse().annotations.size)
        val piSource = BooksNotationSource("home", "book", revision, profile, 3000, 0, 3000,
            BooksTranscript(listOf(BooksCue(0, 1000, "The value of pi."))))
        val json = manifest().put("window_sha256", piSource.windowSha256).put("cue_count", 1)
        json.put("annotations", JSONArray().put(JSONObject().put("annotation_index", 0)
            .put("start_ms", 0).put("end_ms", 1000).put("png_sha256", hash).put("rule", "named_math_symbol")
            .put("spans", JSONArray().put(JSONObject().put("cue_index", 0).put("start", 13).put("end", 15)
                .put("start_ms", 0).put("end_ms", 1000).put("source_text", "pi")))))
        fun parsePi() = requireNotNull(BooksNotationManifest.parse(json.toString(), piSource))
        assertThrows(IllegalArgumentException::class.java) { parsePi() }
        val policy = json.getJSONObject("policy")
        policy.put("recognition", "explicit-notation-v2")
        assertThrows(IllegalArgumentException::class.java) { parsePi() }
        policy.put("narration", "explicit-narration-v2")
        assertEquals("pi", parsePi().forCue(0).single().spans.single().sourceText)
        policy.put("latex", "unknown")
        assertThrows(IllegalArgumentException::class.java) { parsePi() }
        policy.put("latex", "explicit-ast-latex-v1")
        json.getJSONArray("annotations").getJSONObject(0).put("rule", "unknown")
        assertThrows(IllegalArgumentException::class.java) { parsePi() }
    }

    @Test
    fun expandedNotationPolicyRequiresCompleteVersionTuple() {
        val json = manifest()
        val policy = json.getJSONObject("policy")
        policy.put("recognition", "explicit-notation-v3").put("narration", "explicit-narration-v3")
        assertThrows(IllegalArgumentException::class.java) { parse(json) }
        policy.put("latex", "explicit-ast-latex-v2")
        assertEquals(1, parse(json).annotations.size)
        policy.put("narration", "explicit-narration-v2")
        assertThrows(IllegalArgumentException::class.java) { parse(json) }
    }

    @Test
    fun numericNotationPolicyRequiresCompleteVersionTuple() {
        val json = manifest()
        val policy = json.getJSONObject("policy")
        policy.put("recognition", "explicit-notation-v4").put("narration", "explicit-narration-v4")
        assertThrows(IllegalArgumentException::class.java) { parse(json) }
        policy.put("latex", "explicit-ast-latex-v3")
        assertEquals(1, parse(json).annotations.size)
        policy.put("narration", "explicit-narration-v3")
        assertThrows(IllegalArgumentException::class.java) { parse(json) }
    }

    @Test
    fun completenessNotationPolicyRequiresCompleteVersionTuple() {
        val json = manifest()
        val policy = json.getJSONObject("policy")
        policy.put("recognition", "explicit-notation-v5").put("narration", "explicit-narration-v5")
        assertThrows(IllegalArgumentException::class.java) { parse(json) }
        policy.put("latex", "explicit-ast-latex-v4")
        assertEquals(1, parse(json).annotations.size)
        policy.put("narration", "explicit-narration-v4")
        assertThrows(IllegalArgumentException::class.java) { parse(json) }
    }

    @Test
    fun scopeNotationPolicyRequiresCompleteVersionTuple() {
        val json = manifest()
        val policy = json.getJSONObject("policy")
        policy.put("recognition", "explicit-notation-v6").put("narration", "explicit-narration-v6")
        assertThrows(IllegalArgumentException::class.java) { parse(json) }
        policy.put("latex", "explicit-ast-latex-v5")
        assertEquals(1, parse(json).annotations.size)
        policy.put("narration", "explicit-narration-v5")
        assertThrows(IllegalArgumentException::class.java) { parse(json) }
    }

    @Test
    fun functionNotationPolicyRequiresCompleteVersionTuple() {
        val json = manifest()
        val policy = json.getJSONObject("policy")
        policy.put("recognition", "explicit-notation-v7").put("narration", "explicit-narration-v7")
        assertThrows(IllegalArgumentException::class.java) { parse(json) }
        policy.put("latex", "explicit-ast-latex-v6")
        assertEquals(1, parse(json).annotations.size)
        policy.put("narration", "explicit-narration-v6")
        assertThrows(IllegalArgumentException::class.java) { parse(json) }
    }

    @Test
    fun calculusNotationPolicyRequiresCompleteVersionTuple() {
        val json = manifest()
        val policy = json.getJSONObject("policy")
        policy.put("recognition", "explicit-notation-v8").put("narration", "explicit-narration-v8")
        assertThrows(IllegalArgumentException::class.java) { parse(json) }
        policy.put("latex", "explicit-ast-latex-v7")
        assertEquals(1, parse(json).annotations.size)
        policy.put("narration", "explicit-narration-v7")
        assertThrows(IllegalArgumentException::class.java) { parse(json) }
    }

    @Test
    fun precisionNotationPolicyRequiresCompleteVersionTuple() {
        val json = manifest()
        val policy = json.getJSONObject("policy")
        policy.put("recognition", "explicit-notation-v8").put("narration", "explicit-narration-v9")
        assertThrows(IllegalArgumentException::class.java) { parse(json) }
        policy.put("latex", "explicit-ast-latex-v7")
        assertEquals(1, parse(json).annotations.size)
        policy.put("recognition", "explicit-notation-v7")
        assertThrows(IllegalArgumentException::class.java) { parse(json) }
    }

    @Test
    fun boundedAdditionsPolicyRequiresCompleteVersionTuple() {
        val json = manifest()
        val policy = json.getJSONObject("policy")
        policy.put("recognition", "explicit-notation-v9").put("narration", "explicit-narration-v10")
        assertThrows(IllegalArgumentException::class.java) { parse(json) }
        policy.put("latex", "explicit-ast-latex-v8")
        assertEquals(1, parse(json).annotations.size)
        policy.put("recognition", "explicit-notation-v8")
        assertThrows(IllegalArgumentException::class.java) { parse(json) }
    }

    @Test
    fun currentAndHistoricalServerPoliciesAreAcceptedWithoutRelaxingManifestChecks() {
        val versions = listOf(
            Triple(10, 8, 11), Triple(11, 9, 12), Triple(12, 10, 13), Triple(12, 10, 14),
            Triple(13, 11, 15), Triple(14, 11, 16), Triple(15, 12, 17), Triple(16, 12, 18), Triple(16, 12, 19), Triple(17, 12, 20), Triple(18, 12, 21), Triple(19, 12, 22), Triple(20, 12, 23), Triple(21, 12, 24), Triple(22, 12, 25), Triple(23, 12, 26)
        )
        fun setPolicy(json: JSONObject, recognition: Int, latex: Int, narration: Int): JSONObject = json.apply {
            getJSONObject("policy").put("recognition", "explicit-notation-v$recognition")
                .put("latex", "explicit-ast-latex-v$latex").put("narration", "explicit-narration-v$narration")
        }
        for ((recognition, latex, narration) in versions) {
            val staged = setPolicy(manifest(), recognition, latex, narration)
            assertEquals(1, parse(staged).annotations.size)
            for (model in listOf("tiny", "base", "small", "large-v3")) {
                val local = localSource(model)
                val json = setPolicy(localManifest(local), recognition, latex, narration)
                val value = requireNotNull(BooksNotationManifest.parseLocal(json.toString(), local))
                assertTrue(value.local)
                assertEquals("E equals", value.forCue(0).single().spans.first().sourceText)
                json.put("window_sha256", "f".repeat(64))
                assertThrows(IllegalArgumentException::class.java) {
                    BooksNotationManifest.parseLocal(json.toString(), local)
                }
            }
            staged.getJSONObject("policy").put("latex", "explicit-ast-latex-v99")
            assertThrows(IllegalArgumentException::class.java) { parse(staged) }
        }
        assertThrows(IllegalArgumentException::class.java) { parse(setPolicy(manifest(), 16, 12, 17)) }
        assertThrows(IllegalArgumentException::class.java) { parse(setPolicy(manifest(), 17, 12, 19)) }
        val local = localSource()
        assertThrows(IllegalArgumentException::class.java) {
            BooksNotationManifest.parseLocal(setPolicy(localManifest(local), 16, 11, 18).toString(), local)
        }
    }

    @Test
    fun playbackPlanUsesExactCueAndKeepsFullEquationAcrossLinkedCues() {
        val value = parse()
        assertEquals(BooksNotationPlan(0, listOf(hash)), BooksNotationPresentation.plan(value, 0))
        assertEquals(BooksNotationPlan(null, listOf(hash)), BooksNotationPresentation.plan(value, 1000))
        assertEquals(BooksNotationPlan(1, listOf(hash)), BooksNotationPresentation.plan(value, 1100))
        assertEquals(BooksNotationPlan(2, emptyList()), BooksNotationPresentation.plan(value, 2100))
        assertEquals(BooksNotationPlan(null, emptyList()), BooksNotationPresentation.plan(value, 3000))
        val first = BooksNotationPresentation.spans(value, 0, setOf(hash)).single()
        val second = BooksNotationPresentation.spans(value, 1, setOf(hash)).single()
        assertEquals("E equals", first.first.sourceText)
        assertEquals("M C square", second.first.sourceText)
        assertEquals(first.second, second.second)
        assertEquals("📘 ", source.cues[0].text.substring(0, first.first.start))
        assertEquals(".", source.cues[1].text.substring(second.first.end))
        assertTrue(BooksNotationPresentation.spans(value, 0, emptySet()).isEmpty())
        assertTrue(BooksNotationPresentation.spans(value, null, setOf(hash)).isEmpty())
    }

    @Test
    fun cacheCanAdmitOnlyKnownUncachedImages() {
        val cache = BooksNotationCache({ 0L }, { true })
        cache.install(parse())
        assertNull(cache.beginImage("0".repeat(64)))
        val ticket = requireNotNull(cache.beginImage(hash))
        assertNull(cache.beginImage(hash))
        assertTrue(cache.complete(ticket, png))
        assertNull(cache.beginImage(hash))
    }

    @Test
    fun cachedBytesAreBoundToWindowCandidateLeaseAndAuthorization() {
        var now = 0L
        var current = true
        val cache = BooksNotationCache({ now }, { current })
        cache.install(parse())
        assertNull(cache.begin(2))
        val ticket = requireNotNull(cache.begin(0))
        assertNull(cache.begin(1))
        assertTrue(cache.complete(ticket, png))
        assertArrayEquals(png, cache.cached(hash))
        requireNotNull(cache.cached(hash))[0] = 0
        assertArrayEquals(png, cache.cached(hash))
        assertEquals(png.size, cache.retainedBytes())
        now = BooksNotationCache.LEASE_MS
        assertNull(cache.cached(hash))
        assertEquals(0, cache.retainedBytes())
        cache.install(parse())
        val old = requireNotNull(cache.begin(0))
        cache.install(parse(manifest().put("candidate_id", "f".repeat(64))))
        assertFalse(cache.complete(old, png))
        val next = requireNotNull(cache.begin(0))
        current = false
        assertFalse(cache.complete(next, png))
        assertNull(cache.cached(hash))
    }

    @Test
    fun transportRequiresAdvertisedSourceAndBothCredentialsAndVerifiesBytes() {
        val address = "http://192.168.1.20:13378"
        val transcriber = TranscriberConnection("http://192.168.1.21:8765", "a".repeat(64))
        val books = BooksConnection(address, "source-token")
        var capability: Any = true
        var current = true
        var sourceUrl = address
        var requests = 0
        var image = png
        val remote = RemoteBooksNotation(transcriber, books, BooksHttp { _, token ->
            assertEquals(transcriber.token, token)
            BooksHttpResponse(200, JSONObject().put("api_version", 1).put("transcript_schema", "fitbaus.transcript/v1")
                .put("job_api", true).put("source_configured", true).put("source_id", "home")
                .put("source_url", sourceUrl).put("transcription", true).put("engine_ready", true)
                .put("max_window_ms", 300000).put("notation_preview_api", capability).toString())
        }, BooksVisualHttp { url, headers, limit, mime ->
            requests++
            assertEquals("Bearer ${transcriber.token}", headers["Authorization"])
            assertEquals("source-token", headers["X-Audiobookshelf-Token"])
            val path = "${transcriber.address}/v1/items/book/notation/$revision/0"
            if (mime == "application/json") {
                assertEquals(path, url)
                assertEquals(BooksNotationManifest.MAX_BYTES, limit)
                BooksVisualResponse(200, mime, manifest().toString().toByteArray(Charsets.UTF_8))
            } else {
                assertEquals("$path/$candidate/png/$hash", url)
                assertEquals(png.size, limit)
                BooksVisualResponse(200, mime, image)
            }
        }, current = { current })
        capability = "true"
        assertNull(remote.load(source))
        sourceUrl = "http://192.168.1.99:13378"
        capability = true
        assertNull(remote.load(source))
        assertEquals(0, requests)
        sourceUrl = address
        val value = requireNotNull(remote.load(source))
        assertArrayEquals(png, remote.fetch(value, hash))
        image = png.clone().apply { this[0] = 0 }
        assertThrows(IllegalArgumentException::class.java) { remote.fetch(value, hash) }
        current = false
        assertThrows(InterruptedIOException::class.java) { remote.load(source) }
    }
    private val jobId = "9".repeat(64)

    private fun localSource(model: String = "tiny"): BooksNotationSource {
        val localProfile = if (model == "large-v3") profile
            else "faster-whisper-1.2.1-$model-int8-${"a".repeat(40)}-segments-v1:auto"
        return BooksNotationSource("home", "book", revision, localProfile, 3000, 0, 3000,
            BooksTranscript(source.cues), jobId = jobId)
    }

    private fun localManifest(local: BooksNotationSource): JSONObject = manifest().apply {
        remove("transcript_sha256")
        put("schema", "fitbaus.job-notation-window/v1")
        put("state", "local_preview")
        put("job_id", jobId)
        put("profile", local.profile)
        put("window_sha256", local.windowSha256)
        getJSONObject("policy").put("recognition", "explicit-notation-v9")
            .put("narration", "explicit-narration-v10").put("latex", "explicit-ast-latex-v8")
        getJSONArray("annotations").getJSONObject(0).put("annotation_index", 0)
    }

    private fun pending(local: BooksNotationSource): JSONObject = JSONObject()
        .put("schema", "fitbaus.job-notation-window/v1").put("source_id", "home").put("item_id", "book")
        .put("audio_revision", revision).put("window_start_ms", 0).put("window_end_ms", 3000)
        .put("playback_qualified", false).put("state", "pending").put("available", false)
        .put("job_id", jobId).put("duration_ms", 3000).put("profile", local.profile)
        .put("window_sha256", local.windowSha256).put("cue_count", 3)

    @Test
    fun jobBoundManifestSupportsAllModelsAndDistinguishesPendingAndEmpty() {
        for (model in listOf("tiny", "base", "small", "large-v3")) {
            val local = localSource(model)
            assertEquals(source.windowSha256, local.windowSha256)
            val value = requireNotNull(BooksNotationManifest.parseLocal(localManifest(local).toString(), local))
            assertTrue(value.local)
            assertNull(value.transcriptSha256)
            assertEquals("E equals", value.forCue(0).single().spans.first().sourceText)
            assertNull(BooksNotationManifest.parseLocal(pending(local).toString(), local))
            val empty = localManifest(local).put("available", false)
                .put("annotations", JSONArray()).put("images", JSONArray())
            assertTrue(requireNotNull(BooksNotationManifest.parseLocal(empty.toString(), local)).annotations.isEmpty())
        }
    }

    @Test
    fun rejectsWrongJobProfileDigestAndUnsupportedLocalPolicy() {
        val local = localSource()
        val changes: List<(JSONObject) -> Unit> = listOf(
            { it.put("job_id", "0".repeat(64)) },
            { it.put("window_sha256", "0".repeat(64)) },
            { it.put("profile", profile) },
            { it.put("transcript_sha256", "0".repeat(64)) },
            { it.getJSONObject("policy").put("narration", "explicit-narration-v9") },
            { it.getJSONArray("annotations").getJSONObject(0).put("annotation_index", 7) }
        )
        for (change in changes) assertThrows(IllegalArgumentException::class.java) {
            BooksNotationManifest.parseLocal(localManifest(local).also(change).toString(), local)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BooksNotationManifest.parseLocal(pending(local).put("job_id", "0".repeat(64)).toString(), local)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BooksNotationManifest.parse(manifest().toString(), local)
        }
    }

    @Test
    fun stagedPrecedenceAndLocalImageRouteRemainBoundToManifestKind() {
        val address = "http://192.168.1.20:13378"
        val transcriber = TranscriberConnection("http://192.168.1.21:8765", "a".repeat(64))
        val books = BooksConnection(address, "source-token")
        val local = localSource("large-v3")
        val stagedPath = "/v1/items/book/notation/$revision/0"
        val localPath = "/v1/jobs/$jobId/notation/${local.windowSha256}"
        val requests = mutableListOf<String>()
        var staged = true
        var ready = false
        var localCapability: Any = true
        val remote = RemoteBooksNotation(transcriber, books, BooksHttp { _, _ ->
            BooksHttpResponse(200, JSONObject().put("api_version", 1).put("transcript_schema", "fitbaus.transcript/v1")
                .put("job_api", true).put("source_configured", true).put("source_id", "home")
                .put("source_url", address).put("transcription", true).put("engine_ready", true)
                .put("max_window_ms", 300000).put("notation_preview_api", true)
                .put("job_notation_preview_api", localCapability).toString())
        }, BooksVisualHttp { url, headers, _, mime ->
            assertEquals("Bearer ${transcriber.token}", headers["Authorization"])
            assertEquals("source-token", headers["X-Audiobookshelf-Token"])
            val path = url.removePrefix(transcriber.address)
            requests.add(path)
            if (mime == "image/png") {
                assertTrue(path == "$stagedPath/$candidate/png/$hash" || path == "$localPath/$candidate/png/$hash")
                BooksVisualResponse(200, mime, png)
            } else {
                val json = when (path) {
                    stagedPath -> if (staged) manifest() else JSONObject()
                        .put("schema", "fitbaus.notation-window/v1").put("source_id", "home").put("item_id", "book")
                        .put("audio_revision", revision).put("window_start_ms", 0).put("window_end_ms", 3000)
                        .put("playback_qualified", false).put("state", "unavailable").put("available", false)
                    localPath -> if (ready) localManifest(local) else pending(local)
                    else -> error("Unexpected notation path")
                }
                BooksVisualResponse(200, mime, json.toString().toByteArray(Charsets.UTF_8))
            }
        }, current = { true })
        val old = requireNotNull(remote.loadState(local).manifest)
        assertFalse(old.local)
        assertEquals(listOf(stagedPath), requests)
        staged = false
        requests.clear()
        val waiting = remote.loadState(local)
        assertTrue(waiting.pending)
        assertNull(waiting.manifest)
        assertEquals(listOf(stagedPath, localPath), requests)
        ready = true
        val value = requireNotNull(remote.loadState(local).manifest)
        assertTrue(value.local)
        assertArrayEquals(png, remote.fetch(value, hash))
        assertEquals("$localPath/$candidate/png/$hash", requests.last())
        assertArrayEquals(png, remote.fetch(old, hash))
        assertEquals("$stagedPath/$candidate/png/$hash", requests.last())
        localCapability = "true"
        val unavailable = remote.loadState(local)
        assertFalse(unavailable.pending)
        assertNull(unavailable.manifest)
    }

}
