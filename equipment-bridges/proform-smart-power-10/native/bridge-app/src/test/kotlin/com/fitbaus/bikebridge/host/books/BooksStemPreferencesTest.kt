// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host.books

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BooksStemPreferencesTest {
    private val server = "https://books.example"
    private val account = "account:reader"

    private fun key(item: String, address: String = server, scope: String = account): String =
        BooksStemPreferenceKey.forBook(address, scope, item)

    @Test
    fun preferencesAreIsolatedByBookAccountAndServer() {
        val first = key("first")
        val keys = listOf(first, key("second"), key("first", scope = "account:other"),
            key("first", address = "https://other.example"),
            key("first", address = "https://books.example/audiobookshelf"))
        assertEquals(keys.size, keys.distinct().size)
        assertEquals(first, key("first", address = "HTTPS://BOOKS.EXAMPLE:443/"))
        assertTrue(first.matches(Regex("stem_book_v1_[0-9a-f]{64}")))
        assertNotEquals(first, key("first", address = "https://books.example:8443"))
    }

    @Test
    fun legacyDefaultIsFallbackNotAnOverrideAndNeverMutated() {
        for (legacy in listOf(true, false)) {
            val saved = mutableMapOf<String, String>()
            val selection = BooksStemSelection(legacy, saved::get) { k, v -> saved[k] = v }
            selection.open(key("first"))
            assertEquals(BooksStemPreference.AUTO, selection.preference)
            assertEquals(legacy, selection.enabled)
            assertTrue(selection.choose(!legacy))
            assertEquals(!legacy, selection.enabled)
            selection.open(key("second"))
            assertEquals(legacy, selection.enabled)
            assertEquals(BooksStemPreference.AUTO, selection.preference)
            assertEquals(1, saved.size)
        }
    }

    @Test
    fun manualOnAndOffSurviveReopenAndNewSelection() {
        val saved = mutableMapOf<String, String>()
        fun selection() = BooksStemSelection(true, saved::get) { k, v -> saved[k] = v }
        val active = selection()
        active.open(key("first"))
        active.choose(false)
        active.open(key("second"))
        active.choose(true)
        active.close()
        assertFalse(active.choose(false))
        val restored = selection()
        restored.open(key("first"))
        assertFalse(restored.enabled)
        assertEquals(BooksStemPreference.FORCE_OFF, restored.preference)
        restored.open(key("second"))
        assertTrue(restored.enabled)
        assertEquals(BooksStemPreference.FORCE_ON, restored.preference)
        restored.open(key("first", scope = "account:other"))
        assertTrue(restored.enabled)
        assertEquals(BooksStemPreference.AUTO, restored.preference)
    }

    @Test
    fun unknownPreferenceValuesUseLegacyFallback() {
        val selection = BooksStemSelection(false, { "obsolete" }, { _, _ -> error("Unexpected write") })
        selection.open(key("first"))
        assertEquals(BooksStemPreference.AUTO, selection.preference)
        assertFalse(selection.enabled)
    }

    @Test
    fun recommendationResolvesOnlyOnceAndIsNeverPersistedAsManualChoice() {
        val saved = mutableMapOf<String, String>()
        for (legacy in listOf(true, false)) {
            val selection = BooksStemSelection(legacy, saved::get) { k, v -> saved[k] = v }
            for ((recommendation, enabled) in listOf(
                BooksStemRelevance.HIGH to true,
                BooksStemRelevance.VERY_LOW to false,
                BooksStemRelevance.UNCERTAIN to legacy,
                null to legacy,
            )) {
                selection.open(key("first"))
                assertTrue(selection.needsInitialRecommendation)
                selection.resolveInitial(recommendation)
                assertEquals(enabled, selection.enabled)
                assertFalse(selection.needsInitialRecommendation)
                assertEquals(BooksStemPreference.AUTO, selection.preference)
                selection.resolveInitial(if (enabled) BooksStemRelevance.VERY_LOW else BooksStemRelevance.HIGH)
                assertEquals(enabled, selection.enabled)
                assertTrue(saved.isEmpty())
            }
        }
    }

    @Test
    fun manualChoiceBeforeOrAfterRecommendationAlwaysWins() {
        val saved = mutableMapOf<String, String>()
        val selection = BooksStemSelection(true, saved::get) { k, v -> saved[k] = v }
        selection.open(key("first"))
        selection.choose(false)
        selection.resolveInitial(BooksStemRelevance.HIGH)
        assertFalse(selection.enabled)
        assertFalse(selection.needsInitialRecommendation)
        selection.open(key("second"))
        selection.resolveInitial(BooksStemRelevance.VERY_LOW)
        assertFalse(selection.enabled)
        selection.choose(true)
        selection.resolveInitial(BooksStemRelevance.VERY_LOW)
        assertTrue(selection.enabled)
        selection.close()
        selection.resolveInitial(BooksStemRelevance.VERY_LOW)
        assertTrue(selection.enabled)
        selection.open(key("first"))
        assertFalse(selection.enabled)
        assertFalse(selection.needsInitialRecommendation)
        selection.open(key("second"))
        assertTrue(selection.enabled)
        assertFalse(selection.needsInitialRecommendation)
        selection.open(key("third"))
        assertTrue(selection.needsInitialRecommendation)
        assertTrue(selection.enabled)
    }

}
