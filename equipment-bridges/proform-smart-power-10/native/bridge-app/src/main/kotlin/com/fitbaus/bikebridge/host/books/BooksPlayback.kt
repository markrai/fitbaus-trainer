// SPDX-License-Identifier: AGPL-3.0-only

@file:Suppress("DEPRECATION")

package com.fitbaus.bikebridge.host.books

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.DefaultLoadControl
import com.google.android.exoplayer2.ExoPlayer
import com.google.android.exoplayer2.MediaItem
import com.google.android.exoplayer2.PlaybackException
import com.google.android.exoplayer2.Player
import com.google.android.exoplayer2.audio.AudioAttributes
import com.google.android.exoplayer2.source.ProgressiveMediaSource
import com.google.android.exoplayer2.upstream.DataSource
import java.util.UUID
import java.util.concurrent.Executors

internal data class BooksPlayerState(
    val item: BooksItem? = null,
    val session: BooksPlaybackSession? = null,
    val positionMs: Long = 0,
    val playing: Boolean = false,
    val wantsPlay: Boolean = false,
    val speed: Float = 1f,
    val status: String = "",
    val failed: Boolean = false,
    val seekGeneration: Long = 0,
    val tvAudioIntent: BooksTvAudioIntent? = null,
)

internal class BooksPlayback(context: Context, private val render: (BooksPlayerState) -> Unit) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val deviceId by lazy {
        val prefs = app.getSharedPreferences("fitbaus_books_player", Context.MODE_PRIVATE)
        prefs.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            check(prefs.edit().putString("device_id", it).commit())
        }
    }
    private var state = BooksPlayerState()
    private var player: ExoPlayer? = null
    private var api: BooksPlaybackApi? = null
    private var generation = 0L
    private var opening = 0
    private var destroyed = false
    private var syncInFlight = false
    private var listened = 0L
    private var lastClock = 0L
    private var wasPlaying = false
    private var lastSync = 0L
    private var touched = false
    private var dirty = false
    private var speed = 1f
    private var syncFailed = false
    private var tvIntent: BooksTvAudioIntent? = null
    private var tvPosition = 0L
    private var tvPlaying = false
    private var tvReportState = ""
    private var tvReportTime = 0L
    private var audioBlockedUntil = 0L
    private var tvFailure = false
    private val recovery = BooksAudioRecovery()
    private var retryTask: Runnable? = null

    private val ticker = object : Runnable {
        override fun run() {
            val engine = player ?: return
            sample()
            publish()
            if (state.session != null && touched && SystemClock.elapsedRealtime() - lastSync >= 15_000) sync()
            if (player === engine) main.postDelayed(this, 500)
        }
    }

    fun open(connection: BooksConnection, item: BooksItem) {
        if (destroyed) return
        stop()
        val ticket = generation
        val client = BooksPlaybackApi(connection)
        state = BooksPlayerState(item = item, speed = speed, status = "Opening audiobook…")
        render(state)
        opening++
        worker.submit {
            val result = runCatching { client.start(item.id, deviceId) }
            main.post {
                opening--
                if (destroyed || ticket != generation) {
                    result.getOrNull()?.let { session ->
                        worker.submit { runCatching { client.update(session, session.resumeMs, 0, true, false) } }
                    }
                    shutdownIfDone()
                } else {
                    result.fold(
                        onSuccess = { session -> prepare(connection, client, session) },
                        onFailure = {
                            state = state.copy(status = "Could not open audiobook. Check the server and try again.", failed = true)
                            render(state)
                        },
                    )
                }
            }
        }
    }

    private fun prepare(connection: BooksConnection, client: BooksPlaybackApi, session: BooksPlaybackSession) {
        api = client
        state = state.copy(session = session, positionMs = session.resumeMs, status = "Buffering…")
        try {
            val urls = session.tracks.map { it.url }.toSet()
            val sourceFactory = ProgressiveMediaSource.Factory(DataSource.Factory { BooksAudioDataSource(connection.session, urls) })
            val sources = session.tracks.map { sourceFactory.createMediaSource(MediaItem.fromUri(it.url)) }
            val engine = ExoPlayer.Builder(app)
                .setLooper(Looper.getMainLooper())
                .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
                .setHandleAudioBecomingNoisy(true)
                .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 30_000, 1_500, 3_000)
                    .setTargetBufferBytes(4 * 1024 * 1024).build())
                .build()
            player = engine
            engine.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (player !== engine) return
                    sample()
                    if (!isPlaying && touched) sync()
                    publish()
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (player !== engine) return
                    if (playbackState == Player.STATE_READY) {
                        cancelRetry()
                        recovery.reset()
                    }
                    if (playbackState == Player.STATE_ENDED) {
                        cancelRetry()
                        recovery.reset()
                        sample()
                        touched = true
                        dirty = true
                        sync()
                    }
                    publish()
                }

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (player !== engine || tvIntent != null) return
                    if (!playWhenReady) cancelRetry()
                    publish()
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (player !== engine || tvIntent != null) return
                    sample()
                    val position = currentPosition()
                    cancelRetry()
                    state = state.copy(positionMs = position)
                    val networkCode = error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                    if (BooksAudioRecovery.retryable(error, networkCode)) {
                        recovery.failedAt(position)
                        scheduleRetry(engine)
                    } else {
                        recovery.reset()
                        state = state.copy(failed = true, status = "Audio playback failed. Try again.")
                    }
                    sync()
                    publish()
                }
            })
            val start = session.locate(session.resumeMs)
            engine.setMediaSources(sources, start.index, start.positionMs)
            engine.setPlaybackSpeed(speed)
            lastClock = SystemClock.elapsedRealtime()
            lastSync = lastClock
            engine.prepare()
            if (localAudioAllowed()) engine.play()
            main.post(ticker)
            publish()
        } catch (_: Exception) {
            player?.release()
            player = null
            state = state.copy(failed = true, status = "Could not prepare audiobook audio.")
            render(state)
        }
    }

    private fun cancelRetry() {
        retryTask?.let { main.removeCallbacks(it) }
        retryTask = null
    }

    private fun scheduleRetry(engine: ExoPlayer) {
        if (!engine.playWhenReady || !localAudioAllowed() || tvIntent != null) return
        val delay = recovery.nextDelayMs()
        if (delay == null) {
            engine.pause()
            return
        }
        val ticket = generation
        val task = object : Runnable {
            override fun run() {
                if (retryTask !== this) return
                retryTask = null
                if (destroyed || generation != ticket || player !== engine || tvIntent != null ||
                    !engine.playWhenReady || !localAudioAllowed() || state.failed) return
                retryLocal(engine)
            }
        }
        retryTask = task
        main.postDelayed(task, delay)
    }

    private fun retryLocal(engine: ExoPlayer) {
        val session = state.session ?: return
        val position = recovery.beginAttempt() ?: return
        val target = session.locate(position)
        try {
            engine.seekTo(target.index, target.positionMs)
            engine.prepare()
        } catch (_: Exception) {
            state = state.copy(positionMs = position, failed = true, status = "Could not prepare audiobook audio.")
            recovery.reset()
            engine.pause()
        }
        publish()
    }

    private fun setLocalPlaying(engine: ExoPlayer, playing: Boolean) {
        if (!playing) {
            cancelRetry()
            engine.pause()
        } else if (recovery.waiting) {
            cancelRetry()
            recovery.allowManualAttempt()
            engine.play()
            retryLocal(engine)
        } else {
            if (engine.playbackState == Player.STATE_ENDED) seek(0)
            engine.play()
        }
    }

    fun toggle() {
        val engine = player ?: return
        if (state.failed) return
        val remote = tvIntent
        if (remote != null) {
            setRemotePlaying(state.session ?: return, !remote.playing)
            return
        }
        if (!localAudioAllowed()) return
        tvFailure = false
        sample()
        setLocalPlaying(engine, !engine.playWhenReady || engine.playbackState == Player.STATE_ENDED)
        publish()
    }

    fun setRemotePlaying(session: BooksPlaybackSession, playing: Boolean) {
        val engine = player ?: return
        if (state.failed || state.session !== session) return
        val remote = tvIntent
        if (remote != null) {
            if (remote.playing == playing) return
            val restart = playing && tvPosition >= session.durationMs
            tvIntent = if (restart) BooksTvAudioIntent(0, remote.seek + 1, true) else remote.copy(playing = playing)
            tvPlaying = false
            tvReportState = "loading"
            if (restart) state = state.copy(seekGeneration = state.seekGeneration + 1)
            publish()
            return
        }
        if (!localAudioAllowed() && playing) return
        val current = engine.playWhenReady && engine.playbackState != Player.STATE_ENDED
        if (current == playing) return
        sample()
        setLocalPlaying(engine, playing)
        publish()
    }

    fun seek(positionMs: Long) {
        val engine = player ?: return
        val session = state.session ?: return
        if (state.failed) return
        sample()
        val remote = tvIntent
        if (remote != null) {
            tvIntent = BooksTvAudioIntent(positionMs.coerceIn(0L, session.durationMs), remote.seek + 1, remote.playing)
            tvPlaying = false
            tvReportState = "loading"
            state = state.copy(seekGeneration = state.seekGeneration + 1)
            publish()
            return
        }
        val target = session.locate(positionMs)
        state = state.copy(seekGeneration = state.seekGeneration + 1)
        recovery.moveTo(session.position(target.index, target.positionMs))
        if (!recovery.waiting) engine.seekTo(target.index, target.positionMs)
        touched = true
        dirty = true
        publish()
        sync()
    }

    fun speed(value: Float) {
        if (value !in 0.5f..2.5f || tvIntent != null) return
        speed = value
        player?.setPlaybackSpeed(value)
        publish()
    }

    private fun localAudioAllowed(): Boolean = SystemClock.elapsedRealtime() >= audioBlockedUntil

    fun beginTvAudio(session: BooksPlaybackSession): Boolean {
        val engine = player ?: return false
        if (state.session !== session || state.failed || tvIntent != null || recovery.active ||
            !localAudioAllowed() || speed != 1f) return false
        sample()
        tvPosition = currentPosition()
        tvIntent = BooksTvAudioIntent(tvPosition, 0, engine.playWhenReady && engine.playbackState != Player.STATE_ENDED)
        tvPlaying = false
        tvReportState = "loading"
        tvReportTime = 0
        tvFailure = false
        engine.volume = 0f
        engine.pause()
        wasPlaying = false
        publish()
        return true
    }

    fun reportTvAudio(session: BooksPlaybackSession, report: BooksTvAudioReport, stopping: Boolean) {
        val remote = tvIntent ?: return
        if (state.session !== session || state.failed) return
        if (report.state == "loading" || report.state == "error") {
            tvPlaying = false
            tvReportState = report.state
            publish()
            return
        }
        if (report.state == "stopped" && !stopping) return
        if (!stopping && report.state == "playing" && !remote.playing) return
        val position = session.position(report.track, report.positionMs)
        val now = SystemClock.elapsedRealtime()
        if (tvPlaying && tvReportTime > 0 && position > tvPosition) {
            listened += minOf(position - tvPosition, (now - tvReportTime).coerceIn(0L, 3000L))
        }
        if (position != tvPosition) {
            touched = true
            dirty = true
        }
        tvPosition = position
        tvReportTime = now
        tvPlaying = report.state == "playing" && !stopping
        tvReportState = report.state
        if (report.state == "finished" && !stopping && remote.playing) {
            val next = session.tracks.getOrNull(report.track + 1)
            tvIntent = if (next != null) BooksTvAudioIntent(next.offsetMs, remote.seek + 1, true)
                else remote.copy(playing = false)
            tvPlaying = false
            tvReportState = if (next != null) "loading" else "finished"
            state = state.copy(seekGeneration = state.seekGeneration + 1)
            touched = true
            dirty = true
            sync()
        }
        publish()
    }

    fun endTvAudio(session: BooksPlaybackSession, confirmed: Boolean) {
        val remote = tvIntent ?: return
        if (state.session !== session) return
        val engine = player ?: return
        val position = tvPosition
        tvIntent = null
        tvPlaying = false
        tvReportTime = 0
        tvFailure = !confirmed
        if (!confirmed) audioBlockedUntil = maxOf(audioBlockedUntil, SystemClock.elapsedRealtime() + 20_000L)
        val target = session.locate(position)
        state = state.copy(seekGeneration = state.seekGeneration + 1)
        engine.pause()
        engine.seekTo(target.index, target.positionMs)
        if (engine.playbackState == Player.STATE_IDLE) engine.prepare()
        engine.volume = 1f
        wasPlaying = false
        lastClock = SystemClock.elapsedRealtime()
        if (confirmed && remote.playing && position < session.durationMs) engine.play()
        publish()
        sync()
    }

    fun stop() {
        generation++
        cancelRetry()
        main.removeCallbacks(ticker)
        sample()
        val session = state.session
        val client = api
        val position = currentPosition()
        recovery.reset()
        val delta = listened
        val includeProgress = touched
        val engine = player
        if (tvIntent != null) audioBlockedUntil = maxOf(audioBlockedUntil, SystemClock.elapsedRealtime() + 20_000L)
        tvIntent = null
        tvPlaying = false
        tvReportTime = 0
        tvFailure = false
        player = null
        engine?.release()
        api = null
        listened = 0
        lastClock = 0
        wasPlaying = false
        syncInFlight = false
        syncFailed = false
        touched = false
        dirty = false
        state = BooksPlayerState(speed = speed)
        if (session != null && client != null) {
            worker.submit { runCatching { client.update(session, position, delta, true, includeProgress) } }
        }
        render(state)
    }

    fun destroy() {
        stop()
        destroyed = true
        shutdownIfDone()
    }

    private fun shutdownIfDone() {
        if (destroyed && opening == 0) worker.shutdown()
    }

    private fun sample() {
        val engine = player ?: return
        val now = SystemClock.elapsedRealtime()
        if (tvIntent != null) {
            lastClock = now
            wasPlaying = false
            return
        }
        if (wasPlaying && lastClock > 0) {
            listened += (now - lastClock).coerceIn(0, 2_000)
            touched = true
            dirty = true
        }
        lastClock = now
        wasPlaying = engine.isPlaying
    }

    fun currentPosition(): Long {
        if (tvIntent != null) return tvPosition
        val engine = player ?: return state.positionMs
        val session = state.session ?: return 0
        if (engine.playbackState == Player.STATE_ENDED) return session.durationMs
        recovery.positionMs?.let { return it }
        if (engine.currentMediaItemIndex !in session.tracks.indices) return state.positionMs
        return session.position(engine.currentMediaItemIndex, engine.currentPosition)
    }

    private fun sync() {
        val session = state.session ?: return
        val client = api ?: return
        if (!dirty || syncInFlight) return
        val ticket = generation
        val position = currentPosition()
        val delta = listened
        listened = 0
        lastSync = SystemClock.elapsedRealtime()
        syncInFlight = true
        dirty = false
        worker.submit {
            val result = runCatching { client.update(session, position, delta, false) }
            main.post {
                if (generation == ticket && !destroyed) {
                    syncInFlight = false
                    syncFailed = result.isFailure
                    if (syncFailed) dirty = true
                    publish()
                }
            }
        }
    }

    private fun publish() {
        val engine = player
        val remote = tvIntent
        val label = when {
            state.failed -> state.status
            remote != null -> when {
                tvReportState == "finished" -> "Finished"
                tvPlaying -> "Playing on Roku"
                !remote.playing && tvReportState == "paused" -> "Paused on Roku"
                else -> "Connecting to Roku…"
            }
            !localAudioAllowed() -> "Waiting for Roku audio to stop…"
            tvFailure -> "Roku disconnected. Press Play to resume on bike."
            engine == null -> state.status
            recovery.active -> recovery.status(engine.playWhenReady)
            engine.playbackState == Player.STATE_BUFFERING -> "Buffering…"
            engine.playbackState == Player.STATE_ENDED -> "Finished"
            engine.isPlaying -> "Playing"
            else -> "Paused"
        }
        state = state.copy(
            positionMs = currentPosition(),
            playing = if (remote != null) tvPlaying else engine?.isPlaying == true,
            wantsPlay = remote?.playing ?: (engine?.playWhenReady == true && engine.playbackState != Player.STATE_ENDED),
            tvAudioIntent = remote,
            speed = speed,
            status = label,
        )
        render(if (syncFailed) state.copy(status = "$label · Progress sync unavailable") else state)
    }
}
