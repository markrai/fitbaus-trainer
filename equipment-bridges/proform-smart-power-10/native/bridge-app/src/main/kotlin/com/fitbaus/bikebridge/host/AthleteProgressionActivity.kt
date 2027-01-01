// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

class AthleteProgressionActivity : Activity() {
    private var openedScope: AthleteScope? = null
    private val handler = Handler(Looper.getMainLooper())
    private var resumed = false
    private var displayed: AthleteProgressionSnapshot? = null
    private lateinit var status: TextView
    private lateinit var spinner: ProgressBar
    private lateinit var refresh: Button
    private lateinit var historicalProgression: LinearLayout
    private lateinit var diagnosticProgression: LinearLayout
    private lateinit var diagnosticsButton: Button
    private val poll = object : Runnable {
        override fun run() {
            if (!resumed || isFinishing || isDestroyed) return
            update()
            if (resumed && !isFinishing) handler.postDelayed(this, 1000L)
        }
    }

    private fun scopeCurrent(): Boolean = openedScope != null &&
        NativeBridgeService.instance?.workoutRuntime()?.athleteScope() == openedScope

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        openedScope = NativeBridgeService.instance?.workoutRuntime()?.athleteScope()
        if (!scopeCurrent()) { finish(); return }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setBackgroundColor(Color.rgb(18, 20, 23))
        }
        val toolbar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        toolbar.addView(Button(this).apply { text = "Back"; setOnClickListener { finish() } })
        toolbar.addView(label("My Progression", 22f), LinearLayout.LayoutParams(0, -2, 1f))
        refresh = Button(this).apply {
            text = "Refresh"
            setOnClickListener {
                val scope = openedScope ?: return@setOnClickListener
                val runtime = NativeBridgeService.instance?.workoutRuntime() ?: return@setOnClickListener
                if (runtime.athleteScope() != scope) { finish(); return@setOnClickListener }
                runtime.invalidateProgression()
                update()
            }
        }
        toolbar.addView(refresh)
        toolbar.addView(Button(this).apply { text = "Web portal"; setOnClickListener { showBrowserAddress() } })
        root.addView(toolbar)
        val statusRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        spinner = ProgressBar(this).apply {
            isIndeterminate = true
            visibility = View.GONE
            contentDescription = "Analyzing progression"
        }
        statusRow.addView(spinner, LinearLayout.LayoutParams(dp(26), dp(26)))
        status = label("Reading your training history…", 14f)
        statusRow.addView(status, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(8) })
        root.addView(statusRow)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(label("Detailed fitness charts and CSV/JSON exports are available in the web portal.", 14f))
        historicalProgression = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(historicalProgression)
        diagnosticsButton = Button(this).apply {
            text = "Detailed statistics ▾"
            visibility = View.GONE
            setOnClickListener {
                val expanded = diagnosticProgression.visibility != View.VISIBLE
                diagnosticProgression.visibility = if (expanded) View.VISIBLE else View.GONE
                text = if (expanded) "Detailed statistics ▴" else "Detailed statistics ▾"
            }
        }
        content.addView(diagnosticsButton)
        diagnosticProgression = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        content.addView(diagnosticProgression)
        root.addView(ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        if (!scopeCurrent()) { finish(); return }
        resumed = true
        handler.removeCallbacks(poll)
        handler.post(poll)
    }

    override fun onPause() {
        resumed = false
        handler.removeCallbacks(poll)
        super.onPause()
    }

    override fun onDestroy() {
        resumed = false
        handler.removeCallbacks(poll)
        super.onDestroy()
    }

    private fun clearSnapshot() {
        if (displayed == null) return
        displayed = null
        historicalProgression.removeAllViews()
        diagnosticProgression.removeAllViews()
        diagnosticProgression.visibility = View.GONE
        diagnosticsButton.text = "Detailed statistics ▾"
        diagnosticsButton.visibility = View.GONE
    }

    private fun update() {
        val scope = openedScope ?: return
        val runtime = NativeBridgeService.instance?.workoutRuntime()
        if (runtime == null || runtime.athleteScope() != scope) {
            clearSnapshot()
            finish()
            return
        }
        val state = runtime.requestProgression(scope)
        val snapshot = if (state == ProgressionRequestState.READY) runtime.currentProgression(scope) else null
        if (!scopeCurrent() || NativeBridgeService.instance?.workoutRuntime() !== runtime) {
            clearSnapshot()
            finish()
            return
        }
        if (snapshot != null) {
            if (runtime.currentProgression(scope) !== snapshot) {
                clearSnapshot()
                showLoading()
                return
            }
            if (displayed !== snapshot) {
                renderProgression(snapshot.progression)
                displayed = snapshot
                diagnosticsButton.visibility = View.VISIBLE
            }
            spinner.visibility = View.GONE
            refresh.isEnabled = true
            status.text = "Snapshot calculated " + HistoryPresentation.date(snapshot.generatedWallMs)
            return
        }
        clearSnapshot()
        when (state) {
            ProgressionRequestState.LOADING, ProgressionRequestState.READY -> showLoading()
            ProgressionRequestState.FAILED -> {
                spinner.visibility = View.GONE
                refresh.isEnabled = true
                status.text = "Training progression unavailable. Refresh to retry."
            }
            ProgressionRequestState.UNAVAILABLE -> {
                spinner.visibility = View.GONE
                refresh.isEnabled = true
                status.text = "Progression temporarily unavailable."
            }
        }
    }

    private fun showLoading() {
        spinner.visibility = View.VISIBLE
        refresh.isEnabled = false
        status.text = "Analyzing training history…"
    }

    private fun showBrowserAddress() {
        if (!scopeCurrent()) { finish(); return }
        val address = LanEndpointDisplay.format(com.fitbaus.bikebridge.protocol.BridgeHttpJson.DEFAULT_PORT)
        val url = "http://$address/progression"
        AlertDialog.Builder(this)
            .setTitle("Progression in your browser")
            .setMessage("$url\n\nOpen this address on your home network. No sign-in required. Shows the currently selected athlete.")
            .setPositiveButton("Close", null)
            .show()
    }

    private fun card(parent: LinearLayout, heading: String, horizontal: Boolean = false): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.rgb(31, 35, 41))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.rgb(53, 60, 69))
            }
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val params = if (horizontal) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(-1, -2)
        params.setMargins(dp(3), dp(4), dp(3), dp(4))
        parent.addView(panel, params)
        panel.addView(label(heading, 15f).apply {
            setTextColor(Color.rgb(148, 190, 239))
            setTypeface(typeface, Typeface.BOLD)
        })
        return panel
    }

    private fun renderProgression(value: HistoricalProgression) {
        historicalProgression.removeAllViews()
        diagnosticProgression.removeAllViews()
        fun number(value: Double) = HistoryPresentation.number(value)
        fun panel(heading: String, parent: LinearLayout = historicalProgression) = card(parent, heading)
        fun chart(parent: LinearLayout, marks: List<HistoricalChartMark>, unit: String, bars: Boolean = false) {
            if (marks.isEmpty()) return
            parent.addView(HistoricalChartView(this, marks, unit, bars), LinearLayout.LayoutParams(-1, dp(140)))
        }
        fun series(heading: String, value: HistoricalSeries?, unit: String, unavailable: String) {
            val item = panel(heading, diagnosticProgression)
            if (value == null) {
                item.addView(label(unavailable, 14f))
                return
            }
            val points = value.points
            item.addView(label("${points.size} observed dates · ${value.context}", 14f))
            val count = minOf(3, points.size / 2)
            if (points.size >= 4) {
                val first = HistoricalProgressionPolicy.median(points.take(count).map { it.value })
                val last = HistoricalProgressionPolicy.median(points.takeLast(count).map { it.value })
                item.addView(label("${number(first)} → ${number(last)} $unit · change ${number(last - first)} $unit", 18f))
                item.addView(label("First and last $count observed-date medians; descriptive only.", 13f))
            } else {
                item.addView(label("Not enough dates to summarize change. Observed values only.", 14f))
            }
            chart(item, points.map { HistoricalChartMark(it.date, it.value) }, unit)
        }
        val volume = panel("Weekly training time")
        val latestWeek = value.weeks.lastOrNull()
        if (latestWeek == null) volume.addView(label("No recorded training yet.", 16f))
        else {
            volume.addView(label("Week of ${latestWeek.date}", 14f))
            volume.addView(label("${number(latestWeek.active)} recorded min · ${latestWeek.trainingDays} training days", 20f))
            if (latestWeek.reported > 0) volume.addView(label("+ ${number(latestWeek.reported)} legacy reported min", 14f))
        }
        volume.addView(label("Blue: recorded time · Amber: reported time", 13f))
        chart(volume, value.weeks.map { HistoricalChartMark(it.date, it.active, it.reported) }, "min", bars = true)
        val consistency = panel("Training consistency")
        chart(consistency, value.weeks.map { HistoricalChartMark(it.date, it.trainingDays.toDouble()) }, "days", bars = true)
        consistency.addView(label("Training days per observed week, including assigned imports.", 13f))
        val endurance = panel("Longest recorded session per week")
        chart(endurance, value.weeks.mapNotNull { week ->
            week.longestActive?.let { HistoricalChartMark(week.date, it) }
        }, "min", bars = true)
        endurance.addView(label("Recorded active duration only; this is not a fitness test.", 13f))
        fun observed(heading: String, series: List<ObservedBandSeries>, bandUnit: String, unit: String) {
            val item = panel(heading, diagnosticProgression)
            if (series.isEmpty()) {
                item.addView(label("No workload band has at least 60 paired seconds in a workout yet.", 14f))
                return
            }
            val choices = android.widget.Spinner(this)
            val holder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val labels = series.map { "${it.context} · ${it.band}–${it.band + 9} $bandUnit · ${it.points.size} dates" }
            choices.adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
            item.addView(choices)
            item.addView(holder)
            fun show(index: Int) {
                val selected = series.getOrNull(index) ?: return
                holder.removeAllViews()
                val points = selected.points
                chart(holder, points.map { HistoricalChartMark(it.date, it.mean) }, unit)
                val latest = points.last()
                val first = points.first()
                holder.addView(label(if (points.size > 1)
                    "Observed: ${number(first.mean)} → ${number(latest.mean)} $unit"
                    else "Observed: ${number(latest.mean)} $unit", 18f))
                holder.addView(label("${points.size} observed dates · latest ${latest.seconds}s paired", 13f))
                val detail = points.takeLast(120).joinToString("\n") {
                    "${it.date}: ${number(it.mean)} $unit · ${it.seconds}s paired"
                }
                val samples = label(detail, 13f)
                samples.visibility = View.GONE
                holder.addView(Button(this).apply {
                    text = "Show sample time ▾"
                    setOnClickListener {
                        val expanded = samples.visibility == View.VISIBLE
                        samples.visibility = if (expanded) View.GONE else View.VISIBLE
                        text = if (expanded) "Show sample time ▾" else "Hide sample time ▴"
                    }
                })
                holder.addView(samples)
            }
            choices.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    show(position)
                }
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            }
            show(0)
            item.addView(label("Observed averages during recorded work phases or trimmed rides. Variable cadence and effort can affect these values; not a fitness estimate or prescription.", 13f))
        }
        observed("Observed HR at reported power", value.observed.heartRate, "W", "BPM")
        observed("Observed power at heart rate", value.observed.power, "BPM", "W")
        val zones = panel("Reported HR zone distribution", diagnosticProgression)
        if (value.zoneRides == 0) zones.addView(label("No internally consistent reported zone totals.", 14f))
        else {
            val sum = value.zoneMinutes.sum()
            zones.addView(label("${value.zoneRides} workouts · ${number(sum)} reported zone minutes", 16f))
            for ((index, minutes) in value.zoneMinutes.withIndex()) {
                val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                row.addView(label("Z${index + 1}", 14f), LinearLayout.LayoutParams(dp(32), -2))
                val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                val fraction = (minutes / sum).toFloat()
                if (fraction > 0f) bar.addView(View(this).apply { setBackgroundColor(Color.rgb(118, 177, 236)) },
                    LinearLayout.LayoutParams(0, dp(10), fraction))
                if (fraction < 1f) bar.addView(View(this), LinearLayout.LayoutParams(0, dp(10), 1f - fraction))
                row.addView(bar, LinearLayout.LayoutParams(0, dp(10), 1f))
                row.addView(label("${number(minutes)} min", 14f), LinearLayout.LayoutParams(dp(94), -2))
                zones.addView(row)
            }
            zones.addView(label("Imported reported zones only, not recalculated from your current profile. Native zone totals are not yet available. Missing HR time is not a zone.", 13f))
        }
        series("HR at matched reported workload", value.hrAtLoad, "BPM",
            "Not enough comparable settled observations on independent dates.")
        series("Reported workload at matched HR", value.loadAtHr, "W",
            "Not enough comparable settled observations in the same HR window.")
        series("HR drift at steady reported workload", value.drift, "BPM",
            "No comparable imported ten-minute holds on independent dates. Native drift is not yet calculated.")
        val recoveryPanel = panel("Cooldown HR recovery")
        if (value.recovery.isEmpty()) recoveryPanel.addView(label("No supported cooldown readings.", 14f))
        for ((context, points) in value.recovery) {
            recoveryPanel.addView(label(context, 15f))
            recoveryPanel.addView(label("${points.size} dates · latest ${number(points.last().value)} BPM drop", 16f))
            chart(recoveryPanel, points.map { HistoricalChartMark(it.date, it.value) }, "BPM")
        }
        recoveryPanel.addView(label("Active-clock drops, not a clinical recovery test. Raw, trace, recorded and inferred cooldowns remain separate.", 13f))
        val details = panel("Evidence coverage", diagnosticProgression)
        details.addView(label("${value.weeks.sumOf { it.rides }} / ${value.rides} workouts with usable duration", 14f))
        details.addView(label("${value.nativeRides} native bike rides · ${value.importedRides} assigned imported workouts", 14f))
        details.addView(label("${number(value.weeks.sumOf { it.active })} recorded active min · ${number(value.weeks.sumOf { it.reported })} legacy reported min", 14f))
        details.addView(label("${value.matchedWindows} settled native and imported windows · ${HistoricalProgressionPolicy.algorithm}", 14f))
        details.addView(label("Native comparisons use the confirmed equipment period; imported machine selection is reported metadata. Sources remain separate. Reported power is not calibrated. No prescription authority.", 13f))
        if (value.reasons.isNotEmpty()) {
            val reasons = label(value.reasons.entries.joinToString("\n") { "${it.key}: ${it.value}" }, 13f)
            reasons.visibility = View.GONE
            details.addView(Button(this).apply {
                text = "Show exclusions ▾"
                setOnClickListener {
                    val expanded = reasons.visibility == View.VISIBLE
                    reasons.visibility = if (expanded) View.GONE else View.VISIBLE
                    text = if (expanded) "Show exclusions ▾" else "Hide exclusions ▴"
                }
            })
            details.addView(reasons)
        }
    }

    private fun label(text: String, size: Float): TextView = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(Color.rgb(222, 227, 234))
        setPadding(0, dp(6), 0, dp(6))
    }

    private fun dp(value: Int): Int = BridgeUiStateMapper.dp(value, resources.displayMetrics.density)
}
