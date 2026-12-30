// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.workout

import kotlin.math.abs

public data class SameBikeSample(
    public val second: Long,
    public val metric: WorkoutMetric,
    public val reading: WorkoutMetricReading,
)

public data class SameBikeWindow(
    public val startSecond: Long,
    public val resistance: Int,
    public val reportedWatts: Int,
    public val steadyHr: Double,
    public val actualResistance: Int = resistance,
)

public data class SameBikeDay(
    public val date: String,
    public val resistance: Int,
    public val reportedWatts: Int,
    public val heartRate: Double,
    public val actualResistance: Int = resistance,
)

public data class SameBikeTrend(
    public val resistance: Int,
    public val reportedWatts: Int,
    public val baselineHr: Double,
    public val recentHr: Double,
    public val days: List<SameBikeDay>,
    public val meaningfulChange: Boolean,
) {
    public val changeBpm: Double get() = recentHr - baselineHr
    public val algorithm: String get() = "same-bike-hr-v2"
    public val actualResistance: Int get() = days.first().actualResistance
    public val eligibleForPrescription: Boolean get() = false
}

public object SameBikeProgression {
    private const val SETTLE_SECONDS = 10
    private const val WINDOW_SECONDS = 120
    private const val MAX_DURATION = 14400L
    private const val MIN_PAIRED_PER_MINUTE = 45

