// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.content.Context

internal data class AthleteWorkoutPreference(val athleteId: String, val planId: String?)

internal class AthleteWorkoutPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("native_athlete_workouts", Context.MODE_PRIVATE)

    fun read(athleteId: String): AthleteWorkoutPreference =
        AthleteWorkoutPreference(athleteId, prefs.getString(AthletePreferenceKeys.plan(athleteId), null))

    fun save(athleteId: String, planId: String?): AthleteWorkoutPreference {
        require(athleteId.isNotBlank())
        val key = AthletePreferenceKeys.plan(athleteId)
        val editor = prefs.edit()
        if (planId == null) editor.remove(key) else editor.putString(key, planId)
        check(editor.commit()) { "Unable to save workout preference" }
        return AthleteWorkoutPreference(athleteId, planId)
    }
}
