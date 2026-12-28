// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import kotlin.math.abs

internal object HistoricalResponseReader {
    private val ownerPattern = Regex("[A-Za-z0-9._:-]{1,256}")
    private val kinds = setOf("warmup", "work", "recovery", "cooldown")
    private val intensities = setOf("warmup_easy", "aerobic_base", "threshold", "vo2_short", "vo2_long",
        "recovery", "cooldown", "strength_support")
    private val provenance = setOf("measured_watts", "calibrated_watts", "mixed")

    private fun number(value: Any?): Double = (value as? Number)?.toDouble()?.takeIf { it.isFinite() }
        ?: throw HistoryFormatException("Invalid response number")
    private fun integer(value: Any?, max: Long = 86400): Long {
        val n = number(value)
        historyRequire(n >= 0 && n <= max.toDouble() && n % 1.0 == 0.0, "Invalid response count")
        return n.toLong()
    }
    private fun ratio(count: Long, duration: Long): Double =
        if (duration > 0) (count.toDouble() / duration).coerceIn(0.0, 1.0) else 0.0
    private fun checkRatio(value: Any?, count: Long, duration: Long) {
        val actual = number(value)
        historyRequire(actual in 0.0..1.0 && abs(actual - ratio(count, duration)) <= 1e-9, "Inconsistent response coverage")
    }

    private fun scalar(value: Any?, duration: Long, lower: Double, upper: Double) {
        val row = value.historyObject()
        val count = integer(row["sampleCount"])
        historyRequire(count in 1..duration, "Invalid phase sample count")
        checkRatio(row["coverageRatio"], count, duration)
        val min = number(row["min"])
        val max = number(row["max"])
        historyRequire(min in lower..upper && max in min..upper, "Invalid scalar range")
        for (key in listOf("mean", "median", "end")) {
            historyRequire(number(row[key]) in min..max, "Invalid scalar summary")
        }
    }

    fun valid(response: Any?, owner: String, session: String): Boolean = try {
        validate(response, owner, session)
        true
    } catch (_: HistoryFormatException) {
        false
    }

    private fun validate(value: Any?, owner: String, session: String) {
        val row = value.historyObject()
        historyRequire(number(row["schemaVersion"]) == 1.0 && ownerPattern.matches(owner) &&
            ownerPattern.matches(session) && row["athleteId"] == owner && row["sessionId"] == session,
            "Invalid response ownership or schema")
        val completion = row["completion"].historyObject()
        val planned = integer(completion["plannedActiveSec"])
        val completed = integer(completion["completedActiveSec"])
        checkRatio(completion["completionFraction"], completed, planned)
        historyRequire(completion["cancelled"] is Boolean && completion["earlyCooldown"] is Boolean, "Invalid completion flags")
        val evidence = row["evidence"].historyObject()
        val hr = evidence["hr"].historyObject()
        val hrCount = integer(hr["validSampleCount"])
        historyRequire(integer(hr["expectedDurationSec"]) == completed && hrCount <= completed &&
            hr["source"] == if (hrCount == 0L) "unavailable" else "ble_chest_strap", "Invalid HR evidence")
        checkRatio(hr["coverageRatio"], hrCount, completed)
        val bike = evidence["bike"].historyObject()
        val rows = integer(bike["rowCount"])
        val fresh = integer(bike["freshSampleCount"])
        val stale = integer(bike["staleSampleCount"])
        val unavailable = integer(bike["unavailableSampleCount"])
        historyRequire(integer(bike["expectedDurationSec"]) == completed && rows <= completed &&
            fresh + stale + unavailable == rows && integer(bike["implicitMissingCount"]) == completed - rows &&
            bike["wattsProvenance"] in provenance + "unavailable", "Invalid bike evidence")
        checkRatio(bike["freshRowCoverageRatio"], fresh, completed)
        val raw = evidence["rawTelemetry"].historyObject()
        historyRequire(raw["store"] == "ordinary_bike_telemetry" && number(raw["schemaVersion"]) == 1.0, "Invalid telemetry contract")
        val phases = row["phases"].historyArray()
        historyRequire(phases.size <= 2000, "Too many phases")
        var previous = 0L
        val ids = hashSetOf<String>()
        for (item in phases) {
            val phase = item.historyObject()
            val instance = phase["phaseInstanceId"].historyString()
            historyRequire(instance.length <= 256 && ids.add(instance) && phase["phaseId"].historyString().length <= 256 &&
                phase["kind"] in kinds, "Invalid phase identity")
            if (phase.containsKey("intensityId")) historyRequire(phase["intensityId"] in intensities, "Invalid intensity")
            if (phase.containsKey("detailName")) historyRequire(phase["detailName"].historyString().length <= 256, "Invalid detail")
            if (phase.containsKey("intervalIndex")) historyRequire(number(phase["intervalIndex"]).let { it > 0 && it % 1.0 == 0.0 }, "Invalid interval")
            val start = integer(phase["activeStartSec"])
            val end = integer(phase["activeEndSec"])
            val duration = integer(phase["completedDurationSec"])
            historyRequire(start == previous && end > start && integer(phase["plannedDurationSec"]) == end - start &&
                duration == (minOf(end, completed) - start).coerceAtLeast(0), "Invalid phase bounds")
            previous = end
            if (phase.containsKey("expectedHeartRate")) {
                val target = phase["expectedHeartRate"].historyObject()
                val min = if (target.containsKey("min")) number(target["min"]) else null
                val max = if (target.containsKey("max")) number(target["max"]) else null
                historyRequire((min != null || max != null) && (min == null || min in 0.0..250.0) &&
                    (max == null || max in 0.0..250.0) && (min == null || max == null || min <= max), "Invalid HR target")
            }
            for ((key, lower, upper) in listOf(
                Triple("hr", 30.0, 250.0), Triple("cadenceRpm", 0.0, 300.0), Triple("watts", 0.0, 5000.0),
                Triple("observedResistance", 0.0, 100.0), Triple("desiredResistance", 0.0, 100.0),
                Triple("commandedResistance", 0.0, 100.0),
            )) {
                if (!phase.containsKey(key)) continue
                scalar(phase[key], duration, lower, upper)
                if (key == "watts") historyRequire(phase[key].historyObject()["provenance"] in provenance, "Invalid power provenance")
            }
        }
        historyRequire((planned == 0L || phases.isNotEmpty()) && previous <= planned &&
            (completion["earlyCooldown"] == true || previous == planned), "Incomplete phase plan")
    }
}
