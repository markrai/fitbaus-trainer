// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.WorkoutMetric
import java.text.DateFormat
import java.util.Date
import java.util.Locale

internal object HistoryPresentation {
    fun duration(ms: Long?): String {
        if (ms == null) return "Unknown"
        val s = ms / 1000
        return String.format(Locale.US, "%02d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    }

    fun date(ms: Long?): String = ms?.let { DateFormat.getDateTimeInstance().format(Date(it)) } ?: "Unknown date"

    fun number(value: Double?): String =
        value?.takeIf { it.isFinite() }?.let { String.format(Locale.US, "%.1f", it) } ?: "Unknown"

    fun label(value: String?): String = value?.takeIf { it.isNotBlank() }
        ?.replace('_', ' ')?.replaceFirstChar { it.uppercaseChar() } ?: "Unknown"

    fun zone(summary: Map<*, *>): String {
        val zone = (summary["primary_zone"] as? Number)?.toDouble()
        return if (zone != null && zone in 1.0..5.0 && zone % 1.0 == 0.0) zone.toInt().toString() else "Unknown"
    }

    fun warnings(flags: Long): List<String> {
        val messages = listOf(
            HistoryQuality.UNVERIFIED_ZONES to "Reported HR zones are not supported by valid heart-rate evidence.",
            HistoryQuality.NO_VALID_HR to "No valid heart-rate evidence.",
            HistoryQuality.INVALID_HR to "Some HR readings are invalid or missing.",
            HistoryQuality.OUTSIDE_DURATION to "Some observations fall outside the recorded workout.",
            HistoryQuality.INVALID_TIMING to "Workout timing is inconsistent or unavailable.",
            HistoryQuality.LONG_SESSION to "Unusually long recorded session.",
            HistoryQuality.UNKNOWN_ATHLETE to "Original athlete identity unknown.",
            HistoryQuality.UNKNOWN_ACTIVE_TIME to "Active duration unknown.",
            HistoryQuality.UNAVAILABLE_BIKE to "Some bike observations are stale or unavailable.",
            HistoryQuality.INCOMPLETE_EVIDENCE to "Source declares incomplete evidence.",
            HistoryQuality.ATHLETE_MISMATCH to "Some bike observations have a different athlete identity.",
            HistoryQuality.OVERLAPPING_SESSION to "Overlaps another historical workout.",
        )
        return messages.filter { flags and it.first != 0L }.map { it.second }
    }

    fun reportedVo2(summary: Map<*, *>): String? {
        val result = summary["vo2_assessment"] as? Map<*, *> ?: return null
        val estimate = (result["estimate_ml_kg_min"] as? Number)?.toDouble()
        return if (result["status"] == "estimated" && estimate != null && estimate.isFinite() && estimate > 0)
            "Reported VO₂ estimate: ${number(estimate)} mL/kg/min"
        else "Reported VO₂ assessment: ${label(result["status"] as? String)}"
    }

    fun importedSummarySubtitle(summary: Map<*, *>): String = buildList {
        add("Reported zone ${zone(summary)}")
        add("Stress: ${label(summary["stress_profile"] as? String)}")
        reportedVo2(summary)?.let { add(it) }
    }.joinToString(" · ")

    fun observationLabel(metric: WorkoutMetric, value: Double): String {
        val formatted = if (value % 1.0 == 0.0) String.format(Locale.US, "%.0f", value) else number(value)
        return when (metric) {
            WorkoutMetric.HR -> "$formatted BPM"
            WorkoutMetric.RPM -> "$formatted RPM"
            WorkoutMetric.WATTS -> "$formatted W"
            WorkoutMetric.RESISTANCE, WorkoutMetric.ACTUAL_RESISTANCE -> "R$formatted"
        }
    }

    fun averageLabel(plot: HistoryPlot): String =
        plot.mean?.let { "Average: ${observationLabel(plot.metric, it)}" } ?: "Unavailable"

    fun metricLabel(metric: WorkoutMetric): String = when (metric) {
        WorkoutMetric.HR -> "Heart rate (BPM)"
        WorkoutMetric.RPM -> "Cadence (RPM)"
        WorkoutMetric.WATTS -> "Reported power (W)"
        WorkoutMetric.RESISTANCE -> "Resistance level readback"
        WorkoutMetric.ACTUAL_RESISTANCE -> "Actual resistance readback"
    }
}

internal data class HistoryPoint(val index: Int, val low: Double, val high: Double, val mean: Double)
internal data class HistoryExtreme(val second: Long, val value: Double)
internal data class HistoryPlot(val metric: WorkoutMetric, val durationSec: Long, val bucketSeconds: Long,
    val points: List<HistoryPoint>, val count: Long, val mean: Double?, val min: Double?, val max: Double?,
    val trace: Boolean = false, val minimum: HistoryExtreme? = null, val maximum: HistoryExtreme? = null) {
    fun labeledExtrema(): List<HistoryExtreme> = buildList {
        maximum?.let { add(it) }
        if (metric == WorkoutMetric.HR && minimum?.value != maximum?.value) minimum?.let { add(it) }
    }
}

internal class HistoryPlotBuilder(private val metric: WorkoutMetric, private val durationSec: Long) {
    private val bucketSeconds = (durationSec / 180 + if (durationSec % 180 == 0L) 0 else 1).coerceAtLeast(1)
    private data class Bucket(var count: Long = 0, var sum: Double = 0.0,
        var low: Double = Double.POSITIVE_INFINITY, var high: Double = Double.NEGATIVE_INFINITY)
    private val buckets = sortedMapOf<Int, Bucket>()
    private var count = 0L
    private var sum = 0.0
    private var min = Double.POSITIVE_INFINITY
    private var max = Double.NEGATIVE_INFINITY
    private var minimum: HistoryExtreme? = null
    private var maximum: HistoryExtreme? = null

    fun add(second: Long, value: Double) {
        if (second < 0 || second >= durationSec || !value.isFinite()) return
        val range = when (metric) {
            WorkoutMetric.HR -> 30.0..250.0
            WorkoutMetric.RPM -> 0.0..250.0
            WorkoutMetric.WATTS -> 0.0..5000.0
            WorkoutMetric.RESISTANCE -> 0.0..255.0
            WorkoutMetric.ACTUAL_RESISTANCE -> 0.0..22.0
        }
        if (value !in range) return
        val bucket = buckets.getOrPut((second / bucketSeconds).toInt()) { Bucket() }
        bucket.count++
        bucket.sum += value
        bucket.low = minOf(bucket.low, value)
        bucket.high = maxOf(bucket.high, value)
        count++
        sum += value
        if (value < min || (value == min && second < requireNotNull(minimum).second)) {
            min = value
            minimum = HistoryExtreme(second, value)
        }
        if (value > max || (value == max && second < requireNotNull(maximum).second)) {
            max = value
            maximum = HistoryExtreme(second, value)
        }
    }

    fun result(trace: Boolean = false): HistoryPlot = HistoryPlot(metric, durationSec, bucketSeconds,
        buckets.map { (index, b) -> HistoryPoint(index, b.low, b.high, b.sum / b.count) },
        count, if (count == 0L) null else sum / count, min.takeIf { count > 0 }, max.takeIf { count > 0 }, trace, minimum, maximum)
}

internal data class HistoryListRow(val listing: UnifiedHistoryListing, val subtitle: String)

internal data class HistoryDetail(val listing: UnifiedHistoryListing, val lines: List<String>,
    val warnings: List<String>, val plots: List<HistoryPlot>, val originalJson: String?,
    val recovery: HistoryRecovery? = null)
