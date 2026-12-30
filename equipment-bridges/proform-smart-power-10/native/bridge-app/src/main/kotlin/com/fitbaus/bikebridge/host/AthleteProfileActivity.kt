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
    private lateinit var historicalProgression: LinearLayout
    private lateinit var diagnosticProgression: LinearLayout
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
        val progressionHistory = card(content, "Your training & progression")
        historicalProgression = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        progressionHistory.addView(historicalProgression)
        progressionAction = Button(this).apply {
            text = "Refresh progression"
            setOnClickListener { loadProgression() }
        }
        progressionHistory.addView(progressionAction)
        progressionHistory.addView(Button(this).apply {
            text = "Open progression in browser"
            setOnClickListener { showBrowserAccess() }
        })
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
        historical = label("Reading saved workout summaries…", 16f)
        historyCard.addView(historical)
        workload = label("Workload comparison: not analyzed", 16f)
        historyCard.addView(workload)
        diagnosticProgression = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        diagnostics.addView(diagnosticProgression)
        resetProgression()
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

    private fun showBrowserAccess() {
        val scope = openedScope ?: return
        val service = NativeBridgeService.instance ?: return
        if (!scopeCurrent()) { finish(); return }
        val address = LanEndpointDisplay.format(com.fitbaus.bikebridge.protocol.BridgeHttpJson.DEFAULT_PORT)
        val url = "http://$address/progression"
        val code = service.progressionAccessCode(scope)
        val message = if (code == null) "$url\n\nEnable access to generate a temporary code."
            else "$url\n\nAccess code: $code\n\nAccess expires one hour after enabling."
        val dialog = AlertDialog.Builder(this)
            .setTitle("Progression browser access")
            .setMessage("$message\n\nTrusted local network only. HTTP is not encrypted.")
            .setNegativeButton("Close", null)
            .setPositiveButton(if (code == null) "Enable" else "New code") { _, _ ->
                if (scopeCurrent() && service.grantProgressionAccess(scope) != null) showBrowserAccess()
            }
        if (code != null) dialog.setNeutralButton("Disable access") { _, _ ->
            service.revokeProgressionAccess()
        }
        dialog.show()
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
        claimHistory.isEnabled = enabled && !evidenceBusy && (historicalOverview?.unassigned ?: 0) > 0
        refresh.isEnabled = enabled && !evidenceBusy
        progressionAction.isEnabled = enabled && !evidenceBusy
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
        resetProgression()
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
        runDatabase({ it.saveAthleteProfile(values, owner) }) { result ->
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
                append("Loading historical estimates…")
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
        val count = historicalOverview?.unassigned ?: return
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
                    resetProgression()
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
        claimHistory.visibility = if (value.unassigned > 0) View.VISIBLE else View.GONE
        claimHistory.text = "Claim ${value.unassigned} unassigned workouts"
        historical.text = "${value.linkedWorkouts} historical workouts assigned to you" +
            "\n${value.unassigned} unassigned · ${value.claimed} explicitly claimed" +
            "\n${value.evaluations} reported personalization evaluations · ${value.characterized} with characterized workload candidates" +
            "\n${value.shadowEvaluations} reported shadow evaluations · ${value.unsupported} unsupported or mismatched records" +
            "\nHistorical evidence only; no personalized control."
        renderFitness()
    }

    private fun resetProgression() {
        progressionAction.text = "Refresh progression"
        historicalProgression.removeAllViews()
        diagnosticProgression.removeAllViews()
        historicalProgression.addView(label("Reading your training history…", 14f))
    }

    private fun loadProgression() {
        if (!loaded || busy || evidenceBusy) return
        if (!scopeCurrent()) { finish(); return }
        NativeBridgeService.instance?.workoutRuntime()?.invalidateProgression()
        loadEvidence(includeHistory = false)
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
            val item = panel(heading)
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
        historical.text = "Reading saved workout summaries…"
        if (includeHistory) {
            sameBike.text = "Updating same-bike comparison…"
            refresh.text = "Analyzing historical evidence…"
            historicalInventory = null
            historicalComparison = null
            renderFitness()
            inventory.text = "Reading historical workout evidence… You can edit your profile or leave this screen."
        } else {
            resetProgression()
            progressionAction.text = "Updating progression…"
            sameBike.text = "Analyze historical evidence to inspect the controlled comparison."
            sameBikeDetails.text = ""
            if (historicalComparison == null) {
                refresh.text = "Analyze historical evidence"
                inventory.text = "Historical analysis is optional. Tap Analyze historical evidence to run it."
            }
        }
        evidenceTask = evidenceWorker.submit {
            fun <T> read(task: (NativeWorkoutDatabase) -> T): Result<T> = runCatching {
                val db = NativeWorkoutDatabase(applicationContext)
                try { db.readForAthlete(scope.athleteId) { task(db) } } finally { db.close() }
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
                    if (!includeHistory && epoch == null) sameBike.text = "Confirm bike to start controlled comparisons."
                }.onFailure {
                    historicalOverview = null
                    claimHistory.visibility = View.GONE
                    historical.text = "Historical summary unavailable. Refresh to retry."
                    fitness.text = "Historical estimate unavailable. Refresh to retry."
                }
            }
            if (Thread.currentThread().isInterrupted) return@submit
            if (!includeHistory) {
                val result = runCatching { runtime.readProgression(scope) }
                runOnUiThread {
                    if (isFinishing || isDestroyed || generation != evidenceGeneration) return@runOnUiThread
                    if (!scopeCurrent()) { finish(); return@runOnUiThread }
                    evidenceBusy = false
                    progressionAction.text = "Refresh progression"
                    controls()
                    val snapshot = result.getOrNull()
                    if (snapshot != null && NativeBridgeService.instance?.workoutRuntime() === runtime &&
                        runtime.currentProgression(scope) === snapshot) {
                        renderProgression(snapshot.progression)
                    } else {
                        historicalProgression.removeAllViews()
                        historicalProgression.addView(label("Training progression unavailable. Refresh to retry.", 14f))
                    }
                }
                return@submit
            }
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
