// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import com.fitbaus.workout.WorkoutMetric
import com.fitbaus.workout.WorkoutResult
import java.util.concurrent.Executors

class WorkoutHistoryActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var root: LinearLayout
    private lateinit var header: TextView
    private lateinit var body: LinearLayout
    private lateinit var importButton: Button
    private lateinit var importProgress: ProgressBar
    private lateinit var importMessage: TextView
    private var lastImportStatus: HistoryImportStatus? = null
    private var preparingImport = false
    private var deleting = false
    private var resumed = false
    private var openedScope: AthleteScope? = null
    private var athleteName = "Athlete"
    private fun scopeCurrent(): Boolean = openedScope != null && runtime()?.athleteScope() == openedScope
    private val importPoll = object : Runnable {
        override fun run() {
            if (!resumed) return
            refreshImport()
            main.postDelayed(this, 400L)
        }
    }
    private var generation = 0L
    private var offset = 0
    private var rows = emptyList<HistoryListRow>()
    private var listPosition = 0
    private var listTop = 0
    private var hasMore = false
    private var detail: HistoryDetail? = null
    private var showingDetail = false
    private var showingJson = false
    private var jsonPage = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        openedScope = runtime()?.athleteScope()
        if (!scopeCurrent()) { finish(); return }
        athleteName = runtime()?.activeAthlete()?.name ?: "Athlete"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(16, 16, 16))
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val toolbar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        toolbar.addView(button("Back") { goBack() })
        header = label("Workout History · $athleteName", 22f, Color.WHITE, true)
        toolbar.addView(header, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp(12)
        })
        importButton = button("Import History") { prepareImport() }
        toolbar.addView(importButton)
        root.addView(toolbar)
        importMessage = label("", 15f, Color.LTGRAY)
        root.addView(importMessage)
        importProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            visibility = View.GONE
        }
        root.addView(importProgress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(16)))
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        offset = savedInstanceState?.getInt("offset")?.coerceAtLeast(0) ?: 0
        refreshImport()
        if (lastImportStatus?.running != true) loadPage(offset)
    }

    override fun onResume() {
        super.onResume()
        if (!scopeCurrent()) { finish(); return }
        resumed = true
        main.removeCallbacks(importPoll)
        importPoll.run()
    }

    override fun onPause() {
        resumed = false
        main.removeCallbacks(importPoll)
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("offset", offset)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        generation++
        worker.shutdownNow()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    @Deprecated("Legacy back navigation for API 22 compatibility")
    override fun onBackPressed() = goBack()

    private fun runtime(): NativeWorkoutRuntime? = NativeBridgeService.instance?.workoutRuntime()

    private fun refreshImport() {
        if (!scopeCurrent()) { finish(); return }
        val runtime = runtime()
        val status = runtime?.historyImportStatus() ?: HistoryImportStatus()
        val previous = lastImportStatus
        lastImportStatus = status
        importButton.isEnabled = runtime?.view()?.ready == true && !status.running &&
            !preparingImport && !deleting && !showingDetail && !showingJson
        importMessage.visibility = if (status.message.isEmpty()) View.GONE else View.VISIBLE
        importMessage.text = status.message + if (status.running && status.total > 0)
            "  ·  ${status.processed} / ${status.total} records" else ""
        importProgress.visibility = if (status.running) View.VISIBLE else View.GONE
        if (status.running) {
            importProgress.isIndeterminate = status.total <= 0
            if (status.total > 0) importProgress.progress =
                ((status.processed * 1000 / status.total).coerceIn(0, 999)).toInt()
            if (previous?.running != true) {
                generation++
                showingDetail = false
                showingJson = false
                detail = null
                header.text = "Workout History · $athleteName"
                body.removeAllViews()
                body.addView(label("New workouts are disabled until the import finishes.", 16f, Color.LTGRAY))
            }
        } else if (previous?.running == true) {
            loadPage(0)
        }
    }

    private fun prepareImport() {
        val target = runtime() ?: return
        if (preparingImport || deleting || target.historyImportStatus().running || showingDetail) return
        if (target.view().session?.terminal == false) {
            AlertDialog.Builder(this).setMessage("Finish or discard the current workout before importing.")
                .setPositiveButton("OK", null).show()
            return
        }
        preparingImport = true
        refreshImport()
        worker.execute {
            val result = runCatching { HistoryImportSource.locate(applicationContext) }
            main.post {
                preparingImport = false
                if (!resumed || isFinishing || isDestroyed) return@post
                refreshImport()
                result.onSuccess { source ->
                    AlertDialog.Builder(this)
                        .setTitle("Import workout history")
                        .setMessage("Verify this SHA-256 against your trusted backup:\n\n" + source.expectedSha +
                            "\n\nChoose Import & link only if the phone history belongs to $athleteName." +
                            "\nExisting workouts will be retained.")
                        .setNegativeButton("Cancel", null)
                        .setNeutralButton("Import only") { _, _ -> startImport(source, false) }
                        .setPositiveButton("Import & link") { _, _ -> startImport(source, true) }
                        .show()
                }.onFailure {
                    AlertDialog.Builder(this).setMessage(
                        if (it is HistoryFormatException) it.message ?: "Invalid history archive"
                        else "Unable to read staged history files")
                        .setPositiveButton("OK", null).show()
                }
            }
        }
    }

    private fun startImport(source: HistoryImportSource, linkConfirmed: Boolean) {
        val scope = openedScope ?: return
        if (!scopeCurrent()) { finish(); return }
        if (runtime()?.importHistory(source, linkConfirmed, scope) != true) {
            AlertDialog.Builder(this).setMessage("Import unavailable. Finish any current workout and try again.")
                .setPositiveButton("OK", null).show()
        }
        refreshImport()
    }

    private fun goBack() {
        if (deleting) return
        generation++
        when {
            showingJson -> {
                showingJson = false
                detail?.let { renderDetail(it) }
            }
            showingDetail -> {
                showingDetail = false
                detail = null
                renderList()
            }
            else -> finish()
        }
    }

    private fun <T> query(read: (HistoryDetailLoader) -> T, done: (Result<T>) -> Unit) {
        val scope = openedScope ?: return
        if (!scopeCurrent()) { finish(); return }
        val token = ++generation
        worker.execute {
            val result = runCatching {
                val database = NativeWorkoutDatabase(applicationContext)
                try { database.readForAthlete(scope.athleteId) { read(HistoryDetailLoader(database)) } } finally { database.close() }
            }
            main.post {
                if (!isFinishing && !isDestroyed && generation == token) {
                    if (!scopeCurrent()) finish() else done(result)
                }
            }
        }
    }

    private fun loadPage(pageOffset: Int, afterDeletion: Boolean = false) {
        if (runtime()?.historyImportStatus()?.running == true) {
            refreshImport()
            return
        }
        showingDetail = false
        showingJson = false
        header.text = "Workout History · $athleteName"
        body.removeAllViews()
        body.addView(label("Loading workouts…", 16f, Color.LTGRAY))
        query({ it.list(pageOffset, PAGE_SIZE + 1) }) { result ->
            result.onSuccess {
                if (afterDeletion && it.isEmpty() && pageOffset > 0) {
                    loadPage((pageOffset - PAGE_SIZE).coerceAtLeast(0), afterDeletion = true)
                    return@onSuccess
                }
                offset = pageOffset
                hasMore = it.size > PAGE_SIZE
                rows = it.take(PAGE_SIZE)
                listPosition = 0
                listTop = 0
                renderList()
            }.onFailure {
                showError("Unable to load workout history") { loadPage(pageOffset) }
            }
        }
    }

    private fun renderList() {
        header.text = "Workout History · $athleteName"
        body.removeAllViews()
        if (rows.isEmpty()) {
            body.addView(label("No workouts recorded yet", 18f, Color.LTGRAY))
        } else {
            val list = ListView(this).apply {
                dividerHeight = dp(6)
                adapter = HistoryAdapter()
                setOnItemClickListener { _, _, position, _ ->
                    listPosition = firstVisiblePosition
                    listTop = getChildAt(0)?.top ?: 0
                    loadDetail(rows[position].listing)
                }
            }
            body.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            list.setSelectionFromTop(listPosition, listTop)
        }
        val navigation = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        navigation.addView(button("Newer") { loadPage((offset - PAGE_SIZE).coerceAtLeast(0)) }.apply {
            isEnabled = offset > 0
        })
        val pageLabel = if (rows.isEmpty()) "" else "${offset + 1}–${offset + rows.size}"
        navigation.addView(label(pageLabel, 14f, Color.LTGRAY).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        navigation.addView(button("Older") { loadPage(offset + PAGE_SIZE) }.apply { isEnabled = hasMore })
        body.addView(navigation)
    }

    private inner class HistoryAdapter : BaseAdapter() {
        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): HistoryListRow = rows[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val card = convertView as? LinearLayout ?: LinearLayout(this@WorkoutHistoryActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(10), dp(6), dp(10))
                background = GradientDrawable().apply {
                    setColor(Color.rgb(31, 31, 31))
                    cornerRadius = dp(6).toFloat()
                }
                val details = LinearLayout(this@WorkoutHistoryActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(label("", 18f, Color.WHITE, true))
                    addView(label("", 14f, Color.LTGRAY))
                    addView(label("", 13f, Color.LTGRAY))
                }
                addView(details, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(TextView(this@WorkoutHistoryActivity).apply {
                    text = "×"
                    textSize = 24f
                    gravity = Gravity.CENTER
                    setTextColor(Color.rgb(140, 140, 140))
                    isFocusable = false
                    isFocusableInTouchMode = false
                    val attributes = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                    try {
                        background = attributes.getDrawable(0)
                    } finally {
                        attributes.recycle()
                    }
                }, LinearLayout.LayoutParams(dp(48), dp(48)))
            }
            val item = getItem(position)
            val row = item.listing
            val details = card.getChildAt(0) as LinearLayout
            val time = if (row.activeMs != null) HistoryPresentation.duration(row.activeMs) + " active"
                else row.durationMinutes?.let { HistoryPresentation.number(it) + " min reported" } ?: "Unknown duration"
            (details.getChildAt(0) as TextView).text = (row.title ?: "Workout") + "    ·    " + time
            (details.getChildAt(1) as TextView).text = HistoryPresentation.date(row.startedMs) +
                "    ·    " + if (row.key.origin == HistoryOrigin.IMPORTED) "Imported" else "Bike"
            (details.getChildAt(2) as TextView).apply {
                text = item.subtitle
                visibility = if (item.subtitle.isEmpty()) View.GONE else View.VISIBLE
            }
            (card.getChildAt(1) as TextView).apply {
                contentDescription = "Delete ${row.title ?: "workout"} · ${HistoryPresentation.date(row.startedMs)}"
                setOnClickListener { confirmDelete(row) }
            }
            return card
        }
    }

    private fun confirmDelete(entry: UnifiedHistoryListing) {
        val target = runtime() ?: return
        if (deleting || target.historyImportStatus().running) return
        if (target.view().session?.terminal == false) {
            AlertDialog.Builder(this).setMessage("Finish or discard the current workout before deleting history.")
                .setPositiveButton("OK", null).show()
            return
        }
        val source = if (entry.key.origin == HistoryOrigin.IMPORTED) "Imported" else "Bike"
        AlertDialog.Builder(this)
            .setTitle("Delete workout?")
            .setMessage((entry.title ?: "Workout") + "\n" + HistoryPresentation.date(entry.startedMs) +
                " · $source\n\nPermanently delete this workout and its recorded samples from the bike? " +
                "This cannot be undone here.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ -> deleteWorkout(entry.key) }
            .show()
    }

    private fun deleteWorkout(key: HistoryKey) {
        val scope = openedScope ?: return
        if (!scopeCurrent()) { finish(); return }
        val target = runtime() ?: return
        if (deleting) return
        deleting = true
        val page = offset
        val token = ++generation
        body.removeAllViews()
        body.addView(label("Deleting workout…", 16f, Color.LTGRAY))
        refreshImport()
        target.deleteHistory(key, scope) { result ->
            main.post {
                deleting = false
                if (isFinishing || isDestroyed || generation != token) return@post
                if (!scopeCurrent()) { finish(); return@post }
                refreshImport()
                loadPage(page, afterDeletion = true)
                if (result != WorkoutResult.APPLIED && result != WorkoutResult.NO_OP) {
                    val message = if (result == WorkoutResult.REJECTED)
                        "Finish the current workout or wait for the import to finish before deleting."
                    else "Unable to delete workout. Check workout storage."
                    AlertDialog.Builder(this).setMessage(message).setPositiveButton("OK", null).show()
                }
            }
        }
    }

    private fun loadDetail(entry: UnifiedHistoryListing) {
        if (runtime()?.historyImportStatus()?.running == true) {
            refreshImport()
            return
        }
        showingDetail = true
        detail = null
        header.text = entry.title ?: "Workout"
        body.removeAllViews()
        body.addView(label("Loading workout…", 16f, Color.LTGRAY))
        query({ it.detail(entry) }) { result ->
            result.onSuccess { detail = it; renderDetail(it) }
                .onFailure { showError("Unable to load workout details") { loadDetail(entry) } }
        }
    }

    private fun renderDetail(value: HistoryDetail) {
        header.text = value.listing.title ?: "Workout"
        body.removeAllViews()
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(ScrollView(this).apply { addView(content) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        content.addView(label(value.lines.joinToString("\n"), 16f, Color.LTGRAY))
        if (value.warnings.isNotEmpty()) {
            section(content, "Data quality")
            content.addView(label(value.warnings.joinToString("\n"), 14f, Color.rgb(250, 204, 21)))
        }
        section(content, "Recorded observations")
        for (plot in value.plots) {
            val metric = HistoryPresentation.metricLabel(plot.metric)
            val suffix = if (plot.trace) " · summary trace" else ""
            content.addView(label(metric + suffix, 16f, Color.WHITE, true))
            if (plot.count == 0L) {
                content.addView(label("Unavailable", 14f, Color.LTGRAY))
                continue
            }
            content.addView(label(HistoryPresentation.averageLabel(plot), 14f, Color.LTGRAY))
            content.addView(HistoryPlotView(this, plot), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(112)))
            content.addView(label("0:00 — ${HistoryPresentation.duration(plot.durationSec * 1000)} · recorded time",
                12f, Color.LTGRAY))
        }
        value.recovery?.let { recovery ->
            section(content, "Heart Rate Recovery")
            val boundary = recovery.boundary
            if (boundary == null) {
                content.addView(label(recovery.unavailable ?: "Cooldown unavailable", 14f, Color.LTGRAY))
            } else {
                val source = if (boundary.estimated) "Estimated cooldown" else "Recorded cooldown"
                val evidence = if (recovery.trace) "Approximate · summary HR trace" else "Recorded HR"
                content.addView(label("$source · $evidence", 14f, Color.LTGRAY))
                val results = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                for (minute in 1..2) {
                    val reading = recovery.readings.firstOrNull { it.targetSecond == minute * 60L }
                    val approximate = boundary.estimated || recovery.trace ||
                        recovery.baseline?.second != 0L || reading?.observation?.second != reading?.targetSecond
                    val result = reading?.let {
                        val arrow = when {
                            it.drop > 0 -> "↓ "
                            it.drop < 0 -> "↑ "
                            else -> ""
                        }
                        (if (approximate) "≈ " else "") + arrow +
                            HistoryPresentation.observationLabel(WorkoutMetric.HR, kotlin.math.abs(it.drop))
                    } ?: "Unavailable"
                    val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    column.addView(label("$minute min recovery", 13f, Color.LTGRAY))
                    column.addView(label(result, 20f, Color.WHITE, true))
                    results.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                }
                content.addView(results)
                if (recovery.points.isNotEmpty() || recovery.baseline != null) {
                    content.addView(HistoryRecoveryView(this, recovery), LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(156)))
                }
                recovery.unavailable?.let { content.addView(label(it, 13f, Color.LTGRAY)) }
                if (recovery.timingCaution) content.addView(label(
                    "Active workout time; pauses or incomplete timing limit comparability.", 12f, Color.LTGRAY))
                if (boundary.estimated) content.addView(label(
                    "Start inferred from a sustained drop in observed power and resistance.", 12f, Color.LTGRAY))
            }
        }
        if (value.originalJson != null) {
            section(content, "Original metadata")
            content.addView(button("View original workout JSON") {
                showingJson = true
                jsonPage = 0
                renderJson()
            })
        }
    }

    private fun renderJson() {
        val raw = detail?.originalJson ?: return
        header.text = "Original workout metadata"
        body.removeAllViews()
        val pageCount = ((raw.length + JSON_PAGE - 1) / JSON_PAGE).coerceAtLeast(1)
        val start = jsonPage * JSON_PAGE
        val text = label(raw.substring(start, minOf(start + JSON_PAGE, raw.length)), 14f, Color.LTGRAY).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        body.addView(ScrollView(this).apply { addView(text) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val controls = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        controls.addView(button("Previous") { jsonPage--; renderJson() }.apply { isEnabled = jsonPage > 0 })
        controls.addView(label("${jsonPage + 1} / $pageCount", 14f, Color.LTGRAY).apply {
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        controls.addView(button("Next") { jsonPage++; renderJson() }.apply { isEnabled = jsonPage + 1 < pageCount })
        body.addView(controls)
    }

    private fun showError(message: String, retry: () -> Unit) {
        body.removeAllViews()
        body.addView(label(message, 16f, Color.LTGRAY))
        body.addView(button("Retry", retry))
    }

    private fun section(parent: LinearLayout, title: String) {
        parent.addView(label(title, 18f, Color.WHITE, true).apply { setPadding(0, dp(16), 0, dp(6)) })
    }

    private fun button(caption: String, action: () -> Unit): Button = Button(this).apply {
        text = caption
        setOnClickListener { action() }
    }

    private fun label(caption: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = caption
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        }

    private fun dp(value: Int): Int = BridgeUiStateMapper.dp(value, resources.displayMetrics.density)

    private companion object {
        const val PAGE_SIZE = 20
        const val JSON_PAGE = 4096
    }
}

internal class HistoryPlotView(context: Context, private val plot: HistoryPlot) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,
            11f, resources.displayMetrics)
    }
    private val color = when (plot.metric) {
        WorkoutMetric.HR -> Color.rgb(255, 70, 70)
        WorkoutMetric.RPM -> Color.rgb(220, 90, 240)
        WorkoutMetric.WATTS -> Color.rgb(65, 160, 255)
        WorkoutMetric.RESISTANCE -> Color.rgb(255, 160, 65)
        WorkoutMetric.ACTUAL_RESISTANCE -> Color.rgb(220, 185, 85)
    }

    init {
        val extrema = plot.labeledExtrema().mapIndexed { index, point ->
            (if (index == 0) "Maximum " else "Minimum ") + HistoryPresentation.observationLabel(plot.metric, point.value)
        }
        contentDescription = (listOf(HistoryPresentation.metricLabel(plot.metric) + " chart of recorded observations") +
            extrema).joinToString(". ")
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (plot.points.isEmpty() || plot.durationSec <= 0 || width <= 0 || height <= 0) return
        val left = 8f
        val right = (width - 8f).coerceAtLeast(left + 1f)
        val font = labelPaint.fontMetrics
        val labelSpace = font.descent - font.ascent + 8f
        val top = labelSpace
        val bottom = height - if (plot.labeledExtrema().size > 1) labelSpace else 8f
        if (bottom <= top || right <= left) return
        val min = requireNotNull(plot.min)
        val max = requireNotNull(plot.max)
        val low = if (min == max) min - 1 else min
        val high = if (min == max) max + 1 else max
        fun y(value: Double): Float = bottom - ((value - low) / (high - low)).toFloat() * (bottom - top)
        paint.color = Color.DKGRAY
        paint.strokeWidth = 1f
        canvas.drawLine(left, bottom, right, bottom, paint)
        paint.color = color
        paint.strokeWidth = 2f
        for (point in plot.points) {
            val middle = (point.index.toDouble() * plot.bucketSeconds + plot.bucketSeconds / 2.0)
                .coerceAtMost(plot.durationSec.toDouble())
            val x = left + (middle / plot.durationSec).toFloat() * (right - left)
            canvas.drawLine(x, y(point.low), x, y(point.high), paint)
            canvas.drawCircle(x, y(point.mean), 2.5f, paint)
        }
        for ((index, extreme) in plot.labeledExtrema().withIndex()) {
            val x = left + (extreme.second.toDouble() / plot.durationSec).toFloat() * (right - left)
            val pointY = y(extreme.value)
            val text = HistoryPresentation.observationLabel(plot.metric, extreme.value)
            val textWidth = labelPaint.measureText(text)
            val maxLeft = (right - textWidth).coerceAtLeast(left)
            val textX = (if (x + 6f + textWidth <= right) x + 6f else x - 6f - textWidth)
                .coerceIn(left, maxLeft)
            val baseline = if (index == 0) pointY - 4f - font.descent else pointY + 4f - font.ascent
            canvas.drawCircle(x, pointY, 4f, paint)
            canvas.drawText(text, textX, baseline, labelPaint)
        }
    }
}
