// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.database.sqlite.SQLiteDatabase

internal enum class ReportedEvaluation { MISSING, UNSUPPORTED, RECORDED, CHARACTERIZED }

internal data class HistoricalProfileOverview(
    val linkedWorkouts: Int = 0,
    val shadowEvaluations: Int = 0,
    val evaluations: Int = 0,
    val characterized: Int = 0,
    val unsupported: Int = 0,
    val latestVo2: ReportedVo2? = null,
    val unassigned: Int = 0,
    val claimed: Int = 0,
)

internal object HistoricalPersonalization {
    private fun map(value: Any?): Map<*, *>? = value as? Map<*, *>

    private fun candidate(value: Any?): Pair<Double, Double>? {
        val row = map(value) ?: return null
        val min = (row["minWatts"] as? Number)?.toDouble() ?: return null
        val max = (row["maxWatts"] as? Number)?.toDouble() ?: return null
        return (min to max).takeIf { min.isFinite() && max.isFinite() && min > 0 && max >= min }
    }

    fun shadow(summary: Map<*, *>, owner: String): Map<*, *>? {
        val e1 = map(summary["shadow_prescription_evaluation"]) ?: return null
        val resolver = map(e1["resolver"]) ?: return null
        return e1.takeIf {
            it["schemaVersion"] == 1L && resolver["id"] == "personalized-prescription-resolver" &&
                resolver["version"] == 1L && it["mode"] == "shadow" && it["activationEligible"] == false &&
                it["athleteId"] == owner && it["workoutSelector"] == summary["day"] &&
                it["activity"] == summary["activity"] && it["resolvedAt"] is String &&
                (it["phases"] as? List<*>)?.let { phases -> phases.isNotEmpty() && phases.size <= 2000 } == true
        }
    }

    fun evaluation(summary: Map<*, *>, owner: String, session: String): ReportedEvaluation {
        if (!summary.containsKey("shadow_prescription_characterization")) return ReportedEvaluation.MISSING
        if (summary["athlete_id"] != owner || summary["external_session_id"] != session) return ReportedEvaluation.UNSUPPORTED
        val e2 = map(summary["shadow_prescription_characterization"]) ?: return ReportedEvaluation.UNSUPPORTED
        val e1 = shadow(summary, owner) ?: return ReportedEvaluation.UNSUPPORTED
        val characterizer = map(e2["characterizer"]) ?: return ReportedEvaluation.UNSUPPORTED
        val source = map(e2["sourceShadow"]) ?: return ReportedEvaluation.UNSUPPORTED
        val response = map(summary["workout_response"]) ?: return ReportedEvaluation.UNSUPPORTED
        val version = e2["schemaVersion"]
        if (version !in setOf(1L, 2L, 3L) || characterizer["version"] != version ||
            characterizer["id"] != "personalized-prescription-characterization" ||
            e2["mode"] != "diagnostic" || e2["activationEligible"] != false ||
            e2["athleteId"] != owner || e2["workoutSessionId"] != session ||
            e2["activity"] != e1["activity"] || e2["workoutSelector"] != e1["workoutSelector"] ||
            e2["workoutIntent"] != e1["workoutIntent"] ||
            source["resolverId"] != "personalized-prescription-resolver" ||
            source["resolverVersion"] != 1L || source["shadowSchemaVersion"] != 1L ||
            source["resolvedAt"] != e1["resolvedAt"] ||
            response["schemaVersion"] != 1L || response["sessionId"] != session || response["athleteId"] != owner) {
            return ReportedEvaluation.UNSUPPORTED
        }
        val phases = e2["phases"] as? List<*> ?: return ReportedEvaluation.UNSUPPORTED
        val shadowPhases = e1["phases"] as? List<*> ?: return ReportedEvaluation.UNSUPPORTED
        if (phases.size != shadowPhases.size) return ReportedEvaluation.UNSUPPORTED
        var characterized = false
        for ((index, value) in phases.withIndex()) {
            val phase = map(value) ?: return ReportedEvaluation.UNSUPPORTED
            val original = map(shadowPhases[index]) ?: return ReportedEvaluation.UNSUPPORTED
            val outcome = phase["characterizationOutcome"]
            if (phase["phaseId"] !is String || phase["phaseId"] != original["phaseId"] ||
                phase["kind"] != original["kind"] || phase["intensityId"] != original["intensityId"] ||
                phase["shadowOutcome"] != original["outcome"] ||
                original["outcome"] !in setOf("candidate", "fallback") ||
                outcome !in setOf("characterized", "insufficient_evidence", "not_candidate",
                    "unsupported_observed_provenance", "telemetry_unavailable")) return ReportedEvaluation.UNSUPPORTED
            if (original["outcome"] == "candidate") {
                val band = candidate(original["candidatePower"]) ?: return ReportedEvaluation.UNSUPPORTED
                if (candidate(phase["candidatePower"]) != band) return ReportedEvaluation.UNSUPPORTED
                if (outcome == "characterized") characterized = true
            } else if (outcome == "characterized" || phase.containsKey("candidatePower")) {
                return ReportedEvaluation.UNSUPPORTED
            }
        }
        return if (characterized) ReportedEvaluation.CHARACTERIZED else ReportedEvaluation.RECORDED
    }
}

