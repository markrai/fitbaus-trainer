// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.sqrt

internal data class AerobicReading(val value: Double, val received: Long, val sourceId: String)
internal data class AerobicRide(val date: LocalDate, val freestyle: Boolean, val watts: Double,
    val meanCadence: Double, val minutes: Int, val pairedSeconds: Int, val hrMin: Double,
    val hrMax: Double, val fitR2: Double, val rmseWatts: Double)
internal data class AerobicPilot(val rides: List<AerobicRide> = emptyList(),
    val rejected: Map<String, Int> = emptyMap(), val equipmentConfirmed: Boolean = false)
internal data class AerobicFit(val ride: AerobicRide? = null, val reason: String? = null)

internal object AerobicPerformance {
    const val algorithm = "reference-hr-pilot-v3"
    const val referenceHr = 130
    const val lagSeconds = 45
    const val startSecond = 300
    const val endSecond = 2100
    const val feasibilityRides = 8
    private const val MIN_MINUTES = 5
    private const val MIN_PAIRED = 45

    private data class PairSample(val second: Long, val hr: Double, val watts: Double, val rpm: Double,
        val hrGeneration: String, val bikeGeneration: String, val segment: Int)
    private data class Minute(val hr: Double, val watts: Double, val rpm: Double, val seconds: Int)

    fun estimate(date: LocalDate, freestyle: Boolean, work: List<LongRange>,
        hr: Map<Long, AerobicReading>, watts: Map<Long, AerobicReading>,
        rpm: Map<Long, AerobicReading>): AerobicFit {
        fun reject(reason: String) = AerobicFit(reason = reason)
        val pairs = mutableListOf<PairSample>()
        val heartIds = hashSetOf<String>()
        val bikeIds = hashSetOf<String>()
        for (second in startSecond.toLong() until endSecond.toLong()) {
            val earlier = second - lagSeconds
            val segment = work.indexOfFirst { second in it && earlier in it }
            if (segment < 0) continue
            val heart = hr[second] ?: continue
            val power = watts[earlier] ?: continue
            val cadence = rpm[earlier] ?: continue
            if (heart.value !in 80.0..200.0 || power.value !in 30.0..600.0 ||
                cadence.value !in 45.0..120.0 || cadence.sourceId != power.sourceId ||
                cadence.received != power.received ||
                abs(heart.received - power.received - lagSeconds * 1000L) > 2000L) continue
            val heartGeneration = heart.sourceId.substringBeforeLast('-', "")
            val bikeGeneration = power.sourceId.substringBeforeLast(':', "")
            if (heartGeneration.isEmpty() || bikeGeneration.count { it == ':' } != 1) continue
            if (heart.sourceId in heartIds || power.sourceId in bikeIds) continue
            heartIds.add(heart.sourceId)
            bikeIds.add(power.sourceId)
            pairs.add(PairSample(second, heart.value, power.value, cadence.value, heartGeneration, bikeGeneration, segment))
        }
        if (pairs.groupBy { it.segment }.values.any { rows ->
                rows.map { it.hrGeneration }.distinct().size > 1 ||
                    rows.map { it.bikeGeneration }.distinct().size > 1
            }) return reject("Telemetry continuity changed within work segment")
        val minutes = pairs.groupBy { (it.second - startSecond) / 60 }.values.mapNotNull { rows ->
            if (rows.size < MIN_PAIRED || rows.map { it.segment }.distinct().size != 1 ||
                rows.zipWithNext().any { (a, b) -> b.second - a.second > 5 } ||
                rows.zipWithNext().any { (a, b) -> b.second - a.second <= 2 && abs(a.hr - b.hr) > 20 }) null
            else Minute(rows.map { it.hr }.average(), rows.map { it.watts }.average(),
                rows.map { it.rpm }.average(), rows.size)
        }
        if (minutes.size < MIN_MINUTES) return reject("Fewer than five usable work minutes")
        val low = minutes.minOf { it.hr }
        val high = minutes.maxOf { it.hr }
        if (referenceHr.toDouble() !in low..high || high - low < 8)
            return reject("Reference HR not supported by minute averages")
        val centerHr = minutes.map { it.hr }.average()
        val centerWatts = minutes.map { it.watts }.average()
        val variance = minutes.sumOf { (it.hr - centerHr) * (it.hr - centerHr) }
        val slope = minutes.sumOf { (it.hr - centerHr) * (it.watts - centerWatts) } / variance
        if (!slope.isFinite() || slope <= 0) return reject("No positive HR-power relationship")
        val prediction = centerWatts + slope * (referenceHr - centerHr)
        if (prediction !in minutes.minOf { it.watts }..minutes.maxOf { it.watts })
            return reject("Reference power outside observed minute averages")
        val residual = minutes.sumOf {
            val error = it.watts - (centerWatts + slope * (it.hr - centerHr))
            error * error
        }
        val total = minutes.sumOf { (it.watts - centerWatts) * (it.watts - centerWatts) }
        if (total <= 0) return reject("No workload variation")
        return AerobicFit(AerobicRide(date, freestyle, prediction, minutes.map { it.rpm }.average(),
            minutes.size, minutes.sumOf { it.seconds }, low, high, (1 - residual / total).coerceIn(0.0, 1.0),
            sqrt(residual / minutes.size)))
    }
}
