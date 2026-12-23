// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host.books

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.SeekBar
import android.widget.TextView
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal class BooksReadAlong(
    context: Context,
    private val source: BooksTranscriptSource = LocalBooksTranscriptSource(context),
    onFullscreenRequested: () -> Unit = {},
    private val playbackPosition: (() -> Long)? = null,
    private val connectionCurrent: (BooksConnection) -> Boolean = { false },
) : LinearLayout(context) {
    private val transcriberStore = TranscriberConnectionStore(context)
    private var books: BooksConnection? = null
    private val windows = ReadAlongWindowBuffer()
    private var localMode = false
    private data class Loaded(
        val local: BooksTranscriptLoad?,
        val remote: RemoteBooksWindow?,
        val stemRecommendation: BooksStemRelevance? = null,
        val pairedSnapshot: TranscriberConnectionStore.RecordSnapshot? = null,
    )

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val summaryWorker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue<Runnable>(1))
    private val diagramWorker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue<Runnable>(1))
    private val explanationWorker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
        LinkedBlockingQueue<Runnable>(BooksConceptValidation.MAX_CONCEPTS))
    private val elaboration = BooksConceptElaboration()
    private val explanationFutures = mutableMapOf<Int, Future<*>>()
    private val diagramScope = BooksDiagramScope()
    private var diagramFuture: Future<*>? = null
    private var diagramConnection: TranscriberConnectionStore.RecordSnapshot? = null
    private var invalidatedDiagramSummary: BooksSummaryState.Ready? = null
    private val summaryScope = BooksSummaryScope()
    private val inlineAttempt = BooksInlineSummaryAttempt()
    private val sectionPlans = BooksSectionPlans()
    private var planningSelection: BooksSummarySelection? = null
    private var planGeneration = 0L
    private var summaryFuture: Future<*>? = null
    private var summaryCallback: ((BooksSummaryState) -> Unit)? = null
    private val narration = label("", 36f)
    private val details = label("", 14f)
    private val narrationModel = label("", 14f)
    private val illustrationsButton = flatAction("Illustrations")
    private val stemButton = flatAction("STEM")
    private var illustrationsDialog: AlertDialog? = null
    private val scroll = PassageScrollView(context)
    private val passageControls = LinearLayout(context)
    private val passagePrevious = flatAction("↑ Previous")
    private val passageNext = flatAction("Next ↓")
    private val passageHint = label("Scroll passage", 14f)
    private var sourcePassage: BooksSourcePassage? = null
    private var previewAvailable = false
    private var previewSurfaceActive = true
    private val visualPreview = BooksVisualPreviewPanel(context, transcriberStore, connectionCurrent,
        refresh = ::updateVisualPreview)
    private val notationPanel = BooksNotationPanel(transcriberStore, connectionCurrent, ::refreshNotation)
    private var displayedNotation = emptyList<BooksNotationOverlay>()
    private var displayedNotationWidth = 0
    private var lastNotationGate: String? = null
    private var loggedNotationOverlayWindow: Long? = null
    private val readingSelection = BooksReadingSelection()
    private val modeButtons = BooksReadingMode.values().associateWith { flatAction(it.label) }
    private val selectors = LinearLayout(context)
    private val diagramPanel = BooksDiagramPanel(context, ::exploreConcept, ::dismissExplanation)
    private var renderedDiagram: BooksDiagramState? = null
    private val reload = flatAction("Retry narration")
    val cover = ImageView(context)
    private val readingControls = LinearLayout(context)
    private val footer = LinearLayout(context)
    private val actions = LinearLayout(context)
    private val fullscreenButton = NarrationFullscreenButton(context)
    private var recapSelection: BooksRecapSelection? = null
    private val summaryPanel = LinearLayout(context)
    private val summaryTitle = label("Section summary", 26f)
    private val summaryRange = label("", 16f)
    private val summaryNotice = label("AI-generated · May reveal upcoming narration", 14f)
    private val summaryText = label("", 26f)
    private val summaryScroll = ScrollView(context)
    private val summaryRetry = flatAction("Retry summary")
    private var summarySection: BooksSection? = null
    private var summaryState: BooksSummaryState? = null
    private var fullscreen = false
    private var hasNarration = false
    private var narrationPresentation = BooksNarrationPresentation.COVER
    private val readingPrefs = context.applicationContext.getSharedPreferences("fitbaus_books_read_along", Context.MODE_PRIVATE)
    private var previewEnabled = readingPrefs.getBoolean("illustrations_enabled", true)
    private val stemSelection = BooksStemSelection(
        legacyDefault = readingPrefs.getBoolean("stem_enabled", true),
        read = { readingPrefs.getString(it, null) },
        write = { key, value -> readingPrefs.edit().putString(key, value).apply() },
    )
    private val stemEnabled: Boolean get() = stemSelection.enabled
    private var visualPreferences = BooksVisualPreferences(
        mode = BooksVisualMode.fromKey(readingPrefs.getString("illustrations_mode", null)),
        size = BooksVisualPreset.fromKey(readingPrefs.getString("illustrations_size", null)),
        retain = readingPrefs.getBoolean("illustrations_retain", true),
    )
    private var textSizeSp = readingPrefs.getInt("text_size_sp", 36).coerceIn(28, 52)
    private val fontSizeLabel = label("", 14f)
    private val fontSlider = SeekBar(context)
    private var request: BooksTranscriptRequest? = null
    private var transcript: BooksTranscript? = null
    private var pending: Future<*>? = null
    private var generation = 0L
    private var displayed: String? = null
    private var currentState = BooksPlayerState()
    private var destroyed = false

    init {
        orientation = VERTICAL
        setPadding(dp(16), dp(4), dp(16), dp(8))
        setBackgroundColor(Color.BLACK)
        readingControls.orientation = HORIZONTAL
        readingControls.gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL
        readingControls.visibility = GONE
        fontSizeLabel.setTextColor(0xffa0a0a0.toInt())
        fontSizeLabel.gravity = Gravity.CENTER
        fontSizeLabel.text = "Text: $textSizeSp"
        narration.textSize = textSizeSp.toFloat()
        fontSlider.max = 24
        fontSlider.progress = textSizeSp - 28
        fontSlider.contentDescription = "Narration text size"
        fontSlider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                textSizeSp = progress + 28
                narration.textSize = textSizeSp.toFloat()
                scroll.requestLayout()
                fontSizeLabel.text = "Text: $textSizeSp"
                scroll.scrollTo(0, 0)
                readingPrefs.edit().putInt("text_size_sp", textSizeSp).apply()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        readingControls.addView(fontSizeLabel, LayoutParams(dp(80), dp(40)))
        readingControls.addView(fontSlider, LayoutParams(dp(176), dp(40)))
        addView(readingControls, LayoutParams(MATCH, WRAP))
        narration.setTextColor(READING_TEXT_COLOR)
        narration.gravity = Gravity.CENTER
        narration.setPadding(dp(12), dp(6), dp(12), dp(6))
        narration.setLineSpacing(dp(4).toFloat(), 1.12f)
        scroll.isFillViewport = true
        scroll.addView(narration, FrameLayout.LayoutParams(MATCH, WRAP))
        passageControls.orientation = HORIZONTAL
        passageControls.gravity = Gravity.CENTER_VERTICAL
        passageControls.visibility = GONE
        passagePrevious.contentDescription = "Scroll to previous part of passage"
        passageNext.contentDescription = "Scroll to next part of passage"
        passagePrevious.setOnClickListener { pagePassage(-1) }
        passageNext.setOnClickListener { pagePassage(1) }
        passageHint.gravity = Gravity.CENTER
        passageHint.setTextColor(0xffa0a0a0.toInt())
        passageControls.addView(passagePrevious, LayoutParams(0, dp(44), 1f))
        passageControls.addView(passageHint, LayoutParams(0, dp(44), 1f))
        passageControls.addView(passageNext, LayoutParams(0, dp(44), 1f))
        scroll.changed = ::updatePassageControls
        scroll.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updatePassageControls() }
        narration.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updatePassageControls() }
        cover.scaleType = ImageView.ScaleType.FIT_CENTER
        cover.contentDescription = "Audiobook cover"
        val stage = FrameLayout(context)
        stage.addView(cover, FrameLayout.LayoutParams(MATCH, MATCH))
        val narrationStage = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(scroll, LayoutParams(MATCH, 0, 1f))
            addView(passageControls, LayoutParams(MATCH, dp(44)))
            addView(visualPreview.view, LayoutParams(MATCH, 0).apply { gravity = Gravity.CENTER_HORIZONTAL })
            addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
                visualPreview.resize(right - left, bottom - top)
            }
        }
        stage.addView(narrationStage, FrameLayout.LayoutParams(MATCH, MATCH))
        buildSummaryPanel()
        stage.addView(summaryPanel, FrameLayout.LayoutParams(MATCH, MATCH))
        stage.addView(diagramPanel, FrameLayout.LayoutParams(MATCH, MATCH))
        fullscreenButton.visibility = GONE
        fullscreenButton.contentDescription = "Enter fullscreen narration"
        fullscreenButton.setOnClickListener { onFullscreenRequested() }
        scroll.visibility = GONE
        addView(stage, LayoutParams(MATCH, 0, 1f))
        actions.orientation = HORIZONTAL
        actions.gravity = Gravity.CENTER_VERTICAL
        selectors.orientation = HORIZONTAL
        selectors.gravity = Gravity.CENTER_VERTICAL
        selectors.setPadding(dp(8), 0, 0, 0)
        selectors.visibility = GONE
        for ((index, mode) in BooksReadingMode.values().withIndex()) {
            if (index > 0) {
                val separator = label("|", 16f).apply { setTextColor(0xff555555.toInt()) }
                selectors.addView(separator, LayoutParams(WRAP, WRAP))
            }
            val button = requireNotNull(modeButtons[mode])
            button.textSize = 16f
            button.minWidth = 0
            button.minimumWidth = 0
            button.setPadding(dp(12), 0, dp(12), 0)
            button.setOnClickListener {
                if (fullscreen && readingSelection.select(mode, readingAvailability())) updateSummaryChrome()
            }
            selectors.addView(button, LayoutParams(WRAP, dp(48)))
        }
        actions.addView(selectors, LayoutParams(WRAP, WRAP))
        narrationModel.setTextColor(0xffa0a0a0.toInt())
        narrationModel.gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL
        narrationModel.maxLines = 1
        narrationModel.ellipsize = TextUtils.TruncateAt.END
        narrationModel.setPadding(dp(8), 0, dp(8), 0)
        narrationModel.visibility = INVISIBLE
        actions.addView(narrationModel, LayoutParams(0, dp(44), 1f))
        illustrationsButton.textSize = 16f
        illustrationsButton.minWidth = 0
        illustrationsButton.minimumWidth = 0
        illustrationsButton.setPadding(dp(12), 0, dp(12), 0)
        illustrationsButton.visibility = GONE
        illustrationsButton.setOnClickListener { openIllustrationsSettings() }
        actions.addView(illustrationsButton, LayoutParams(WRAP, dp(44)))
        stemButton.textSize = 16f
        stemButton.minWidth = 0
        stemButton.minimumWidth = 0
        stemButton.setPadding(dp(12), 0, dp(12), 0)
        stemButton.visibility = GONE
        stemButton.setOnClickListener { setStemEnabled(!stemEnabled) }
        actions.addView(stemButton, LayoutParams(WRAP, dp(44)))
        actions.addView(fullscreenButton, LayoutParams(dp(48), dp(44)))
        addView(actions, LayoutParams(MATCH, WRAP))
        footer.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        details.setTextColor(0xffa0a0a0.toInt())
        details.maxLines = 2
        details.ellipsize = TextUtils.TruncateAt.END
        footer.addView(details, LayoutParams(0, WRAP, 1f))
        reload.setOnClickListener { reloadCurrent() }
        reload.visibility = GONE
        footer.addView(reload, LayoutParams(WRAP, dp(44)))
        addView(footer, LayoutParams(MATCH, WRAP))
        visibility = GONE
    }

    fun canEnterFullscreen(): Boolean = visibility == VISIBLE && hasNarration

    fun setFullscreen(value: Boolean) {
        if (fullscreen == value) return
        fullscreen = value
        if (value) readingSelection.reset()
        if (!value) {
            if (tvSummaryDemand()) dismissBikeSummary()
            else {
                inlineAttempt.reset()
                if (!canRetainConcepts()) dismissSummary()
            }
        }
        fullscreenButton.expanded = value
        fullscreenButton.contentDescription = if (value) "Exit fullscreen narration" else "Enter fullscreen narration"
        fullscreenButton.invalidate()
        setPadding(if (value) 0 else dp(16), if (value) 0 else dp(4),
            if (value) 0 else dp(16), if (value) 0 else dp(8))
        updateReadingChrome()
        if (value) maybeStartInlineSummary()
    }

    private fun updateReadingChrome() {
        if (narration.currentTextColor != READING_TEXT_COLOR) narration.setTextColor(READING_TEXT_COLOR)
        if (summaryText.currentTextColor != READING_TEXT_COLOR) summaryText.setTextColor(READING_TEXT_COLOR)
        readingControls.visibility = if (hasNarration && !fullscreen) VISIBLE else GONE
        footer.visibility = if (!fullscreen && (details.text.isNotEmpty() || reload.visibility == VISIBLE)) VISIBLE else GONE
        val showButton = hasNarration || fullscreen
        fullscreenButton.visibility = if (showButton) VISIBLE else GONE
        updateSummaryChrome()
    }

    private fun buildSummaryPanel() {
        summaryPanel.orientation = VERTICAL
        summaryPanel.setBackgroundColor(Color.BLACK)
        summaryPanel.setPadding(dp(24), dp(12), dp(24), dp(8))
        summaryPanel.visibility = GONE
        summaryTitle.setTextColor(0xFFFFCE1B.toInt())
        summaryTitle.gravity = Gravity.CENTER
        summaryPanel.addView(summaryTitle, LayoutParams(MATCH, WRAP))
        summaryRange.gravity = Gravity.CENTER
        summaryRange.setTextColor(Color.LTGRAY)
        summaryPanel.addView(summaryRange, LayoutParams(MATCH, WRAP))
        summaryNotice.gravity = Gravity.CENTER
        summaryNotice.setTextColor(Color.LTGRAY)
        summaryNotice.setPadding(0, dp(4), 0, dp(8))
        summaryPanel.addView(summaryNotice, LayoutParams(MATCH, WRAP))
        summaryScroll.isFillViewport = true
        summaryText.setTextColor(READING_TEXT_COLOR)
        summaryText.gravity = Gravity.CENTER
        summaryText.setPadding(dp(8), dp(8), dp(8), dp(8))
        summaryText.setLineSpacing(dp(4).toFloat(), 1.12f)
        summaryScroll.addView(summaryText, FrameLayout.LayoutParams(MATCH, WRAP))
        summaryPanel.addView(summaryScroll, LayoutParams(MATCH, 0, 1f))
        summaryRetry.setAllCaps(false)
        summaryRetry.visibility = GONE
        summaryRetry.setOnClickListener {
            val recap = recapSelection
            when (val state = summaryState) {
                is BooksSummaryState.MissingCoverage -> {
                    if (recap != null && canShowRecap()) showRecap(false, recap.copy(cumulative = false))
                }
                is BooksSummaryState.Failed -> {
                    if (BooksSummaryPresentation.retryable(state.failure)) {
                        val retry = state.failure == BooksSummaryFailure.BOOK_CHANGED_OR_TRANSCRIPT_FAILED
                        if (recap != null) showRecap(retry, recap) else showSummary(retry)
                    }
                }
                else -> Unit
            }
        }
        val retryParams = LayoutParams(WRAP, dp(48))
        retryParams.gravity = Gravity.CENTER_HORIZONTAL
        summaryPanel.addView(summaryRetry, retryParams)
    }

    private fun summaryContextAvailable(): Boolean = !localMode && windows.summaryAvailable &&
        summarySelection() != null

    private fun canShowSummary(): Boolean = fullscreen && summaryContextAvailable()

    private fun tvSummaryDemand(): Boolean = currentState.tvAudioIntent != null &&
        currentState.session != null && !currentState.failed

    private fun sectionSummaryDemand(): Boolean =
        BooksPlayerPresentation.sectionSummaryDemand(fullscreen, tvSummaryDemand())

    private fun canRequestSectionSummary(): Boolean = sectionSummaryDemand() && summaryContextAvailable()

    private fun canRetainConcepts(): Boolean {
        val selection = summarySelection(livePosition())
        return diagramScope.state is BooksDiagramState.Concepts &&
            diagramConnectionMatches() && diagramScope.matches(selection, diagramSummary(selection))
    }

    private fun livePosition(): Long = playbackPosition?.invoke() ?: currentState.positionMs

    private fun recapContextAvailable(): Boolean = fullscreen && visibility == VISIBLE && !destroyed &&
        !currentState.failed && currentState.session != null && request != null &&
        !localMode && windows.revision != null

    private fun canShowRecap(): Boolean = recapContextAvailable() && windows.recapAvailable

    private fun canShowBookRecap(positionMs: Long = currentState.positionMs): Boolean =
        recapContextAvailable() && windows.cumulativeRecapMaxPositionMs?.let { positionMs in 0..it } == true

    private fun recapMatches(selection: BooksRecapSelection): Boolean =
        (if (selection.cumulative) canShowBookRecap(selection.positionMs) else canShowRecap()) &&
            selection.matches(request?.itemId, currentState.session, windows.revision,
                currentState.seekGeneration, livePosition())

    private fun currentSummaryReady(selection: BooksSummarySelection?): Boolean {
        val ready = summaryState as? BooksSummaryState.Ready ?: return false
        return summaryContextAvailable() && recapSelection == null && selection != null &&
            summarySection == selection.section && summaryScope.matches(selection) &&
            ready.revision == windows.revision && ready.summary.isNotBlank()
    }

    private fun readingAvailability(): BooksReadingAvailability {
        val selection = summarySelection(livePosition())
        val ready = currentSummaryReady(selection)
        val concepts = ready && diagramConnectionMatches() &&
            diagramScope.matches(selection, diagramSummary(selection)) &&
            (diagramScope.state is BooksDiagramState.Concepts || diagramScope.state is BooksDiagramState.Ready)
        return BooksReadingAvailability(ready, concepts)
    }

    private fun updateSummaryChrome() {
        val selection = summarySelection(livePosition())
        val ready = diagramSummary(selection)
        if (diagramScope.ticket != null &&
            (!diagramScope.matches(selection, ready) || !diagramConnectionMatches())) {
            invalidatedDiagramSummary = diagramScope.ticket?.identity?.summary
            clearDiagram()
        }
        if (fullscreen && ready != null) prefetchDiagram()
        val availability = readingAvailability()
        val recap = BooksPlayerPresentation.recapPanelVisible(fullscreen, recapSelection != null)
        val mode = readingSelection.visibleMode(fullscreen)
        val showSummary = recap || mode == BooksReadingMode.SUMMARY
        val showConcepts = !recap && mode == BooksReadingMode.CONCEPTS
        val showNarration = !showSummary && !showConcepts

        selectors.visibility = if (fullscreen && !recap) VISIBLE else GONE
        for ((choice, button) in modeButtons) {
            val enabled = availability.allows(choice)
            button.isEnabled = enabled
            button.isSelected = choice == mode
            button.setTextColor(when {
                !enabled -> 0xff555555.toInt()
                choice == mode -> 0xffffce1b.toInt()
                else -> 0xffdddddd.toInt()
            })
        }
        narrationModel.visibility = if (showNarration && hasNarration) VISIBLE else INVISIBLE
        actions.visibility = if (fullscreenButton.visibility == VISIBLE) VISIBLE else GONE
        cover.visibility = if (showNarration && !hasNarration) VISIBLE else GONE
        scroll.visibility = if (showNarration && hasNarration) VISIBLE else GONE
        updatePassageControls()
        if (!showNarration || !hasNarration) clearNotation()
        updateStemButton()
        updateVisualPreview()
        summaryPanel.visibility = if (showSummary) VISIBLE else GONE
        if (!showConcepts) {
            diagramPanel.finishConceptDrag()
            dismissExplanation()
        }
        diagramPanel.visibility = if (showConcepts) VISIBLE else GONE
        summaryTitle.visibility = if (recap) VISIBLE else GONE
        summaryRange.visibility = if (recap) VISIBLE else GONE
        summaryNotice.visibility = if (recap) VISIBLE else GONE
        if (recap) {
            if (summaryState is BooksSummaryState.MissingCoverage) {
                summaryRetry.visibility = if (canShowRecap()) VISIBLE else GONE
            }
        } else {
            val state = summaryState
            val presentation = when {
                availability.summary && state is BooksSummaryState.Ready -> BooksSummaryPresentation.resolve(state)
                state != null && state !is BooksSummaryState.Ready && summarySection == selection?.section &&
                    canShowSummary() -> BooksSummaryPresentation.resolve(state)
                narrationPresentation == BooksNarrationPresentation.UNAVAILABLE ->
                    BooksSummaryPresentation("Narration unavailable · audio continues")
                canShowSummary() || narrationPresentation == BooksNarrationPresentation.LOADING ->
                    BooksSummaryPresentation("Preparing section summary…")
                else -> BooksSummaryPresentation("Summary unavailable")
            }
            if (summaryText.text.toString() != presentation.text) {
                summaryText.text = presentation.text
                summaryScroll.scrollTo(0, 0)
            }
            summaryRetry.text = "Retry summary"
            summaryRetry.visibility = if (showSummary && presentation.retry) VISIBLE else GONE
        }
        if (showConcepts) {
            val state = if (availability.concepts) requireNotNull(diagramScope.state)
                else if (diagramScope.state == BooksDiagramState.Unavailable ||
                    summaryState is BooksSummaryState.Failed || summaryState is BooksSummaryState.Empty ||
                    (narrationPresentation == BooksNarrationPresentation.UNAVAILABLE) ||
                    (!windows.visualizationAvailable && hasNarration)) BooksDiagramState.Unavailable
                else BooksDiagramState.Loading
            if (renderedDiagram != state) {
                diagramPanel.render(state)
                renderedDiagram = state
            }
        }
    }

    fun setPreviewSurfaceActive(value: Boolean) {
        previewSurfaceActive = value
        if (!value) clearNotation()
        updateStemButton()
        updateVisualPreview()
    }

    private fun updateStemButton() {
        val eligible = fullscreen && hasNarration && !localMode && previewSurfaceActive &&
            !destroyed && visibility == VISIBLE && isShown && windowVisibility == VISIBLE &&
            recapSelection == null && readingSelection.visibleMode(fullscreen) == BooksReadingMode.NARRATION
        stemButton.visibility = if (eligible) VISIBLE else GONE
        stemButton.isSelected = stemEnabled
        stemButton.setTextColor(if (stemEnabled) 0xffffce1b.toInt() else 0xffaaaaaa.toInt())
        stemButton.contentDescription = if (stemEnabled) "STEM on, turn off" else "STEM off, turn on"
    }

    private fun setStemEnabled(enabled: Boolean) {
        val connection = books ?: return
        if (request == null || !connectionCurrent(connection) || stemButton.visibility != VISIBLE) return
        if (stemEnabled == enabled || !stemSelection.choose(enabled)) return
        if (!enabled) clearNotation()
        updateStemButton()
        refreshNotation()
    }

    private fun setIllustrationsEnabled(enabled: Boolean) {
        if (previewEnabled == enabled) return
        previewEnabled = enabled
        readingPrefs.edit().putBoolean("illustrations_enabled", enabled).apply()
        updateVisualPreview()
    }

    private fun setVisualPreferences(value: BooksVisualPreferences) {
        if (visualPreferences == value) return
        visualPreferences = value
        readingPrefs.edit()
            .putString("illustrations_mode", value.mode.key)
            .putString("illustrations_size", value.size.key)
            .putBoolean("illustrations_retain", value.retain)
            .apply()
        updateVisualPreview()
    }

    private fun <T> illustrationChoices(values: List<T>, selected: T,
                                        labelFor: (T) -> String, changed: (T) -> Unit): RadioGroup {
        val group = RadioGroup(context).apply { orientation = HORIZONTAL }
        val choices = values.associateBy { View.generateViewId() }
        for ((id, value) in choices) {
            group.addView(RadioButton(context).apply {
                this.id = id
                text = labelFor(value)
                textSize = 16f
                gravity = Gravity.CENTER_VERTICAL
            }, RadioGroup.LayoutParams(0, dp(48), 1f))
        }
        choices.entries.firstOrNull { it.value == selected }?.let { group.check(it.key) }
        group.setOnCheckedChangeListener { _, id -> choices[id]?.let(changed) }
        return group
    }

    private fun openIllustrationsSettings() {
        if (illustrationsButton.visibility != VISIBLE || !visualPreview.hasIllustrations()) return
        illustrationsDialog?.dismiss()
        val options = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(8))
        }
        val toggle = Switch(context).apply {
            text = "Show illustrations"
            textSize = 18f
            gravity = Gravity.CENTER_VERTICAL
            isChecked = previewEnabled
            setOnCheckedChangeListener { _, enabled -> setIllustrationsEnabled(enabled) }
        }
        options.addView(toggle, LayoutParams(MATCH, dp(56)))
        fun heading(text: String) {
            options.addView(TextView(context).apply {
                this.text = text
                textSize = 17f
                setPadding(0, dp(12), 0, 0)
            }, LayoutParams(MATCH, WRAP))
        }
        heading("Viewing mode")
        options.addView(illustrationChoices(BooksVisualMode.values().toList(), visualPreferences.mode,
            { it.label }) { setVisualPreferences(visualPreferences.copy(mode = it)) }, LayoutParams(MATCH, WRAP))
        heading("Illustration size")
        options.addView(illustrationChoices(BooksVisualPreset.values().toList(), visualPreferences.size,
            { it.label }) { setVisualPreferences(visualPreferences.copy(size = it)) }, LayoutParams(MATCH, WRAP))
        options.addView(Switch(context).apply {
            text = "Retain between illustrations"
            textSize = 18f
            gravity = Gravity.CENTER_VERTICAL
            isChecked = visualPreferences.retain
            setOnCheckedChangeListener { _, retain -> setVisualPreferences(visualPreferences.copy(retain = retain)) }
        }, LayoutParams(MATCH, dp(56)).apply { topMargin = dp(8) })
        options.addView(TextView(context).apply {
            text = "Keep the last illustration view between timed intervals."
            textSize = 14f
        }, LayoutParams(MATCH, WRAP))
        illustrationsDialog = AlertDialog.Builder(context)
            .setTitle("Illustrations")
            .setView(ScrollView(context).apply { addView(options) })
            .setPositiveButton("Done", null)
            .show()
    }

    private fun hideIllustrationsControls() {
        illustrationsButton.visibility = GONE
        illustrationsDialog?.dismiss()
        illustrationsDialog = null
    }

    private fun updateVisualPreview() {
        val eligible = fullscreen && previewAvailable && previewSurfaceActive &&
            !destroyed && visibility == VISIBLE && isShown && windowVisibility == VISIBLE && hasNarration && !localMode &&
            recapSelection == null && readingSelection.visibleMode(fullscreen) == BooksReadingMode.NARRATION
        val revision = windows.revision
        val connection = books
        if (!eligible || revision == null || connection == null) {
            hideIllustrationsControls()
            visualPreview.clear()
            return
        }
        visualPreview.update(currentState.copy(positionMs = livePosition()), revision, connection, previewEnabled, visualPreferences)
        illustrationsButton.visibility = if (visualPreview.hasIllustrations()) VISIBLE else GONE
        illustrationsButton.setTextColor(if (previewEnabled) 0xffffce1b.toInt() else 0xffaaaaaa.toInt())
    }

    private fun diagramSummary(selection: BooksSummarySelection?): BooksSummaryState.Ready? =
        (summaryState as? BooksSummaryState.Ready)?.takeIf {
            windows.visualizationAvailable && currentSummaryReady(selection) &&
                selection != null && summarySection == selection.section && it.sourceId != null &&
                it.promptVersion == "section-v1" && it.revision == windows.revision && it !== invalidatedDiagramSummary
        }

    private fun diagramConnectionMatches(): Boolean = diagramConnection?.isCurrent() == true

    private fun prefetchDiagram(): Boolean {
        if (destroyed || !fullscreen || !isShown) return false
        val selection = summarySelection(livePosition()) ?: return false
        val ready = diagramSummary(selection) ?: return false
        if (diagramScope.matches(selection, ready)) return true
        clearDiagram()
        val connection = books ?: return false
        val paired = transcriberStore.snapshot() ?: return false
        val identity = BooksDiagramIdentity(selection, ready)
        val ticket = diagramScope.begin(identity) ?: return true
        diagramConnection = paired
        diagramFuture = diagramWorker.submit {
            val result = try {
                RemoteBooksDiagram(paired.connection(), connection).loadVisualization(identity)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return@submit
            } catch (_: Exception) {
                if (Thread.currentThread().isInterrupted) return@submit
                BooksDiagramState.Unavailable
            }
            main.post {
                if (diagramScope.ticket !== ticket) return@post
                diagramFuture = null
                val liveSelection = summarySelection(livePosition())
                if (!diagramScope.matches(liveSelection, diagramSummary(liveSelection)) || !diagramConnectionMatches()) {
                    invalidatedDiagramSummary = ticket.identity.summary
                    clearDiagram()
                    updateSummaryChrome()
                    return@post
                }
                if (diagramScope.complete(ticket, result)) updateSummaryChrome()
            }
        }
        return true
    }

    private fun exploreConcept(index: Int) {
        if (destroyed || !fullscreen || readingSelection.visibleMode(fullscreen) != BooksReadingMode.CONCEPTS ||
            !readingAvailability().concepts) return
        val scope = diagramScope.ticket ?: return
        val cards = diagramScope.state as? BooksDiagramState.Concepts ?: return
        val concept = cards.snippets.getOrNull(index) ?: return
        val paired = diagramConnection ?: return
        val connection = books ?: return
        val ticket = elaboration.open(index)
        diagramPanel.showExplanation(concept, elaboration.state(index))
        if (ticket == null) return
        try {
            explanationFutures[index] = explanationWorker.submit {
                var latest = ""
                var lastUpdate = 0L
                val result = try {
                    ConceptExplanation.Ready(RemoteBooksElaboration(paired.connection(), connection)
                        .load(scope.identity, index, concept) { text ->
                            latest = text
                            val now = System.nanoTime()
                            if (lastUpdate == 0L || now - lastUpdate >= 100_000_000L) {
                                lastUpdate = now
                                main.post {
                                    val selection = summarySelection(livePosition())
                                    if (destroyed || diagramScope.ticket !== scope || !diagramConnectionMatches() ||
                                        !diagramScope.matches(selection, diagramSummary(selection))) return@post
                                    if (elaboration.progress(ticket, text) && elaboration.selected == index && fullscreen &&
                                        readingSelection.visibleMode(fullscreen) == BooksReadingMode.CONCEPTS) {
                                        diagramPanel.showExplanation(concept, elaboration.state(index))
                                    }
                                }
                            }
                        })
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return@submit
                } catch (_: Exception) {
                    if (Thread.currentThread().isInterrupted) return@submit
                    if (latest.isBlank()) ConceptExplanation.Unavailable else ConceptExplanation.Incomplete(latest)
                }
                main.post {
                    val selection = summarySelection(livePosition())
                    if (destroyed || diagramScope.ticket !== scope || !diagramConnectionMatches() ||
                        !diagramScope.matches(selection, diagramSummary(selection))) return@post
                    if (!elaboration.complete(ticket, result)) return@post
                    explanationFutures.remove(index)
                    if (elaboration.selected == index && fullscreen &&
                        readingSelection.visibleMode(fullscreen) == BooksReadingMode.CONCEPTS) {
                        diagramPanel.showExplanation(concept, elaboration.state(index))
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            elaboration.complete(ticket, ConceptExplanation.Unavailable)
            diagramPanel.showExplanation(concept, elaboration.state(index))
        }
    }

    private fun dismissExplanation() {
        elaboration.dismiss()
        diagramPanel.hideExplanation()
    }

    private fun clearDiagram() {
        elaboration.clear()
        explanationFutures.values.forEach { it.cancel(true) }
        explanationFutures.clear()
        explanationWorker.purge()
        diagramScope.clear()
        diagramConnection = null
        diagramFuture?.cancel(true)
        diagramFuture = null
        diagramWorker.purge()
        diagramPanel.clear()
        renderedDiagram = null
    }

    private fun maybeStartInlineSummary() {
        if (!hasNarration || recapSelection != null || summarySection != null || !canRequestSectionSummary()) return
        val selection = summarySelection() ?: return
        if (!inlineAttempt.begin(selection)) return
        showSummary(false)
    }

    private fun showSummary(retryTranscript: Boolean) {
        if (!canRequestSectionSummary()) return
        val selection = summarySelection() ?: return
        val connection = books ?: return
        dismissSummary()
        summarySection = selection.section
        presentSummary(BooksSummaryState.Preparing)
        val block = sectionPlans.pendingBlock(selection.session, currentState.positionMs)
        val revision = selection.expectedRevision
        if (block == null || revision == null) {
            startSelectedSummary(retryTranscript)
            return
        }
        if (!windows.sectionPlanAvailable) {
            sectionPlans.freeze(selection.session, block, block.boundaries)
            startSelectedSummary(retryTranscript)
            return
        }
        planningSelection = selection
        val ticket = ++planGeneration
        summaryFuture = summaryWorker.submit {
            val cuts = try {
                val paired = transcriberStore.load() ?: throw BooksSummaryException(BooksSummaryFailure.UNAVAILABLE)
                RemoteBooksSectionPlan(paired, connection).load(selection.itemId, revision, block)
            } catch (_: Exception) {
                if (Thread.currentThread().isInterrupted) return@submit
                block.boundaries
            }
            main.post {
                if (ticket != planGeneration || planningSelection == null) return@post
                if (!canRequestSectionSummary() || !planningMatches()) {
                    dismissSummary()
                    return@post
                }
                planningSelection = null
                summaryFuture = null
                sectionPlans.freeze(selection.session, block, cuts)
                startSelectedSummary(retryTranscript)
            }
        }
    }

    private fun showRecap(retryTranscript: Boolean, previous: BooksRecapSelection? = null,
                          cumulative: Boolean = previous?.cumulative ?: false) {
        val session = currentState.session ?: return
        val key = request ?: return
        val revision = windows.revision ?: return
        val connection = books ?: return
        val position = previous?.positionMs ?: livePosition().coerceIn(0, session.durationMs)
        if (!(if (cumulative) canShowBookRecap(position) else canShowRecap())) return
        val selection = previous ?: BooksRecapSelection(key.itemId, session, position, revision,
            currentState.seekGeneration, cumulative)
        if (!recapMatches(selection)) {
            dismissSummary()
            return
        }
        dismissSummary()
        recapSelection = selection
        summaryTitle.text = if (selection.cumulative) "Book recap" else "Recent recap"
        summaryNotice.text = "AI-generated · Narration before the requested position"
        summaryRetry.text = "Retry recap"
        summaryRange.text = BooksSummaryPresentation.recapRange(selection)
        presentSummary(BooksSummaryState.Preparing)
        val ticket = ++planGeneration
        fun deliver(state: BooksSummaryState) {
            main.post {
                if (ticket != planGeneration || recapSelection !== selection) return@post
                if (!recapMatches(selection) || (state.revision != null && state.revision != selection.expectedRevision)) {
                    dismissSummary()
                    return@post
                }
                presentSummary(state)
            }
        }
        summaryFuture = summaryWorker.submit {
            try {
                val paired = transcriberStore.load() ?: throw BooksSummaryException(BooksSummaryFailure.UNAVAILABLE)
                val remote = RemoteBooksSummary(paired, connection)
                val result = if (selection.cumulative) remote.loadBookRecap(selection) { deliver(it) }
                    else remote.loadRecap(selection, retryTranscript) { deliver(it) }
                deliver(result)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (error: BooksSummaryException) {
                deliver(BooksSummaryState.Failed(error.failure))
            } catch (_: Exception) {
                if (!Thread.currentThread().isInterrupted) deliver(BooksSummaryState.Failed(BooksSummaryFailure.NETWORK_OR_RESPONSE))
            }
        }
    }

    private fun planningMatches(): Boolean {
        val original = planningSelection ?: return false
        val current = summarySelection() ?: return false
        return current.session === original.session && current.itemId == original.itemId &&
            current.expectedRevision == original.expectedRevision && current.section == original.section
    }

    private fun startSelectedSummary(retryTranscript: Boolean) {
        val selection = summarySelection()
        if (selection == null) {
            dismissSummary()
            return
        }
        inlineAttempt.mark(selection)
        summarySection = selection.section
        if (!requestCurrentSummary(retryTranscript, ::presentSummary)) dismissSummary()
    }

    private fun presentSummary(state: BooksSummaryState) {
        if (state == BooksSummaryState.Cancelled) {
            clearSummaryPanel()
            return
        }
        if (recapSelection != null) {
            if (!fullscreen) return
        } else if (!sectionSummaryDemand() || summarySection == null) return
        summaryState = state
        if (recapSelection == null) {
            updateSummaryChrome()
            return
        }
        val presentation = BooksSummaryPresentation.resolve(state, recap = recapSelection != null,
            cumulative = recapSelection?.cumulative == true)
        summaryText.text = presentation.text
        if (recapSelection != null) {
            summaryRetry.text = if (state is BooksSummaryState.MissingCoverage) "Recent recap" else "Retry recap"
        }
        summaryRetry.visibility = if (presentation.retry ||
            (state is BooksSummaryState.MissingCoverage && canShowRecap())) VISIBLE else GONE
        summaryScroll.scrollTo(0, 0)
        updateSummaryChrome()
    }

    private fun clearSummaryPanel() {
        clearDiagram()
        invalidatedDiagramSummary = null
        summarySection = null
        recapSelection = null
        summaryState = null
        summaryText.text = ""
        summaryRange.text = ""
        summaryRetry.visibility = GONE
        summaryScroll.scrollTo(0, 0)
        updateSummaryChrome()
    }

    fun dismissSummary() {
        clearSummaryPanel()
        cancelSummary()
    }

    fun dismissBikeSummary() {
        if (!tvSummaryDemand()) {
            dismissSummary()
            return
        }
        if (recapSelection != null) {
            inlineAttempt.reset()
            dismissSummary()
        } else if (!canRetainConcepts()) {
            clearDiagram()
        }
    }

    fun tvCues(session: BooksPlaybackSession, revision: String, startMs: Long, endMs: Long): List<BooksCue> {
        if (destroyed || currentState.session !== session || currentState.failed ||
            startMs < 0 || endMs <= startMs || endMs > session.durationMs) return emptyList()
        if (localMode) return transcript?.overlappingCues(startMs, endMs).orEmpty()
        return windows.timedCues(revision, startMs, endMs, session.durationMs)
    }

    fun floatingNarration(): String? = if (visibility == VISIBLE && hasNarration) displayed else null

    fun tvSummary(): String = if (tvSummaryDemand() && currentSummaryReady(summarySelection(currentState.positionMs)))
        (summaryState as? BooksSummaryState.Ready)?.summary.orEmpty() else ""

    fun currentSection(): BooksSectionTranscript? {
        if (visibility != VISIBLE || destroyed || currentState.failed) return null
        val session = currentState.session ?: return null
        val section = sectionPlans.at(session, currentState.positionMs) ?: return null
        return if (localMode) BooksSectionResolver.local(section, transcript) else windows.sectionTranscript(section)
    }

    private fun summarySelection(positionMs: Long = currentState.positionMs): BooksSummarySelection? {
        if (visibility != VISIBLE || destroyed || currentState.failed) return null
        val key = request ?: return null
        val session = currentState.session ?: return null
        val section = sectionPlans.at(session, positionMs) ?: return null
        return BooksSummarySelection(key.itemId, session, section, windows.revision)
    }

    fun requestCurrentSummary(retryTranscript: Boolean = false, onState: (BooksSummaryState) -> Unit): Boolean {
        if (!canRequestSectionSummary()) return false
        val selection = summarySelection() ?: return false
        val connection = books ?: return false
        cancelSummary()
        val ticket = summaryScope.begin(selection)
        summaryCallback = onState
        onState(BooksSummaryState.Preparing)
        if (!summaryScope.accepts(ticket, summarySelection())) return false
        fun deliver(state: BooksSummaryState) {
            main.post {
                val current = summarySelection()
                if (!canRequestSectionSummary() || !summaryScope.accepts(ticket, current)) return@post
                if (!summaryScope.accepts(ticket, current, state.revision)) {
                    cancelSummary()
                    return@post
                }
                summaryCallback?.invoke(state)
            }
        }
        summaryFuture = summaryWorker.submit {
            try {
                val paired = transcriberStore.load() ?: throw BooksSummaryException(BooksSummaryFailure.UNAVAILABLE)
                val result = RemoteBooksSummary(paired, connection).load(selection, retryTranscript) { deliver(it) }
                deliver(result)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (error: BooksSummaryException) {
                deliver(BooksSummaryState.Failed(error.failure))
            } catch (_: Exception) {
                if (!Thread.currentThread().isInterrupted) deliver(BooksSummaryState.Failed(BooksSummaryFailure.NETWORK_OR_RESPONSE))
            }
        }
        return true
    }

    fun cancelSummary() {
        planGeneration++
        planningSelection = null
        summaryScope.cancel()
        summaryFuture?.cancel(true)
        summaryFuture = null
        summaryWorker.purge()
        val callback = summaryCallback
        summaryCallback = null
        callback?.invoke(BooksSummaryState.Cancelled)
    }

    fun open(next: BooksTranscriptRequest, state: BooksPlayerState, connection: BooksConnection) {
        if (destroyed) return
        close()
        request = next
        books = connection
        stemSelection.open(BooksStemPreferenceKey.forBook(connection.address, connection.preferenceScope, next.itemId))
        currentState = state
        visibility = VISIBLE
        render(state)
    }

    fun close() {
        clearNotation()
        hideIllustrationsControls()
        previewAvailable = false
        visualPreview.clear()
        inlineAttempt.reset()
        dismissSummary()
        generation++
        pending?.cancel(true)
        pending = null
        request = null
        books = null
        stemSelection.close()
        windows.clear()
        sectionPlans.clear()
        localMode = false
        transcript = null
        displayed = null
        sourcePassage = null
        scroll.scrollTo(0, 0)
        passageControls.visibility = GONE
        currentState = BooksPlayerState()
        narration.text = ""
        details.text = ""
        narrationModel.text = ""
        hasNarration = false
        narrationPresentation = BooksNarrationPresentation.COVER
        cover.visibility = VISIBLE
        scroll.visibility = GONE
        setFullscreen(false)
        updateReadingChrome()
        reload.visibility = GONE
        visibility = GONE
    }

    override fun onDetachedFromWindow() {
        stemButton.visibility = GONE
        clearNotation()
        hideIllustrationsControls()
        visualPreview.clear()
        super.onDetachedFromWindow()
    }

    fun destroy() {
        close()
        destroyed = true
        worker.shutdownNow()
        summaryWorker.shutdownNow()
        diagramWorker.shutdownNow()
        explanationWorker.shutdownNow()
        visualPreview.destroy()
        notationPanel.destroy()
    }

    private fun clearNotation() {
        notationPanel.clear()
        if (displayedNotation.isNotEmpty()) narration.text = displayed.orEmpty()
        displayedNotation = emptyList()
        displayedNotationWidth = 0
    }

    private fun refreshNotation() {
        if (!destroyed && visibility == VISIBLE) render(currentState.copy(positionMs = livePosition()))
    }

    fun render(state: BooksPlayerState) {
        if (visibility != VISIBLE) return
        val previousTvDemand = tvSummaryDemand()
        currentState = state
        if (previousTvDemand && !tvSummaryDemand() && !fullscreen) {
            inlineAttempt.reset()
            if (!canRetainConcepts()) dismissSummary()
        }
        if (diagramScope.ticket != null && !diagramConnectionMatches()) {
            invalidatedDiagramSummary = diagramScope.ticket?.identity?.summary
            clearDiagram()
        }
        val ready = state.session != null && !state.failed
        val session = state.session
        if (ready && windows.revision != null && !localMode) {
            sectionPlans.configure(session, windows.sectionPlanAvailable)
        }
        if ((summaryScope.active && (!summaryScope.matches(summarySelection()) || !summaryContextAvailable())) ||
            (planningSelection != null && (!planningMatches() || !canRequestSectionSummary())) ||
            recapSelection?.let { !recapMatches(it) } == true) dismissSummary()
        if (ready && !localMode) {
            val next = windows.plan(state.positionMs, session.durationMs, state.wantsPlay)
                ?: windows.planSourceCheck(state.positionMs, session.durationMs, SystemClock.elapsedRealtime())
            next?.let(::load)
        }
        val window = session?.let { windows.current(state.positionMs, it.durationMs) }
        val document = if (localMode) transcript else window?.transcript
        val failed = session != null && windows.failed(state.positionMs, session.durationMs)
        val presentation = BooksNarrationPresentation.resolve(document != null, ready, localMode, failed)
        narrationPresentation = presentation
        hasNarration = presentation == BooksNarrationPresentation.NARRATION
        if (hasNarration) stemSelection.resolveInitial(null)
        previewAvailable = hasNarration && !localMode && window?.visualPreviewAvailable == true
        val model = if (localMode) BooksNarrationModel.LOCAL else window?.narrationModel ?: BooksNarrationModel.UNKNOWN
        val modelLabel = if (hasNarration) model.label else ""
        if (narrationModel.text.toString() != modelLabel) narrationModel.text = modelLabel
        details.text = when (presentation) {
            BooksNarrationPresentation.NARRATION -> ""
            BooksNarrationPresentation.LOADING -> "Preparing narration…"
            BooksNarrationPresentation.UNAVAILABLE -> "Narration unavailable · audio continues"
            BooksNarrationPresentation.COVER -> ""
        }
        reload.visibility = if (ready && presentation == BooksNarrationPresentation.UNAVAILABLE) VISIBLE else GONE
        reload.isEnabled = pending == null
        updateReadingChrome()
        val cue = if (hasNarration) document?.cueAt(state.positionMs) else null
        val text = if (hasNarration) cue?.text ?: "…" else null
        val nextPassage = BooksSourcePassage.from(window?.sourceBinding,
            cue?.let { window?.presentationCue(it) ?: it })
        val passageChanged = nextPassage != sourcePassage
        sourcePassage = nextPassage
        val notationEligible = stemEnabled && !localMode && hasNarration && previewSurfaceActive && !destroyed &&
            isShown && windowVisibility == VISIBLE && scroll.visibility == VISIBLE &&
            recapSelection == null && readingSelection.visibleMode(fullscreen) == BooksReadingMode.NARRATION
        if (hasNarration) {
            val gate = "gate window=${window?.startMs ?: -1} model=${model.name} enabled=$stemEnabled " +
                "eligible=$notationEligible bound=${window?.notationSource != null} local=$localMode " +
                "surface=$previewSurfaceActive mode=${readingSelection.visibleMode(fullscreen).name}"
            if (gate != lastNotationGate) {
                lastNotationGate = gate
                BooksNotationDiagnostics.report(gate)
            }
        } else {
            lastNotationGate = null
        }
        val overlays = notationPanel.update(state, window?.notationSource?.takeIf { notationEligible }, books)
        val width = (narration.width - narration.paddingLeft - narration.paddingRight).coerceAtLeast(0)
        val visibleOverlays = if (width > 0) overlays else emptyList()
        val notationWidth = if (visibleOverlays.isEmpty()) 0 else width
        if (visibleOverlays.isNotEmpty() && loggedNotationOverlayWindow != window?.startMs) {
            loggedNotationOverlayWindow = window?.startMs
            val matches = visibleOverlays.count { overlay ->
                val span = overlay.span
                text != null && span.start >= 0 && span.end <= text.length && span.start < span.end &&
                    text.substring(span.start, span.end) == span.sourceText
            }
            BooksNotationDiagnostics.report("overlay window=${window?.startMs} count=${visibleOverlays.size} " +
                "matching=$matches width=$notationWidth")
        }
        val changed = text != displayed
        if (changed || visibleOverlays != displayedNotation || notationWidth != displayedNotationWidth) {
            displayed = text
            displayedNotation = visibleOverlays
            displayedNotationWidth = notationWidth
            narration.text = BooksNotationText.render(text.orEmpty(), visibleOverlays, notationWidth)
            scroll.requestLayout()
        }
        if (changed || passageChanged) scroll.scrollTo(0, 0)
        updatePassageControls()
        maybeStartInlineSummary()
    }

    private fun updatePassageControls() {
        val shown = passageControls.visibility == VISIBLE
        val viewport = scroll.height + if (shown) dp(44) else 0
        val contentHeight = narration.layout?.height?.let {
            it + narration.compoundPaddingTop + narration.compoundPaddingBottom
        } ?: 0
        val show = sourcePassage != null && scroll.visibility == VISIBLE &&
            BooksPassagePaging.needsControls(contentHeight, viewport)
        if (show != shown) passageControls.visibility = if (show) VISIBLE else GONE
        if (!show) return
        val limit = BooksPassagePaging.maxScroll(narration.height, scroll.height)
        passagePrevious.isEnabled = scroll.scrollY > 0
        passageNext.isEnabled = scroll.scrollY < limit
    }

    private fun pagePassage(direction: Int) {
        if (sourcePassage == null || passageControls.visibility != VISIBLE) return
        val target = BooksPassagePaging.target(scroll.scrollY, narration.height, scroll.height,
            narration.lineHeight, direction)
        scroll.scrollTo(0, target)
        updatePassageControls()
    }

    private fun reloadCurrent() {
        clearNotation()
        hideIllustrationsControls()
        visualPreview.clear()
        val session = currentState.session ?: return
        if (destroyed || currentState.failed) return
        localMode = false
        transcript = null
        load(windows.reload(currentState.positionMs, session.durationMs))
        render(currentState)
    }

    private fun resetTimelinePresentation() {
        clearNotation()
        hideIllustrationsControls()
        previewAvailable = false
        visualPreview.clear()
        inlineAttempt.reset()
        sectionPlans.clear()
        readingSelection.reset()
        dismissSummary()
        sourcePassage = null
        displayed = null
        scroll.scrollTo(0, 0)
    }

    private fun load(target: ReadAlongWindowRequest) {
        val key = request ?: return
        val connection = books ?: return
        val session = currentState.session ?: return
        if (destroyed || currentState.failed) return
        val revision = windows.revision
        val sourceBinding = windows.sourceBinding
        val initialStem = stemSelection.needsInitialRecommendation
        val seek = currentState.seekGeneration
        pending?.cancel(true)
        val ticket = ++generation
        windows.begin(target)
        pending = worker.submit {
            val result = runCatching {
                val pairedSnapshot = transcriberStore.snapshot()
                val paired = pairedSnapshot?.connection()
                if (paired == null) {
                    check(revision == null && !target.sourceOnly)
                    Loaded(source.load(key), null)
                } else {
                    val client = RemoteBooksTranscript(paired, connection)
                    val remote = if (target.sourceOnly) client.probeSource(
                        key.itemId, session, target.startMs, revision, sourceBinding)
                    else client.load(key.itemId, session, target.startMs, revision, target.retry, sourceBinding)
                    val recommendation = if (initialStem && remote?.stemRelevanceAvailable == true) {
                        runCatching {
                            RemoteBooksStemRelevance(paired, connection, current = {
                                pairedSnapshot?.isCurrent() == true && connectionCurrent(connection)
                            }).load(remote)
                        }.getOrNull()
                    } else null
                    Loaded(null, remote, recommendation, pairedSnapshot)
                }
            }
            main.post {
                if (ticket == generation && request == key && !destroyed) {
                    pending = null
                    if (currentState.session !== session || books !== connection ||
                        (target.sourceOnly && (currentState.seekGeneration != seek ||
                            RemoteBooksTranscript.windowStart(currentState.positionMs, session.durationMs) != target.startMs))) {
                        windows.finishSourceCheck()
                        render(currentState)
                        return@post
                    }
                    result.fold(
                        onSuccess = { loaded ->
                            val remote = loaded.remote
                            if (loaded.pairedSnapshot?.isCurrent() == false) {
                                if (target.sourceOnly) windows.finishSourceCheck()
                                else windows.fail(currentState.positionMs, session.durationMs)
                            } else if (remote != null) {
                                val previousBinding = windows.sourceBinding
                                windows.complete(remote, currentState.positionMs, session.durationMs)
                                if (previousBinding != windows.sourceBinding) resetTimelinePresentation()
                                if (stemSelection.needsInitialRecommendation && currentState.session === session &&
                                    currentState.seekGeneration == seek && books === connection &&
                                    connectionCurrent(connection) && loaded.pairedSnapshot?.isCurrent() == true &&
                                    RemoteBooksTranscript.windowStart(livePosition(), session.durationMs) == remote.startMs &&
                                    windows.current(currentState.positionMs, session.durationMs) === remote) {
                                    stemSelection.resolveInitial(loaded.stemRecommendation)
                                }
                            } else if (target.sourceOnly) {
                                windows.finishSourceCheck()
                            } else {
                                windows.clear()
                                localMode = true
                                transcript = loaded.local?.transcript
                            }
                        },
                        onFailure = { error ->
                            if (error is PublishedSourceUnavailable || error is BooksAudioRevisionChanged) {
                                windows.invalidateTimeline(currentState.positionMs, session.durationMs)
                                resetTimelinePresentation()
                            } else if (target.sourceOnly) {
                                windows.finishSourceCheck()
                            } else {
                                windows.fail(currentState.positionMs, session.durationMs)
                            }
                        },
                    )
                    render(currentState)
                }
            }
        }
    }

    private fun label(value: String, size: Float) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(Color.WHITE)
    }

    private fun flatAction(value: String) = Button(context).apply {
        text = value
        setAllCaps(false)
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.TRANSPARENT)
        stateListAnimator = null
        elevation = 0f
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    private class PassageScrollView(context: Context) : ScrollView(context) {
        var changed: (() -> Unit)? = null

        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            changed?.invoke()
        }
    }

    private class NarrationFullscreenButton(context: Context) : ImageButton(context) {
        var expanded = false
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2f * resources.displayMetrics.density
            strokeCap = Paint.Cap.SQUARE
        }

        init {
            setBackgroundColor(Color.TRANSPARENT)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val radius = 10f * resources.displayMetrics.density
            val arm = 6f * resources.displayMetrics.density
            val cx = width / 2f
            val cy = height / 2f
            for (sx in listOf(-1f, 1f)) {
                for (sy in listOf(-1f, 1f)) {
                    val x = cx + sx * (if (expanded) radius - arm else radius)
                    val y = cy + sy * (if (expanded) radius - arm else radius)
                    val direction = if (expanded) 1f else -1f
                    canvas.drawLine(x, y, x + sx * arm * direction, y, stroke)
                    canvas.drawLine(x, y, x, y + sy * arm * direction, stroke)
                }
            }
        }
    }

    private companion object {
        val READING_TEXT_COLOR = 0xfff5f5f5.toInt()
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