internal class HistoricalProfileOverviewReader(private val db: SQLiteDatabase) {
    fun read(): HistoricalProfileOverview {
        var result = db.rawQuery("SELECT COUNT(*) FROM imported_workout_ownership WHERE native_athlete_id IS NULL", null).use {
            check(it.moveToFirst())
            HistoricalProfileOverview(unassigned = it.getInt(0))
        }
        db.rawQuery(
            "SELECT w.session_id,w.source_athlete_id,w.ended_ms,w.original_row_json,o.claimed " +
                "FROM imported_workout w JOIN imported_workout_ownership o ON o.session_id=w.session_id " +
                "JOIN athlete_identity a ON a.slot=1 AND a.athlete_id=o.native_athlete_id " +
                "ORDER BY w.ended_ms DESC,w.session_id", null).use { cursor ->
            while (cursor.moveToNext()) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val session = cursor.getString(0)
                result = result.copy(linkedWorkouts = result.linkedWorkouts + 1,
                    claimed = result.claimed + if (cursor.getInt(4) != 0) 1 else 0)
                if (cursor.isNull(1)) continue
                val owner = cursor.getString(1)
                val summary = try {
                    HistoryJson.parse(cursor.getBlob(3)).historyObject()["summary"].historyObject()
                } catch (_: HistoryFormatException) {
                    continue
                }
                if (summary["athlete_id"] != owner || summary["external_session_id"] != session) continue
                val evaluation = HistoricalPersonalization.evaluation(summary, owner, session)
                val assessment = summary["vo2_assessment"] as? Map<*, *>
                val estimate = (assessment?.get("estimate_ml_kg_min") as? Number)?.toDouble()
                val reported = if (result.latestVo2 == null && !cursor.isNull(2) &&
                    assessment != null && assessment["status"] == "estimated" && estimate != null && estimate in 10.0..100.0)
                    ReportedVo2(estimate, cursor.getLong(2), (assessment["fit_quality"] as? String)?.take(40))
                else result.latestVo2
                result = result.copy(shadowEvaluations = result.shadowEvaluations + if (HistoricalPersonalization.shadow(summary, owner) != null) 1 else 0,
                    evaluations = result.evaluations + if (evaluation in setOf(ReportedEvaluation.RECORDED, ReportedEvaluation.CHARACTERIZED)) 1 else 0,
                    characterized = result.characterized + if (evaluation == ReportedEvaluation.CHARACTERIZED) 1 else 0,
                    unsupported = result.unsupported + if (evaluation == ReportedEvaluation.UNSUPPORTED) 1 else 0,
                    latestVo2 = reported)
            }
        }
        return result
    }
}
