// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host.books

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class BooksInlineSummaryAttemptTest {
    private val session = BooksPlaybackSession("session", listOf(
        BooksAudioTrack("http://192.168.1.193:13378/api/items/book/file/123", 0, 900_000)
    ), emptyList(), 0)
    private val section = BooksSection(0, 300_000, null, 1, 3)
    private val selection = BooksSummarySelection("book", session, section, "a".repeat(64))

    @Test
    fun repeatedTicksDoNotResubmitPendingFailedOrReadySection() {
        val attempt = BooksInlineSummaryAttempt()
        assertTrue(attempt.begin(selection))
        repeat(1000) { assertFalse(attempt.begin(selection.copy())) }
        assertTrue(attempt.begin(selection.copy(section = BooksSection(300_000, 600_000, null, 2, 3))))
        assertTrue(attempt.begin(selection))
        val revised = selection.copy(expectedRevision = "b".repeat(64))
        assertTrue(attempt.begin(revised))
        assertFalse(attempt.begin(revised.copy()))
        val replacementSession = BooksPlaybackSession(session.id, session.tracks, session.chapters, session.resumeMs)
        val reopened = revised.copy(session = replacementSession)
        assertTrue(attempt.begin(reopened))
        assertFalse(attempt.begin(reopened.copy()))
        val otherItem = reopened.copy(itemId = "other")
        assertTrue(attempt.begin(otherItem))
        assertFalse(attempt.begin(otherItem.copy()))
        attempt.reset()
        assertTrue(attempt.begin(selection))
    }

    @Test
    fun tvSummaryUsesSharedSectionPipelineWithoutOpeningBikeUiOrRequestingConcepts() {
        val source = File("src/main/kotlin/com/fitbaus/bikebridge/host/books/BooksReadAlong.kt").readText()
        val content = File("src/main/kotlin/com/fitbaus/bikebridge/host/books/BooksContent.kt").readText()
        assertTrue(source.contains("currentState.tvAudioIntent != null"))
        assertTrue(source.contains("BooksPlayerPresentation.sectionSummaryDemand(fullscreen, tvSummaryDemand())"))
        assertTrue(source.contains("sectionSummaryDemand() && summaryContextAvailable()"))
        val inline = source.substringAfter("private fun maybeStartInlineSummary()").substringBefore("private fun showSummary(")
        assertTrue(inline.contains("!canRequestSectionSummary()"))
        assertTrue(inline.contains("inlineAttempt.begin(selection)"))
        assertFalse(inline.contains("!fullscreen"))
        val plan = source.substringAfter("private fun showSummary(").substringBefore("private fun showRecap(")
        assertTrue(plan.contains("!canRequestSectionSummary() || !planningMatches()"))
        val request = source.substringAfter("fun requestCurrentSummary(").substringBefore("fun cancelSummary()")
        assertTrue(request.contains("if (!canRequestSectionSummary()) return false"))
        assertTrue(request.contains("!canRequestSectionSummary() || !summaryScope.accepts(ticket, current)"))
        val present = source.substringAfter("private fun presentSummary(").substringBefore("private fun clearSummaryPanel()")
        assertTrue(present.contains("!sectionSummaryDemand() || summarySection == null"))
        assertTrue(source.contains("if (fullscreen && ready != null) prefetchDiagram()"))
        assertTrue(source.contains("if (destroyed || !fullscreen || !isShown) return false"))
        assertTrue(source.contains("private fun recapContextAvailable(): Boolean = fullscreen"))
        assertTrue(source.contains("fun tvSummary(): String = if (tvSummaryDemand() && currentSummaryReady("))
        val minimize = content.substringAfter("fun minimize(): Boolean").substringBefore("fun ")
        assertTrue(minimize.contains("readAlong.dismissBikeSummary()"))
        val leaving = source.substringAfter("fun dismissBikeSummary()").substringBefore("fun tvCues(")
        assertTrue(leaving.contains("if (!tvSummaryDemand())"))
        assertTrue(leaving.contains("if (recapSelection != null)"))
        val render = source.substringAfter("fun render(state: BooksPlayerState)").substringBefore("private fun reloadCurrent()")
        assertTrue(render.contains("previousTvDemand && !tvSummaryDemand() && !fullscreen"))
        assertTrue(render.contains("inlineAttempt.reset()"))
        assertTrue(render.contains("maybeStartInlineSummary()"))
        val attempt = BooksInlineSummaryAttempt()
        assertTrue(attempt.begin(selection))
        assertFalse(attempt.begin(selection.copy()))
        attempt.reset()
        assertTrue(attempt.begin(selection))
    }

    @Test
    fun resolvedSectionPlanReplacesNominalAttemptIdentity() {
        val attempt = BooksInlineSummaryAttempt()
        assertTrue(attempt.begin(selection))
        val resolved = selection.copy(section = BooksSection(0, 310_000, null, 1, 3))
        attempt.mark(resolved)
        assertFalse(attempt.begin(resolved))
    }

    @Test
    fun exclusiveViewsShareTheSameStageAndKeepRecapSupport() {
        val source = File("src/main/kotlin/com/fitbaus/bikebridge/host/books/BooksReadAlong.kt").readText()
        assertTrue(source.contains("scroll.addView(narration, FrameLayout.LayoutParams(MATCH, WRAP))"))
        assertTrue(source.contains("scroll.isFillViewport = true"))
        assertTrue(source.contains("narration.gravity = Gravity.CENTER"))
        val narrationStage = source.substringAfter("val narrationStage = LinearLayout(context).apply {")
            .substringBefore("stage.addView(narrationStage, FrameLayout.LayoutParams(MATCH, MATCH))")
        assertTrue(source.contains("stage.addView(narrationStage, FrameLayout.LayoutParams(MATCH, MATCH))"))
        assertTrue(narrationStage.contains("addView(scroll, LayoutParams(MATCH, 0, 1f))"))
        assertTrue(narrationStage.contains("addView(visualPreview.view, LayoutParams(MATCH, 0)"))
        assertTrue(source.contains("readingSelection.visibleMode(fullscreen) == BooksReadingMode.NARRATION"))
        assertTrue(source.contains("visualPreview.clear()"))
        assertTrue(source.contains("stage.addView(summaryPanel, FrameLayout.LayoutParams(MATCH, MATCH))"))
        assertTrue(source.contains("stage.addView(diagramPanel, FrameLayout.LayoutParams(MATCH, MATCH))"))
        assertTrue(source.contains("val showNarration = !showSummary && !showConcepts"))
        assertTrue(source.contains("scroll.visibility = if (showNarration && hasNarration) VISIBLE else GONE"))
        assertTrue(source.contains("summaryPanel.visibility = if (showSummary) VISIBLE else GONE"))
        assertTrue(source.contains("diagramPanel.visibility = if (showConcepts) VISIBLE else GONE"))
        assertFalse(source.contains("narrationViewport"))
        assertTrue(source.contains("remote.loadRecap(selection"))
        assertTrue(source.contains("remote.loadBookRecap(selection"))
        assertTrue(source.contains("if (value) maybeStartInlineSummary()"))
        val entry = source.substringAfter("fun setFullscreen(value: Boolean) {").substringBefore("private fun updateReadingChrome()")
        val reset = entry.indexOf("if (value) readingSelection.reset()")
        assertTrue(reset > entry.indexOf("if (fullscreen == value) return"))
        assertTrue(reset < entry.indexOf("updateReadingChrome()"))
        assertTrue(reset < entry.indexOf("maybeStartInlineSummary()"))
        val render = source.substringAfter("fun render(state: BooksPlayerState)")
            .substringBefore("private fun updatePassageControls()")
        assertFalse(render.contains("readingSelection.reset()"))
        assertFalse(render.contains("resetTimelinePresentation()"))
        val resetTimeline = source.substringAfter("private fun resetTimelinePresentation()")
            .substringBefore("private fun load(target: ReadAlongWindowRequest)")
        assertTrue(resetTimeline.contains("readingSelection.reset()"))
        val load = source.substringAfter("private fun load(target: ReadAlongWindowRequest)")
            .substringBefore("private fun label")
        assertTrue(load.contains("if (previousBinding != windows.sourceBinding) resetTimelinePresentation()"))
        val invalidation = load.substringAfter("if (error is PublishedSourceUnavailable || error is BooksAudioRevisionChanged)")
            .substringBefore("else if (target.sourceOnly)")
        assertTrue(invalidation.contains("windows.invalidateTimeline("))
        assertTrue(invalidation.contains("resetTimelinePresentation()"))
    }

    @Test
    fun narrationAndSummaryUseTheSameOffWhiteInAllReadingModes() {
        val source = File("src/main/kotlin/com/fitbaus/bikebridge/host/books/BooksReadAlong.kt").readText()
        assertTrue(source.contains("val READING_TEXT_COLOR = 0xfff5f5f5.toInt()"))
        assertTrue(source.contains("narration.setTextColor(READING_TEXT_COLOR)"))
        assertTrue(source.contains("summaryText.setTextColor(READING_TEXT_COLOR)"))
        val chrome = source.substringAfter("private fun updateReadingChrome() {")
            .substringBefore("private fun buildSummaryPanel()")
        assertTrue(chrome.contains("narration.currentTextColor != READING_TEXT_COLOR"))
        assertTrue(chrome.contains("summaryText.currentTextColor != READING_TEXT_COLOR"))
        val fullscreen = source.substringAfter("fun setFullscreen(value: Boolean) {")
            .substringBefore("private fun updateReadingChrome()")
        assertTrue(fullscreen.contains("updateReadingChrome()"))
    }

    @Test
    fun illustrationsDefaultOnAndAreRestrictedToFullscreenNarration() {
        val readAlong = File("src/main/kotlin/com/fitbaus/bikebridge/host/books/BooksReadAlong.kt").readText()
        assertTrue(readAlong.contains("readingPrefs.getBoolean(\"illustrations_enabled\", true)"))
        assertTrue(readAlong.contains("readingPrefs.edit().putBoolean(\"illustrations_enabled\", enabled).apply()"))
        val update = readAlong.substringAfter("private fun updateVisualPreview() {")
            .substringBefore("private fun diagramSummary(")
        assertTrue(update.contains("val eligible = fullscreen && previewAvailable && previewSurfaceActive"))
        assertTrue(update.contains("visualPreview.hasIllustrations()) VISIBLE else GONE"))
        assertTrue(update.contains("revision, connection, previewEnabled, visualPreferences)"))
        assertTrue(update.contains("readingSelection.visibleMode(fullscreen) == BooksReadingMode.NARRATION"))
        assertTrue(update.contains("visualPreview.clear()"))
        assertFalse(readAlong.contains("previewToggle"))
        val close = readAlong.substringAfter("fun close() {").substringBefore("override fun onDetachedFromWindow()")
        assertFalse(close.contains("previewEnabled ="))
        val player = File("src/main/kotlin/com/fitbaus/bikebridge/host/books/BooksContent.kt").readText()
        assertFalse(player.contains("illustrationsButton"))
        val actions = readAlong.substringAfter("actions.addView(selectors").substringBefore("addView(actions")
        val illustrations = actions.indexOf("actions.addView(illustrationsButton")
        assertTrue(illustrations >= 0 && illustrations < actions.indexOf("actions.addView(fullscreenButton"))
        assertTrue(actions.contains("illustrationsButton.visibility = GONE"))
        val menu = readAlong.substringAfter("private fun openIllustrationsSettings() {").substringBefore("private fun hideIllustrationsControls()")
        assertTrue(menu.contains("Switch(context)"))
        assertTrue(menu.contains("isChecked = previewEnabled"))
        assertTrue(menu.contains("setIllustrationsEnabled(enabled)"))
        assertTrue(menu.contains("BooksVisualMode.values()"))
        assertTrue(menu.contains("BooksVisualPreset.values()"))
        assertTrue(menu.contains("Retain between illustrations"))
        assertTrue(menu.contains("visualPreferences.copy(retain = retain)"))
        assertTrue(readAlong.contains("readingPrefs.getBoolean(\"illustrations_retain\", true)"))
        assertTrue(readAlong.contains(".putString(\"illustrations_mode\", value.mode.key)"))
        assertTrue(readAlong.contains(".putString(\"illustrations_size\", value.size.key)"))
        assertTrue(readAlong.contains(".putBoolean(\"illustrations_retain\", value.retain)"))
        assertTrue(menu.contains("!visualPreview.hasIllustrations()"))
        assertTrue(menu.contains(".setTitle(\"Illustrations\")"))
    }

    @Test
    fun stemToggleDefaultsOnAndIndependentlyGatesNotationWork() {
        val source = File("src/main/kotlin/com/fitbaus/bikebridge/host/books/BooksReadAlong.kt").readText()
        assertTrue(source.contains("readingPrefs.getBoolean(\"stem_enabled\", true)"))
        val actions = source.substringAfter("actions.addView(selectors").substringBefore("addView(actions")
        val illustrations = actions.indexOf("actions.addView(illustrationsButton")
        val stem = actions.indexOf("actions.addView(stemButton")
        assertTrue(illustrations >= 0 && stem > illustrations && stem < actions.indexOf("actions.addView(fullscreenButton"))
        assertTrue(actions.contains("stemButton.setOnClickListener { setStemEnabled(!stemEnabled) }"))
        val toggle = source.substringAfter("private fun setStemEnabled(enabled: Boolean) {")
            .substringBefore("private fun setIllustrationsEnabled")
        assertTrue(source.contains("private val stemEnabled: Boolean get() = stemSelection.enabled"))
        assertTrue(toggle.contains("!connectionCurrent(connection)"))
        val choice = toggle.indexOf("!stemSelection.choose(enabled)")
        assertTrue(choice >= 0 && choice < toggle.indexOf("if (!enabled) clearNotation()"))
        assertFalse(source.contains("putBoolean(\"stem_enabled\""))
        assertTrue(toggle.contains("refreshNotation()"))
        assertFalse(toggle.contains("visualPreview"))
        assertFalse(toggle.contains("previewEnabled"))
        val render = source.substringAfter("fun render(state: BooksPlayerState) {").substringBefore("private fun reloadCurrent()")
        assertTrue(render.contains("val notationEligible = stemEnabled &&"))
        assertTrue(render.contains("window?.notationSource?.takeIf { notationEligible }"))
        val clear = source.substringAfter("private fun clearNotation() {").substringBefore("private fun refreshNotation()")
        assertTrue(clear.contains("notationPanel.clear()"))
        assertTrue(clear.contains("narration.text = displayed.orEmpty()"))
        val chrome = source.substringAfter("private fun updateStemButton() {").substringBefore("private fun setStemEnabled")
        assertTrue(chrome.contains("fullscreen && hasNarration && !localMode"))
        assertTrue(chrome.contains("stemButton.visibility = if (eligible) VISIBLE else GONE"))
        assertFalse(chrome.contains("visualPreview.hasIllustrations()"))
        assertFalse(chrome.contains("&& stemEnabled"))
        val close = source.substringAfter("fun close() {").substringBefore("override fun onDetachedFromWindow()")
        assertFalse(close.contains("stemEnabled ="))
        assertTrue(close.contains("stemSelection.close()"))
        val open = source.substringAfter("fun open(next: BooksTranscriptRequest").substringBefore("fun close()")
        val restore = open.indexOf("stemSelection.open(BooksStemPreferenceKey.forBook(")
        assertTrue(restore >= 0 && restore < open.indexOf("render(state)"))
    }


    @Test
    fun automaticStemDecisionIsBoundToInitialCurrentNarrationAndNeverRetriedAfterPresentation() {
        val source = File("src/main/kotlin/com/fitbaus/bikebridge/host/books/BooksReadAlong.kt").readText()
        val load = source.substringAfter("private fun load(target: ReadAlongWindowRequest)")
            .substringBefore("private fun label")
        assertTrue(load.contains("val initialStem = stemSelection.needsInitialRecommendation"))
        assertTrue(load.contains("if (initialStem && remote?.stemRelevanceAvailable == true)"))
        assertTrue(load.contains("currentState.session === session"))
        assertTrue(load.contains("currentState.seekGeneration == seek"))
        assertTrue(load.contains("books === connection"))
        assertTrue(load.contains("loaded.pairedSnapshot?.isCurrent() == true"))
        assertTrue(load.contains("windows.current(currentState.positionMs, session.durationMs) === remote"))
        val resolve = load.indexOf("stemSelection.resolveInitial(loaded.stemRecommendation)")
        assertTrue(resolve >= 0 && resolve < load.lastIndexOf("render(currentState)"))
        val render = source.substringAfter("fun render(state: BooksPlayerState)").substringBefore("private fun reloadCurrent()")
        assertTrue(render.indexOf("if (hasNarration) stemSelection.resolveInitial(null)") in 0 until render.indexOf("updateReadingChrome()"))
    }

}
