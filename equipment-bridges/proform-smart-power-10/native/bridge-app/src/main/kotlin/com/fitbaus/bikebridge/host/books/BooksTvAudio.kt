package com.fitbaus.bikebridge.host.books

import org.json.JSONObject

internal data class BooksTvAudioIntent(val positionMs: Long, val seek: Long, val playing: Boolean)

internal data class BooksTvAudioCommand(
    val generation: Int, val seek: Int, val track: Int, val positionMs: Long,
    val mode: String, val format: String,
) {
    fun payload(session: String): JSONObject = JSONObject().put("session", session).put("command",
        JSONObject().put("generation", generation).put("seek", seek).put("track", track)
            .put("position_ms", positionMs).put("mode", mode).put("format", format))
}

internal data class BooksTvAudioReport(val generation: Int, val track: Int, val positionMs: Long, val state: String) {
    companion object {
        fun parse(json: JSONObject?): BooksTvAudioReport? {
            if (json == null) return null
            val generation = json.opt("generation") as? Int ?: return null
            val track = json.opt("track") as? Int ?: return null
            val ms = when (val position = json.opt("position_ms")) {
                is Int -> position.toLong()
                is Long -> position
                else -> return null
            }
            val state = json.opt("state") as? String ?: return null
            if (generation < 0 || track < 0 || ms < 0 ||
                state !in setOf("loading", "playing", "paused", "stopped", "finished", "error")) return null
            return BooksTvAudioReport(generation, track, ms, state)
        }
    }
}

internal class BooksTvAudioCommands(private val session: BooksPlaybackSession) {
    private var lastIntent: BooksTvAudioIntent? = null
    private var command: BooksTvAudioCommand? = null

    fun next(intent: BooksTvAudioIntent, stopping: Boolean): BooksTvAudioCommand {
        val previous = command
        val old = lastIntent
        val mode = if (stopping) "stopped" else if (intent.playing) "playing" else "paused"
        if (previous != null && previous.mode == "stopped") return previous
        if (previous != null && stopping) {
            return previous.copy(generation = previous.generation + 1, mode = mode).also { command = it }
        }
        val changedSeek = old == null || intent.seek != old.seek
        if (previous != null && !changedSeek && previous.mode == mode) return previous
        val generation = (previous?.generation ?: -1) + 1
        val target = session.locate(intent.positionMs)
        val format = requireNotNull(session.tracks[target.index].rokuFormat)
        val next = if (previous != null && !changedSeek) previous.copy(generation = generation, mode = mode)
            else BooksTvAudioCommand(generation, generation, target.index, target.positionMs, mode, format)
        lastIntent = intent
        command = next
        return next
    }

    fun accepts(report: BooksTvAudioReport): Boolean {
        val active = command ?: return false
        return report.generation == active.generation && report.track == active.track &&
            report.positionMs <= session.tracks[active.track].durationMs
    }
}

internal fun verifyTvAudioManifest(manifest: JSONObject, itemId: String, sourceId: String,
                                   playback: BooksPlaybackSession): String {
    require(manifest.getString("source_id") == sourceId && manifest.getString("item_id") == itemId)
    val revision = manifest.getString("audio_revision")
    require(revision.matches(Regex("[0-9a-f]{64}")))
    require(manifest.getLong("duration_ms") == playback.durationMs)
    val rows = manifest.getJSONArray("tracks")
    require(rows.length() == playback.tracks.size)
    playback.tracks.forEachIndexed { index, track ->
        val row = rows.getJSONObject(index)
        require(track.rokuFormat != null && track.durationMs <= Int.MAX_VALUE.toLong())
        require(row.getString("file_id") == track.url.substringAfterLast('/'))
        require(row.getLong("offset_ms") == track.offsetMs && row.getLong("duration_ms") == track.durationMs)
        require(row.getLong("size") in 1L..(2L * 1024 * 1024 * 1024))
    }
    return revision
}
