package com.fitbaus.bikebridge.host.books

import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

internal data class BooksTvTarget(val id: String, val name: String, val audio: Boolean = false,
                                  val longPassages: Boolean = false)

internal data class BooksTvFrame(
    val title: String, val author: String, val clock: String, val narration: String,
    val summary: String, val status: String, val progress: Int,
) {
    private fun clean(value: String, limit: Int): String =
        value.filter { it == '\n' || (it >= ' ' && it != '\u007f') }.take(limit)
            .let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }

    fun payload(session: String, sequence: Long, timed: BooksTvTimedCues? = null,
                longPassages: Boolean = false): String {
        val limit = if (longPassages) BooksTranscript.MAX_CUE_CHARS else 480
        var text = clean(narration, limit)
        var recap = clean(summary, 240)
        while (true) {
            val frame = JSONObject().put("title", clean(title, 200)).put("author", clean(author, 160))
                .put("clock", clean(clock, 64)).put("narration", text).put("summary", recap)
                .put("status", clean(status, 64)).put("progress", progress.coerceIn(0, 1000))
            val rows = JSONArray()
            if (timed != null) frame.put("timed_cues", JSONObject().put("track", timed.track)
                .put("seek", timed.seek).put("rows", rows))
            val body = JSONObject().put("session", session).put("sequence", sequence).put("frame", frame)
            if (fitsTvFrame(body.toString(), timed != null, longPassages)) {
                if (timed != null) {
                    for (cue in timed.rows.take(12)) {
                        val value = clean(cue.text, limit)
                        if (value.isBlank()) continue
                        rows.put(JSONObject().put("start_ms", cue.startMs).put("end_ms", cue.endMs).put("text", value))
                        if (!fitsTvFrame(body.toString(), true, longPassages)) {
                            rows.remove(rows.length() - 1)
                            break
                        }
                    }
                }
                return body.toString()
            }
            if (recap.isNotEmpty()) recap = clean(recap, recap.length / 2)
            else if (text.isNotEmpty()) text = clean(text, text.length / 2)
            else throw IllegalArgumentException("Display frame too large")
        }
    }
}

internal fun fitsTvFrame(value: String, timed: Boolean, longPassages: Boolean = false): Boolean {
    val bytes = value.toByteArray(Charsets.UTF_8).size
    val escaped = value.length + 5 * value.count { it.code > 127 }
    if (!longPassages) return bytes <= 4096 && (!timed || escaped <= 6500)
    return bytes <= 16384 && escaped + value.count { it == ',' || it == ':' } <= 22000
}

internal fun extendedTvPassages(receiver: Boolean, server: Boolean): Boolean = receiver && server

internal data class BooksTvTimedCues(val track: Int, val seek: Int, val rows: List<BooksCue>)

internal fun trackLocalTvCues(track: BooksAudioTrack, cues: List<BooksCue>): List<BooksCue> =
    cues.mapNotNull { cue ->
        val start = maxOf(cue.startMs, track.offsetMs)
        val end = minOf(cue.endMs, track.offsetMs + track.durationMs)
        if (start >= end) null else BooksCue(start - track.offsetMs, end - track.offsetMs, cue.text)
    }.take(12)

internal fun playbackIntent(status: String): Boolean? = when (status) {
    "PLAYING", "BUFFERING" -> true
    "PAUSED" -> false
    else -> null
}

