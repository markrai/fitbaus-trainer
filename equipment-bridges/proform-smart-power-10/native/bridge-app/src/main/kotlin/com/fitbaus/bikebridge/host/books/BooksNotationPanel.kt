package com.fitbaus.bikebridge.host.books

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

internal data class BooksNotationOverlay(val span: BooksNotationSpan, val bitmap: Bitmap)

internal class BooksNotationPanel(
    private val store: TranscriberConnectionStore,
    private val sourceCurrent: (BooksConnection) -> Boolean,
    private val refresh: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var binding: Binding? = null
    private var job: Job? = null
    private var destroyed = false
    private var missingPairingWindow: Long? = null

    private class Binding(
        val source: BooksNotationSource,
        val session: BooksPlaybackSession,
        val seek: Long,
        val books: BooksConnection,
        val paired: TranscriberConnectionStore.RecordSnapshot,
        private val sourceCurrent: (BooksConnection) -> Boolean,
    ) {
        @Volatile var closed = false
        val cache = BooksNotationCache(SystemClock::elapsedRealtime, ::current)
        var manifest: BooksNotationManifest? = null
        var retryAt = 0L
        var targets = emptyList<String>()
        val decoded = mutableMapOf<String, Bitmap>()
        val failed = mutableSetOf<String>()

        fun current(): Boolean = !closed && paired.isCurrent() && sourceCurrent(books)
        fun matches(state: BooksPlayerState, source: BooksNotationSource, books: BooksConnection): Boolean =
            this.source === source && session === state.session && seek == state.seekGeneration &&
                this.books === books && current()
        fun remote() = RemoteBooksNotation(paired.connection(), books, current = ::current)

        fun retireImages() {
            manifest = null
            targets = emptyList()
            decoded.clear()
            failed.clear()
        }
    }

    private class Job {
        private var thread: Thread? = null
        private var cancelled = false
        @Synchronized fun begin(): Boolean {
            if (cancelled) return false
            thread = Thread.currentThread()
            return true
        }
        @Synchronized fun finish() { thread = null }
        @Synchronized fun cancel() {
            cancelled = true
            thread?.interrupt()
        }
    }

    private sealed class Result {
        data class Loaded(val state: BooksNotationLoad) : Result()
        data class Decoded(val manifest: BooksNotationManifest, val key: String, val bitmap: Bitmap?) : Result()
    }

    fun update(state: BooksPlayerState, source: BooksNotationSource?, books: BooksConnection?): List<BooksNotationOverlay> {
        val session = state.session
        if (destroyed || state.failed || source == null || books == null || session == null ||
            state.item?.id != source.itemId || state.positionMs !in source.startMs until source.endMs ||
            !sourceCurrent(books)) {
            clear()
            return emptyList()
        }
        val active = binding?.takeIf { it.matches(state, source, books) } ?: run {
            clear()
            val paired = store.snapshot() ?: run {
                if (missingPairingWindow != source.startMs) {
                    missingPairingWindow = source.startMs
                    BooksNotationDiagnostics.report("pairing_missing window=${source.startMs}")
                }
                return emptyList()
            }
            Binding(source, session, state.seekGeneration, books, paired, sourceCurrent).also {
                binding = it
                missingPairingWindow = null
                BooksNotationDiagnostics.report("binding window=${source.startMs} staged=${source.stagedEligible}")
            }
        }
        val manifest = active.cache.manifest()
        if (manifest == null) {
            if (active.manifest != null) active.retireImages()
            if (job == null && SystemClock.elapsedRealtime() >= active.retryAt) {
                submit(active, "manifest") { Result.Loaded(active.remote().loadState(source)) }
            }
            return emptyList()
        }
        val plan = BooksNotationPresentation.plan(manifest, state.positionMs)
        active.targets = plan.targets
        active.decoded.keys.retainAll(plan.targets.toSet())
        if (job == null) {
            val key = plan.targets.firstOrNull { it !in active.decoded && it !in active.failed }
            if (key != null) submit(active, "image") {
                if (active.cache.manifest() !== manifest) return@submit null
                val bytes = active.cache.cached(key) ?: run {
                    val ticket = active.cache.beginImage(key) ?: return@submit null
                    val fetched = active.remote().fetch(manifest, key)
                    if (!active.cache.complete(ticket, fetched)) {
                        BooksNotationDiagnostics.report("image_cache_rejected window=${source.startMs}")
                        return@submit null
                    }
                    fetched
                }
                val bitmap = decode(manifest.images.getValue(key), bytes)
                Result.Decoded(manifest, key, bitmap)
            }
        }
        return BooksNotationPresentation.spans(manifest, plan.cueIndex, active.decoded.keys).map { (span, key) ->
            BooksNotationOverlay(span, active.decoded.getValue(key))
        }
    }

    private fun submit(active: Binding, operation: String, work: () -> Result?) {
        val task = Job()
        job = task
        try {
            worker.execute {
                var result: Result? = null
                try {
                    if (task.begin() && active.current()) result = work()
                } catch (error: Exception) {
                    if (active.current() && !Thread.currentThread().isInterrupted) {
                        BooksNotationDiagnostics.report("request_failed window=${active.source.startMs} " +
                            "operation=$operation reason=${BooksNotationDiagnostics.failure(error)}")
                    }
                    result = null
                } finally {
                    task.finish()
                    val completed = result
                    main.post { complete(task, active, completed) }
                }
            }
        } catch (_: RejectedExecutionException) {
            job = null
            clear()
        }
    }

    private fun complete(task: Job, active: Binding, result: Result?) {
        if (job !== task) {
            (result as? Result.Decoded)?.bitmap?.recycle()
            return
        }
        job = null
        if (destroyed || binding !== active || !active.current()) {
            (result as? Result.Decoded)?.bitmap?.recycle()
            if (binding === active) clear()
            if (!destroyed) refresh()
            return
        }
        when (result) {
            is Result.Loaded -> {
                active.retireImages()
                val manifest = result.state.manifest
                if (manifest != null) {
                    active.cache.install(manifest)
                    active.manifest = active.cache.manifest()
                } else active.retryAt = SystemClock.elapsedRealtime() +
                    (if (result.state.pending) PENDING_RETRY_MS else BooksNotationCache.LEASE_MS)
            }
            is Result.Decoded -> {
                if (active.cache.manifest() !== result.manifest || result.key !in active.targets) {
                    result.bitmap?.recycle()
                } else if (result.bitmap == null) {
                    active.failed.add(result.key)
                    BooksNotationDiagnostics.report("image_decode_rejected window=${active.source.startMs}")
                } else {
                    active.decoded[result.key] = result.bitmap
                    BooksNotationDiagnostics.report("image_decoded window=${active.source.startMs} " +
                        "width=${result.bitmap.width} height=${result.bitmap.height}")
                }
            }
            null -> {
                active.cache.clear()
                active.retireImages()
                active.retryAt = SystemClock.elapsedRealtime() + RETRY_MS
            }
        }
        refresh()
    }

    fun clear() {
        binding?.let {
            it.closed = true
            it.cache.clear()
            it.retireImages()
        }
        binding = null
        job?.cancel()
    }

    fun destroy() {
        destroyed = true
        clear()
        worker.shutdownNow()
    }

    private fun decode(image: BooksVisualImage, bytes: ByteArray): Bitmap? {
        if (Thread.currentThread().isInterrupted) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth != image.width || bounds.outHeight != image.height) return null
        val sample = if (image.width > 512 || image.height > 300) 2 else 1
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inScaled = false
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: return null
        if (Thread.currentThread().isInterrupted || bitmap.width !in 1..512 || bitmap.height !in 1..300 ||
            bitmap.allocationByteCount > MAX_BITMAP_BYTES) {
            bitmap.recycle()
            return null
        }
        return bitmap
    }

    private companion object {
        const val PENDING_RETRY_MS = 5_000L
        const val RETRY_MS = 15_000L
        const val MAX_BITMAP_BYTES = 512 * 300 * 4
    }
}
