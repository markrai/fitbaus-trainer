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
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.fitbaus.workout.WorkoutHistoryEntry
import com.fitbaus.workout.FinishReason
import com.fitbaus.workout.NativePhaseKind
import com.fitbaus.workout.NativePrescriptionPhase
import com.fitbaus.workout.WorkoutPhaseProjection
import com.fitbaus.workout.AdvisoryStatus
import com.fitbaus.workout.ManualHoldStatus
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
    private val controllerStatus = label("", 13f, Color.LTGRAY)
    private val endBikeSession = Button(activity)
    private val primary = Button(activity)
    private val secondary = Button(activity)
    private val discard = Button(activity)
    private val history = Button(activity)
    private val choose = Button(activity)
    private val cooldown = Button(activity)
    private val hold = Button(activity)
    private val holdLine = label("", 13f, Color.LTGRAY)
    private val phase = label("", 16f, Color.rgb(250, 204, 21))
    private val nextPhase = label("", 13f, Color.LTGRAY)
    private val advisoryLine = label("", 13f, Color.rgb(180, 210, 255))
    private val progress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 1000
        visibility = View.GONE
    }
    private var selectedPlanId: String? = null
    private var selectionDialog: AlertDialog? = null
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
        addView(controllerStatus)
        addView(phase)
        addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)))
        addView(nextPhase)
        addView(advisoryLine)
        addView(holdLine)
        addView(message)
        val row = LinearLayout(activity)
        row.orientation = HORIZONTAL
        for (button in listOf(choose, primary, secondary, cooldown, discard, history)) {
            row.addView(button, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        addView(row)
        addView(hold, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(endBikeSession, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        endBikeSession.text = "End bike session"
        endBikeSession.setOnClickListener {
            val target = runtime ?: return@setOnClickListener
            runAction(target) { target.endBikeSession(it) }
        }
        hold.setOnClickListener {
            val target = runtime ?: return@setOnClickListener
            if (target.manualHoldView().armed) {
                target.releaseManualHold()
                bind(target)
            } else {
                val id = target.view().session?.id ?: return@setOnClickListener
                AlertDialog.Builder(activity).setTitle("Hold rider-selected resistance?")
                    .setMessage("While pedaling, hold may latch the current observed resistance or a new stable selection (levels 1–15) by writing that same level once. A reset to zero after a latch suspends hold; it is not automatically restored. You can enable before pedaling. Stopping or interruption after a write, or leaving Dashboard, releases hold. HR never controls resistance.")
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton("Enable hold") { _, _ ->
                        if (runtime === target && hostResumed && isShown && !busy) {
                            val armed = target.armManualHold(id)
                            outcome = if (armed) "" else "Hold unavailable: workout is not running"
                            Toast.makeText(activity, if (armed) "Resistance hold enabled. Pedal at your selected level."
                                else outcome, Toast.LENGTH_SHORT).show()
                            bind(target)
                        } else {
                            Toast.makeText(activity, "Hold not enabled: return to the active Dashboard", Toast.LENGTH_SHORT).show()
                        }
                    }.show()
            }
        }
        choose.text = "Choose workout"
        choose.setOnClickListener { chooseWorkout() }
        cooldown.text = "Cool down"
        cooldown.setOnClickListener {
            val target = runtime ?: return@setOnClickListener
            val session = target.view().session ?: return@setOnClickListener
            runAction(target) { target.earlyCooldown(session.id, it) }
        }
        history.text = "History"
        history.setOnClickListener { showHistory(0) }
        primary.setOnClickListener {
            val target = runtime ?: return@setOnClickListener
            val view = target.view()
            val session = view.session
            when {
                !view.ready && view.storageError -> runAction(target) { target.restore(it) }
                !view.ready -> Unit
                session == null || session.terminal -> {
                    val id = selectedPlanId
                    if (id == null) runAction(target) { target.start(it) }
                    else runAction(target) { target.startStructured(id, it) }
                }
                session.status == WorkoutStatus.RUNNING || target.isControllerPaused(session.id) ->
                    runAction(target) { target.pause(session.id, it) }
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
        runtime?.releaseManualHold()
        hostResumed = false
        historyRequest += 1
        historyBusy = false
        historyDialog?.dismiss()
        historyDialog = null
        selectionDialog?.dismiss()
        selectionDialog = null
    }

    private fun chooseWorkout() {
        val target = runtime ?: return
        if (busy || selectionDialog != null || !target.view().ready || target.view().session?.terminal == false) return
        val plans = target.plans()
        val names = listOf("Freestyle · open-ended") + plans.map { it.name + " · " + it.totalSec / 60 + " min" }
        val dialog = AlertDialog.Builder(activity).setTitle("Choose workout")
            .setItems(names.toTypedArray()) { _, index ->
                if (runtime === target && hostResumed && target.view().session?.terminal != false) {
                    selectedPlanId = if (index == 0) null else plans[index - 1].id
                    outcome = ""
                    bind(target)
                }
            }.setNegativeButton(android.R.string.cancel, null).create()
        selectionDialog = dialog
        dialog.setOnDismissListener {
            if (selectionDialog === dialog) selectionDialog = null
            bind(runtime)
        }
        dialog.show()
        bind(target)
    }

    fun bind(nextRuntime: NativeWorkoutRuntime?) {
        if (runtime !== nextRuntime) {
            runtime = nextRuntime
            request += 1
            historyRequest += 1
            historyBusy = false
            historyDialog?.dismiss()
            historyDialog = null
            selectionDialog?.dismiss()
            selectionDialog = null
            selectedPlanId = null
            busy = false
            outcome = ""
        }
        val view = runtime?.view()
        val session = view?.session
        val ready = view?.ready == true
        val live = session != null && !session.terminal
        val sessionStatus = session?.status
        val now = SystemClock.elapsedRealtime()
        val active = if (ready) session?.activeAt(now) ?: 0L else session?.activeMs ?: 0L
        val selected = runtime?.plans()?.firstOrNull { it.id == selectedPlanId }
        if (selected == null) selectedPlanId = null
        val name = if (live) session?.frozenPlan?.plan?.name ?: "Freestyle" else selected?.name ?: "Freestyle"
        setText(heading, if (live) "WORKOUTS · $name" else "WORKOUTS")
        setText(timer, if (live) duration(active) else name)
        val projection = if (live) WorkoutPhaseProjection.project(session, active) else null
        val phaseState = projection?.current
        val cue = ready && sessionStatus == WorkoutStatus.RUNNING && projection != null &&
            runtime?.phaseCue()?.visibleFor(projection.key, now) == true
        val phaseText = if (phaseState != null) {
            val p = phaseState.phase
            val prefix = if (cue) "Now: " else ""
            val remaining = duration(((phaseState.remainingMs + 999L) / 1000L) * 1000L)
            "$prefix${phaseName(p)}  |  $remaining left  |  HR ${p.heartRate.display} BPM"
        } else if (!live && selected != null) {
            "${selected.totalSec / 60} min · fixed legacy HR targets · manual resistance"
        } else if (!live && ready && runtime?.plans().isNullOrEmpty()) "Structured workouts unavailable" else ""
        setText(phase, phaseText)
        phase.visibility = if (phaseText.isEmpty()) View.GONE else View.VISIBLE
        val phaseColor = if (cue) Color.WHITE else Color.rgb(250, 204, 21)
        if (phase.currentTextColor != phaseColor) phase.setTextColor(phaseColor)
        val nextText = if (projection == null) "" else {
            val upcoming = projection.next?.phase
            val until = duration(((projection.untilNextMs + 999L) / 1000L) * 1000L)
            val next = if (upcoming == null) "Finish" else phaseName(upcoming) + " · HR " + upcoming.heartRate.display + " BPM"
            "Next: $next in $until  |  ${projection.progressPermille / 10}% of workout"
        }
        setText(nextPhase, nextText)
        nextPhase.visibility = if (nextText.isEmpty()) View.GONE else View.VISIBLE
        progress.visibility = if (projection == null) View.GONE else View.VISIBLE
        val amount = projection?.progressPermille ?: 0
        if (progress.progress != amount) progress.progress = amount
        val advisory = runtime?.advisory()
        val advisoryText = if (!ready || sessionStatus != WorkoutStatus.RUNNING || projection == null) "" else {
            if (advisory == null || !advisory.visibleFor(projection.key, now) ||
                advisory.status == AdvisoryStatus.WAITING_FOR_EVIDENCE || advisory.status == AdvisoryStatus.UNAVAILABLE) {
                "Advisory only · waiting for fresh bike and strap evidence"
            } else {
                val detail = when (advisory.status) {
                    AdvisoryStatus.LOAD_DIFFERS -> "load differs; HR adaptation withheld"
                    AdvisoryStatus.OBSERVING_RESPONSE -> "observing response"
                    AdvisoryStatus.SHADOW_READY -> "reference evaluation enabled"
                    else -> "waiting for evidence"
                }
                "Advisory only · reference R${advisory.referenceResistance} / observed R${advisory.observedResistance}" +
                    " · reference ${advisory.referenceCadence} RPM · $detail"
            }
        }
        setText(advisoryLine, advisoryText)
        advisoryLine.visibility = if (advisoryText.isEmpty()) View.GONE else View.VISIBLE
        setText(status, when {
            view == null -> "Workout service unavailable"
            view.storageError -> "Workout storage unavailable. Recover the last saved checkpoint."
            !ready -> "Opening workout storage"
            session == null || session.terminal -> when (session?.finishReason) {
                FinishReason.PLAN_COMPLETED -> "Planned workout completed · saved"
                FinishReason.EARLY_COOLDOWN_COMPLETED -> "Early cooldown completed · saved"
                FinishReason.USER_FINISHED, FinishReason.INTERRUPTED_FINISHED ->
                    if (session.status == WorkoutStatus.COMPLETED) "Last workout saved" else "Ride at your own pace"
                null -> "Ride at your own pace"
            }
            session.status == WorkoutStatus.RUNNING -> "Recording · manual resistance"
            session.status == WorkoutStatus.PAUSED -> when {
                runtime?.isControllerPaused(session.id) == true -> "Bike paused · pedal to resume recording"
                runtime?.controllerWorkoutView() != null -> "Recording paused · bike session may remain active"
                else -> "Paused"
            }
            session.status == WorkoutStatus.INTERRUPTED -> "Interrupted · saved time only"
            else -> "Workout ended · save pending"
        })
        val holdView = runtime?.manualHoldView()
        val controller = runtime?.controllerWorkoutView()
        val controllerText = controller?.let {
            "Bike: ${it.mode ?: "UNKNOWN"} · ${it.detail}. Lower resistance and stop pedaling before dismounting."
        } ?: ""
        setText(controllerStatus, controllerText)
        controllerStatus.visibility = if (controller == null) View.GONE else View.VISIBLE
        val canEndBike = controller?.canEnd == true && (!live || !controller.owned)
        endBikeSession.visibility = if (canEndBike) View.VISIBLE else View.GONE
        endBikeSession.isEnabled = !busy && canEndBike
        val showHold = controller == null && ready && sessionStatus == WorkoutStatus.RUNNING
        val holdText = when (holdView?.status) {
            ManualHoldStatus.WAITING -> holdView.reason ?: "Hold enabled: waiting for fresh readings"
            ManualHoldStatus.LEARNING -> holdView.target?.let { "Hold: verifying observed R$it" }
                ?: holdView.candidate?.let { "Hold: learning R$it" } ?: holdView.reason
                ?: "Hold: pedal and change resistance with bike keys"
            ManualHoldStatus.HOLDING -> "Latched R${holdView.target} · confirmed by bike"
            ManualHoldStatus.SUSPENDED -> holdView.reason ?: "Hold suspended"
            else -> ""
        }
        setText(holdLine, holdText)
        holdLine.visibility = if (showHold && holdText.isNotEmpty()) View.VISIBLE else View.GONE
        setText(hold, when (holdView?.status) {
            ManualHoldStatus.WAITING -> "Hold enabled · release"
            ManualHoldStatus.LEARNING, ManualHoldStatus.HOLDING -> "Release resistance hold"
            ManualHoldStatus.SUSPENDED -> "Hold suspended · re-enable"
            else -> "Enable resistance hold"
        })
        hold.visibility = if (showHold) View.VISIBLE else View.GONE
        hold.isEnabled = showHold && !busy
        setText(message, outcome)
        message.visibility = if (outcome.isEmpty()) View.GONE else View.VISIBLE
        setText(primary, when {
            view?.storageError == true -> "Recover"
            !live -> "Start"
            sessionStatus == WorkoutStatus.RUNNING -> "Pause"
            runtime?.isControllerPaused(session?.id) == true -> "Keep paused"
            sessionStatus == WorkoutStatus.PAUSED || sessionStatus == WorkoutStatus.INTERRUPTED -> "Resume"
            else -> "Retry save"
        })
        primary.isEnabled = !busy && (ready || view?.storageError == true) && when {
            controller == null || view?.storageError == true -> true
            !live -> controller.canStart
            sessionStatus in setOf(WorkoutStatus.PAUSED, WorkoutStatus.INTERRUPTED) -> controller.canResumeRecording
            else -> true
        }
        setText(secondary, "Finish")
        val canFinish = ready && live && sessionStatus in setOf(WorkoutStatus.RUNNING, WorkoutStatus.PAUSED, WorkoutStatus.INTERRUPTED)
        secondary.visibility = if (canFinish) View.VISIBLE else View.GONE
        secondary.isEnabled = !busy && canFinish &&
            (controller == null || controller.canEnd || controller.canStart)
        val canCool = ready && live && phaseState != null && phaseState.phase.kind != NativePhaseKind.COOLDOWN &&
            (sessionStatus == WorkoutStatus.RUNNING || (controller == null && sessionStatus == WorkoutStatus.PAUSED))
        cooldown.visibility = if (canCool) View.VISIBLE else View.GONE
        cooldown.isEnabled = !busy && canCool
        choose.visibility = if (live) View.GONE else View.VISIBLE
        choose.isEnabled = ready && !busy && selectionDialog == null && runtime?.plans()?.isNotEmpty() == true
        setText(discard, "Discard")
        discard.visibility = if (ready && live) View.VISIBLE else View.GONE
        discard.isEnabled = !busy && ready && live &&
            (controller == null || controller.canEnd || controller.canStart)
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
                    WorkoutResult.REJECTED -> target.controllerWorkoutView()?.detail
                        ?: "Action unavailable. Check session state or free storage (512 MiB required to start)."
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
                    val title = label((entry.summary.frozenPlan?.plan?.name ?: "Freestyle") + "  ·  " +
                        DateFormat.getDateTimeInstance().format(Date(entry.summary.startedWallMs)), 15f, Color.WHITE)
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
        if (s.frozenPlan != null) {
            lines.add(when (s.finishReason) {
                FinishReason.PLAN_COMPLETED -> "Planned workout completed"
                FinishReason.EARLY_COOLDOWN_COMPLETED -> "Completed with early cooldown"
                FinishReason.USER_FINISHED, FinishReason.INTERRUPTED_FINISHED -> "Finished early"
            })
        }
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

    private fun phaseName(phase: NativePrescriptionPhase): String {
        val name = when (phase.kind) {
            NativePhaseKind.WARMUP -> "Warm-up"
            NativePhaseKind.WORK -> "Work"
            NativePhaseKind.RECOVERY -> "Recovery"
            NativePhaseKind.COOLDOWN -> "Cool-down"
        }
        val detail = phase.detailName?.let { " · $it" }.orEmpty()
        val interval = phase.intervalIndex?.let { " #$it" }.orEmpty()
        return name + interval + detail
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
