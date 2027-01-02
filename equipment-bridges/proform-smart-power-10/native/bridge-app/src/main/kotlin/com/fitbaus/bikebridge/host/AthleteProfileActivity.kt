// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.text.TextUtils
import android.widget.ArrayAdapter
import android.widget.ListPopupWindow
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.PopupMenu
import android.widget.TextView
import java.util.concurrent.Executors
import java.util.concurrent.Future

class AthleteProfileActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val evidenceWorker = Executors.newSingleThreadExecutor()
    private var evidenceTask: Future<*>? = null
    private var evidenceGeneration = 0L
    private var evidenceBusy = false
    private var historicalOverview: HistoricalProfileOverview? = null
    private var historicalInventory: ProfileEvidenceInventory? = null
    private var historicalComparison: HistoricalWorkloadComparison? = null
    private lateinit var athleteSelector: Button
    private var athletes = emptyList<LocalAthlete>()
    private lateinit var historical: TextView
    private lateinit var claimHistory: Button
    private lateinit var workload: TextView
    private lateinit var progressionAction: Button
    private var unassignedCount = 0
    private lateinit var learning: TextView
    private val learningHandler = Handler(Looper.getMainLooper())
    private var profileResumed = false
    private val learningRefresh = object : Runnable {
        override fun run() {
            if (!profileResumed || isFinishing || isDestroyed || !scopeCurrent()) return
            if (loaded && !busy) renderLearning()
            learningHandler.postDelayed(this, 1000L)
        }
    }
    private lateinit var fitnessDetails: TextView
    private lateinit var sameBikeDetails: TextView
    private lateinit var diagnostics: LinearLayout
    private lateinit var age: Button
    private lateinit var mass: Button
    private lateinit var height: Button
    private lateinit var sex: Button
    private lateinit var vo2: Button
    private lateinit var avatar: Button
    private lateinit var refresh: Button
    private lateinit var equipment: Button
    private lateinit var adaptiveToggle: Button
    private lateinit var sameBike: TextView
    private lateinit var status: TextView
    private lateinit var fitness: TextView
    private lateinit var inventory: TextView
    private var loaded = false
    private var busy = false
    private var profile: NativeAthleteProfile? = null
    private var openedScope: AthleteScope? = null

    private fun scopeCurrent(): Boolean = openedScope != null &&
        NativeBridgeService.instance?.workoutRuntime()?.athleteScope() == openedScope

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        openedScope = NativeBridgeService.instance?.workoutRuntime()?.athleteScope()
        if (!scopeCurrent()) { finish(); return }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setBackgroundColor(Color.rgb(18, 20, 23))
        }
        val toolbar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        toolbar.addView(Button(this).apply { text = "Back"; setOnClickListener { if (!busy) finish() } })
        toolbar.addView(label("Athlete Profile", 22f), LinearLayout.LayoutParams(0, -2, 1f))
        athleteSelector = Button(this).apply { text = "Athlete"; setOnClickListener { chooseAthlete() } }
        toolbar.addView(athleteSelector)
        root.addView(toolbar)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        val profileCard = card(content, "Your profile")
        val demographicsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        profileCard.addView(demographicsRow)
        age = demographicButton(demographicsRow, "Age") {
            editNumber("Age (years)", currentDemographics().ageYears) { values, number -> values.copy(ageYears = number) }
        }
        mass = demographicButton(demographicsRow, "Weight") {
            editNumber("Weight (lb)", currentDemographics().bodyMassLbs) { values, number -> values.copy(bodyMassLbs = number) }
        }
        height = demographicButton(demographicsRow, "Height") {
            editNumber("Height (in)", currentDemographics().heightInches) { values, number -> values.copy(heightInches = number) }
        }
        sex = demographicButton(demographicsRow, "Sex") { chooseSex() }
        vo2 = demographicButton(demographicsRow, "VO₂") {
            editNumber("User-entered VO₂ (mL/kg/min)", currentDemographics().userVo2) { values, number -> values.copy(userVo2 = number) }
        }
        avatar = demographicButton(demographicsRow, "Avatar") { chooseAvatar() }
        showDemographics()
        status = label("", 14f)
        content.addView(status)
        val adaptiveCard = card(content, "What FitBaus has learned")
        learning = label("Reading your recent training…", 16f)
        adaptiveCard.addView(learning)
        adaptiveToggle = Button(this).apply { text = "Adaptive personalization"; setOnClickListener { toggleAdaptive() } }
        adaptiveCard.addView(adaptiveToggle)
        claimHistory = Button(this).apply {
            text = "Claim unassigned workouts"
            visibility = View.GONE
            setOnClickListener { confirmHistoryClaim() }
        }
        content.addView(claimHistory)
        val progressionHistory = card(content, "My Progression")
        val progressionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        progressionAction = Button(this).apply {
            text = "View progression"
            setOnClickListener {
                if (!loaded || busy || !scopeCurrent()) return@setOnClickListener
                startActivity(Intent(this@AthleteProfileActivity, AthleteProgressionActivity::class.java))
            }
        }
        progressionRow.addView(progressionAction, LinearLayout.LayoutParams(0, -2, 1f))
        progressionRow.addView(Button(this).apply {
            text = "Web portal"
            setOnClickListener { showBrowserAddress() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        progressionHistory.addView(progressionRow)
        progressionHistory.addView(label("Open your training charts or view detailed fitness statistics on another device.", 14f))
        val details = Button(this).apply {
            text = "Diagnostics ▾"
            setOnClickListener {
                val expanded = diagnostics.visibility != View.VISIBLE
                diagnostics.visibility = if (expanded) View.VISIBLE else View.GONE
                text = if (expanded) "Diagnostics ▴" else "Diagnostics ▾"
            }
        }
        content.addView(details)
        diagnostics = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        content.addView(diagnostics)
        val fitnessRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        diagnostics.addView(fitnessRow)
        val fitnessCard = card(fitnessRow, "Fitness", horizontal = true)
        fitness = label("Loading fitness summary…", 17f)
        fitnessCard.addView(fitness)
        val progressionCard = card(fitnessRow, "Same-bike progression", horizontal = true)
        sameBike = label("Loading comparison…", 17f)
        progressionCard.addView(sameBike)
        equipment = Button(this).apply { text = "Confirm bike configuration"; setOnClickListener { confirmEquipment() } }
        progressionCard.addView(equipment)
        val historyCard = card(diagnostics, "Historical evidence")
        historical = label("Historical analysis is optional.", 16f)
        historyCard.addView(historical)
        workload = label("Workload comparison: not analyzed", 16f)
        historyCard.addView(workload)
        fitnessDetails = label("", 14f)
        diagnostics.addView(fitnessDetails)
        sameBikeDetails = label("", 14f)
        diagnostics.addView(sameBikeDetails)
        refresh = Button(this).apply { text = "Analyze historical evidence"; setOnClickListener { loadEvidence(includeHistory = true) } }
        diagnostics.addView(refresh)
        inventory = label("Historical analysis is optional and may take time. Tap Analyze historical evidence to run it.", 14f)
        diagnostics.addView(inventory)
        setContentView(root)
        root.requestFocus()
        controls()
        loadProfile()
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

    private fun currentDemographics(): AthleteDemographics = profile?.demographics ?: AthleteDemographics()

    private fun showDemographics() {
        val values = currentDemographics()
        fun display(value: Double?, unit: String): String =
            value?.let { "${HistoryPresentation.number(it)} $unit" } ?: "Not set"
        fun update(button: Button, name: String, value: String) {
            button.text = "$name: $value ▾"
            button.contentDescription = "$name, $value. Tap to edit."
        }
        update(age, "Age", display(values.ageYears, "yr"))
        update(mass, "Weight", display(values.bodyMassLbs, "lb"))
        update(height, "Height", display(values.heightInches, "in"))
        update(sex, "Sex", values.sex?.let(HistoryPresentation::label) ?: "Not set")
        update(vo2, "VO₂", values.userVo2?.let(HistoryPresentation::number) ?: "Not set")
        vo2.contentDescription = "User-entered VO₂, ${display(values.userVo2, "mL/kg/min")}. Tap to edit."
        showAvatar()
    }

    private fun demographicButton(parent: LinearLayout, name: String, action: () -> Unit): Button =
        Button(this).apply {
            text = "$name ▾"
            setAllCaps(false)
            textSize = 16f
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            minimumWidth = 0
            minWidth = 0
            minimumHeight = dp(48)
            setPadding(dp(4), 0, dp(4), 0)
            setOnClickListener {
                if (loaded && !busy && scopeCurrent()) action()
            }
            parent.addView(this, LinearLayout.LayoutParams(0, dp(48), 1f))
        }

    private fun chooseSex() {
        val choices = listOf(null, "male", "female")
        val labels = listOf("Not set", "Male", "Female")
        val menu = PopupMenu(this, sex)
        for (index in choices.indices) {
            menu.menu.add(0, index + 1, index, labels[index])
                .setCheckable(true).setChecked(choices[index] == currentDemographics().sex)
        }
        menu.menu.setGroupCheckable(0, true, true)
        menu.setOnMenuItemClickListener { item ->
            if (loaded && !busy && scopeCurrent()) {
                val selected = choices[item.itemId - 1]
                saveProfile(currentDemographics().copy(sex = selected))
            }
            true
        }
        menu.show()
    }

    private fun currentAvatar(): AthleteAvatar? {
        val scope = openedScope ?: return null
        val runtime = NativeBridgeService.instance?.workoutRuntime() ?: return null
        if (runtime.athleteScope() != scope) return null
        return runtime.athleteRoster().firstOrNull { it.id == scope.athleteId }?.avatar
    }

    private fun showAvatar() {
        val value = currentAvatar()
        avatar.text = "Avatar ▾"
        avatar.contentDescription = "Avatar, ${value?.icon?.label ?: "Not set"}. Tap to select."
        avatar.setCompoundDrawables(AthleteAvatarDrawable.icon(this, value?.icon, value?.color ?: Color.LTGRAY, 24), null, null, null)
        avatar.compoundDrawablePadding = dp(4)
    }

    private fun chooseAvatar() {
        val scope = openedScope ?: return
        val runtime = NativeBridgeService.instance?.workoutRuntime() ?: return
        if (!loaded || busy || runtime.athleteScope() != scope) return
        val selected = currentAvatar()
        val choices = AthleteAvatarIcon.entries
        val adapter = object : ArrayAdapter<AthleteAvatarIcon>(this, android.R.layout.simple_list_item_1, choices) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = super.getView(position, convertView, parent) as TextView
                val item = choices[position]
                row.text = item.label + if (item == selected?.icon) " ✓" else ""
                val color = selected?.takeIf { it.icon == item }?.color ?: Color.LTGRAY
                row.setCompoundDrawables(AthleteAvatarDrawable.icon(this@AthleteProfileActivity, item,
                    color, 26), null, null, null)
                row.compoundDrawablePadding = dp(12)
                return row
            }
        }
        val popup = ListPopupWindow(this)
        popup.anchorView = avatar
        popup.width = dp(220)
        popup.setModal(true)
        popup.setAdapter(adapter)
        popup.setOnItemClickListener { _, _, position, _ ->
            popup.dismiss()
            if (!loaded || busy || !scopeCurrent() || runtime.athleteScope() != scope) return@setOnItemClickListener
            val icon = choices[position]
            if (selected?.icon == icon) return@setOnItemClickListener
            busy = true
            controls()
            status.text = "Saving avatar…"
            runtime.setAthleteAvatar(scope, icon) { result ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (!scopeCurrent()) { finish(); return@runOnUiThread }
                    busy = false
                    controls()
                    showAvatar()
                    status.text = if (result == com.fitbaus.workout.WorkoutResult.APPLIED) "Avatar saved"
                        else "Unable to save avatar"
                }
            }
        }
        popup.show()
    }

    @Suppress("DEPRECATION")
    private fun editNumber(name: String, current: Double?, update: (AthleteDemographics, Double?) -> AthleteDemographics) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setSingleLine(true)
            hint = "Not set"
            contentDescription = name
            setText(current?.toString().orEmpty())
            selectAll()
        }
        val field = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(20), 0)
            addView(input, LinearLayout.LayoutParams(-1, -2))
            addView(label("Optional. User-entered values are unverified and do not change workout targets.", 13f))
        }
        val dialog = AlertDialog.Builder(this).setTitle(name).setView(field)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Clear") { _, _ ->
                if (loaded && !busy && scopeCurrent()) saveProfile(update(currentDemographics(), null))
            }
            .setPositiveButton("Save", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (!loaded || busy || !scopeCurrent()) { dialog.dismiss(); return@setOnClickListener }
                val value = try {
                    val raw = input.text.toString().trim()
                    val number = if (raw.isBlank()) null else raw.toDoubleOrNull()
                    require(raw.isBlank() || (number != null && number.isFinite())) { "Enter a valid number" }
                    update(currentDemographics(), number)
                } catch (error: IllegalArgumentException) {
                    input.error = error.message ?: "Invalid value"
                    return@setOnClickListener
                }
                dialog.dismiss()
                saveProfile(value)
            }
        }
        input.requestFocus()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.show()
    }

    override fun onResume() {
        super.onResume()
        if (!scopeCurrent()) { finish(); return }
        profileResumed = true
        learningHandler.removeCallbacks(learningRefresh)
        learningHandler.post(learningRefresh)
    }

    override fun onPause() {
        profileResumed = false
        learningHandler.removeCallbacks(learningRefresh)
        super.onPause()
    }

    private fun renderLearning() {
        val scope = openedScope ?: return
        val runtime = NativeBridgeService.instance?.workoutRuntime() ?: return
        if (runtime.athleteScope() != scope) return
        runtime.requestRecommendation()
        val publication = runtime.recommendation()?.takeIf { it.scope == scope }
        val recommendation = publication?.takeUnless { it.failed }?.recommendation
        val plans = runtime.plans()
        val enabled = runtime.adaptiveEnabled()
        val text = buildString {
            if (recommendation != null) {
                val plan = plans.firstOrNull { it.id == recommendation.planId }
                if (plan != null) append("Suggested next: ${plan.name}\n${recommendation.reason}\n\n")
            } else when {
                publication?.failed == true -> append("Workout recommendation temporarily unavailable. You can still choose a workout.\n\n")
                publication != null -> append("No workout recommendation available.\n\n")
                else -> append("Finding your next workout…\n\n")
            }
            when {
                !enabled -> append("Adaptive personalization is off.")
                runtime.adaptiveEvidenceFailed() -> append("Workout learning is temporarily unavailable.")
                !runtime.adaptiveEvidenceReady() -> append("Reviewing previous rides…")
                else -> {
                    val previews = plans.mapNotNull { plan ->
                        runtime.adaptivePreview(plan.id)?.let { plan to it }
                    }
                    if (previews.isEmpty()) append("No supported workout adjustments yet. Keep riding to build your training history.")
                    else for ((index, entry) in previews.withIndex()) {
                        if (index > 0) append("\n\n")
                        val (plan, adapted) = entry
                        val receipt = adapted.adaptiveReceipt ?: continue
                        append(plan.name)
                        append("\nDuration: ${plan.totalSec / 60} → ${adapted.plan.totalSec / 60} min")
                        append(" · Start: R8 → R${receipt.initialResistance}")
                        if (receipt.targetShift != 0)
                            append("\nHR target: ${receipt.originalMin}–${receipt.originalMax} → ${receipt.min}–${receipt.max} BPM")
                        else append("\nHR target: ${receipt.min}–${receipt.max} BPM")
                        append("\nBased on a previous ${if (receipt.evidence.origin == com.fitbaus.workout.AdaptiveEvidenceOrigin.NATIVE) "ride" else "imported response"}.")
                    }
                }
            }
        }
        if (scopeCurrent() && learning.text.toString() != text) learning.text = text
    }

    private fun controls() {
        val enabled = loaded && !busy
        for (view in listOf(age, mass, height, sex, vo2, avatar, equipment)) view.isEnabled = enabled
        athleteSelector.isEnabled = enabled
        adaptiveToggle.isEnabled = enabled
        claimHistory.isEnabled = enabled && !evidenceBusy && unassignedCount > 0
        refresh.isEnabled = enabled && !evidenceBusy
        progressionAction.isEnabled = enabled
    }

    private fun <T> runDatabase(task: (NativeWorkoutDatabase) -> T, done: (Result<T>) -> Unit) {
        val scope = openedScope ?: return
        if (!scopeCurrent()) { finish(); return }
        busy = true
        controls()
        worker.execute {
            val result = runCatching {
                val db = NativeWorkoutDatabase(applicationContext)
                try { db.readForAthlete(scope.athleteId) { task(db) } } finally { db.close() }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (!scopeCurrent()) { finish(); return@runOnUiThread }
                busy = false
                controls()
                done(result)
            }
        }
    }

    private fun loadProfile() {
        status.text = "Loading profile…"
        runDatabase({ db ->
            val local = db.localAthletes()
            val owner = local.single { it.active }.id
            val saved = db.loadAthleteProfile()
            check(db.athleteId() == owner && (saved == null || saved.athleteId == owner)) { "Selected athlete changed; reopen Profile" }
            local to saved
        }) { result ->
            result.onSuccess { (local, saved) ->
                athletes = local
                val active = local.single { it.active }
                athleteSelector.text = "${active.name} ▾"
                athleteSelector.contentDescription = "Switch athlete · ${active.name}"
                profile = saved
                showDemographics()
                loaded = true
                controls()
                status.text = ""
                showAdaptiveSetting()
                renderLearning()
                renderFitness()
                loadEvidence(includeHistory = false)
            }.onFailure { status.text = "Unable to load profile. Reopen Profile to retry." }
        }
    }

    private fun showAdaptiveSetting() {
        val enabled = NativeBridgeService.instance?.workoutRuntime()?.adaptiveEnabled() == true
        adaptiveToggle.text = if (enabled) "Adaptive personalization: On" else "Adaptive personalization: Off"
    }

    private fun toggleAdaptive() {
        val scope = openedScope ?: return
        val runtime = NativeBridgeService.instance?.workoutRuntime() ?: return
        if (!loaded || busy || !scopeCurrent()) return
        busy = true
        controls()
        runtime.setAdaptiveEnabled(scope, !runtime.adaptiveEnabled()) { result ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (!scopeCurrent()) { finish(); return@runOnUiThread }
                busy = false
                controls()
                showAdaptiveSetting()
                renderLearning()
                status.text = if (result == com.fitbaus.workout.WorkoutResult.APPLIED) "Workout preference saved"
                    else "Unable to change personalization. Finish any workout first."
            }
        }
    }

    private fun chooseAthlete() {
        if (!loaded || busy) return
        val current = athletes.singleOrNull { it.active } ?: return
        val choices = athletes.filterNot { it.active }
        val labels = choices.map { "Switch to ${it.name}" } + listOf("Add athlete", "Rename ${current.name}")
        AlertDialog.Builder(this).setTitle("Who's riding? · ${current.name}")
            .setItems(labels.toTypedArray()) { _, which ->
                when {
                    which < choices.size -> changeAthlete(LocalAthleteChange.Select(choices[which].id))
                    which == choices.size -> enterAthleteName(false)
                    else -> enterAthleteName(true)
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun enterAthleteName(rename: Boolean) {
        val field = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setSingleLine(true)
            if (rename) setText(athletes.single { it.active }.name)
            hint = "Name"
        }
        AlertDialog.Builder(this).setTitle(if (rename) "Rename athlete" else "Add athlete")
            .setView(field).setNegativeButton("Cancel", null)
            .setPositiveButton(if (rename) "Rename" else "Create") { _, _ ->
                val name = try { LocalAthleteName.validate(field.text.toString()) }
                catch (error: IllegalArgumentException) {
                    status.text = error.message ?: "Invalid name"
                    return@setPositiveButton
                }
                changeAthlete(if (rename) LocalAthleteChange.Rename(name) else LocalAthleteChange.Create(name))
            }.show()
    }

    private fun changeAthlete(change: LocalAthleteChange) {
        if (busy || !loaded) return
        if (!scopeCurrent()) { finish(); return }
        val current = athletes.single { it.active }
        val runtime = NativeBridgeService.instance?.workoutRuntime()
        if (runtime == null) {
            status.text = "Workout service unavailable"
            return
        }
        evidenceGeneration++
        evidenceTask?.cancel(true)
        evidenceBusy = false
        historicalOverview = null
        historicalInventory = null
        historicalComparison = null
        claimHistory.visibility = View.GONE
        unassignedCount = 0
        learning.text = "Updating athlete…"
        busy = true
        controls()
        status.text = "Updating athlete…"
        runtime.changeAthlete(current.id, change) { result ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                result.onSuccess {
                    finish()
                }.onFailure {
                    status.text = it.message ?: "Unable to change athlete"
                    controls()
                    loadEvidence(includeHistory = false)
                }
            }
        }
    }

    private fun saveProfile(values: AthleteDemographics) {
        if (!loaded || busy || !scopeCurrent()) return
        if (values == currentDemographics()) return
        status.text = "Saving…"
        val owner = athletes.single { it.active }.id
        val runtime = NativeBridgeService.instance?.workoutRuntime()
        runDatabase({ it.saveAthleteProfile(values, owner).also {
            runtime?.invalidateProgression()
        } }) { result ->
            result.onSuccess {
                profile = it
                status.text = "Profile saved"
                showDemographics()
                renderFitness()
            }.onFailure { status.text = "Unable to save profile. Your previous saved values are unchanged." }
        }
    }

    private fun confirmEquipment() {
        if (!loaded || busy) return
        AlertDialog.Builder(this)
            .setTitle("Start a new same-bike comparison?")
            .setMessage("Confirm that this is your ProForm Smart Power 10.0. Future qualifying rides will be compared only within this equipment period. Start a new period if the bike, brake, controller, firmware or configuration changes. This is shared equipment. Starting a new period resets current equipment comparisons for all athletes, not workout history. Physical power accuracy is not verified.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Confirm") { _, _ ->
                sameBike.text = "Starting new equipment period…"
                val owner = athletes.single { it.active }.id
                val runtime = NativeBridgeService.instance?.workoutRuntime()
                runDatabase({ it.confirmSameBikeConfiguration(owner).also {
                    runtime?.invalidateProgression()
                } }) { result ->
                    result.onSuccess {
                        NativeBridgeService.instance?.workoutRuntime()?.takeIf { it.athleteScope() == openedScope }
                            ?.invalidateRecommendation()
                        learning.text = "Reviewing updated equipment evidence…"
                        loadEvidence(includeHistory = false)
                    }.onFailure {
                        sameBike.text = "Unable to change equipment period. Finish any active workout and refresh evidence."
                    }
                }
            }.show()
    }

    private fun showSameBike(value: SameBikeComparison) {
        val epoch = value.epoch
        equipment.text = if (epoch == null) "Confirm bike configuration" else "Start new equipment period"
        sameBikeDetails.text = buildString {
            if (epoch == null) {
                append("Confirm this bike to begin collecting comparable future rides. Older rides are not retroactively linked.")
                return@buildString
            }
            append("Equipment period: ${HistoryPresentation.date(epoch.confirmedMs)} · Owner-confirmed; not a hardware serial verification")
            append("\nQualifying rides in current equipment period: ${value.qualifiedRides} / ${value.rides} · Settled windows: ${value.windows}")
            append("\nComparable UTC dates: ${value.bestComparableDates} / 6 minimum")
            val trend = value.trend
            if (trend == null) {
                append("\nInsufficient matched evidence for a comparison.")
            } else {
                append("\nR${trend.resistance} · 70 RPM median · ${trend.reportedWatts} W controller-reported")
                append("\nBaseline HR: ${HistoryPresentation.number(trend.baselineHr)} BPM · Recent HR: ${HistoryPresentation.number(trend.recentHr)} BPM")
                append("\nChange: ${HistoryPresentation.number(trend.changeBpm)} BPM")
                append(if (trend.meaningfulChange) "\nConsistent descriptive change above the comparison threshold."
                    else "\nChange does not exceed the consistency and variability thresholds.")
                append("\n${trend.days.first().date} to ${trend.days.last().date} · ${trend.days.size} independent dates")
                append("\nAlgorithm: ${trend.algorithm}")
            }
            for ((reason, count) in value.rejected) append("\n$reason: $count")
            append("\nComparable controller workload, not measured power or a VO₂ estimate. Sleep, heat, medication and other factors can affect HR. No workout targets are changed.")
        }
        sameBike.text = buildString {
            if (epoch == null) {
                append("Confirm bike to start")
                return@buildString
            }
            val trend = value.trend
            if (trend == null) {
                append("Collecting data")
            } else {
                append("${HistoryPresentation.number(trend.changeBpm)} BPM change")
                append("\nBaseline ${HistoryPresentation.number(trend.baselineHr)} → recent ${HistoryPresentation.number(trend.recentHr)} BPM")
                append("\nR${trend.resistance} · 70 RPM · controller-reported workload")
                if (!trend.meaningfulChange) append("\nChange not yet consistent")
            }
            append("\nQualifying rides this equipment period: ${value.qualifiedRides}/${value.rides}")
            append("\n${value.bestComparableDates}/6 comparable dates")
        }
        emphasizeHeadline(sameBike)
    }

    private fun renderFitness() {
        val saved = profile
        val comparison = historicalComparison
        val reported = historicalOverview?.latestVo2 ?: historicalInventory?.latestReportedVo2
        fitnessDetails.text = buildString {
            append("No qualified native assessment or verified fitness progression yet.")
            append("\n\nFormal VO₂ assessment readiness")
            append(if (saved?.demographics?.ageYears != null && saved.demographics.bodyMassLbs != null)
                "\nAge and weight: saved" else "\nAge and weight: enter both in Profile")
            append("\nLive assessment: not enabled. Native workload provenance and assessment control require physical qualification.")
            append("\nHistorical assessment replay is available in History; it does not establish new calibration.")
            append("\n\nHistorical workload comparison")
            if (comparison == null) {
                append("\nHistorical analysis has not been loaded. Use Analyze historical evidence below.")
            } else {
                val trend = comparison.trend
                if (trend == null) {
                    append("\nInsufficient comparable historical evidence.")
                } else {
                    append("\n${HistoryPresentation.label(trend.intensity)} · ${trend.hrMin}–<${trend.hrMin + 2} BPM")
                    append("\nBaseline: ${HistoryPresentation.number(trend.baselineWatts)} W · Guarded trend: ${HistoryPresentation.number(trend.guardedWatts)} W")
                    append("\nChange: ${HistoryPresentation.number(trend.changePercent)}% · ${trend.sampleCount} sessions across ${trend.distinctDates} dates")
                    append("\n${trend.firstAt.take(10)} to ${trend.lastAt.take(10)} · ${comparison.machine}")
                    append("\nAlgorithm: ${trend.algorithm} · Reported-data quality: ${trend.quality} · Evidence digest: ${trend.digest}")
                    append("\nReported controller workload only. Same physical machine and power accuracy are not verified.")
                }
                append("\nPhone-policy replay (known original owners): ${comparison.policyAudit.qualified}/${comparison.policyAudit.knownOwners}")
                append("\nMissing responses: ${comparison.policyAudit.missingResponses} · Invalid responses: ${comparison.policyAudit.invalidResponses}")
                append("\nPolicy-qualified but not linked: ${comparison.policyAudit.qualifiedButUnlinked}")
                append("\nLinked policy candidates: ${comparison.policyCandidates} · Raw-reconciled: ${comparison.reconciledCandidates}")
                append("\nNative workouts excluded pending workload provenance qualification: ${comparison.nativeCount}")
                append("\nDescriptive only; no automatic workout changes.")
            }
            if (saved != null) saved.demographics.userVo2?.let {
                append("\nUser-entered VO₂: ${HistoryPresentation.number(it)} mL/kg/min · Unverified · ${HistoryPresentation.date(saved.vo2ObservedMs)}")
            }
            if (reported != null) {
                append("\nHistorical reported VO₂: ${HistoryPresentation.number(reported.value)} mL/kg/min")
                append("\nReported fit: ${HistoryPresentation.label(reported.fitQuality)} · ${HistoryPresentation.date(reported.endedMs)}")
                append("\nHistorical report only; not promoted to calibration.")
            }
        }
        fitness.text = buildString {
            if (reported != null) {
                append("${HistoryPresentation.number(reported.value)} mL/kg/min")
                append("\nHistorical VO₂ estimate · Reported fit: ${HistoryPresentation.label(reported.fitQuality)}")
                append("\n${HistoryPresentation.date(reported.endedMs)}")
            } else if (historicalOverview == null) {
                append("Historical VO₂ estimate not analyzed")
            } else {
                append("No historical VO₂ estimate")
            }
            if (saved != null) saved.demographics.userVo2?.let {
                append("\nUser-entered VO₂: ${HistoryPresentation.number(it)} · Unverified")
            }
            append("\nFormal assessment not enabled")
            append(if (saved?.demographics?.ageYears != null && saved.demographics.bodyMassLbs != null)
                " · Profile ready" else " · Age and weight needed")
        }
        emphasizeHeadline(fitness)
        workload.text = when {
            comparison == null -> "Historical workload comparison: not analyzed"
            comparison.trend == null -> "Historical workload comparison: insufficient comparable evidence"
            else -> "Historical workload comparison: ${HistoryPresentation.number(comparison.trend.changePercent)}% reported workload change"
        }
    }

    private fun confirmHistoryClaim() {
        if (!loaded || busy || evidenceBusy) return
        val count = unassignedCount
        if (count <= 0) return
        AlertDialog.Builder(this)
            .setTitle("Claim $count unassigned workouts?")
            .setMessage("Assign all currently unassigned imported workouts to your profile. Existing assignments, original records and evidence quality are preserved. This does not validate fitness or power measurements.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Claim all") { _, _ ->
                status.text = "Claiming workouts…"
                val owner = athletes.single { it.active }.id
                val runtime = NativeBridgeService.instance?.workoutRuntime()
                runDatabase({ it.claimUnassignedHistory(count, owner).also {
                    runtime?.invalidateProgression()
                } }) { result ->
                    historicalOverview = null
                    historicalComparison = null
                    historicalInventory = null
                    unassignedCount = 0
                    claimHistory.visibility = View.GONE
                    renderFitness()
                    result.onSuccess {
                        status.text = "$it workouts assigned to your profile"
                        NativeBridgeService.instance?.workoutRuntime()?.takeIf { it.athleteScope() == openedScope }
                            ?.invalidateRecommendation()
                        learning.text = "Reviewing updated training history…"
                    }
                        .onFailure { status.text = "Unable to claim workouts. Finish any active workout, refresh and confirm again." }
                    loadEvidence(includeHistory = false)
                }
            }.show()
    }

    private fun renderHistoricalOverview(value: HistoricalProfileOverview) {
        historicalOverview = value
        showClaimCount(value.unassigned)
        historical.text = "${value.linkedWorkouts} historical workouts assigned to you" +
            "\n${value.unassigned} unassigned · ${value.claimed} explicitly claimed" +
            "\n${value.evaluations} reported personalization evaluations · ${value.characterized} with characterized workload candidates" +
            "\n${value.shadowEvaluations} reported shadow evaluations · ${value.unsupported} unsupported or mismatched records" +
            "\nHistorical evidence only; no personalized control."
        renderFitness()
    }

    private fun showClaimCount(count: Int) {
        unassignedCount = count
        claimHistory.visibility = if (count > 0) View.VISIBLE else View.GONE
        claimHistory.text = "Claim $count unassigned workouts"
    }

    private fun renderInventory(value: ProfileEvidenceInventory, comparison: HistoricalWorkloadComparison) {
        inventory.text = buildString {
            append("Bike workouts: ${value.nativeCount} · HR: ${value.nativeWithHr} · Power: ${value.nativeWithPower}")
            append("\nImported workouts: ${value.importedCount} · Assigned to current athlete: ${value.linkedCount} · Claimed: ${value.claimedCount}")
            append("\nWithout original athlete identity: ${value.originalUnknownCount} (including claimed records)")
            append("\nUnassigned with unknown original identity: ${value.unknownCount} · Other unlinked: ${value.unlinkedCount}")
            append("\nWith valid raw HR: ${value.importedWithHr} · Bike: ${value.importedWithBike}")
            append("\nValid raw rows: ${value.rawHrRows} HR · ${value.rawBikeRows} bike")
            fun group(title: String, counts: Map<String, Int>) {
                append("\n\n$title")
                if (counts.isEmpty()) append("\nNone") else counts.forEach { (key, count) ->
                    append("\n${HistoryPresentation.label(key)}: $count")
                }
            }
            group("Reported response versions (not strict validation)", value.responseVersions)
            group("Reported phase kinds", value.phaseKinds)
            group("Reported workload provenance", value.workloadSources)
            group("Preliminary evidence screening", value.screeningReasons)
            group("Phone-policy rejection reasons (nonexclusive)", comparison.policyAudit.rejected)
            group("Native historical comparison exclusion reasons", comparison.rejected)
            append("\n\nInventory only. No workout is approved for personalization by this screen.")
        }
    }

    private fun loadEvidence(includeHistory: Boolean) {
        val scope = openedScope ?: return
        val runtime = NativeBridgeService.instance?.workoutRuntime() ?: return
        if (!scopeCurrent() || runtime.athleteScope() != scope) { finish(); return }
        evidenceTask?.cancel(true)
        val generation = ++evidenceGeneration
        evidenceBusy = true
        controls()
        if (includeHistory) {
            historical.text = "Reading saved workout summaries…"
            sameBike.text = "Updating same-bike comparison…"
            refresh.text = "Analyzing historical evidence…"
            historicalInventory = null
            historicalComparison = null
            renderFitness()
            inventory.text = "Reading historical workout evidence… You can edit your profile or leave this screen."
        } else {
            historicalOverview = null
            historicalInventory = null
            historicalComparison = null
            renderFitness()
            historical.text = "Historical analysis is optional."
            sameBike.text = "Analyze historical evidence to inspect the controlled comparison."
            sameBikeDetails.text = ""
            refresh.text = "Analyze historical evidence"
            inventory.text = "Historical analysis is optional. Tap Analyze historical evidence to run it."
        }
        evidenceTask = evidenceWorker.submit {
            fun <T> read(task: (NativeWorkoutDatabase) -> T): Result<T> = runCatching {
                val db = NativeWorkoutDatabase(applicationContext)
                try { db.readForAthlete(scope.athleteId) { task(db) } } finally { db.close() }
            }
            if (!includeHistory) {
                val result = read { db ->
                    val count = db.readableDatabase.rawQuery(
                        "SELECT COUNT(*) FROM imported_workout_ownership WHERE native_athlete_id IS NULL", null).use {
                        check(it.moveToFirst())
                        it.getInt(0)
                    }
                    count to SameBikeReader(db.readableDatabase).epoch()
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed || generation != evidenceGeneration) return@runOnUiThread
                    if (!scopeCurrent()) { finish(); return@runOnUiThread }
                    evidenceBusy = false
                    result.onSuccess { (count, epoch) ->
                        showClaimCount(count)
                        equipment.text = if (epoch == null) "Confirm bike configuration" else "Start new equipment period"
                        if (epoch == null) sameBike.text = "Confirm bike to start controlled comparisons."
                    }.onFailure {
                        showClaimCount(0)
                        historical.text = "History ownership or equipment status unavailable. Analyze historical evidence to retry."
                    }
                    controls()
                }
                return@submit
            }
            val overviewResult = read { db ->
                db.historicalProfileOverview() to SameBikeReader(db.readableDatabase).epoch()
            }
            runOnUiThread {
                if (isFinishing || isDestroyed || generation != evidenceGeneration) return@runOnUiThread
                if (!scopeCurrent()) { finish(); return@runOnUiThread }
                overviewResult.onSuccess { (overview, epoch) ->
                    renderHistoricalOverview(overview)
                    equipment.text = if (epoch == null) "Confirm bike configuration" else "Start new equipment period"
                }.onFailure {
                    historicalOverview = null
                    historical.text = "Historical summary unavailable. Analyze historical evidence to retry."
                    fitness.text = "Historical estimate unavailable."
                }
            }
            if (Thread.currentThread().isInterrupted) return@submit
            val sameBikeResult = read { db -> db.sameBikeComparison() }
            runOnUiThread {
                if (isFinishing || isDestroyed || generation != evidenceGeneration) return@runOnUiThread
                if (!scopeCurrent()) { finish(); return@runOnUiThread }
                sameBikeResult.onSuccess(::showSameBike).onFailure {
                    sameBike.text = "Same-bike comparison unavailable. Analyze historical evidence to retry."
                }
            }
            if (Thread.currentThread().isInterrupted) return@submit
            val historyResult = read { db -> db.profileEvidenceInventory() to db.historicalWorkloadComparison() }
            runOnUiThread {
                if (isFinishing || isDestroyed || generation != evidenceGeneration) return@runOnUiThread
                if (!scopeCurrent()) { finish(); return@runOnUiThread }
                evidenceBusy = false
                controls()
                historyResult.onSuccess { (value, comparison) ->
                    historicalInventory = value
                    historicalComparison = comparison
                    renderFitness()
                    renderInventory(value, comparison)
                    refresh.text = "Refresh evidence"
                }.onFailure {
                    refresh.text = "Analyze historical evidence"
                    inventory.text = "Unable to read historical evidence. Tap Analyze historical evidence to retry."
                }
            }
        }
    }

    override fun onDestroy() {
        profileResumed = false
        learningHandler.removeCallbacks(learningRefresh)
        evidenceGeneration++
        evidenceTask?.cancel(true)
        evidenceWorker.shutdownNow()
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun emphasizeHeadline(view: TextView) {
        val value = view.text.toString()
        val end = value.indexOf('\n').let { if (it < 0) value.length else it }
        if (end == 0) return
        view.text = SpannableString(value).apply {
            setSpan(AbsoluteSizeSpan(23, true), 0, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(StyleSpan(Typeface.BOLD), 0, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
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
