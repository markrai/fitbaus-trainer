// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

internal object ProgressionCsv {
    private fun cell(value: Any?): String {
        if (value == null || value == JSONObject.NULL) return "\"\""
        val raw = value.toString()
        val text = if (value is String && (raw.firstOrNull()?.let { it == '\t' || it == '\r' || it == '\n' } == true ||
                raw.trimStart().firstOrNull() in listOf('=', '+', '-', '@', '\uFF1D', '\uFF0B', '\uFF0D', '\uFF20'))) {
            "'$raw"
        } else raw
        return "\"" + text.replace("\"", "\"\"") + "\""
    }

    fun encode(json: String): String {
        val root = JSONObject(json)
        val out = StringBuilder("\uFEFF")
        fun line(values: List<Any?>) {
            out.append(values.joinToString(",") { cell(it) }).append("\r\n")
        }
        line(listOf("athlete", "schema_version", "snapshot_revision", "generated_utc", "algorithm",
            "section", "metric", "date_utc", "context", "band_min", "band_max", "band_unit",
            "value", "unit", "paired_seconds"))
        val prefix = listOf(root.getString("athleteName"), root.getInt("schemaVersion"),
            root.getLong("revision"), Instant.ofEpochMilli(root.getLong("generatedWallMs")).toString(),
            root.getString("algorithm"))
        fun row(section: String, metric: String, value: Any?, unit: String = "", date: String = "",
            context: String = "", band: Int? = null, bandUnit: String = "", seconds: Int? = null) {
            if (value == null || value == JSONObject.NULL) return
            line(prefix + listOf(section, metric, date, context, band, band?.plus(9), bandUnit, value, unit, seconds))
        }
        fun objects(array: JSONArray?): Sequence<JSONObject> =
            (0 until (array?.length() ?: 0)).asSequence().map { requireNotNull(array).getJSONObject(it) }

        for (week in objects(root.optJSONArray("weeks"))) {
            val date = week.getString("date")
            for ((metric, unit) in listOf("activeMinutes" to "min", "reportedMinutes" to "min",
                "rides" to "workouts", "trainingDays" to "days", "longestActiveMinutes" to "min")) {
                row("weekly", metric, week.opt(metric), unit, date)
            }
        }
        val observed = root.getJSONObject("observed")
        for ((metric, units) in listOf("heartRate" to ("W" to "BPM"), "power" to ("BPM" to "W"))) {
            for (series in objects(observed.optJSONArray(metric))) {
                for (point in objects(series.optJSONArray("points"))) {
                    row("observed", metric, point.getDouble("mean"), units.second, point.getString("date"),
                        series.getString("context"), series.getInt("band"), units.first, point.getInt("seconds"))
                }
            }
        }
        for ((metric, unit) in listOf("hrAtLoad" to "BPM", "loadAtHr" to "W", "drift" to "BPM")) {
            val series = root.optJSONObject(metric) ?: continue
            for (point in objects(series.optJSONArray("points"))) {
                row("controlled", metric, point.getDouble("value"), unit, point.getString("date"),
                    series.getString("context"))
            }
        }
        val recovery = root.getJSONObject("recovery")
        for (context in recovery.keys()) {
            for (point in objects(recovery.optJSONArray(context))) {
                row("recovery", "heartRateDrop", point.getDouble("value"), "BPM", point.getString("date"), context)
            }
        }
        root.optJSONObject("hrv")?.let { hrv ->
            val context = hrv.getString("context")
            for (key in listOf("baselineDays", "minimumBaselineDays", "trendDays", "minimumTrendDays", "baselineMethod")) {
                row("hrvPolicy", key, hrv.opt(key), if (key.endsWith("Days")) "days" else "", context = context)
            }
            hrv.optJSONObject("baseline")?.let { baseline ->
                for ((key, unit) in listOf("days" to "days", "lowerMs" to "ms", "upperMs" to "ms", "comparison" to "")) {
                    row("hrvBaseline", key, baseline.opt(key), unit, context = context)
                }
            }
            for ((field, section) in listOf("observations" to "hrvObservation", "daily" to "hrvDaily")) {
                for (item in objects(hrv.optJSONArray(field))) {
                    val timestamp = Instant.ofEpochMilli(item.getLong("endedMs")).toString()
                    val source = context + " · " + item.getString("algorithm")
                    for ((key, unit) in listOf("rmssdMs" to "ms", "meanHrBpm" to "BPM", "durationMs" to "ms",
                        "intervals" to "beats", "pairs" to "pairs", "retransmits" to "intervals",
                        "rollingMs" to "ms", "rollingDays" to "days")) {
                        row(section, key, item.opt(key), unit, timestamp, source)
                    }
                }
            }
        }
        root.optJSONObject("vo2")?.let { vo2 ->
            vo2.optJSONObject("manual")?.let { manual ->
                row("vo2Manual", "value", manual.opt("value"), "mL/kg/min",
                    Instant.ofEpochMilli(manual.getLong("observedMs")).toString(), "User-entered · unverified")
            }
            for ((index, item) in objects(vo2.optJSONArray("historical")).withIndex()) {
                val timestamp = Instant.ofEpochMilli(item.getLong("endedMs")).toString()
                val context = "Historical report · observation " + (index + 1)
                for (key in listOf("reportedEstimate", "estimatorVersion", "protocolVersion", "fitQuality", "eligibleStages", "replay")) {
                    row("vo2Historical", key, item.opt(key), if (key == "reportedEstimate") "mL/kg/min" else "",
                        timestamp, context)
                }
            }
            for (key in listOf("absent", "rejected")) row("vo2Coverage", key, vo2.opt(key), "workouts")
        }
        val zones = root.getJSONArray("zoneMinutes")
        if (root.getInt("zoneRides") > 0) for (i in 0 until zones.length()) {
            row("reportedZones", "zoneMinutes", zones.getDouble(i), "min", context = "Z" + (i + 1))
        }
        for (metric in listOf("rides", "nativeRides", "importedRides", "zoneRides", "matchedWindows", "detailed")) {
            row("coverage", metric, root.opt(metric))
        }
        val reasons = root.getJSONObject("reasons")
        for (reason in reasons.keys()) row("exclusions", "count", reasons.getInt(reason), "records", context = reason)
        root.optJSONObject("aerobicPerformance")?.let { pilot ->
            for ((key, unit) in listOf("algorithm" to "", "status" to "", "referenceHr" to "BPM",
                "lagSeconds" to "s", "startSecond" to "s", "endSecond" to "s",
                "maxPausedSeconds" to "s", "resumeSettleSeconds" to "s",
                "feasibilityRides" to "rides", "equipmentConfirmed" to "")) {
                row("aerobicPilot", key, pilot.opt(key), unit)
            }
            for ((index, ride) in objects(pilot.optJSONArray("rides")).withIndex()) {
                val context = "Current equipment · observation " + (index + 1)
                for ((key, unit) in listOf("watts" to "W", "meanCadence" to "RPM", "minutes" to "min",
                    "freestyle" to "", "hrMin" to "BPM", "hrMax" to "BPM", "fitR2" to "", "rmseWatts" to "W")) {
                    row("aerobicObservation", key, ride.opt(key), unit, ride.getString("date"), context,
                        seconds = ride.getInt("pairedSeconds"))
                }
            }
            pilot.optJSONObject("reasons")?.let { reasons ->
                for (reason in reasons.keys()) row("aerobicExclusions", "count", reasons.getInt(reason), "rides", context = reason)
            }
        }
        val learning = root.getJSONObject("learning")
        for (metric in listOf("recommendationStatus", "adaptiveEnabled", "adaptiveStatus")) {
            row("learning", metric, learning.opt(metric))
        }
        fun fields(section: String, item: JSONObject, context: String) {
            for (key in item.keys()) {
                val unit = when (key) {
                    "catalogTotalSec", "totalSec", "catalogSustainSec", "sustainSec" -> "s"
                    "initialResistance", "catalogInitialResistance" -> "level"
                    "originalMin", "originalMax", "min", "max" -> "BPM"
                    "recentMinutes", "reportedMinutes" -> "min"
                    "recentDays" -> "days"
                    "recentRides" -> "workouts"
                    "evidenceEndedMs" -> "unix_ms"
                    else -> ""
                }
                row(section, key, item.opt(key), unit, context = context)
            }
        }
        learning.optJSONObject("recommendation")?.let { fields("recommendation", it, it.optString("planId")) }
        for (item in objects(learning.optJSONArray("adjustments"))) fields("adjustment", item, item.optString("planId"))
        return out.toString()
    }
}
