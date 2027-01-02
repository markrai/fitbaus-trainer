// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import kotlin.math.abs

public data class NativeVo2Level(public val resistance: Int, public val nominalWatts: Double)

public enum class NativeVo2Phase { WARMUP, WORK, COOLDOWN, COMPLETE }

public data class NativeVo2Frame(
    public val activeSecond: Long,
    public val nowElapsedMs: Long,
    public val continuity: String,
    public val controllerReady: Boolean,
    public val hr: WorkoutMetricReading?,
    public val rpm: WorkoutMetricReading?,
    public val watts: WorkoutMetricReading?,
    public val resistance: WorkoutMetricReading?,
)

public data class NativeVo2StageResult(
    public val id: String,
    public val level: NativeVo2Level,
    public val startSecond: Long,
    public val endSecond: Long,
    public val firstCount: Int,
    public val secondCount: Int,
    public val firstHr: Double?,
    public val secondHr: Double?,
    public val reportedWatts: Double?,
    public val cadenceMedian: Double?,
    public val cadenceInBandRatio: Double?,
    public val point: Vo2StagePoint,
) {
    public val workloadSource: String get() = "controller_reported_watts"
}

public data class NativeVo2View(
    public val phase: NativeVo2Phase,
    public val targetResistance: Int?,
    public val targetCadence: Int?,
    public val phaseStartSecond: Long,
    public val phaseEndSecond: Long,
    public val stages: List<NativeVo2StageResult>,
    public val termination: String?,
    public val estimate: Vo2Estimate?,
) {
    public val protocolId: String get() = "native-controller-submax-70rpm"
    public val protocolVersion: Int get() = 1
}