    private data class Matched(
        val requestedLevel: Int,
        val actualLevel: Int,
        val rpm: Int,
        val watts: Int,
        val hr: Int?,
        val bikeGeneration: String,
        val hrGeneration: String?,
    )

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[middle - 1] + sorted[middle]) / 2 else sorted[middle]
    }

    public fun windows(duration: Long, samples: Sequence<SameBikeSample>): List<SameBikeWindow> {
        if (duration !in 430L..MAX_DURATION) return emptyList()
        val bySecond = Array(duration.toInt()) { mutableMapOf<WorkoutMetric, WorkoutMetricReading>() }
        for (sample in samples) {
            if (sample.second !in 0 until duration) continue
            val readings = bySecond[sample.second.toInt()]
            if (readings.put(sample.metric, sample.reading) != null) return emptyList()
        }
        val matched = arrayOfNulls<Matched>(duration.toInt())
        val requestedLevels = arrayOfNulls<Int>(duration.toInt())
        val actualLevels = arrayOfNulls<Int>(duration.toInt())
        var requested: WorkoutMetricReading? = null
        var actual: WorkoutMetricReading? = null
        for (i in bySecond.indices) {
            val row = bySecond[i]
            val r = row[WorkoutMetric.RESISTANCE]
            val a = row[WorkoutMetric.ACTUAL_RESISTANCE]
            if (r != null) {
                requested = r.takeIf { it.evidenceSource == WorkoutEvidenceSource.CONTROLLER_REQUESTED_LEVEL_READBACK }
                requestedLevels[i] = requested?.value
            }
            if (a != null) {
                actual = a.takeIf { it.evidenceSource == WorkoutEvidenceSource.CONTROLLER_ACTUAL_LEVEL_READBACK }
                actualLevels[i] = actual?.value
            }
            val rpm = row[WorkoutMetric.RPM] ?: continue
            val watts = row[WorkoutMetric.WATTS] ?: continue
            if (rpm.evidenceSource != WorkoutEvidenceSource.CONTROLLER_CADENCE ||
                watts.evidenceSource != WorkoutEvidenceSource.CONTROLLER_REPORTED_WATTS ||
                rpm.sourceId != watts.sourceId || rpm.receivedElapsedMs != watts.receivedElapsedMs) continue
            val generation = watts.sourceId.substringBeforeLast(':', "")
            if (generation.isEmpty() || generation.count { it == ':' } != 1) continue
            val req = requested ?: continue
            val act = actual ?: continue
            if (req.sourceId.substringBeforeLast(':', "") != generation ||
                act.sourceId.substringBeforeLast(':', "") != generation ||
                watts.receivedElapsedMs - req.receivedElapsedMs !in 0L..2500L ||
                watts.receivedElapsedMs - act.receivedElapsedMs !in 0L..2500L ||
                req.value !in 1..15 || act.value !in 1..15) continue
            val hr = row[WorkoutMetric.HR]?.takeIf {
                it.evidenceSource == WorkoutEvidenceSource.DIRECT_HR && it.value in 80..200 &&
                    abs(it.receivedElapsedMs - watts.receivedElapsedMs) <= 1000 &&
                    it.sourceId.substringBeforeLast('-', "").isNotEmpty()
            }
            matched[i] = Matched(req.value, act.value, rpm.value, watts.value, hr?.value, generation,
                hr?.sourceId?.substringBeforeLast('-'))
        }
        val result = mutableListOf<SameBikeWindow>()
        var start = 300
        while (start + SETTLE_SECONDS + WINDOW_SECONDS <= duration) {
            val from = start + SETTLE_SECONDS
            val end = from + WINDOW_SECONDS
            val usable = (start until end).mapNotNull { second -> matched[second]?.let { second to it } }
            val first = usable.firstOrNull()?.first
            val last = usable.lastOrNull()?.first
            val requestedLevel = usable.firstOrNull()?.second?.requestedLevel
            val actualLevel = usable.firstOrNull()?.second?.actualLevel
            val stable = requestedLevel != null && actualLevel != null && first != null && last != null &&
                first - start <= 2 && end - 1 - last <= 2 &&
                usable.zipWithNext().all { (a, b) -> b.first - a.first <= 3 } &&
                usable.map { it.second.bikeGeneration }.distinct().size == 1 &&
                usable.all { it.second.requestedLevel == requestedLevel && it.second.actualLevel == actualLevel &&
                    it.second.rpm in 69..71 && it.second.watts in 1..5000 } &&
                (start until end).all { i ->
                    (requestedLevels[i] == null || requestedLevels[i] == requestedLevel) &&
                        (actualLevels[i] == null || actualLevels[i] == actualLevel)
                }
            if (stable) {
                val window = usable.filter { it.first >= from }
                val left = window.filter { it.first < from + 60 && it.second.hr != null }
                val right = window.filter { it.first >= from + 60 && it.second.hr != null }
                val watts = median(window.map { it.second.watts.toDouble() })
                if (left.size >= MIN_PAIRED_PER_MINUTE && right.size >= MIN_PAIRED_PER_MINUTE &&
                    (left + right).map { it.second.hrGeneration }.distinct().size == 1 &&
                    median(window.map { it.second.rpm.toDouble() }) == 70.0 &&
                    watts % 1.0 == 0.0 && window.all { abs(it.second.watts - watts) <= 3 }) {
                    val a = left.map { requireNotNull(it.second.hr).toDouble() }
                    val b = right.map { requireNotNull(it.second.hr).toDouble() }
                    if (abs(a.average() - b.average()) <= 5 &&
                        (a + b).let { it.maxOrNull()!! - it.minOrNull()!! <= 20 }) {
                        result.add(SameBikeWindow(from.toLong(), requireNotNull(requestedLevel), watts.toInt(),
                            b.average(), requireNotNull(actualLevel)))
                        start = end
                        continue
                    }
                }
            }
            start += 10
        }
        return result
    }

    public fun day(date: String, windows: List<SameBikeWindow>): List<SameBikeDay> =
        windows.groupBy { Triple(it.resistance, it.actualResistance, it.reportedWatts) }.map { (key, values) ->
            SameBikeDay(date, key.first, key.third, median(values.map { it.steadyHr }), key.second)
        }

    public fun trend(days: List<SameBikeDay>): SameBikeTrend? {
        val cohorts = days.groupBy { Triple(it.resistance, it.actualResistance, it.reportedWatts) }.mapNotNull { (key, rows) ->
            val unique = rows.groupBy { it.date }.map { (date, entries) ->
                SameBikeDay(date, key.first, key.third, median(entries.map { it.heartRate }), key.second)
            }.sortedBy { it.date }
            if (unique.size < 6) null else unique
        }.sortedWith(compareBy<List<SameBikeDay>> { it[5].date }
            .thenBy { it.first().resistance }.thenBy { it.first().reportedWatts }.thenBy { it.first().actualResistance })
        val selected = cohorts.firstOrNull() ?: return null
        val initial = selected.take(3).map { it.heartRate }
        val recent = selected.takeLast(3).map { it.heartRate }
        val baseline = median(initial)
        val current = median(recent)
        val noise = maxOf(median(initial.map { abs(it - baseline) }), median(recent.map { abs(it - current) }))
        val separated = recent.maxOrNull()!! < initial.minOrNull()!! || recent.minOrNull()!! > initial.maxOrNull()!!
        return SameBikeTrend(selected.first().resistance, selected.first().reportedWatts, baseline, current,
            selected, separated && abs(current - baseline) >= maxOf(5.0, 2 * noise))
    }
}
