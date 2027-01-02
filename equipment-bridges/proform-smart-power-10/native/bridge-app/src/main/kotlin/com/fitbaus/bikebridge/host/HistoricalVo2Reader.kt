// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.Vo2Assessment
import com.fitbaus.workout.Vo2AssessmentStage
import com.fitbaus.workout.Vo2ProfileInputs
import com.fitbaus.workout.Vo2StageWorkload
import kotlin.math.abs

internal data class HistoricalVo2Replay(val message: String, val status: Vo2ReplayStatus)

internal object HistoricalVo2Reader {
    private fun finite(value: Any?): Double? = (value as? Number)?.toDouble()?.takeIf { it.isFinite() }

    private fun count(value: Any?): Int {
        val n = finite(value)
        historyRequire(n != null && n in 0.0..86400.0 && n % 1.0 == 0.0, "Invalid VO2 count")
        return requireNotNull(n).toInt()
    }

    private fun close(a: Double?, b: Double?): Boolean =
        if (a == null || b == null) a == b else abs(a - b) <= 1e-7 * maxOf(1.0, abs(a), abs(b))

    fun replay(summary: Map<*, *>): HistoricalVo2Replay? {
        if (summary["vo2_assessment"] == null) return null
        return try {
            val recorded = summary["vo2_assessment"].historyObject()
            val evidence = summary["vo2_evidence"].historyObject()
            val protocol = evidence["protocol"].historyObject()
            val snapshot = recorded["input_snapshot"].historyObject()
            if (recorded["schema_version"] != 2L || recorded["estimator_version"] != 2L ||
                recorded["estimator_id"] != "bike-submax-linear-hr-workload" ||
                evidence["schema_version"] != 2L || protocol["protocol_id"] != "bike-submax-70rpm" ||
                protocol["protocol_version"] !in setOf(2L, 3L) ||
                snapshot["protocol_id"] != protocol["protocol_id"] ||
                snapshot["protocol_version"] != protocol["protocol_version"]) {
                return HistoricalVo2Replay("Historical VO₂ replay: unsupported estimator/protocol pairing; original report retained.",
                    Vo2ReplayStatus.UNSUPPORTED)
            }
            val duration = count(evidence["active_duration_sec"])
            val stageRows = protocol["stages"].historyArray()
            historyRequire(protocol["prescribed_cadence_rpm"] == 70L && stageRows.size <= 12, "Invalid stage envelope")
            val ids = hashSetOf<String>()
            var previousEnd = 0
            val stages = stageRows.map {
                val row = it.historyObject()
                val id = row["stage_id"].historyString()
                val start = count(row["active_start_sec"])
                val end = count(row["active_end_sec"])
                val status = row["status"].historyString()
                val actual = count(row["actual_duration_sec"])
                historyRequire(ids.add(id) && id.length <= 256 && start >= previousEnd && end >= start &&
                    end <= duration && actual == end - start && count(row["nominal_duration_sec"]) == 180 &&
                    status in setOf("accepted", "unstable_hr", "insufficient_hr", "incomplete") &&
                    (status != "accepted" || actual in 180..300), "Invalid stage bounds")
                previousEnd = end
                val hr = row["hr"] as? Map<*, *>
                val steady = finite(hr?.get("steady_state_bpm"))
                if (status == "accepted") {
                    val first = finite(hr?.get("minute_2_mean_bpm"))
                    val second = finite(hr?.get("minute_3_mean_bpm"))
                    historyRequire(first != null && second != null && first in 30.0..250.0 &&
                        second in 30.0..250.0 && abs(first - second) <= 5 && close(steady, second) &&
                        close(finite(hr?.get("final_two_window_delta_bpm")), abs(first - second)) &&
                        count(hr?.get("sample_count")) >= 90, "Invalid accepted HR stage")
                }
                val work = row["workload"] as? Map<*, *>
                val workload = work?.let { w ->
                    val source = w["source"].historyString()
                    val calibrated = finite(w["calibrated_watts_at_70rpm"])
                    historyRequire(source in setOf("measured_watts", "calibrated_at_verified_cadence", "prescribed_only") &&
                        calibrated != null && calibrated > 0 && close(calibrated, finite(row["calibrated_watts_at_70rpm"])) &&
                        w["watts_measured"] is Boolean && w["cadence_measured"] is Boolean, "Invalid workload")
                    Vo2StageWorkload(source, finite(w["estimator_watts"]), requireNotNull(calibrated),
                        count(w["measured_watts_sample_count"]), finite(w["measured_watts_median"]),
                        count(w["measured_cadence_sample_count"]), finite(w["measured_cadence_median_rpm"]),
                        finite(w["cadence_in_band_ratio"]), w["watts_measured"] == true, w["cadence_measured"] == true)
                }
                Vo2AssessmentStage(id, status, steady, workload)
            }
            val profile = Vo2ProfileInputs(finite(snapshot["age_years"]), finite(snapshot["weight_kg"]))
            val result = Vo2Assessment.estimate(2, "bike-submax-70rpm",
                (protocol["protocol_version"] as Long).toInt(), profile, stages)
            val expectedStatus = if (result.estimateMlKgMin == null) "insufficient_evidence" else "estimated"
            val diagnostics = recorded["diagnostics"].historyObject()
            val recordedReasons = recorded["reason_codes"].historyArray().toSet()
            val recordedIds = recorded["stages_used"].historyArray()
            val matches = recorded["status"] == expectedStatus &&
                count(recorded["accepted_stage_count"]) == result.acceptedCount &&
                count(recorded["eligible_stage_count"]) == result.eligibleCount &&
                recordedIds == result.points.filter { it.eligible }.map { it.id } &&
                recordedReasons == result.reasons.toSet() &&
                close(finite(recorded["estimate_ml_kg_min"]), result.estimateMlKgMin) &&
                recorded["fit_quality"] == result.fitQuality &&
                close(finite(diagnostics["slope"]), result.fit?.slope) &&
                close(finite(diagnostics["intercept"]), result.fit?.intercept) &&
                close(finite(diagnostics["r_squared"]), result.fit?.rSquared) &&
                close(finite(diagnostics["predicted_max_watts"]), result.predictedMaxWatts)
            HistoricalVo2Replay(if (matches)
                "Historical VO₂ replay: estimator agrees with the retained stage evidence and frozen profile. Raw workload and physical calibration remain unverified."
            else "Historical VO₂ replay: result differs from retained report under native evidence checks. No calibration promoted.",
                if (matches) Vo2ReplayStatus.AGREES else Vo2ReplayStatus.DIFFERS)
        } catch (_: HistoryFormatException) {
            HistoricalVo2Replay("Historical VO₂ replay: missing or inconsistent evidence; original report retained.",
                Vo2ReplayStatus.INCONSISTENT)
        }
    }
}
