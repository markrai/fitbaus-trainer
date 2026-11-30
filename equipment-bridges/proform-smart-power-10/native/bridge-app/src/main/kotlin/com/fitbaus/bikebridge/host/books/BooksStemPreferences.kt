// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host.books

import java.net.URI
import java.security.MessageDigest
import java.util.Locale

internal enum class BooksStemPreference(val key: String) {
    AUTO("auto"),
    FORCE_ON("on"),
    FORCE_OFF("off");

    companion object {
        fun fromKey(key: String?): BooksStemPreference = values().firstOrNull { it.key == key } ?: AUTO
    }
}

internal object BooksStemPreferenceKey {
    private val connectionScope = Regex("connection:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

    fun validScope(scope: String, accountId: String?): Boolean =
        connectionScope.matches(scope) || (accountId != null && BooksIdentifier.isValid(accountId) && scope == "account:$accountId")

    fun forBook(address: String, scope: String, itemId: String): String {
        BooksServer(address)
        require(BooksIdentifier.isValid(itemId))
        require(connectionScope.matches(scope) ||
            (scope.startsWith("account:") && BooksIdentifier.isValid(scope.removePrefix("account:"))))
        val uri = URI(address.trim())
        val scheme = uri.scheme.lowercase(Locale.ROOT)
        val host = requireNotNull(uri.host).lowercase(Locale.ROOT)
        val port = if (uri.port != -1) uri.port else if (scheme == "https") 443 else 80
        val origin = "$scheme://$host:$port${uri.rawPath.orEmpty().trimEnd('/')}"
        val raw = listOf("fitbaus-stem-preference/v1", origin, scope, itemId).joinToString("\u0000")
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return "stem_book_v1_" + digest.joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
    }
}

internal class BooksStemSelection(
    private val legacyDefault: Boolean,
    private val read: (String) -> String?,
    private val write: (String, String) -> Unit,
) {
    private var activeKey: String? = null
    private var initialResolved = false
    private var recommendation: BooksStemRelevance? = null

    val needsInitialRecommendation: Boolean
        get() = activeKey != null && preference == BooksStemPreference.AUTO && !initialResolved
    var preference = BooksStemPreference.AUTO
        private set

    val enabled: Boolean
        get() = when (preference) {
            BooksStemPreference.AUTO -> when (recommendation) {
                BooksStemRelevance.HIGH -> true
                BooksStemRelevance.VERY_LOW -> false
                else -> legacyDefault
            }
            BooksStemPreference.FORCE_ON -> true
            BooksStemPreference.FORCE_OFF -> false
        }

    fun open(key: String) {
        preference = BooksStemPreference.fromKey(read(key))
        activeKey = key
        initialResolved = false
        recommendation = null
    }

    fun resolveInitial(value: BooksStemRelevance?) {
        if (!needsInitialRecommendation) return
        initialResolved = true
        recommendation = value
    }

    fun choose(enabled: Boolean): Boolean {
        val key = activeKey ?: return false
        val next = if (enabled) BooksStemPreference.FORCE_ON else BooksStemPreference.FORCE_OFF
        write(key, next.key)
        preference = next
        initialResolved = true
        recommendation = null
        return true
    }

    fun close() {
        activeKey = null
        preference = BooksStemPreference.AUTO
        initialResolved = false
        recommendation = null
    }
}
