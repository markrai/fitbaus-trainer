package com.fitbaus.bikebridge.host.books

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.ImageView
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

internal class BooksVisualPreviewPanel(
    context: Context,
    private val store: TranscriberConnectionStore,
    private val sourceCurrent: (BooksConnection) -> Boolean,
    private val refresh: () -> Unit,
) {
    val view = ImageView(context).apply {
        visibility = View.GONE
        scaleType = ImageView.ScaleType.FIT_CENTER
        setBackgroundColor(0xfffafafa.toInt())
        contentDescription = "Original EPUB illustration, unqualified preview"
    }
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val maxHeight = (220 * context.resources.displayMetrics.density + 0.5f).toInt()
    private var stageWidth = 0
    private var stageHeight = 0
    private var binding: Binding? = null
    private var job: Job? = null
    private var displayed: BooksVisualTicket? = null
    private var failedDecode: BooksVisualTicket? = null
    private var destroyed = false
    private var initializationRetryAt = 0L

    private class Binding(
        val itemId: String,
        val session: BooksPlaybackSession,
        val revision: String,
        val books: BooksConnection,
        val paired: TranscriberConnectionStore.RecordSnapshot,
        private val sourceCurrent: (BooksConnection) -> Boolean,
    ) {
        @Volatile var closed = false
        var playback: BooksVisualPlayback? = null
        fun current(): Boolean = !closed && paired.isCurrent() && sourceCurrent(books)
        fun matches(state: BooksPlayerState, revision: String, books: BooksConnection): Boolean =
            !state.failed && state.item?.id == itemId && state.session === session &&
                this.revision == revision && this.books === books && current()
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

    private data class Result(val playback: BooksVisualPlayback? = null, val ticket: BooksVisualTicket? = null,
                              val bitmap: Bitmap? = null)

    fun update(state: BooksPlayerState, revision: String, books: BooksConnection) {
        if (destroyed) return
        val item = state.item
        val session = state.session
        if (state.failed || item == null || session == null || !sourceCurrent(books)) {
            clear()
            return
        }
        val active = binding?.takeIf { it.matches(state, revision, books) } ?: run {
            clear()
            val paired = store.snapshot() ?: return
            Binding(item.id, session, revision, books, paired, sourceCurrent).also { binding = it }
        }
        val playback = active.playback
        if (playback == null) {
            if (job == null && SystemClock.elapsedRealtime() >= initializationRetryAt) submit(active) {
                val remote = BooksVisualPlayback.remote(active.itemId, active.session, active.revision,
                    active.paired.connection(), active.books, active::current)
                Result(playback = remote)
            }
            return
        }
        playback.advance(state, revision)
        val ticket = playback.preview()
        if (ticket != displayed) clearImage()
        if (failedDecode != ticket) failedDecode = null
        if (job != null) return
        if (ticket != null && ticket != displayed && ticket != failedDecode) {
            submit(active) {
                val bytes = playback.read(ticket)
                val bitmap = try { bytes?.let { decode(ticket, it) } } catch (_: Exception) { null }
                Result(ticket = ticket, bitmap = bitmap)
            }
        } else if (playback.needsWork()) {
            submit(active) {
                playback.workOne()
                Result()
            }
        }
    }

    private fun submit(active: Binding, work: () -> Result) {
        val task = Job()
        job = task
        try {
            worker.execute {
                var result: Result? = null
                try {
                    if (task.begin() && active.current()) result = work()
                } catch (_: Exception) {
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
            result?.bitmap?.recycle()
            result?.playback?.close()
            return
        }
        try {
            if (destroyed || binding !== active || !active.current()) {
                result?.bitmap?.recycle()
                result?.playback?.close()
                return
            }
            if (result == null) {
                clearImage()
                active.playback?.close()
                active.playback = null
                initializationRetryAt = SystemClock.elapsedRealtime() + BooksVisualPlayback.MAX_RETRY_MS
                return
            }
            result.playback?.let { active.playback = it }
            refresh()
            val ticket = result.ticket
            val bitmap = result.bitmap
            if (ticket != null && binding === active && active.current() &&
                active.playback?.preview() == ticket) {
                if (bitmap != null) {
                    displayed = ticket
                    view.setImageBitmap(bitmap)
                    view.visibility = View.VISIBLE
                    resize(stageWidth, stageHeight)
                } else {
                    failedDecode = ticket
                }
            } else {
                bitmap?.recycle()
            }
        } finally {
            job = null
        }
    }

    fun resize(width: Int, height: Int) {
        stageWidth = width
        stageHeight = height
        val ticket = displayed ?: return
        val size = BooksVisualPreviewLayout.fit(ticket.image.width, ticket.image.height,
            width, height, maxHeight) ?: return
        val params = view.layoutParams ?: return
        if (params.width != size.width || params.height != size.height) {
            params.width = size.width
            params.height = size.height
            view.layoutParams = params
        }
    }

    private fun clearImage() {
        if (displayed != null || view.visibility != View.GONE) {
            displayed = null
            view.setImageDrawable(null)
            view.visibility = View.GONE
        }
    }

    fun clear() {
        binding?.let {
            it.closed = true
            it.playback?.close()
        }
        binding = null
        initializationRetryAt = 0L
        failedDecode = null
        job?.cancel()
        clearImage()
    }

    fun destroy() {
        destroyed = true
        clear()
        worker.shutdownNow()
    }

    private fun decode(ticket: BooksVisualTicket, bytes: ByteArray): Bitmap? {
        if (Thread.currentThread().isInterrupted) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth != ticket.image.width || bounds.outHeight != ticket.image.height) return null
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: return null
        if (Thread.currentThread().isInterrupted || bitmap.width != ticket.image.width ||
            bitmap.height != ticket.image.height || bitmap.allocationByteCount > MAX_BITMAP_BYTES) {
            bitmap.recycle()
            return null
        }
        return bitmap
    }

    private companion object {
        const val MAX_BITMAP_BYTES = 1024 * 600 * 4
    }
}
