// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.fitbaus.workout.FinishReason
import com.fitbaus.workout.FrozenWorkoutPlan
import com.fitbaus.workout.AdaptiveWorkoutPrescription
import com.fitbaus.workout.NativeWorkoutPlan
import com.fitbaus.workout.NativePhaseKind
import com.fitbaus.workout.NativePrescriptionPhase
import com.fitbaus.workout.WorkoutPhaseProjection
import com.fitbaus.workout.WorkoutResult
import com.fitbaus.workout.WorkoutStatus
import java.util.Locale

internal class NativeWorkoutPanel(private val activity: Activity, private val onOpenSettings: () -> Unit) : LinearLayout(activity) {
    private val heading = label("", 12f, Color.LTGRAY)
    private val timer = label("", 28f, Color.WHITE)
    private val message = label("", 13f, Color.LTGRAY)
    private val status = label("", 13f, Color.LTGRAY)
    private val controllerStatus = label("", 13f, Color.LTGRAY)
    private val endBikeSession = Button(activity)
    private val primary = Button(activity)
    private val start = iconButton(R.drawable.books_play, "Start workout")
    private val pause = iconButton(R.drawable.books_pause, "Pause workout")
    private val secondary = iconButton(R.drawable.workout_flag, "Finish workout")
    private val discard = iconButton(R.drawable.workout_trash, "Discard workout")
    private val history = iconButton(R.drawable.workout_square_library, "Workout history")
    private val settings = iconButton(R.drawable.ic_settings, activity.getString(R.string.open_bike_bridge_settings))
    private val previousWorkout = iconButton(R.drawable.workout_previous_triangle, "Previous workout")
    private val nextWorkout = iconButton(R.drawable.workout_next_triangle, "Next workout")
    private val useRecommendation = iconButton(R.drawable.workout_wand_sparkles, "Review recommended workout")
    private val cooldown = iconButton(R.drawable.workout_trending_down, "Cool down")
    private val phase = label("", 16f, Color.rgb(250, 204, 21))
    private val nextPhase = label("", 13f, Color.LTGRAY)
    private val advisoryLine = label("", 13f, Color.rgb(180, 210, 255))
    private val progress = WorkoutProgressView(activity)
    private var selectedPlanId: String? = null
    private var displayedAdaptivePlan: FrozenWorkoutPlan? = null
    private var selectionDialog: AlertDialog? = null
    private var runtime: NativeWorkoutRuntime? = null
    private var selectedAthleteId: String? = null
    private var busy = false
    private var request = 0L
    private var outcome = ""
    private var hostResumed = false

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        heading.setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
        heading.letterSpacing = 0.12f
        heading.visibility = View.GONE
        heading.gravity = Gravity.CENTER
        addView(heading, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        timer.setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
        timer.gravity = Gravity.CENTER
        val titleRow = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
        for (arrow in listOf(previousWorkout, nextWorkout)) {
            arrow.setBackgroundColor(Color.TRANSPARENT)
            arrow.setPadding(0, 0, 0, 0)
            arrow.minimumWidth = dp(48)
        }
        titleRow.addView(previousWorkout, LinearLayout.LayoutParams(dp(48), dp(48)))
        titleRow.addView(timer, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        titleRow.addView(nextWorkout, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(titleRow)
        previousWorkout.setOnClickListener { cycleWorkout(-1) }
        nextWorkout.setOnClickListener { cycleWorkout(1) }
        timer.setOnClickListener { chooseWorkout() }
        addView(status)
        addView(controllerStatus)
        addView(phase)
        addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(nextPhase)
        addView(advisoryLine)
        addView(message)
        useRecommendation.visibility = View.GONE
        useRecommendation.setOnClickListener { reviewRecommendation() }
        val row = LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (button in listOf(useRecommendation, start, pause, primary, secondary, cooldown, discard, history, settings)) {
            applyOutline(button)
            row.addView(button, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                setMargins(dp(3), dp(3), dp(3), dp(3))
            })
        }
        addView(row)
        settings.setOnClickListener {
            if (hostResumed && !activity.isFinishing && !activity.isDestroyed) onOpenSettings()
        }
        applyOutline(endBikeSession)
        addView(endBikeSession, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply {
            setMargins(dp(3), dp(3), dp(3), dp(3))
        })
        endBikeSession.text = "End bike session"
        endBikeSession.setOnClickListener {
            val target = runtime ?: return@setOnClickListener
            runAction(target) { target.endBikeSession(it) }
        }
        cooldown.setOnClickListener {
            val target = runtime ?: return@setOnClickListener
            val session = target.view().session ?: return@setOnClickListener
            runAction(target) { target.earlyCooldown(session.id, it) }
        }
        history.setOnClickListener {
            if (hostResumed && !activity.isFinishing && !activity.isDestroyed) {
                activity.startActivity(Intent(activity, WorkoutHistoryActivity::class.java))
            }
        }
        val primaryAction = View.OnClickListener {
            val target = runtime ?: return@OnClickListener
            val view = target.view()
            val session = view.session
            when {
                !view.ready && view.storageError -> runAction(target) { target.restore(it) }
                !view.ready -> Unit
                session == null || session.terminal -> {
                    val owner = selectedAthleteId ?: return@OnClickListener
                    val id = selectedPlanId
                    val preview = displayedAdaptivePlan
                    if (id == null) runAction(target) { target.start(owner, it) }
                    else runAction(target) { target.startStructured(id, owner, it, preview) }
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
        primary.setOnClickListener(primaryAction)
        start.setOnClickListener(primaryAction)
        pause.setOnClickListener(primaryAction)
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

    fun idlePickerAvailable(): Boolean = hostResumed && !busy && selectionDialog == null

    fun profileAvailable(target: NativeWorkoutRuntime?): Boolean =
        idlePickerAvailable() && target?.activeAthlete() != null && target.view().ready &&
            target.view().session?.terminal != false && !target.historyImportStatus().running

    fun onHostResume() {
        hostResumed = true
        runtime?.invalidateRecommendation()
    }

    fun onHostPause() {
        hostResumed = false
        selectionDialog?.dismiss()
        selectionDialog = null
    }

    private fun adaptiveDescription(target: NativeWorkoutRuntime, plan: NativeWorkoutPlan, preview: FrozenWorkoutPlan?): String {
        val receipt = preview?.adaptiveReceipt
        return when {
            receipt != null -> "Adaptive · " + receipt.explanation
            !target.adaptiveEnabled() -> "Standard targets · personalization off"
            AdaptiveWorkoutPrescription.phase(plan) == null -> "Standard targets · this workout type is unchanged"
            target.adaptiveEvidenceFailed() -> "Standard targets · response analysis unavailable"
            !target.adaptiveEvidenceReady() -> "Checking previous responses… Standard targets until ready."
            else -> "Standard targets · " + target.adaptiveEvidenceReason(plan.id)
        }
    }

    private fun reviewRecommendation() {
        val target = runtime ?: return
        if (!hostResumed || activity.isFinishing || activity.isDestroyed || busy ||
            selectionDialog != null || target.historyImportStatus().running ||
            !target.view().ready || target.view().storageError || target.view().session?.terminal == false) return
        val publication = target.recommendation() ?: return
        val recommendation = publication.recommendation ?: return
        if (publication.failed || target.athleteScope() != publication.scope ||
            selectedAthleteId != publication.scope.athleteId) return
        val plan = target.plans().firstOrNull { it.id == recommendation.planId } ?: return
        val preview = target.adaptivePreview(plan.id)
        val adaptiveText = adaptiveDescription(target, plan, preview)
        val duration = (preview?.plan?.totalSec ?: plan.totalSec) / 60
        val currentPlan = target.plans().firstOrNull { it.id == selectedPlanId && it.id != plan.id }
        val description = buildString {
            append("${plan.name} · $duration min\n\n")
            append(recommendation.reason)
            append("\n\nLast 7 days: ${recommendation.recentRides} rides · ${recommendation.recentMinutes} min")
            if (recommendation.reportedMinutes > 0) append(" (${recommendation.reportedMinutes} legacy reported)")
            append("\n\n$adaptiveText")
            if (currentPlan != null) {
                append("\n\nCurrently selected: ${currentPlan.name}\n")
                append(adaptiveDescription(target, currentPlan, target.adaptivePreview(currentPlan.id)))
            }
            if (selectedPlanId == plan.id) append("\n\nThis workout is already selected.")
        }
        val dialog = AlertDialog.Builder(activity).setTitle("Recommended workout")
            .setMessage(description)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Proceed") { _, _ ->
                if (runtime !== target || !hostResumed || busy || target.historyImportStatus().running ||
                    !target.view().ready || target.view().storageError || target.view().session?.terminal == false ||
                    target.athleteScope() != publication.scope || selectedAthleteId != publication.scope.athleteId) {
                    return@setPositiveButton
                }
                if (target.recommendation() != publication ||
                    adaptiveDescription(target, plan, target.adaptivePreview(plan.id)) != adaptiveText ||
                    target.adaptivePreview(plan.id) != preview) {
                    outcome = "Recommendation updated. Open it again to review the latest targets."
                    bind(target)
                    return@setPositiveButton
                }
                if (target.preferredPlanId(publication.scope.athleteId) != recommendation.planId) {
                    runAction(target) { callback ->
                        target.choosePreferredWorkout(publication.scope.athleteId, recommendation.planId, callback, publication.scope)
                    }
                }
            }.create()
        selectionDialog = dialog
        dialog.setOnDismissListener {
            if (selectionDialog === dialog) selectionDialog = null
            bind(runtime)
        }
        dialog.show()
        bind(target)
    }

    private fun chooseWorkout() {
        val target = runtime ?: return
        if (!canSelectWorkout(target)) return
        val scope = target.athleteScope() ?: return
        val owner = scope.athleteId
        val plans = target.selectablePlans()
        val names = listOf("Freestyle · open-ended") + plans.map { plan ->
            val seconds = target.adaptivePreview(plan.id)?.plan?.totalSec ?: plan.totalSec
            plan.name + " · " + (if (plan.id == NativeVo2Workout.ID) "up to " else "") + seconds / 60 + " min"
        }
        val dialog = AlertDialog.Builder(activity).setTitle("Choose workout")
            .setItems(names.toTypedArray()) { _, index ->
                if (runtime === target && hostResumed && !busy && selectedAthleteId == owner &&
                    target.athleteScope() == scope && target.view().ready && !target.view().storageError &&
                    !target.historyImportStatus().running && target.view().session?.terminal != false) {
                    val planId = if (index == 0) null else plans[index - 1].id
                    if (target.preferredPlanId(owner) != planId) {
                        runAction(target) { target.choosePreferredWorkout(owner, planId, it, scope) }
                    }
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

    private fun canSelectWorkout(target: NativeWorkoutRuntime): Boolean =
        hostResumed && !activity.isFinishing && !activity.isDestroyed && !busy &&
            selectionDialog == null && target.view().ready && !target.view().storageError &&
            target.view().session?.terminal != false && !target.historyImportStatus().running &&
            selectedAthleteId != null && target.athleteScope()?.athleteId == selectedAthleteId &&
            target.plans().isNotEmpty()

    private fun cycleWorkout(direction: Int) {
        val target = runtime ?: return
        if (!canSelectWorkout(target)) return
        val scope = target.athleteScope() ?: return
        val current = target.preferredPlanId(scope.athleteId)
        val planId = WorkoutSelectionCycle.next(target.selectablePlans().map { it.id }, current, direction)
        if (planId == current) return
        runAction(target) { target.choosePreferredWorkout(scope.athleteId, planId, it, scope) }
    }

    fun bind(nextRuntime: NativeWorkoutRuntime?) {
        if (runtime !== nextRuntime) {
            runtime = nextRuntime
            request += 1
            selectionDialog?.dismiss()
            selectionDialog = null
            selectedPlanId = null
            busy = false
            outcome = ""
        }
        val view = runtime?.view()
        val athlete = runtime?.activeAthlete()
        if (selectedAthleteId != athlete?.id) {
            selectedAthleteId = athlete?.id
            selectionDialog?.dismiss()
            selectionDialog = null
            selectedPlanId = null
            outcome = ""
        }
        val session = view?.session?.takeIf { !it.terminal || athlete == null || it.athleteId == athlete.id }
        val ready = view?.ready == true
        val importing = runtime?.historyImportStatus()?.running == true
        val live = session != null && !session.terminal
        val sessionStatus = session?.status
        val controller = runtime?.controllerWorkoutView()
        val pauseNotice = WorkoutPausePresentation.notice(
            sessionStatus, runtime?.isControllerPaused(session?.id) == true &&
                (controller == null || controller.canResumeRecording),
            controller == null || controller.canResumeWorkout,
        )
        val pausedColor = Color.rgb(255, 199, 87)
        val timerColor = if (pauseNotice == null) Color.WHITE else pausedColor
        if (timer.currentTextColor != timerColor) timer.setTextColor(timerColor)
        val statusColor = if (pauseNotice == null) Color.LTGRAY else pausedColor
        if (status.currentTextColor != statusColor) status.setTextColor(statusColor)
        val now = SystemClock.elapsedRealtime()
        val active = if (ready) session?.activeAt(now) ?: 0L else session?.activeMs ?: 0L
        selectedPlanId = athlete?.let { runtime?.preferredPlanId(it.id) }
        val selected = runtime?.selectablePlans()?.firstOrNull { it.id == selectedPlanId }
        val unavailablePreference = selectedPlanId != null && selected == null
        if (selected == null) selectedPlanId = null
        displayedAdaptivePlan = if (!live) selected?.let { runtime?.adaptivePreview(it.id) } else null
        val name = if (live) session?.frozenPlan?.plan?.name ?: "Freestyle" else selected?.name ?: "Freestyle"
        setText(heading, if (live) name else "")
        heading.visibility = if (live) View.VISIBLE else View.GONE
        setText(timer, if (live) duration(active) else name)
        val assessment = live && NativeVo2Workout.isAssessment(session?.frozenPlan)
        val assessmentView = if (assessment) runtime?.assessmentView(session?.id) else null
        val projection = if (live && !assessment) WorkoutPhaseProjection.project(session, active) else null
        val phaseState = projection?.current
        val cue = ready && sessionStatus == WorkoutStatus.RUNNING && projection != null &&
            runtime?.phaseCue()?.visibleFor(projection.key, now) == true
        val phaseText = if (assessment) {
            if (assessmentView == null) {
                if (sessionStatus == WorkoutStatus.RUNNING) "Preparing assessment" else "Assessment interrupted · Finish or discard"
            } else {
                val remaining = duration((assessmentView.phaseEndSecond * 1000 - active).coerceAtLeast(0L))
                val label = when (assessmentView.phase) {
                    com.fitbaus.workout.NativeVo2Phase.WARMUP -> "Warmup"
                    com.fitbaus.workout.NativeVo2Phase.WORK -> "Stage " + (assessmentView.stages.size + 1)
                    com.fitbaus.workout.NativeVo2Phase.COOLDOWN -> "Cooldown"
                    com.fitbaus.workout.NativeVo2Phase.COMPLETE -> "Complete"
                }
                "$label  |  $remaining left  |  70 RPM"
            }
        } else if (!live && selected?.id == NativeVo2Workout.ID) {
            "Up to 30 min · HR strap and saved age/weight required"
        } else if (phaseState != null) {
            val p = phaseState.phase
            val prefix = if (cue) "Now: " else ""
            val remaining = duration(((phaseState.remainingMs + 999L) / 1000L) * 1000L)
            "$prefix${phaseName(p)}  |  $remaining left  |  HR ${p.heartRate.display} BPM"
        } else if (!live && selected != null) {
            "${(displayedAdaptivePlan?.plan?.totalSec ?: selected.totalSec) / 60} min"
        } else if (!live && unavailablePreference) "Saved workout unavailable · choose a workout or start Freestyle"
        else if (!live && ready && runtime?.plans().isNullOrEmpty()) "Structured workouts unavailable" else ""
        setText(phase, phaseText)
        phase.visibility = if (phaseText.isEmpty()) View.GONE else View.VISIBLE
        val phaseColor = if (cue) Color.WHITE else Color.rgb(250, 204, 21)
        if (phase.currentTextColor != phaseColor) phase.setTextColor(phaseColor)
        val nextText = if (assessmentView != null) {
            val eligible = assessmentView.stages.count { it.point.eligible }
            val outcomeText = assessmentView.termination?.replace('_', ' ')
            "$eligible / 3 eligible stages" + (outcomeText?.let { " · $it" } ?: "")
        } else if (projection == null) "" else {
            val upcoming = projection.next?.phase
            val until = duration(((projection.untilNextMs + 999L) / 1000L) * 1000L)
            val next = if (upcoming == null) "Finish" else phaseName(upcoming) + " · HR " + upcoming.heartRate.display + " BPM"
            "Next: $next in $until  |  ${projection.progressPermille / 10}% of workout"
        }
        setText(nextPhase, nextText)
        nextPhase.visibility = if (nextText.isEmpty()) View.GONE else View.VISIBLE
        val timeline = if (assessment || selected?.id == NativeVo2Workout.ID) null else if (live) session?.frozenPlan?.plan?.let {
            WorkoutTimeline.project(it, active, session.earlyCooldownMs)
        } else (displayedAdaptivePlan?.plan ?: selected)?.let { WorkoutTimeline.project(it, 0L) }
        progress.bind(timeline)
        val guidance = runtime?.advisory()?.takeIf { projection != null && it.visibleFor(projection.key, now) }
        val automatic = runtime?.automaticResistanceEnabled() == true
        val automationWarning = if (live && session?.frozenPlan != null && !automatic &&
            sessionStatus == WorkoutStatus.RUNNING) {
            val reason = runtime?.automaticResistanceReason()
            "Automatic resistance unavailable" + (reason?.let { ": $it" } ?: "") + ". Use the bike controls."
        } else ""
        val targetText = if (assessment) {
            assessmentView?.targetResistance?.let { "Target R$it · 70 RPM" }.orEmpty()
        } else if (projection == null || !ready || sessionStatus != WorkoutStatus.RUNNING || !automatic) "" else {
            val resistance = guidance?.referenceResistance
            val cadence = guidance?.referenceCadence
            if (resistance != null && cadence != null) "Target R$resistance · $cadence RPM"
            else if (automatic) "Pedal to begin" else ""
        }
        setText(advisoryLine, targetText)
        advisoryLine.visibility = if (targetText.isEmpty()) View.GONE else View.VISIBLE
        setText(status, when {
            importing -> "Importing workout history…"
            view == null -> "Workout service unavailable"
            view.storageError -> "Workout storage unavailable. Recover the last saved checkpoint."
            !ready -> "Opening workout storage"
            session == null || session.terminal -> when (session?.finishReason) {
                FinishReason.PLAN_COMPLETED -> "Planned workout completed · saved"
                FinishReason.EARLY_COOLDOWN_COMPLETED -> "Early cooldown completed · saved"
                FinishReason.USER_FINISHED, FinishReason.INTERRUPTED_FINISHED ->
                    if (session.status == WorkoutStatus.COMPLETED) "Last workout saved" else ""
                null -> ""
            }
            session.status == WorkoutStatus.RUNNING -> automationWarning
            assessment && session.status in setOf(WorkoutStatus.PAUSED, WorkoutStatus.INTERRUPTED) ->
                "Assessment interrupted · Finish or discard"
            session.status == WorkoutStatus.PAUSED -> requireNotNull(pauseNotice)
            session.status == WorkoutStatus.INTERRUPTED -> "Interrupted · saved time only"
            else -> "Workout ended · save pending"
        })
        status.visibility = if (status.text.isEmpty()) View.GONE else View.VISIBLE
        if (automationWarning.isNotEmpty()) status.setTextColor(pausedColor)
        val controllerText = controller?.takeIf { it.busy || it.mode == null ||
            (live && !it.owned && !it.canStart) || (!live && !it.canStart) }?.detail.orEmpty()
        setText(controllerStatus, controllerText)
        controllerStatus.visibility = if (controllerText.isEmpty()) View.GONE else View.VISIBLE
        val canEndBike = controller?.canEnd == true && (!live || !controller.owned)
        endBikeSession.visibility = if (canEndBike) View.VISIBLE else View.GONE
        endBikeSession.isEnabled = !busy && !importing && canEndBike
        setText(message, outcome)
        message.visibility = if (outcome.isEmpty()) View.GONE else View.VISIBLE
        setText(primary, when {
            importing -> "Importing…"
            view?.storageError == true -> "Recover"
            !live -> if (busy) "Starting…" else "Start"
            sessionStatus == WorkoutStatus.RUNNING -> "Pause"
            runtime?.isControllerPaused(session?.id) == true -> "Keep paused"
            sessionStatus == WorkoutStatus.PAUSED || sessionStatus == WorkoutStatus.INTERRUPTED -> if (busy) "Resuming…" else "Resume"
            else -> "Retry save"
        })
        primary.isEnabled = !busy && !importing && (ready || view?.storageError == true) && when {
            view?.storageError == true -> true
            controller == null -> live || athlete != null
            !live -> controller.canStart && athlete != null
            sessionStatus in setOf(WorkoutStatus.PAUSED, WorkoutStatus.INTERRUPTED) -> !assessment && controller.canResumeWorkout
            else -> true
        }
        val showStart = !live && !busy && !importing && view?.storageError != true
        start.visibility = if (showStart) View.VISIBLE else View.GONE
        start.isEnabled = primary.isEnabled
        val showPause = live && sessionStatus == WorkoutStatus.RUNNING && !importing && view?.storageError != true
        pause.visibility = if (showPause) View.VISIBLE else View.GONE
        pause.isEnabled = primary.isEnabled
        primary.visibility = if (showStart || showPause) View.GONE else View.VISIBLE
        val canFinish = ready && live && sessionStatus in setOf(WorkoutStatus.RUNNING, WorkoutStatus.PAUSED, WorkoutStatus.INTERRUPTED)
        secondary.visibility = if (canFinish) View.VISIBLE else View.GONE
        secondary.isEnabled = !busy && canFinish
        val canCool = ready && live && (if (assessment) assessmentView?.phase in
            setOf(com.fitbaus.workout.NativeVo2Phase.WARMUP, com.fitbaus.workout.NativeVo2Phase.WORK)
            else phaseState != null && phaseState.phase.kind != NativePhaseKind.COOLDOWN) &&
            (sessionStatus == WorkoutStatus.RUNNING || (controller == null && sessionStatus == WorkoutStatus.PAUSED))
        cooldown.visibility = if (canCool) View.VISIBLE else View.GONE
        cooldown.isEnabled = !busy && canCool
        val canChoose = runtime?.let(::canSelectWorkout) == true
        previousWorkout.visibility = if (live) View.GONE else View.VISIBLE
        nextWorkout.visibility = if (live) View.GONE else View.VISIBLE
        previousWorkout.isEnabled = canChoose
        nextWorkout.isEnabled = canChoose
        timer.isClickable = canChoose
        timer.isFocusable = canChoose
        timer.contentDescription = if (live) null else "$name · Choose workout"
        discard.visibility = if (ready && live) View.VISIBLE else View.GONE
        discard.isEnabled = !busy && ready && live
        history.isEnabled = ready && !busy
        settings.isEnabled = hostResumed
        val showRecommendation = hostResumed && ready && !live && !importing && athlete != null &&
            view?.storageError != true && runtime?.plans()?.isNotEmpty() == true
        if (showRecommendation) runtime?.requestRecommendation()
        val publication = if (showRecommendation) runtime?.recommendation() else null
        val recommendation = publication?.recommendation
        val recommendedPlan = recommendation?.let { value -> runtime?.plans()?.firstOrNull { it.id == value.planId } }
        useRecommendation.visibility = if (recommendedPlan != null) View.VISIBLE else View.GONE
        useRecommendation.isEnabled = showRecommendation && !busy && selectionDialog == null && recommendedPlan != null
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

    private fun applyOutline(button: View) {
        fun outline(color: Int, width: Int = 1) = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            setStroke(dp(width).coerceAtLeast(1), color)
            cornerRadius = dp(5).toFloat()
        }
        button.backgroundTintList = null
        button.background = StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), outline(0x66FFFFFF))
            addState(intArrayOf(android.R.attr.state_pressed), outline(Color.WHITE, 2))
            addState(intArrayOf(android.R.attr.state_focused), outline(Color.WHITE, 2))
            addState(intArrayOf(), outline(Color.WHITE))
        }
        button.minimumHeight = dp(48)
        button.minimumWidth = 0
        button.setPadding(dp(6), 0, dp(6), 0)
        if (button is Button) {
            button.minWidth = 0
            button.minHeight = dp(48)
            button.setTextColor(ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(Color.GRAY, Color.WHITE),
            ))
        }
    }

    private fun iconButton(resource: Int, description: String): ImageButton = ImageButton(activity).apply {
        setImageResource(resource)
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = description
        imageTintList = ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(Color.GRAY, Color.WHITE),
        )
        minimumHeight = dp(48)
        isFocusable = true
    }

    private fun dp(value: Int): Int = BridgeUiStateMapper.dp(value, resources.displayMetrics.density)
}
