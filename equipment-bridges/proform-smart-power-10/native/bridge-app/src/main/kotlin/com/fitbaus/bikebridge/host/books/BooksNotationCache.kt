package com.fitbaus.bikebridge.host.books

internal class BooksNotationCache(
    private val clockMs: () -> Long,
    private val current: () -> Boolean,
) {
    private var active: BooksNotationManifest? = null
    private var expires = 0L
    private var generation = 0L
    private var pending: Ticket? = null
    private val entries = LinkedHashMap<String, ByteArray>(4, 0.75f, true)
    private var retained = 0

    internal class Ticket internal constructor(val manifest: BooksNotationManifest, val image: BooksVisualImage,
                                                     internal val generation: Long)

    @Synchronized
    fun install(manifest: BooksNotationManifest) {
        clear()
        if (!current()) return
        active = manifest
        expires = clockMs() + LEASE_MS
    }

    @Synchronized
    fun manifest(): BooksNotationManifest? {
        if (active != null && (!current() || clockMs() >= expires)) clear()
        return active
    }

    @Synchronized
    fun begin(cueIndex: Int): Ticket? {
        val manifest = manifest() ?: return null
        if (pending != null) return null
        val key = manifest.forCue(cueIndex).firstOrNull { it.pngSha256 !in entries }?.pngSha256 ?: return null
        return beginImage(key)
    }

    @Synchronized
    fun beginImage(key: String): Ticket? {
        val manifest = manifest() ?: return null
        if (pending != null || key in entries) return null
        val image = manifest.images[key] ?: return null
        return Ticket(manifest, image, generation).also { pending = it }
    }

    @Synchronized
    fun complete(ticket: Ticket, bytes: ByteArray?): Boolean {
        if (pending !== ticket) return false
        pending = null
        if (manifest() !== ticket.manifest || ticket.generation != generation || bytes == null) return false
        try {
            RemoteBooksVisuals.verifyPng(ticket.image, bytes)
        } catch (_: IllegalArgumentException) {
            return false
        }
        if (bytes.size > MAX_BYTES) return false
        while (entries.isNotEmpty() && (entries.size >= MAX_ENTRIES || retained + bytes.size > MAX_BYTES)) {
            val entry = entries.entries.iterator()
            retained -= entry.next().value.size
            entry.remove()
        }
        entries[ticket.image.sha256] = bytes.copyOf()
        retained += bytes.size
        return true
    }

    @Synchronized
    fun cached(key: String): ByteArray? {
        if (manifest() == null) return null
        return entries[key]?.copyOf()
    }

    @Synchronized
    fun retainedBytes(): Int {
        manifest()
        return retained
    }

    @Synchronized
    fun clear() {
        active = null
        expires = 0
        generation++
        pending = null
        entries.clear()
        retained = 0
    }

    companion object {
        const val LEASE_MS = 60_000L
        const val MAX_ENTRIES = 4
        const val MAX_BYTES = 2 * 1024 * 1024
    }
}
