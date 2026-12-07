package com.fitbaus.bikebridge.host.books

import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject
import java.util.concurrent.Executors

internal data class BooksTvTarget(val id: String, val name: String)

internal data class BooksTvFrame(
    val title: String, val author: String, val clock: String, val narration: String,
    val summary: String, val status: String, val progress: Int,
) {
    private fun clean(value: String, limit: Int): String =
        value.filter { it == '\n' || (it >= ' ' && it != '\u007f') }.take(limit)
            .let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }

    fun payload(session: String, sequence: Long): String {
        var text = clean(narration, 480)
        var recap = clean(summary, 240)
        while (true) {
            val frame = JSONObject().put("title", clean(title, 200)).put("author", clean(author, 160))
                .put("clock", clean(clock, 64)).put("narration", text).put("summary", recap)
                .put("status", clean(status, 64)).put("progress", progress.coerceIn(0, 1000))
            val body = JSONObject().put("session", session).put("sequence", sequence).put("frame", frame).toString()
            if (body.toByteArray(Charsets.UTF_8).size <= 4096) return body
            if (recap.isNotEmpty()) recap = clean(recap, recap.length / 2)
            else if (text.isNotEmpty()) text = clean(text, text.length / 2)
            else throw IllegalArgumentException("Display frame too large")
        }
    }
}

internal fun playbackIntent(status: String): Boolean? = when (status) {
    "PLAYING", "BUFFERING" -> true
    "PAUSED" -> false
    else -> null
}

internal class BooksTvDisplay(
    private val context: Context,
    private val playbackControl: (BooksPlaybackSession, Boolean) -> Unit,
    private val changed: (String) -> Unit,
) {
    private val store = TranscriberConnectionStore(context)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val http = BooksUrlConnectionHttp(readTimeoutMs = 2000, connectTimeoutMs = 2000, maxResponseBytes = 16 * 1024)
    private data class Discovery(val snapshot: TranscriberConnectionStore.RecordSnapshot,
                                 val connection: TranscriberConnection, val targets: List<BooksTvTarget>)
    private data class Session(val discovery: Discovery, val id: String, val target: BooksTvTarget, var sequence: Long = 0)
    private var discovery: Discovery? = null
    private var session: Session? = null
    private var pendingStop: Session? = null
    private var owner: BooksPlaybackSession? = null
    private var latest: BooksTvFrame? = null
    private var intentGeneration = 0L
    private var dialog: AlertDialog? = null
    private var generation = 0L
    private var busy = false
    private var destroyed = false
    private var nextDiscovery = 0L
    private var nextPublish = 0L

    private fun post(connection: TranscriberConnection, action: String, body: JSONObject): JSONObject =
        request(connection, action, body.toString())

    private fun request(connection: TranscriberConnection, action: String, body: String? = null): JSONObject {
        val url = "${connection.address}/v1/display/$action"
        val headers = mapOf("Authorization" to "Bearer ${connection.token}").let {
            if (action == "publish") it + ("X-Fitbaus-Playback-Control" to "v1") else it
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
            active != null -> "TV · Stop"
            targets.size == 1 -> targets.first().name
            targets.isNotEmpty() -> "TV (${targets.size})"
            else -> "TV"
        })
    }

    fun update(playback: BooksPlaybackSession?, frame: BooksTvFrame?) {
        if (destroyed) return
        if (owner !== playback || playback == null || frame == null) {
            if (owner != null || session != null || discovery != null) stop()
            owner = playback
        }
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
        if (session != null) {
            stop()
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
                BooksTvTarget(id, "Roku · " + id.takeLast(6).uppercase(java.util.Locale.US))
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
        dialog = AlertDialog.Builder(context).setTitle("Display narration on")
            .setItems(found.targets.map { it.name }.toTypedArray()) { _, index ->
                if (ticket == generation && !destroyed && !busy && pendingStop == null) {
                    start(found, found.targets[index])
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun start(found: Discovery, target: BooksTvTarget) {
        val ticket = generation
        task({
            check(found.snapshot.isCurrent())
            val result = post(found.connection, "start", JSONObject().put("display_id", target.id))
            val id = result.getString("session")
            require(id.matches(Regex("[0-9a-f]{32}")))
            Session(found, id, target)
        }) { result ->
            val started = result.getOrNull()
            if (ticket != generation || destroyed || owner == null || !found.snapshot.isCurrent()) {
                if (started != null) pendingStop = started
                return@task
            }
            if (started == null) {
                discovery = null
                nextDiscovery = 0
                button()
                dialog = AlertDialog.Builder(context).setTitle("Read Along TV")
                    .setMessage("Could not connect to the display. Open the Roku app and try again.")
                    .setPositiveButton("OK", null).show()
            } else {
                session = started
                nextPublish = 0
                button()
                latest?.let { publish(started, it) }
            }
        }
    }

    private fun publish(active: Session, frame: BooksTvFrame) {
        val ticket = generation
        val playback = owner ?: return
        val sequence = active.sequence++
        val intentTicket = intentGeneration
        val issued = SystemClock.elapsedRealtime()
        nextPublish = issued + 1000
        task({
            check(active.discovery.snapshot.isCurrent())
            request(active.discovery.connection, "publish", frame.payload(active.id, sequence))
        }) { result ->
            if (ticket != generation || session !== active) return@task
            if (result.isFailure) {
                stop()
                return@task
            }
            val desired = result.getOrNull()?.optJSONObject("playback_control")?.opt("playing") as? Boolean
            val intent = playbackIntent(frame.status)
            if (desired != null && intent != null && desired != intent &&
                owner === playback && intentTicket == intentGeneration &&
                latest?.status?.let(::playbackIntent) == intent &&
                active.discovery.snapshot.isCurrent() &&
                SystemClock.elapsedRealtime() - issued < 3000L) {
                playbackControl(playback, desired)
            }
        }
    }

    fun stop() {
        generation++
        dialog?.dismiss()
        dialog = null
        session?.let { pendingStop = it }
        session = null
        discovery = null
        latest = null
        owner = null
        nextDiscovery = 0
        button()
        drain()
    }

    fun destroy() {
        destroyed = true
        stop()
    }
}
