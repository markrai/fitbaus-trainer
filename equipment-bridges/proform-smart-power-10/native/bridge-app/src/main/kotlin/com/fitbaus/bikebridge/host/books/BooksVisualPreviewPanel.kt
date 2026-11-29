package com.fitbaus.bikebridge.host.books

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import kotlin.math.abs
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

internal class BooksVisualPreviewPanel(
    context: Context,
    private val store: TranscriberConnectionStore,
    private val sourceCurrent: (BooksConnection) -> Boolean,
    private val refresh: () -> Unit,
) {
    private val carousel = BooksVisualCarousel()
    val view: LinearLayout = CarouselView(context) { older ->
        if (older) carousel.older() else carousel.newer()
        refresh()
    }.apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        visibility = View.GONE
        contentDescription = "Illustration history. Swipe right for older images, left for newer images."
    }
    private val slots = List(BooksVisualCarousel.VISIBLE_COUNT) {
        ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(0xfffafafa.toInt())
            visibility = View.GONE
            setOnClickListener {
                val index = slotsIndex(this)
                targets.getOrNull(index)?.let { target ->
                    carousel.select(target.occurrence)
                    refresh()
                }
            }
        }.also { view.addView(it, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)) }
    }
    private fun slotsIndex(image: ImageView): Int = view.indexOfChild(image)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val density = context.resources.displayMetrics.density
    private var preferences = BooksVisualPreferences()
    private var stageWidth = 0
    private var stageHeight = 0
    private var binding: Binding? = null
    private var job: Job? = null
    private data class Displayed(val ticket: BooksVisualTicket, val bitmap: Bitmap)
    private val displayed = mutableMapOf<BooksVisualOccurrence, Displayed>()
    private var targets = emptyList<BooksVisualTicket>()
    private val failedDecode = mutableSetOf<BooksVisualTicket>()
    private var historyContext: BooksVisualHistoryContext? = null
    @Volatile private var renderEnabled = false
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

    fun hasIllustrations(): Boolean = binding?.let { it.current() && it.playback?.hasIllustrations() == true } == true

    fun update(state: BooksPlayerState, revision: String, books: BooksConnection, enabled: Boolean,
               presentation: BooksVisualPreferences) {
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
        renderEnabled = enabled
        preferences = presentation
        carousel.configure(presentation)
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
        if (!enabled) {
            if (historyContext != null || targets.isNotEmpty() || displayed.isNotEmpty()) {
                carousel.clear()
                historyContext = null
                failedDecode.clear()
                clearImages()
            }
            if (job == null && playback.needsWork(allowImages = false)) {
                submit(active) {
                    playback.workOne(allowImages = false)
                    Result()
                }
            }
            return
        }
        val context = playback.historyContext()
        if (context == null) {
            view.visibility = View.GONE
        } else {
            val previous = historyContext
            if (previous != null && (previous.candidateId != context.candidateId || previous.seek != context.seek)) {
                carousel.clear()
                clearImages()
            }
            historyContext = context
            val live = playback.preview()
            carousel.update(live?.occurrence)
            targets = carousel.visible().mapNotNull { playback.historyTicket(it, context.candidateId) }
            if (previous != null && previous.candidateId == context.candidateId &&
                previous.seek == context.seek && previous.scope != context.scope) {
                for (ticket in targets) {
                    val retained = displayed[ticket.occurrence] ?: continue
                    if (retained.ticket.image == ticket.image) displayed[ticket.occurrence] = retained.copy(ticket = ticket)
                }
            }
            renderSlots()
            if (job != null) return
            val selected = carousel.selected()
            val needed = targets.sortedBy { if (it.occurrence == selected) 0 else 1 }
                .firstOrNull { displayed[it.occurrence]?.ticket != it && it !in failedDecode }
            if (needed != null) {
                submit(active) {
                    val bytes = if (!renderEnabled) null else if (playback.preview() == needed) playback.read(needed) else playback.readHistory(needed)
                    val bitmap = try { bytes?.let { decode(needed, it) } } catch (_: Exception) { null }
                    Result(ticket = needed, bitmap = bitmap)
                }
                return
            }
        }
        if (job == null && playback.needsWork()) {
            submit(active) {
                playback.workOne(allowImages = renderEnabled)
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
                clearImages()
                carousel.clear()
                historyContext = null
                active.playback?.close()
                active.playback = null
                initializationRetryAt = SystemClock.elapsedRealtime() + BooksVisualPlayback.MAX_RETRY_MS
                return
            }
            result.playback?.let { active.playback = it }
            refresh()
            val ticket = result.ticket
            val bitmap = result.bitmap
            if (ticket != null && renderEnabled && binding === active && active.current() &&
                ticket in targets && active.playback?.historyTicket(ticket.occurrence, ticket.candidateId) == ticket) {
                if (bitmap != null) {
                    displayed[ticket.occurrence] = Displayed(ticket, bitmap)
                    renderSlots()
                } else {
                    failedDecode.add(ticket)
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
        val params = view.layoutParams ?: return
        val maxHeight = (preferences.size.maxHeightDp * density + 0.5f).toInt()
        val imageHeight = BooksVisualPreviewLayout.illustrationHeight(height, maxHeight, preferences.size)
        val lift = (height.toLong() * 8 / 100).toInt().coerceAtLeast(0)
        val visibleHeight = if (targets.isEmpty()) 0 else imageHeight + lift
        if (view.paddingBottom != lift) view.setPadding(0, 0, 0, lift)
        if (params.width != width || params.height != visibleHeight) {
            params.width = width
            params.height = visibleHeight
            view.layoutParams = params
        }
    }

    private fun renderSlots() {
        val selected = carousel.selected()
        for (index in slots.indices) {
            val slot = slots[index]
            val target = targets.getOrNull(index)
            val image = target?.let { displayed[it.occurrence] }?.takeIf { it.ticket == target }
            if (image == null) slot.setImageDrawable(null)
            else if ((slot.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap !== image.bitmap) {
                slot.setImageBitmap(image.bitmap)
            }
            slot.visibility = if (target == null) View.GONE else if (image == null) View.INVISIBLE else View.VISIBLE
            val focused = target != null && target.occurrence == selected
            val weight = if (focused) 1.5f else 1f
            val params = slot.layoutParams as LinearLayout.LayoutParams
            if (params.weight != weight) {
                params.weight = weight
                slot.layoutParams = params
            }
            slot.alpha = if (focused) 1f else 0.35f
            slot.contentDescription = if (target == null) null else
                "Illustration ${target.occurrence.index + 1}" + if (target.occurrence == selected) ", selected" else ", tap to highlight"
        }
        displayed.entries.removeAll { (_, value) -> value.ticket !in targets }
        failedDecode.retainAll(targets.toSet())
        view.visibility = if (displayed.isEmpty()) View.GONE else View.VISIBLE
        resize(stageWidth, stageHeight)
    }

    private fun clearImages() {
        targets = emptyList()
        renderSlots()
    }

    fun clear() {
        renderEnabled = false
        binding?.let {
            it.closed = true
            it.playback?.close()
        }
        binding = null
        initializationRetryAt = 0L
        carousel.clear()
        historyContext = null
        failedDecode.clear()
        job?.cancel()
        clearImages()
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

    private class CarouselView(context: Context, private val swipe: (Boolean) -> Unit) : LinearLayout(context) {
        private val threshold = maxOf(ViewConfiguration.get(context).scaledTouchSlop * 2,
            (24 * resources.displayMetrics.density).toInt())
        private var downX = 0f
        private var downY = 0f
        private var dragging = false

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - downX
                    if (abs(dx) >= threshold && abs(dx) > abs(event.y - downY)) {
                        dragging = true
                        return true
                    }
                }
            }
            return super.onInterceptTouchEvent(event)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    dragging = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(event.x - downX) >= threshold && abs(event.x - downX) > abs(event.y - downY)) dragging = true
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    val dx = event.x - downX
                    if (dragging && abs(dx) >= threshold) swipe(dx > 0)
                    else performClick()
                    dragging = false
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    return true
                }
            }
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }
    }

    private companion object {
        const val MAX_BITMAP_BYTES = 1024 * 600 * 4
    }
}
