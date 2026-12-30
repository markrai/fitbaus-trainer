// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import java.security.MessageDigest
import java.security.SecureRandom

internal class ProgressionAccess(private val elapsed: () -> Long) {
    private data class Grant(val scope: AthleteScope, val code: String, val issued: Long)
    private val random = SecureRandom()
    private var grant: Grant? = null

    @Synchronized
    fun grant(scope: AthleteScope): String {
        val alphabet = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
        val code = (1..12).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
        grant = Grant(scope, code, elapsed())
        return code
    }

    @Synchronized
    fun code(scope: AthleteScope): String? = grant?.takeIf {
        it.scope == scope && elapsed() - it.issued in 0L until 3_600_000L
    }?.code

    @Synchronized
    fun accepts(scope: AthleteScope, candidate: String?): Boolean {
        val expected = code(scope) ?: return false
        if (candidate == null || candidate.length != expected.length) return false
        return MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), candidate.toByteArray(Charsets.UTF_8))
    }

    @Synchronized
    fun revoke() { grant = null }

    @Synchronized
    fun revokeOtherScope(scope: AthleteScope) {
        if (grant?.scope != scope) grant = null
    }
}
