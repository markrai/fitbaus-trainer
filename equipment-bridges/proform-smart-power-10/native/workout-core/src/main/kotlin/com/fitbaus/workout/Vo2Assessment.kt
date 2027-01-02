// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import kotlin.math.abs

public data class Vo2ProfileInputs(public val ageYears: Double?, public val weightKg: Double?)

public data class Vo2TimedHr(public val second: Long, public val bpm: Double)

public data class Vo2SteadyState(
    public val firstCount: Int,
    public val secondCount: Int,
    public val firstMean: Double?,
    public val secondMean: Double?,
    public val delta: Double?,
    public val steadyBpm: Double?,
)

public data class Vo2StageWorkload(
    public val source: String,
    public val estimatorWatts: Double?,
    public val calibratedWatts: Double,
    public val measuredWattsCount: Int,
    public val measuredWattsMedian: Double?,
    public val cadenceCount: Int,
    public val cadenceMedian: Double?,
    public val cadenceInBandRatio: Double?,
    public val wattsMeasured: Boolean,
    public val cadenceMeasured: Boolean,
)

public data class Vo2AssessmentStage(
    public val id: String,
    public val status: String,
    public val steadyBpm: Double?,
    public val workload: Vo2StageWorkload?,
)

public data class Vo2StagePoint(
    public val id: String,
    public val accepted: Boolean,
    public val watts: Double?,
    public val bpm: Double?,
    public val reasons: List<String>,
) {
    public val eligible: Boolean get() = accepted && reasons.isEmpty()
}

public data class Vo2LinearFit(public val slope: Double, public val intercept: Double, public val rSquared: Double)

public data class Vo2Estimate(
    public val estimateMlKgMin: Double?,
    public val predictedHrMax: Double?,
    public val predictedMaxWatts: Double?,
    public val fit: Vo2LinearFit?,
    public val fitQuality: String?,
    public val points: List<Vo2StagePoint>,
    public val reasons: List<String>,
    public val estimatorId: String = "bike-submax-linear-hr-workload",
    public val estimatorVersion: Int = 2,
) {
    public val acceptedCount: Int get() = points.count { it.accepted }
    public val eligibleCount: Int get() = points.count { it.eligible }
}

public object Vo2Assessment {
    public fun predictedHrMax(ageYears: Double): Double = 208.0 - 0.7 * ageYears
    public fun submaxCeiling(hrMax: Double): Double = 0.85 * hrMax

    public fun steadyState(samples: List<Vo2TimedHr>, stageStart: Long, elapsed: Long): Vo2SteadyState? {
        val relative = elapsed - stageStart
        if (relative < 180) return null
        val end = stageStart + when {
            relative >= 300 -> 300
            relative >= 240 -> 240
            else -> 180
        }
        val valid = samples.filter { it.bpm in 30.0..250.0 && it.second in end - 120 until end }
        require(valid.map { it.second }.distinct().size == valid.size)
        val first = valid.filter { it.second < end - 60 }.map { it.bpm }
        val second = valid.filter { it.second >= end - 60 }.map { it.bpm }
        val a = first.takeIf { it.isNotEmpty() }?.average()
        val b = second.takeIf { it.isNotEmpty() }?.average()
        val delta = if (a != null && b != null) abs(b - a) else null
        return Vo2SteadyState(first.size, second.size, a, b, delta,
            b.takeIf { first.size >= 45 && second.size >= 45 && delta != null && delta <= 5 })
    }

    private fun positive(value: Double?): Double? = value?.takeIf { it.isFinite() && it > 0 }

    public fun classify(stage: Vo2AssessmentStage, hrMax: Double?): Vo2StagePoint {
        val reasons = mutableListOf<String>()
        val accepted = stage.status == "accepted"
        val bpm = positive(stage.steadyBpm)
        val workload = stage.workload
        val watts = positive(workload?.estimatorWatts)
        if (!accepted) reasons.add(when (stage.status) {
            "unstable_hr" -> "stage_unstable_hr"
            "insufficient_hr" -> "insufficient_stage_hr_samples"
            else -> "stage_incomplete"
        }) else if (bpm == null) reasons.add("missing_stage_hr")
        val verified = when (workload?.source) {
            "measured_watts" -> watts != null && workload.wattsMeasured &&
                workload.measuredWattsCount >= 45 && workload.measuredWattsMedian == watts
            "calibrated_at_verified_cadence" -> watts != null && workload.calibratedWatts == watts &&
                workload.cadenceMeasured && workload.cadenceCount >= 45 &&
                (workload.cadenceInBandRatio ?: 0.0) in 0.75..1.0 &&
                workload.cadenceMedian?.let { it in 65.0..75.0 } == true
            else -> false
        }
        if (!verified) {
            reasons.add("unverified_performed_workload")
            val outside = workload != null && workload.cadenceCount >= 45 &&
                ((workload.cadenceInBandRatio ?: 0.0) < 0.75 ||
                    workload.cadenceMedian?.let { it in 65.0..75.0 } != true)
            reasons.add(if (outside) "cadence_outside_verified_range" else "insufficient_workload_samples")
        }
        if (bpm != null) {
            if (bpm < 110) reasons.add("hr_below_estimator_range")
            if (hrMax != null && bpm >= submaxCeiling(hrMax)) reasons.add("hr_above_submax_ceiling")
        }
        return Vo2StagePoint(stage.id, accepted, watts, bpm, reasons)
    }

