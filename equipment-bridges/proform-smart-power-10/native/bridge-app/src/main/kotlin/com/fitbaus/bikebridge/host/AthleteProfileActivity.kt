// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.graphics.Color
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import java.util.concurrent.Executors
import java.util.concurrent.Future

class AthleteProfileActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val evidenceWorker = Executors.newSingleThreadExecutor()
    private var evidenceTask: Future<*>? = null
    private var evidenceGeneration = 0L
    private var evidenceBusy = false
    private var historicalInventory: ProfileEvidenceInventory? = null
    private var historicalComparison: HistoricalWorkloadComparison? = null
    private lateinit var age: EditText
    private lateinit var mass: EditText
    private lateinit var height: EditText
    private lateinit var sex: Spinner
    private lateinit var vo2: EditText
    private lateinit var save: Button
    private lateinit var refresh: Button
    private lateinit var equipment: Button
    private lateinit var sameBike: TextView
    private lateinit var status: TextView
    private lateinit var fitness: TextView
    private lateinit var inventory: TextView
    private var loaded = false
    private var busy = false
    private var profile: NativeAthleteProfile? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setBackgroundColor(Color.rgb(16, 16, 16))
        }
        val toolbar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        toolbar.addView(Button(this).apply { text = "Back"; setOnClickListener { if (!busy) finish() } })
        toolbar.addView(label("Athlete Profile", 22f), LinearLayout.LayoutParams(0, -2, 1f))
        save = Button(this).apply { text = "Save"; setOnClickListener { saveProfile() } }
        toolbar.addView(save)
        root.addView(toolbar)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        val fields = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(fields)
        age = field(fields, "Age (years)")
        mass = field(fields, "Weight (lb)")
        height = field(fields, "Height (in)")
        val sexRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        sexRow.addView(label("Sex (optional)", 16f), LinearLayout.LayoutParams(0, -2, 1f))
        sex = Spinner(this).apply {
            adapter = ArrayAdapter(this@AthleteProfileActivity, android.R.layout.simple_spinner_item,
                listOf("Not set", "Male", "Female")).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
        }
        sexRow.addView(sex, LinearLayout.LayoutParams(0, -2, 1f))
        fields.addView(sexRow)
        vo2 = field(fields, "User-entered VO₂ (mL/kg/min)")
        content.addView(label("All fields optional. User-entered values are unverified and do not change workout targets.", 13f))
        status = label("", 14f)
        content.addView(status)
        content.addView(label("Fitness", 20f))
        fitness = label("No qualified native assessment or fitness projection yet.", 16f)
        content.addView(fitness)
        content.addView(label("Same-bike cardiovascular progression", 20f))
        sameBike = label("Loading comparison…", 16f)
        content.addView(sameBike)
        equipment = Button(this).apply { text = "Confirm bike configuration"; setOnClickListener { confirmEquipment() } }
        content.addView(equipment)
        content.addView(label("Historical evidence", 20f))
        refresh = Button(this).apply { text = "Analyze historical evidence"; setOnClickListener { loadEvidence(includeHistory = true) } }
        content.addView(refresh)
        inventory = label("Historical analysis is optional and may take time. Tap Analyze historical evidence to run it.", 14f)
        content.addView(inventory)
        setContentView(root)
        root.requestFocus()
        controls()
        loadProfile()
    }

    private fun field(parent: LinearLayout, name: String): EditText {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(label(name, 16f), LinearLayout.LayoutParams(0, -2, 1f))
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setSingleLine(true)
            hint = "Not set"
            contentDescription = name
        }
        row.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        parent.addView(row)
        return input
    }

    private fun controls() {
        val enabled = loaded && !busy
        for (view in listOf(age, mass, height, sex, vo2, save, equipment)) view.isEnabled = enabled
        refresh.isEnabled = enabled && !evidenceBusy
    }

    private fun <T> runDatabase(task: (NativeWorkoutDatabase) -> T, done: (Result<T>) -> Unit) {
        busy = true
        controls()
        worker.execute {
            val result = runCatching {
                val db = NativeWorkoutDatabase(applicationContext)
                try { task(db) } finally { db.close() }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                controls()
                done(result)
            }
        }
    }

    private fun loadProfile() {
        status.text = "Loading profile…"
        runDatabase({ it.loadAthleteProfile() }) { result ->
            result.onSuccess {
                profile = it
                val values = it?.demographics ?: AthleteDemographics()
                age.setText(values.ageYears?.toString().orEmpty())
                mass.setText(values.bodyMassLbs?.toString().orEmpty())
                height.setText(values.heightInches?.toString().orEmpty())
                sex.setSelection(when (values.sex) { "male" -> 1; "female" -> 2; else -> 0 })
                vo2.setText(values.userVo2?.toString().orEmpty())
                loaded = true
                controls()
                status.text = ""
                renderFitness()
                loadEvidence(includeHistory = false)
            }.onFailure { status.text = "Unable to load profile. Reopen Profile to retry." }
        }
    }

    private fun saveProfile() {
        if (!loaded || busy) return
        val values = try {
            AthleteDemographics.parse(age.text.toString(), mass.text.toString(), height.text.toString(),
                when (sex.selectedItemPosition) { 1 -> "male"; 2 -> "female"; else -> null }, vo2.text.toString())
        } catch (error: IllegalArgumentException) {
            status.text = error.message ?: "Invalid profile"
            return
        }
        status.text = "Saving…"
        runDatabase({ it.saveAthleteProfile(values) }) { result ->
            result.onSuccess {
                profile = it
                status.text = "Profile saved"
                renderFitness()
            }.onFailure { status.text = "Unable to save profile. Your previous saved values are unchanged." }
        }
    }

    private fun confirmEquipment() {
        if (!loaded || busy) return
        AlertDialog.Builder(this)
            .setTitle("Start a new same-bike comparison?")
            .setMessage("Confirm that this is your ProForm Smart Power 10.0. Future qualifying rides will be compared only within this equipment period. Start a new period if the bike, brake, controller, firmware or configuration changes. This resets the comparison, not workout history. Physical power accuracy is not verified.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Confirm") { _, _ ->
                sameBike.text = "Starting new equipment period…"
                runDatabase({ it.confirmSameBikeConfiguration() }) { result ->
                    result.onSuccess { loadEvidence(includeHistory = false) }.onFailure {
                        sameBike.text = "Unable to change equipment period. Finish any active workout and refresh evidence."
                    }
                }
            }.show()
    }

    private fun showSameBike(value: SameBikeComparison) {
        val epoch = value.epoch
        equipment.text = if (epoch == null) "Confirm bike configuration" else "Start new equipment period"
        sameBike.text = buildString {
            if (epoch == null) {
                append("Confirm this bike to begin collecting comparable future rides. Older rides are not retroactively linked.")
                return@buildString
            }
            append("Equipment period: ${HistoryPresentation.date(epoch.confirmedMs)} · Owner-confirmed; not a hardware serial verification")
            append("\nQualifying rides: ${value.qualifiedRides} / ${value.rides} · Settled windows: ${value.windows}")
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
    }

    private fun renderFitness() {
        val saved = profile
        val comparison = historicalComparison
        val reported = historicalInventory?.latestReportedVo2
        fitness.text = buildString {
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
                append("\nPhone-policy candidates: ${comparison.policyCandidates} · Raw-reconciled: ${comparison.reconciledCandidates}")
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
    }

    private fun renderInventory(value: ProfileEvidenceInventory, comparison: HistoricalWorkloadComparison) {
        inventory.text = buildString {
            append("Bike workouts: ${value.nativeCount} · HR: ${value.nativeWithHr} · Power: ${value.nativeWithPower}")
            append("\nImported workouts: ${value.importedCount} · Linked: ${value.linkedCount} · Unknown owner: ${value.unknownCount} · Unlinked: ${value.unlinkedCount}")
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
            group("Historical comparison exclusion reasons", comparison.rejected)
            append("\n\nInventory only. No workout is approved for personalization by this screen.")
        }
    }

    private fun loadEvidence(includeHistory: Boolean) {
        evidenceTask?.cancel(true)
        val generation = ++evidenceGeneration
        evidenceBusy = true
        controls()
        sameBike.text = "Updating same-bike comparison…"
        if (includeHistory) {
            refresh.text = "Analyzing historical evidence…"
            historicalInventory = null
            historicalComparison = null
            renderFitness()
            inventory.text = "Reading historical workout evidence… You can edit, save or leave Profile."
        } else if (historicalComparison == null) {
            refresh.text = "Analyze historical evidence"
            inventory.text = "Historical analysis is optional. Tap Analyze historical evidence to run it."
        }
        evidenceTask = evidenceWorker.submit {
            val sameBikeResult = runCatching {
                val db = NativeWorkoutDatabase(applicationContext)
                try { db.sameBikeComparison() } finally { db.close() }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed || generation != evidenceGeneration) return@runOnUiThread
                sameBikeResult.onSuccess(::showSameBike).onFailure {
                    sameBike.text = "Same-bike comparison unavailable. Analyze historical evidence to retry."
                }
                if (!includeHistory) {
                    evidenceBusy = false
                    controls()
                }
            }
            if (!includeHistory || Thread.currentThread().isInterrupted) return@submit
            val historyResult = runCatching {
                val db = NativeWorkoutDatabase(applicationContext)
                try { db.profileEvidenceInventory() to db.historicalWorkloadComparison() } finally { db.close() }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed || generation != evidenceGeneration) return@runOnUiThread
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
        evidenceGeneration++
        evidenceTask?.cancel(true)
        evidenceWorker.shutdownNow()
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun label(text: String, size: Float): TextView = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(Color.LTGRAY)
        setPadding(0, dp(6), 0, dp(6))
    }

    private fun dp(value: Int): Int = BridgeUiStateMapper.dp(value, resources.displayMetrics.density)
}
