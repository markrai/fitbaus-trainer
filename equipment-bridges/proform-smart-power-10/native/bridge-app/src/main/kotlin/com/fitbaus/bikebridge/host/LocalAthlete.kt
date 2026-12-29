// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

internal data class LocalAthlete(val id: String, val name: String, val active: Boolean, val avatar: AthleteAvatar? = null)

internal data class AthleteScope(val athleteId: String, val token: String)

internal data class AthleteSelection(val athlete: LocalAthlete, val scope: AthleteScope)

internal sealed class LocalAthleteChange {
    data class Select(val id: String) : LocalAthleteChange()
    data class Create(val name: String) : LocalAthleteChange()
    data class Rename(val name: String) : LocalAthleteChange()
}

internal object LocalAthleteName {
    fun validate(value: String): String {
        val normalized = value.trim()
        require(normalized.length in 1..40 && normalized.none { it.isISOControl() }) {
            "Enter a name of 1–40 characters without control characters"
        }
        return normalized
    }
}

internal object AthletePreferenceKeys {
    fun plan(athleteId: String): String = "plan:$athleteId"
    fun avatar(athleteId: String): String = "avatar:$athleteId"
    fun strapAddress(athleteId: String): String = "address:$athleteId"
    fun strapName(athleteId: String): String = "name:$athleteId"

    fun adoptLegacyStrap(initialized: Boolean, onlyAthlete: Boolean): Boolean =
        !initialized && onlyAthlete
}