public class NativeVo2Protocol(
    private val profile: Vo2ProfileInputs,
    levels: List<NativeVo2Level>,
    private val continuity: String,
) {
    private data class PairSample(val second: Long, val hr: Double, val rpm: Double, val watts: Double)

    private val ladder = levels.sortedBy { it.resistance }
    private val warmup = ladder.first()
    private val hrMax = Vo2Assessment.predictedHrMax(requireNotNull(profile.ageYears))
    private val hard = Vo2Assessment.submaxCeiling(hrMax)
    private val planning = hard - 12
    private val stages = mutableListOf<NativeVo2StageResult>()
    private val samples = mutableListOf<PairSample>()
    private val usedHr = hashSetOf<String>()
    private val usedBike = hashSetOf<String>()
    private var phase = NativeVo2Phase.WARMUP
    private var level = warmup
    private var phaseStart = 0L
    private var phaseEnd = 300L
    private var lastSecond = -1L
    private var lastElapsed: Long? = null
    private var termination: String? = null
    private var result: Vo2Estimate? = null

    init {
        require(requireNotNull(profile.ageYears) in 10.0..100.0 &&
            requireNotNull(profile.weightKg) in 20.0..250.0 && hrMax in 120.0..220.0)
        require(continuity.isNotBlank() && ladder.size in 4..10 &&
            ladder.all { it.resistance in 1..10 && it.nominalWatts in 1.0..600.0 } &&
            ladder.zipWithNext().all { (a, b) -> b.resistance > a.resistance && b.nominalWatts > a.nominalWatts })
    }

    public fun view(): NativeVo2View = NativeVo2View(phase,
        if (phase == NativeVo2Phase.COMPLETE) null else level.resistance,
        if (phase == NativeVo2Phase.COMPLETE) null else 70,
        phaseStart, phaseEnd, stages.toList(), termination, result)

    public fun stop(reason: String = "user_cancelled"): NativeVo2View {
        require(reason in setOf("user_cancelled", "early_cooldown", "interrupted", "controller_lost", "hr_lost"))
        if (phase == NativeVo2Phase.WARMUP || phase == NativeVo2Phase.WORK) {
            cooldown(lastSecond.coerceAtLeast(0), reason)
        }
        return view()
    }

    public fun advance(frame: NativeVo2Frame): NativeVo2View {
        if (phase == NativeVo2Phase.COMPLETE) return view()
        val second = frame.activeSecond
        val previous = lastElapsed
        if (second < 0 || second > 1800 || frame.nowElapsedMs < 0 || second < lastSecond ||
            previous != null && frame.nowElapsedMs < previous) {
            if (phase != NativeVo2Phase.COOLDOWN) cooldown(lastSecond.coerceAtLeast(0), "interrupted")
            return view()
        }
        if (phase == NativeVo2Phase.COOLDOWN) {
            if (second >= phaseEnd) phase = NativeVo2Phase.COMPLETE
            return view()
        }
        if (frame.continuity != continuity || !frame.controllerReady ||
            lastSecond < 0 && second > 1 ||
            lastSecond >= 0 && second - lastSecond > 5 ||
            previous != null && frame.nowElapsedMs - previous > 5000) {
            cooldown(lastSecond.coerceAtLeast(0), if (!frame.controllerReady) "controller_lost" else "interrupted")
            return view()
        }
        lastElapsed = frame.nowElapsedMs
        lastSecond = second
        val hr = frame.hr?.takeIf { fresh(it, WorkoutEvidenceSource.DIRECT_HR, frame.nowElapsedMs) &&
            it.value in 30..250 }
        if (hr == null) {
            cooldown(second, "hr_lost")
            return view()
        }
        if (hr.value >= hard) {
            cooldown(second, "submax_hr_ceiling")
            return view()
        }
        if (phase == NativeVo2Phase.WARMUP) {
            if (second >= phaseEnd) {
                if (hr.value > planning - 10) cooldown(second, "insufficient_hr_headroom")
                else nextStage(second, hr.value.toDouble())
            }
            return view()
        }
        if (second >= phaseEnd) {
            val stage = evaluate(phaseEnd)
            if (stage.point.accepted || phaseEnd - phaseStart >= 300) {
                stages.add(stage)
                if (stage.point.eligible && stages.count { it.point.eligible } >= 3) {
                    val estimate = Vo2Assessment.estimateControllerReported(profile, stages.map { it.point })
                    if (estimate.estimateMlKgMin != null) {
                        result = estimate
                        cooldown(second, "protocol_complete")
                    } else {
                        result = estimate
                        cooldown(second, "invalid_fit")
                    }
                } else if (!stage.point.accepted ||
                    stage.point.reasons.any { it != "hr_below_estimator_range" }) {
                    cooldown(second, "insufficient_stage_evidence")
                } else if (stages.size >= 4) {
                    cooldown(second, "stage_limit_reached")
                } else nextStage(second, hr.value.toDouble())
            } else phaseEnd += 60
            if (phase != NativeVo2Phase.WORK) return view()
        }
        val rpm = frame.rpm ?: return view()
        val watts = frame.watts ?: return view()
        val resistance = frame.resistance ?: return view()
        if (!fresh(rpm, WorkoutEvidenceSource.CONTROLLER_CADENCE, frame.nowElapsedMs) ||
            !fresh(watts, WorkoutEvidenceSource.CONTROLLER_REPORTED_WATTS, frame.nowElapsedMs) ||
            !fresh(resistance, WorkoutEvidenceSource.CONTROLLER_REQUESTED_LEVEL_READBACK, frame.nowElapsedMs) ||
            rpm.sourceId != watts.sourceId || rpm.receivedElapsedMs != watts.receivedElapsedMs ||
            abs(hr.receivedElapsedMs - watts.receivedElapsedMs) > 1500 ||
            rpm.value !in 45..120 || watts.value !in 1..600 || resistance.value != level.resistance ||
            samples.lastOrNull()?.second == second || hr.sourceId in usedHr || watts.sourceId in usedBike) return view()
        usedHr.add(hr.sourceId)
        usedBike.add(watts.sourceId)
        samples.add(PairSample(second, hr.value.toDouble(), rpm.value.toDouble(), watts.value.toDouble()))
        return view()
    }

    private fun fresh(reading: WorkoutMetricReading, source: WorkoutEvidenceSource, now: Long): Boolean =
        reading.evidenceSource == source && reading.sourceId.isNotBlank() &&
            reading.receivedElapsedMs >= 0 && now - reading.receivedElapsedMs in 0L..2500L

    private fun median(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        return (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2
    }

    private fun evaluate(end: Long): NativeVo2StageResult {
        val rows = samples.filter { it.second in end - 120 until end }
        val first = rows.filter { it.second < end - 60 }
        val second = rows.filter { it.second >= end - 60 }
        val a = first.takeIf { it.isNotEmpty() }?.map { it.hr }?.average()
        val b = second.takeIf { it.isNotEmpty() }?.map { it.hr }?.average()
        val watts = median(rows.map { it.watts })
        val cadence = median(rows.map { it.rpm })
        val ratio = rows.takeIf { it.isNotEmpty() }?.let { r -> r.count { it.rpm in 65.0..75.0 }.toDouble() / r.size }
        val reasons = mutableListOf<String>()
        val hrStable = first.size >= 45 && second.size >= 45 &&
            a != null && b != null && abs(a - b) <= 5
        if (!hrStable) reasons.add(if (first.size < 45 || second.size < 45) "insufficient_stage_hr_samples" else "stage_unstable_hr")
        if (rows.isEmpty() || rows.first().second > end - 115 || rows.last().second < end - 5 ||
            rows.zipWithNext().any { (x, y) -> y.second - x.second > 5 }) reasons.add("unverified_continuity")
        if (cadence == null || cadence !in 65.0..75.0 || ratio == null || ratio < 0.75)
            reasons.add("cadence_outside_verified_range")
        if (watts == null || rows.count { abs(it.watts - watts) <= maxOf(5.0, watts * 0.10) } < rows.size * 0.90)
            reasons.add("unstable_controller_workload")
        val accepted = reasons.isEmpty()
        if (b != null && b < 110) reasons.add("hr_below_estimator_range")
        if (b != null && b >= hard) reasons.add("hr_above_submax_ceiling")
        val id = "native-stage:" + (stages.size + 1)
        return NativeVo2StageResult(id, level, phaseStart, end, first.size, second.size, a, b,
            watts, cadence, ratio, Vo2StagePoint(id, accepted, watts, b.takeIf { hrStable }, reasons.toList()))
    }

    private fun nextStage(second: Long, liveHr: Double) {
        val last = stages.lastOrNull()
        val eligible = stages.filter { it.point.eligible }
        val base = last?.level ?: warmup
        val candidates = ladder.filter { it.resistance > base.resistance &&
            it.nominalWatts - base.nominalWatts in 5.0..25.0 }
        if (candidates.isEmpty()) {
            cooldown(second, "workload_bounds_exhausted")
            return
        }
        if (liveHr >= planning) {
            cooldown(second, "insufficient_hr_headroom")
            return
        }
        val chosen = if (eligible.size >= 2) {
            val line = Vo2Assessment.fit(eligible.map {
                it.point.copy(watts = it.level.nominalWatts)
            })
            if (line == null || line.slope <= 0 ||
                eligible.zipWithNext().any { (a, b) ->
                    requireNotNull(b.reportedWatts) <= requireNotNull(a.reportedWatts) ||
                        requireNotNull(b.point.bpm) <= requireNotNull(a.point.bpm)
                }) {
                cooldown(second, "invalid_fit")
                return
            }
            candidates.filter {
                val predicted = line.slope * it.nominalWatts + line.intercept
                predicted >= 110 && predicted < planning
            }.minWithOrNull(compareBy<NativeVo2Level> { abs(it.nominalWatts - (base.nominalWatts + 20)) }
                .thenBy { it.nominalWatts })
        } else {
            if (liveHr > planning - 10 || last?.point?.bpm?.let { it > planning - 10 } == true) {
                cooldown(second, "insufficient_hr_headroom")
                return
            }
            val target = base.nominalWatts + if (last == null || eligible.size == 1) 5 else 15
            candidates.minWithOrNull(compareBy<NativeVo2Level> { abs(it.nominalWatts - target) }.thenBy { it.nominalWatts })
        }
        if (chosen == null) {
            cooldown(second, "insufficient_hr_headroom")
            return
        }
        phase = NativeVo2Phase.WORK
        level = chosen
        phaseStart = second
        phaseEnd = second + 180
        samples.clear()
    }

    private fun cooldown(second: Long, reason: String) {
        if (phase == NativeVo2Phase.WORK && samples.isNotEmpty() &&
            stages.lastOrNull()?.startSecond != phaseStart) {
            val partial = evaluate(second)
            stages.add(partial.copy(point = partial.point.copy(accepted = false,
                reasons = (partial.point.reasons + "stage_incomplete").distinct())))
        }
        if (reason != "protocol_complete" && reason != "invalid_fit") result = null
        termination = reason
        phase = NativeVo2Phase.COOLDOWN
        level = warmup
        phaseStart = second
        phaseEnd = minOf(1800L, second + 300)
        samples.clear()
    }

    public companion object {
        public fun proFormNominalLevels(): List<NativeVo2Level> =
            listOf(66, 69, 70, 78, 82, 86, 97, 108, 114, 123).mapIndexed { index, watts ->
                NativeVo2Level(index + 1, watts.toDouble())
            }
    }
}