    public fun fit(points: List<Vo2StagePoint>): Vo2LinearFit? {
        val usable = points.filter { positive(it.watts) != null && positive(it.bpm) != null }
        val n = usable.size
        if (n < 2) return null
        val sumX = usable.sumOf { requireNotNull(it.watts) }
        val sumY = usable.sumOf { requireNotNull(it.bpm) }
        val sumXY = usable.sumOf { requireNotNull(it.watts) * requireNotNull(it.bpm) }
        val sumXX = usable.sumOf { requireNotNull(it.watts) * requireNotNull(it.watts) }
        val denominator = n * sumXX - sumX * sumX
        if (!denominator.isFinite() || denominator == 0.0) return null
        val slope = (n * sumXY - sumX * sumY) / denominator
        val intercept = (sumY - slope * sumX) / n
        val meanY = sumY / n
        val total = usable.sumOf { val d = requireNotNull(it.bpm) - meanY; d * d }
        val residual = usable.sumOf {
            val d = requireNotNull(it.bpm) - (slope * requireNotNull(it.watts) + intercept)
            d * d
        }
        if (total == 0.0 || !total.isFinite()) return null
        val rSquared = 1 - residual / total
        return if (listOf(slope, intercept, rSquared).all { it.isFinite() }) Vo2LinearFit(slope, intercept, rSquared) else null
    }

    public fun estimate(schemaVersion: Int, protocolId: String?, protocolVersion: Int?,
        profile: Vo2ProfileInputs, stages: List<Vo2AssessmentStage>): Vo2Estimate {
        val reasons = mutableListOf<String>()
        if (schemaVersion != 2) reasons.add("unsupported_evidence_schema")
        when {
            protocolId == null -> reasons.add("missing_protocol_evidence")
            protocolId != "bike-submax-70rpm" -> reasons.add("unsupported_protocol_id")
            protocolVersion !in setOf(2, 3) -> reasons.add("unsupported_protocol_version")
        }
        val hrMax = profile.ageYears?.takeIf { it in 10.0..100.0 }?.let(::predictedHrMax)
        return estimatePoints(profile, stages.map { classify(it, hrMax) }, reasons,
            "bike-submax-linear-hr-workload", 2)
    }

    internal fun estimateControllerReported(profile: Vo2ProfileInputs, points: List<Vo2StagePoint>): Vo2Estimate =
        estimatePoints(profile, points, emptyList(), "native-controller-submax-linear-hr-workload", 1)

    private fun estimatePoints(profile: Vo2ProfileInputs, points: List<Vo2StagePoint>,
        initialReasons: List<String>, estimatorId: String, estimatorVersion: Int): Vo2Estimate {
        val reasons = initialReasons.toMutableList()
        val age = profile.ageYears
        val mass = profile.weightKg
        if (age == null || !age.isFinite()) reasons.add("missing_profile_age")
        else if (age !in 10.0..100.0) reasons.add("invalid_profile_age")
        if (mass == null || !mass.isFinite()) reasons.add("missing_profile_weight")
        else if (mass !in 20.0..250.0) reasons.add("invalid_profile_weight")
        val hrMax = age?.takeIf { it in 10.0..100.0 }?.let(::predictedHrMax)
        val eligible = points.filter { it.eligible }
        if (points.count { it.accepted } < 3) {
            reasons.add("too_few_accepted_stages")
            reasons.addAll(points.flatMap { it.reasons })
        } else if (eligible.size < 3) {
            reasons.add("too_few_eligible_stages")
            reasons.addAll(points.flatMap { it.reasons })
        }
        if (eligible.zipWithNext().any { (a, b) -> requireNotNull(b.watts) <= requireNotNull(a.watts) })
            reasons.add("invalid_workload_progression")
        if (eligible.zipWithNext().any { (a, b) -> requireNotNull(b.bpm) <= requireNotNull(a.bpm) })
            reasons.add("invalid_hr_progression")
        fun fail(reason: String? = null, fit: Vo2LinearFit? = null, predictedWatts: Double? = null): Vo2Estimate =
            Vo2Estimate(null, hrMax, predictedWatts, fit, null, points, (reasons + listOfNotNull(reason)).distinct(),
                estimatorId, estimatorVersion)
        if (reasons.isNotEmpty()) return fail()
        val fit = fit(eligible) ?: return fail("unstable_regression")
        if (fit.slope <= 0) return fail("nonpositive_slope", fit)
        if (fit.rSquared < 0.7) return fail("unstable_regression", fit)
        val maximum = requireNotNull(hrMax)
        if (maximum !in 120.0..220.0 || maximum <= requireNotNull(eligible.last().bpm))
            return fail("invalid_extrapolation", fit)
        val watts = (maximum - fit.intercept) / fit.slope
        if (!watts.isFinite() || watts <= requireNotNull(eligible.last().watts) || watts > 800)
            return fail("invalid_extrapolation", fit, watts)
        val estimate = 10.8 * watts / requireNotNull(mass) + 7
        if (estimate !in 10.0..100.0) return fail("invalid_estimate", fit, watts)
        val quality = when {
            fit.rSquared >= 0.95 -> "high"
            fit.rSquared >= 0.85 -> "moderate"
            else -> "low"
        }
        return Vo2Estimate(estimate, maximum, watts, fit, quality, points, emptyList(), estimatorId, estimatorVersion)
    }
}