internal class BooksTvDisplay(
    private val context: Context,
    private val playbackControl: (BooksPlaybackSession, Boolean) -> Unit,
    private val beginAudio: (BooksPlaybackSession) -> Boolean,
    private val reportAudio: (BooksPlaybackSession, BooksTvAudioReport, Boolean) -> Unit,
    private val endAudio: (BooksPlaybackSession, Boolean) -> Unit,
    private val narrationCues: (BooksPlaybackSession, String, Long, Long) -> List<BooksCue>,
    private val changed: (String) -> Unit,
) {
    private val store = TranscriberConnectionStore(context)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val http = BooksUrlConnectionHttp(readTimeoutMs = 2000, connectTimeoutMs = 2000, maxResponseBytes = 16 * 1024)
    private data class Discovery(val snapshot: TranscriberConnectionStore.RecordSnapshot,
                                 val connection: TranscriberConnection, val targets: List<BooksTvTarget>)
    private val audioHttp = BooksUrlConnectionHttp(readTimeoutMs = 4000, connectTimeoutMs = 2000, maxResponseBytes = 256 * 1024)
    private data class Session(
        val discovery: Discovery, val id: String, val target: BooksTvTarget,
        val playback: BooksPlaybackSession, val books: BooksConnection, val itemId: String, val sourceId: String,
        val revision: String, val timedCues: Boolean = false, val longPassages: Boolean = false,
        val commands: BooksTvAudioCommands = BooksTvAudioCommands(playback),
        var sequence: Long = 0, var grantUntil: Long = 0, var sent: BooksTvAudioCommand? = null,
        var commandAt: Long = 0, var lastReport: Long = 0, var stopping: Boolean = false,
        var handoff: Boolean = false, var cuePosition: Long? = null,
    )
    private var discovery: Discovery? = null
    private var session: Session? = null
    private var pendingStop: Session? = null
    private var owner: BooksPlaybackSession? = null
    private var latest: BooksTvFrame? = null
    private var books: BooksConnection? = null
    private var itemId: String? = null
    private var latestAudio: BooksTvAudioIntent? = null
    private var speed = 1f
    private var intentGeneration = 0L
    private var dialog: AlertDialog? = null
    @Volatile private var generation = 0L
    private var busy = false
    private var destroyed = false
    private var nextDiscovery = 0L
    private var nextPublish = 0L

    private fun post(connection: TranscriberConnection, action: String, body: JSONObject): JSONObject =
        request(connection, action, body.toString())

    private fun request(connection: TranscriberConnection, action: String, body: String? = null,
                        longPassages: Boolean = false): JSONObject {
        val url = "${connection.address}/v1/display/$action"
        val headers = mapOf("Authorization" to "Bearer ${connection.token}").let {
            if (action == "publish") it + ("X-Fitbaus-Playback-Control" to "v1") +
                (if (longPassages) mapOf("X-Fitbaus-Long-Passages" to "v1") else emptyMap()) else it
        }
        val response = if (body == null) http.get(url, connection.token)
            else http.post(url, headers, body)
        if (response.status != 200) throw java.io.IOException("Display HTTP ${response.status}")
        return JSONObject(response.body)
    }

    private fun <T> task(work: () -> T, complete: (Result<T>) -> Unit) {
        check(!busy && !worker.isShutdown)
        busy = true
        worker.execute {
            val result = runCatching(work)
            main.post {
                busy = false
                complete(result)
                drain()
            }
        }
    }

    private fun drain() {
        if (busy) return
        val stopping = pendingStop
        if (stopping != null) {
            pendingStop = null
            task({
                post(stopping.discovery.connection, "stop", JSONObject().put("session", stopping.id))
            }, {})
            return
        }
        if (destroyed) worker.shutdown()
    }

    private fun button() {
        val active = session
        val targets = discovery?.targets.orEmpty()
        changed(when {
            active?.stopping == true -> "TV · Stopping…"
            active != null -> "TV · Stop"
            targets.size == 1 -> targets.first().name
            targets.isNotEmpty() -> "TV (${targets.size})"
            else -> "TV"
        })
    }

    fun update(playback: BooksPlaybackSession?, frame: BooksTvFrame?, source: BooksConnection?, item: String?,
               audio: BooksTvAudioIntent?, playbackSpeed: Float) {
        if (destroyed) return
        if (owner !== playback || books !== source || itemId != item || playback == null || frame == null) {
            if (owner != null || session != null || discovery != null) stop()
            owner = playback
        }
        books = source
        itemId = item
        speed = playbackSpeed
        latestAudio = audio
        if (latest?.status?.let(::playbackIntent) != frame?.status?.let(::playbackIntent)) intentGeneration++
        latest = frame
        if (playback == null || frame == null) return
        val active = session
        if (active != null && !active.discovery.snapshot.isCurrent()) {
            stop()
            owner = playback
            return
        }
        if (discovery?.snapshot?.isCurrent() == false) {
            discovery = null
            button()
        }
        if (busy || pendingStop != null || dialog?.isShowing == true) return
        val now = SystemClock.elapsedRealtime()
        if (active != null) {
            if (now >= nextPublish) publish(active, frame)
        } else if (now >= nextDiscovery) {
            discover(false)
        }
    }

    fun choose() {
        if (destroyed || owner == null || latest == null) return
        val active = session
        if (active != null) {
            if (!active.stopping) {
                active.stopping = true
                nextPublish = 0
                button()
                if (!busy) latest?.let { publish(active, it) }
            }
            return
        }
        if (busy || pendingStop != null || dialog?.isShowing == true) return
        val found = discovery
        if (found == null || !found.snapshot.isCurrent() || found.targets.isEmpty()) {
            discover(true)
        } else if (found.targets.size == 1) {
            start(found, found.targets.first())
        } else {
            select(found)
        }
    }

    private fun discover(interactive: Boolean) {
        val ticket = generation
        nextDiscovery = SystemClock.elapsedRealtime() + 5000
        task({
            val snapshot = store.snapshot() ?: throw IllegalStateException("Transcriber not paired")
            val connection = snapshot.connection()
            val rows = request(connection, "available").getJSONArray("displays")
            require(rows.length() in 0..32)
            val targets = (0 until rows.length()).map { index ->
                val row = rows.getJSONObject(index)
                val id = row.getString("id")
                require(id.matches(Regex("[0-9a-f]{64}")))
                BooksTvTarget(id, "Roku · " + id.takeLast(6).uppercase(java.util.Locale.US), row.opt("audio") == true,
                    row.opt("long_passages") == true)
            }
            require(targets.map { it.id }.distinct().size == targets.size)
            Discovery(snapshot, connection, targets)
        }) { result ->
            if (ticket != generation || destroyed || owner == null) return@task
            discovery = result.getOrNull()?.takeIf { it.snapshot.isCurrent() }
            button()
            if (interactive) {
                val found = discovery
                if (found != null && found.targets.isNotEmpty()) select(found)
                else dialog = AlertDialog.Builder(context).setTitle("Read Along TV")
                    .setMessage("Open Fitbaus on your Roku and check that it uses the same Transcriber server.")
                    .setPositiveButton("OK", null).show()
            }
        }
    }

    private fun select(found: Discovery) {
        val ticket = generation
        dialog = AlertDialog.Builder(context).setTitle("Play on TV")
            .setItems(found.targets.map { it.name }.toTypedArray()) { _, index ->
                if (ticket == generation && !destroyed && !busy && pendingStop == null) {
                    start(found, found.targets[index])
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun message(text: String) {
        dialog = AlertDialog.Builder(context).setTitle("Read Along TV").setMessage(text)
            .setPositiveButton("OK", null).show()
    }

    private fun sourceRequest(connection: TranscriberConnection, books: BooksConnection,
                              path: String, body: JSONObject? = null): JSONObject =
        books.session.authorized { token ->
            val headers = mapOf("Authorization" to "Bearer ${connection.token}", "X-Audiobookshelf-Token" to token)
            val response = if (body == null) audioHttp.getWithHeaders(connection.address + path, headers)
                else audioHttp.post(connection.address + path, headers, body.toString())
            if (response.status != 200) throw BooksHttpFailure(response.status)
            JSONObject(response.body)
        }

    private fun start(found: Discovery, target: BooksTvTarget) {
        val playback = owner ?: return
        val source = books ?: return
        val item = itemId ?: return
        if (!target.audio) {
            message("Update Transcriber and the Roku app before projecting audio.")
            return
        }
        if (speed != 1f || playback.tracks.any { it.rokuFormat == null }) {
            message("Roku playback requires a supported original audio format at 1× speed.")
            return
        }
        val ticket = generation
        task({
            check(found.snapshot.isCurrent())
            val caps = audioHttp.get(found.connection.address + "/v1/capabilities", found.connection.token)
            require(caps.status == 200)
            val capability = JSONObject(caps.body)
            require(capability.opt("display_audio_clock_api") == true)
            require(capability.optString("source_url").trimEnd('/') == source.address.trimEnd('/'))
            val sourceId = capability.getString("source_id")
            require(BooksIdentifier.isValid(sourceId) && BooksIdentifier.isValid(item))
            val manifest = sourceRequest(found.connection, source, "/v1/items/$item/manifest")
            val revision = verifyTvAudioManifest(manifest, item, sourceId, playback)
            check(ticket == generation && found.snapshot.isCurrent())
            val result = post(found.connection, "start", JSONObject().put("display_id", target.id))
            val id = result.getString("session")
            require(id.matches(Regex("[0-9a-f]{32}")))
            Session(found, id, target, playback, source, item, sourceId, revision,
                capability.opt("display_timed_cues_api") == true,
                extendedTvPassages(target.longPassages, capability.opt("display_long_passages_api") == true))
        }) { result ->
            val started = result.getOrNull()
            if (ticket != generation || destroyed || owner !== playback || books !== source || !found.snapshot.isCurrent()) {
                if (started != null) pendingStop = started
                return@task
            }
            if (started == null) {
                discovery = null
                nextDiscovery = 0
                button()
                message("Could not prepare Roku audio. Check the matching Transcriber source and update both devices.")
                return@task
            }
            session = started
            nextPublish = 0
            started.handoff = true
            button()
            if (!beginAudio(playback)) {
                started.handoff = false
                stop()
                message("Could not transfer audio. Playback has not moved to Roku.")
            } else if (!busy) {
                latest?.let { publish(started, it) }
            }
        }
    }

    private fun publish(active: Session, frame: BooksTvFrame) {
        val ticket = generation
        val playback = owner ?: return
        val audio = latestAudio ?: return
        val sequence = active.sequence++
        val intentTicket = intentGeneration
        val issued = SystemClock.elapsedRealtime()
        val stopping = active.stopping
        val command = active.commands.next(audio, stopping)
        val changedCommand = active.sent != command
        if (active.sent?.seek != command.seek || active.sent?.track != command.track) active.cuePosition = null
        val timed = if (active.timedCues && command.track in 0..999) {
            val track = playback.tracks[command.track]
            val anchor = (active.cuePosition ?: command.positionMs).coerceIn(0, track.durationMs)
            val from = track.offsetMs + (if (active.longPassages) anchor else (anchor - 1000L).coerceAtLeast(0L))
            val until = track.offsetMs + minOf(track.durationMs, anchor + 30_000L)
            val rows = if (from < until) trackLocalTvCues(track,
                narrationCues(playback, active.revision, from, until)) else emptyList()
            BooksTvTimedCues(command.track, command.seek, rows)
        } else null
        val renew = issued >= active.grantUntil
        nextPublish = issued + 1000
        task({
            check(ticket == generation && active.discovery.snapshot.isCurrent())
            val connection = active.discovery.connection
            val result = request(connection, "publish", frame.payload(active.id, sequence, timed, active.longPassages),
                longPassages = active.longPassages)
            if (renew) {
                check(ticket == generation && active.discovery.snapshot.isCurrent())
                val body = JSONObject().put("session", active.id).put("item_id", active.itemId)
                    .put("audio_revision", active.revision)
                val grant = sourceRequest(connection, active.books, "/v1/display/audio", body)
                require(grant.getString("session") == active.id)
                require(verifyTvAudioManifest(grant.getJSONObject("manifest"), active.itemId, active.sourceId, playback) == active.revision)
            }
            if (changedCommand) {
                check(ticket == generation && active.discovery.snapshot.isCurrent())
                require(post(connection, "audio-command", command.payload(active.id)).opt("accepted") == true)
            }
            result
        }) { result ->
            if (ticket != generation || session !== active) return@task
            if (result.isFailure || !active.discovery.snapshot.isCurrent()) {
                stop()
                return@task
            }
            val now = SystemClock.elapsedRealtime()
            if (renew) active.grantUntil = issued + 30_000L
            if (changedCommand) {
                active.sent = command
                active.commandAt = now
                active.lastReport = 0
            }
            val response = result.getOrNull()
            val report = BooksTvAudioReport.parse(response?.optJSONObject("audio_report"))
            if (!changedCommand && report != null && active.commands.accepts(report)) {
                active.lastReport = now
                if (report.state in setOf("playing", "paused", "finished", "stopped")) {
                    active.cuePosition = report.positionMs
                }
                if (report.state == "error") {
                    stop()
                    return@task
                }
                if (stopping && active.stopping && report.state == "stopped") {
                    reportAudio(playback, report, true)
                    stop(confirmed = true)
                    return@task
                }
                if (!active.stopping && latestAudio == audio) reportAudio(playback, report, false)
            } else if (!changedCommand && now - maxOf(active.lastReport, active.commandAt) >= 10_000L) {
                stop()
                return@task
            }
            if (active.stopping) return@task
            val desired = response?.optJSONObject("playback_control")?.opt("playing") as? Boolean
            val intent = playbackIntent(frame.status)
            if (desired != null && intent != null && desired != intent &&
                owner === playback && intentTicket == intentGeneration &&
                latest?.status?.let(::playbackIntent) == intent &&
                active.discovery.snapshot.isCurrent() &&
                now - issued < 3000L) {
                playbackControl(playback, desired)
            }
        }
    }

    fun stop(confirmed: Boolean = false) {
        generation++
        dialog?.dismiss()
        dialog = null
        val active = session
        active?.let { pendingStop = it }
        session = null
        discovery = null
        latest = null
        latestAudio = null
        books = null
        itemId = null
        owner = null
        nextDiscovery = 0
        button()
        if (active?.handoff == true) endAudio(active.playback, confirmed)
        drain()
    }

    fun destroy() {
        destroyed = true
        stop()
    }
}
