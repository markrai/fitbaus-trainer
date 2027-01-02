// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.floor

internal data class HistoricalTrainingRide(
    val date: LocalDate,
    val activeMinutes: Double?,
    val reportedMinutes: Double?,
    val zones: List<Double>?,
)

internal data class HistoricalWeek(val date: LocalDate, val active: Double, val reported: Double, val rides: Int,
    val trainingDays: Int = 0, val longestActive: Double? = null)
internal data class HistoricalPoint(val date: LocalDate, val value: Double)
internal data class HistoricalSeries(val context: String, val points: List<HistoricalPoint>)
internal data class HistoricalLoad(val second: Long, val rpm: Double, val resistance: Int, val watts: Double)
internal data class HistoricalWindow(val date: LocalDate, val machine: String, val resistance: Int,
    val watts: Double, val hr: Double, val drift: Double? = null, val actualResistance: Int? = null)

internal data class HistoricalProgression(
    val rides: Int,
    val weeks: List<HistoricalWeek>,
    val zoneMinutes: List<Double>,
    val zoneRides: Int,
    val hrAtLoad: HistoricalSeries?,
    val loadAtHr: HistoricalSeries?,
    val drift: HistoricalSeries?,
    val recovery: Map<String, List<HistoricalPoint>>,
    val matchedWindows: Int,
    val reasons: Map<String, Int>,
    val detailed: Boolean,
    val nativeRides: Int = 0,
    val importedRides: Int = 0,
    val observed: ObservedBands = ObservedBands(),
    val aerobic: AerobicPilot = AerobicPilot(),
    val hrv: HrvProgression = HrvProgression(),
    val vo2: Vo2Progression = Vo2Progression(),
)

internal object HistoricalProgressionPolicy {
    const val algorithm = "training-description-v4"
    private val UNSAFE_TIMING = HistoryQuality.INVALID_TIMING or HistoryQuality.LONG_SESSION or
        HistoryQuality.OVERLAPPING_SESSION

