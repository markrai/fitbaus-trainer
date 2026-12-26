// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.fitbaus.workout.WorkoutHistoryEntry
import com.fitbaus.workout.WorkoutMetric
import com.fitbaus.workout.WorkoutResult
import com.fitbaus.workout.WorkoutStatus
import java.text.DateFormat
import java.util.Date
import java.util.Locale

internal class NativeWorkoutPanel(private val activity: Activity) : LinearLayout(activity) {
    private val heading = label("WORKOUTS", 12f, Color.LTGRAY)
    private val timer = label("", 28f, Color.WHITE)
    private val message = label("", 13f, Color.LTGRAY)
    private val status = label("", 13f, Color.LTGRAY)
    private val primary = Button(activity)
    private val secondary = Button(activity)
    private val discard = Button(activity)
    private val history = Button(activity)
    private var runtime: NativeWorkoutRuntime? = null
    private var busy = false
    private var request = 0L
    private var historyRequest = 0L
    private var historyBusy = false
    private var historyDialog: AlertDialog? = null
    private var outcome = ""
    private var hostResumed = false

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        heading.setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
        heading.letterSpacing = 0.12f
        addView(heading)
        timer.setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
        addView(timer)
        addView(status)
        addView(message)
        val row = LinearLayout(activity)
        row.orientation = HORIZONTAL
        for (button in listOf(primary, secondary, discard, history)) {
            row.addView(button, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        addView(row)
        history.text = "History"
        history.setOnClickListener { showHistory(0) }
        primary.setOnClickListener {
            val target = runtime ?: return@setOnClickListener
            val view = target.view()
            val session = view.session
            when {
                !view.ready && view.storageError -> runAction(target) { target.restore(it) }
                !view.ready -> Unit
                session == null || session.terminal -> runAction(target) { target.start(it) }
                session.status == WorkoutStatus.RUNNING -> runAction(target) { target.pause(session.id, it) }
                session.status == WorkoutStatus.PAUSED || session.status == WorkoutStatus.INTERRUPTED ->
                    runAction(target) { target.resume(session.id, it) }
                session.status == WorkoutStatus.FINALIZING || session.status == WorkoutStatus.SAVE_FAILED ->
                    runAction(target) { target.retrySave(session.id, it) }
                else -> Unit
            }
        }
        secondary.setOnClickListener {
            val target = runtime ?: return@setOnClickListener
            val session = target.view().session ?: return@setOnClickListener
            runAction(target) { target.finish(session.id, it) }
        }
        discard.setOnClickListener {
            val target = runtime ?: return@setOnClickListener
            val session = target.view().session ?: return@setOnClickListener
            AlertDialog.Builder(activity).setTitle("Discard workout?")
                .setMessage("This ride will not be added to your workout history.")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("Discard") { _, _ ->
                    if (runtime === target) runAction(target) { target.discard(session.id, it) }
                }.show()
        }
    }

    fun onHostResume() {
        hostResumed = true
    }

    fun onHostPause() {
        hostResumed = false
        historyRequest += 1
        historyBusy = false
        historyDialog?.dismiss()
        historyDialog = null
    }

    fun bind(nextRuntime: NativeWorkoutRuntime?) {
        if (runtime !== nextRuntime) {
            runtime = nextRuntime
            request += 1
            historyRequest += 1
            historyBusy = false
            historyDialog?.dismiss()
            historyDialog = null
            busy = false
            outcome = ""
        }
        val view = runtime?.view()
        val session = view?.session
        val ready = view?.ready == true
        val live = session != null && !session.terminal
        val sessionStatus = session?.status
        val active = if (session == null) 0L else {
            val anchor = session.segmentElapsedMs
            session.activeMs + if (ready && session.status == WorkoutStatus.RUNNING && anchor != null)
                (SystemClock.elapsedRealtime() - anchor).coerceAtLeast(0L) else 0L
        }
        setText(timer, if (live) duration(active) else "Freestyle")
        setText(status, when {
            view == null -> "Workout service unavailable"
            view.storageError -> "Workout storage unavailable. Recover the last saved checkpoint."
            !ready -> "Opening workout storage"
            session == null || session.terminal -> if (session?.status == WorkoutStatus.COMPLETED) "Last workout saved" else "Ride at your own pace"
            session.status == WorkoutStatus.RUNNING -> "Recording · manual resistance"
            session.status == WorkoutStatus.PAUSED -> "Paused"
            session.status == WorkoutStatus.INTERRUPTED -> "Interrupted · saved time only"
            else -> "Workout ended · save pending"
        })
        setText(message, outcome)
        message.visibility = if (outcome.isEmpty()) View.GONE else View.VISIBLE
        setText(primary, when {
            view?.storageError == true -> "Recover"
            !live -> "Start"
            sessionStatus == WorkoutStatus.RUNNING -> "Pause"
            sessionStatus == WorkoutStatus.PAUSED || sessionStatus == WorkoutStatus.INTERRUPTED -> "Resume"
            else -> "Retry save"
        })
        primary.isEnabled = !busy && (ready || view?.storageError == true)
        setText(secondary, "Finish")
        val canFinish = ready && live && sessionStatus in setOf(WorkoutStatus.RUNNING, WorkoutStatus.PAUSED, WorkoutStatus.INTERRUPTED)
        secondary.visibility = if (canFinish) View.VISIBLE else View.GONE
        secondary.isEnabled = !busy && canFinish
        setText(discard, "Discard")
        discard.visibility = if (ready && live) View.VISIBLE else View.GONE
        discard.isEnabled = !busy && ready && live
        history.isEnabled = ready && !busy && !historyBusy && historyDialog == null
    }

    private fun runAction(target: NativeWorkoutRuntime, action: ((WorkoutResult) -> Unit) -> Unit) {
        if (busy || runtime !== target) return
        busy = true
        outcome = ""
        val token = ++request
        bind(target)
        action { result ->
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed || runtime !== target || request != token) return@runOnUiThread
                busy = false
                outcome = when (result) {
                    WorkoutResult.APPLIED, WorkoutResult.NO_OP -> ""
                    WorkoutResult.REJECTED -> "Action unavailable. Check session state or free storage (512 MiB required to start)."
                    WorkoutResult.STORAGE_FAILED -> "Storage operation failed. Recover to continue."
                    WorkoutResult.SAVE_FAILED -> "Workout retained. Retry save."
                }
                bind(target)
            }
        }
    }

    private fun showHistory(offset: Int) {
        val target = runtime ?: return
        if (historyBusy || activity.isFinishing || activity.isDestroyed) return
        historyBusy = true
        val token = ++historyRequest
        history.isEnabled = false
        target.history(offset) { result ->
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed || runtime !== target || historyRequest != token) return@runOnUiThread
                historyBusy = false
                if (!isShown || !hostResumed) {
                    bind(target)
                    return@runOnUiThread
                }
                val entries = result.getOrNull()
                if (entries == null) {
                    outcome = "Unable to load workout history"
                    bind(target)
                    return@runOnUiThread
                }
                val body = LinearLayout(activity).apply {
                    orientation = VERTICAL
                    setPadding(dp(18), dp(8), dp(18), dp(8))
                }
                if (entries.isEmpty()) body.addView(label("No workouts on this page", 15f, Color.WHITE))
                for (entry in entries) {
                    val title = label("Freestyle  ·  " + DateFormat.getDateTimeInstance().format(Date(entry.summary.startedWallMs)), 15f, Color.WHITE)
                    title.setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
                    body.addView(title)
                    val detail = label(describe(entry), 14f, Color.LTGRAY)
                    detail.setPadding(0, 0, 0, dp(14))
                    body.addView(detail)
                }
                val scroll = ScrollView(activity).apply { addView(body) }
                val builder = AlertDialog.Builder(activity).setTitle("Workout history")
                    .setView(scroll).setPositiveButton("Done", null)
                if (offset > 0) builder.setNeutralButton("Newer") { _, _ -> showHistory((offset - 20).coerceAtLeast(0)) }
                if (entries.size == 20) builder.setNegativeButton("Older") { _, _ -> showHistory(offset + 20) }
                val dialog = builder.create()
                historyDialog = dialog
                dialog.setOnDismissListener {
                    if (historyDialog === dialog) historyDialog = null
                    bind(runtime)
                }
                dialog.show()
                bind(target)
            }
        }
    }

    private fun describe(entry: WorkoutHistoryEntry): String {
        val s = entry.summary
        val lines = mutableListOf("Active ${duration(s.activeMs)}  |  Paused ${duration(s.pausedMs)}")
        if (s.unknownGap) lines.add("Interrupted: unobserved downtime excluded")
        for ((metric, name) in listOf(WorkoutMetric.HR to "HR (BPM)", WorkoutMetric.RPM to "Cadence (RPM)",
            WorkoutMetric.WATTS to "Power (W)", WorkoutMetric.RESISTANCE to "Observed resistance")) {
            val stats = entry.metrics[metric]
            lines.add(if (stats == null) "$name: unavailable" else
                "$name: ${decimal(stats.mean)} avg (${stats.min}–${stats.max}), ${(stats.coverage(s.activeMs) * 100).toInt()}% coverage")
        }
        lines.add("Observed work: " + (entry.observedWorkKj?.let { decimal(it) + " kJ" } ?: "unavailable"))
        return lines.joinToString("\n")
    }

    private fun decimal(value: Double?): String = if (value == null) "—" else String.format(Locale.US, "%.1f", value)

    private fun duration(ms: Long): String {
        val seconds = ms / 1000L
        return String.format(Locale.US, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    }

    private fun setText(view: TextView, text: String) {
        if (view.text.toString() != text) view.text = text
    }

    private fun label(text: String, size: Float, color: Int): TextView = TextView(activity).apply {
        this.text = text
        textSize = size
        setTextColor(color)
    }

    private fun dp(value: Int): Int = BridgeUiStateMapper.dp(value, resources.displayMetrics.density)
}