    fun date(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atOffset(ZoneOffset.UTC).toLocalDate()

    fun training(start: Long?, end: Long?, activeMs: Long?, reported: Double?, flags: Long,
        summary: Map<*, *>): HistoricalTrainingRide? {
        if (start == null || end == null || start < 0 || end <= start || end - start >= 10_800_000 ||
            flags and UNSAFE_TIMING != 0L) return null
        val wallMinutes = (end - start) / 60000.0
        val active = activeMs?.let {
            if (it <= 0 || it > end - start) return null
            it / 60000.0
        }
        val fallback = if (active == null) reported?.takeIf {
            it.isFinite() && it > 0 && it < 180 && it <= wallMinutes + 0.05
        } else null
        if (active == null && fallback == null) return null
        val zones = summary["zone_minutes"] as? Map<*, *>
        val values = (1..5).map { (zones?.get("z$it") as? Number)?.toDouble() }
        val verified = if (flags and (HistoryQuality.UNVERIFIED_ZONES or HistoryQuality.NO_VALID_HR or
                HistoryQuality.INCOMPLETE_EVIDENCE) == 0L &&
            values.all { it != null && it.isFinite() && it >= 0 }) {
            val minutes = values.filterNotNull()
            minutes.takeIf { it.sum() > 0 && it.sum() <= (active ?: requireNotNull(fallback)) + 0.05 }
        } else null
        return HistoricalTrainingRide(date(start), active, fallback, verified)
    }

    fun nativeTraining(start: Long, end: Long, active: Long, paused: Long): HistoricalTrainingRide? {
        if (start < 0 || end <= start || active <= 0 || paused < 0 ||
            active > end - start + 5000 || paused > end - start + 5000 - active) return null
        return HistoricalTrainingRide(date(start), active / 60000.0, null, null)
    }

    fun weeks(rides: List<HistoricalTrainingRide>): List<HistoricalWeek> =
        rides.groupBy { it.date.minusDays((it.date.dayOfWeek.value - 1).toLong()) }.toSortedMap().map { (date, rows) ->
            HistoricalWeek(date, rows.sumOf { it.activeMinutes ?: 0.0 },
                rows.sumOf { it.reportedMinutes ?: 0.0 }, rows.size, rows.map { it.date }.distinct().size,
                rows.mapNotNull { it.activeMinutes }.maxOrNull())
        }

    fun machine(summary: Map<*, *>, session: String): String? {
        HistoricalPassiveEvidence.reportedMachine(summary, session)?.let { return "$it · frozen selection" }
        if (summary.containsKey("execution_provenance")) return null
        val version = summary["machine_profile_version"] as? Long ?: return null
        if (summary["machine_id"] != "proform-smart-power-10" || version <= 0) return null
        return "ProForm profile $version · legacy selection"
    }

    fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        return (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2
    }

    fun load(row: Map<*, *>, session: String, owner: String, second: Long, started: Long, ended: Long): Pair<String, HistoricalLoad>? {
        val sample = row["sample"] as? Map<*, *> ?: return null
        if (row["session_id"] != session || row["athlete_id"] != owner || row["active_sec"] != second ||
            sample["schemaVersion"] != 1L || sample["athleteId"] != owner || sample["sessionId"] != session ||
            sample["activeSec"] != second || sample["availability"] != "fresh") return null
        val source = (sample["sourceSampleId"] as? String)?.takeIf { it.isNotBlank() && it.length <= 256 } ?: return null
        val observed = HistoryQuality.instant(sample["observedAt"]) ?: return null
        if (observed !in started until ended) return null
        val freshness = HistoryQuality.nonnegative(sample["freshnessMs"])?.takeIf { it <= 2500 } ?: return null
        fun metric(key: String, label: String): Double? {
            val field = sample[key] as? Map<*, *> ?: return null
            if (field["source"] != label || HistoryQuality.nonnegative(field["freshnessMs"]) != freshness) return null
            return HistoryQuality.nonnegative(field["value"])
        }
        val rpm = metric("cadenceRpm", "measured")?.takeIf { it in 0.0..300.0 } ?: return null
        val resistance = metric("observedResistance", "observed")?.takeIf { it in 0.0..22.0 && it % 1 == 0.0 } ?: return null
        val watts = metric("watts", "measured_watts")?.takeIf { it in 0.0..5000.0 } ?: return null
        return source to HistoricalLoad(second, rpm, resistance.toInt(), watts)
    }

    fun windows(date: LocalDate, machine: String, duration: Long, hr: Map<Long, Double>,
        load: Map<Long, HistoricalLoad>): List<HistoricalWindow> {
        if (duration !in 370L..10799L || load.size < 53 || hr.size < 46) return emptyList()
        val result = mutableListOf<HistoricalWindow>()
        fun block(start: Long, length: Int): List<HistoricalLoad>? {
            val end = start + length
            val rows = (start until end).mapNotNull { load[it] }
            if (rows.size < length * 0.75 || rows.first().second - start > 2 ||
                end - 1 - rows.last().second > 2 || rows.zipWithNext().any { (a,b) -> b.second - a.second > 3 }) return null
            if (rows.any { it.resistance != rows.first().resistance || it.resistance !in 1..15 ||
                    it.rpm !in 69.0..71.0 || it.watts !in 30.0..600.0 }) return null
            val watts = median(rows.map { it.watts })
            if (median(rows.map { it.rpm }) != 70.0 || rows.any { abs(it.watts - watts) > 3 }) return null
            return rows
        }
        fun paired(rows: List<HistoricalLoad>, start: Long, length: Int): List<Double>? {
            val paired = rows.filter { it.second in start until start + length }.mapNotNull { row ->
                hr[row.second]?.takeIf { bpm -> bpm in 80.0..200.0 }?.let { row.second to it }
            }
            if (paired.size < length * 0.75 || paired.first().first - start > 5 ||
                start + length - 1 - paired.last().first > 5 ||
                paired.zipWithNext().any { (a, b) -> b.first - a.first > 6 }) return null
            if (length >= 60 && (start until start + length step 60).any { minute ->
                    paired.count { it.first in minute until minOf(minute + 60, start + length) } < 45
                }) return null
            return paired.map { it.second }
        }
        var start = 300L
        while (start + 70 <= duration) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val rows = block(start, 70)
            if (rows != null) {
                val first = paired(rows, start + 10, 30)
                val last = paired(rows, start + 40, 30)
                val observed = rows.filter { it.second >= start + 10 }
                if (first != null && last != null && median(observed.map { it.rpm }) == 70.0 &&
                    abs(first.average() - last.average()) <= 5 &&
                    (first + last).let { it.maxOrNull()!! - it.minOrNull()!! <= 20 }) {
                    result.add(HistoricalWindow(date, machine, rows.first().resistance,
                        median(observed.map { it.watts }), median(first + last)))
                    start += 70
                    continue
                }
            }
            start += 10
        }
        start = 300
        while (start + 610 <= duration) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val rows = block(start, 610)
            if (rows != null) {
                val first = paired(rows, start + 10, 300)
                val last = paired(rows, start + 310, 300)
                if (first != null && last != null) {
                    result.add(HistoricalWindow(date, machine, rows.first().resistance,
                        median(rows.map { it.watts }), median(first), last.average() - first.average()))
                    start += 610
                    continue
                }
            }
            start += 60
        }
        return result
    }

    fun daily(points: List<HistoricalPoint>): List<HistoricalPoint> =
        points.groupBy { it.date }.toSortedMap().map { (day, rows) -> HistoricalPoint(day, median(rows.map { it.value })) }

    fun comparisons(windows: List<HistoricalWindow>): Triple<HistoricalSeries?, HistoricalSeries?, HistoricalSeries?> {
        val settled = windows.filter { it.drift == null }
        fun choose(rows: List<HistoricalWindow>, key: (HistoricalWindow) -> String,
            value: (HistoricalWindow) -> Double): HistoricalSeries? =
            rows.groupBy(key).map { (context, items) ->
                HistoricalSeries(context, daily(items.map { HistoricalPoint(it.date, value(it)) }))
            }.filter { it.points.size >= 2 }.sortedWith(compareByDescending<HistoricalSeries> { it.points.size }
                .thenBy { it.context }).firstOrNull()
        fun workloadContext(window: HistoricalWindow): String {
            val actual = window.actualResistance?.let { " · actual R$it" }.orEmpty()
            return "${window.machine} · R${window.resistance}$actual · ${window.watts} reported W · 70 RPM"
        }
        val hr = choose(settled, ::workloadContext, { it.hr })
        val power = choose(settled, {
            val bin = floor(it.hr / 2).toInt() * 2
            "${it.machine} · $bin–<${bin + 2} BPM · 70 RPM"
        }, { it.watts })
        val drift = choose(windows.filter { it.drift != null },
            ::workloadContext, { requireNotNull(it.drift) })
        return Triple(hr, power, drift)
    }
}
