// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.database.sqlite.SQLiteDatabase
import com.fitbaus.workout.NativeWorkoutResponseDeriver
import com.fitbaus.workout.PassiveFitness
import com.fitbaus.workout.PassiveObservation
import com.fitbaus.workout.PassivePhase
import com.fitbaus.workout.PassiveTrend
import com.fitbaus.workout.ResponseScalar
import java.time.Instant
import java.time.format.DateTimeFormatterBuilder
import kotlin.math.abs

internal data class HistoricalWorkloadComparison(
    val trend: PassiveTrend?,
    val machine: String?,
    val policyCandidates: Int,
    val reconciledCandidates: Int,
    val rejected: Map<String, Int>,
    val nativeCount: Int,
    val policyAudit: HistoricalPolicyAudit,
)

internal object HistoricalPassiveEvidence {
    private val timestamp = DateTimeFormatterBuilder().appendInstant(3).toFormatter()
    fun canonicalTime(value: Any?): String? {
        val input = value as? String ?: return null
        return runCatching { timestamp.format(Instant.parse(input)).takeIf { it == input } }.getOrNull()
    }

    fun scalar(value: Any?): ResponseScalar? {
        val row = value as? Map<*, *> ?: return null
        fun n(key: String) = (row[key] as Number).toDouble()
        return ResponseScalar(n("sampleCount").toInt(), n("coverageRatio"), n("mean"),
            n("median"), n("min"), n("max"), n("end"))
    }

    fun responseSecond(value: Any?): Long = (value as? Number)?.toDouble()?.let {
        if (it.isFinite() && it in 0.0..86400.0 && it % 1.0 == 0.0) it.toLong() else null
    } ?: throw HistoryFormatException("Invalid response duration")

    fun phases(response: Map<*, *>): List<PassivePhase> =
        response["phases"].historyArray().map {
            val row = it.historyObject()
            PassivePhase(row["kind"].historyString(), row["intensityId"] as? String,
                responseSecond(row["plannedDurationSec"]), responseSecond(row["completedDurationSec"]),
                scalar(row["hr"]), scalar(row["watts"]), scalar(row["cadenceRpm"]),
                (row["watts"] as? Map<*, *>)?.get("provenance") as? String)
        }

    fun reportedMachine(summary: Map<*, *>, session: String): String? {
        val execution = summary["execution_provenance"] as? Map<*, *> ?: return null
        if (execution["schemaVersion"] != 1L || execution["sessionId"] != session) return null
        val machine = execution["machine"] as? Map<*, *> ?: return null
        val id = machine["machineId"] as? String ?: return null
        val version = machine["machineProfileVersion"] as? Long ?: return null
        if (machine["status"] != "selected" || machine["selectionChangedDuringWorkout"] != false ||
            id != "proform-smart-power-10" || version <= 0 ||
            summary["machine_id"] != id || summary["machine_profile_version"] != version) return null
        return "$id / profile $version"
    }

    fun sameScalar(expected: ResponseScalar?, values: List<Double>, duration: Long): Boolean {
        val actual = NativeWorkoutResponseDeriver.summarize(values, duration)
        if (expected == null || actual == null) return expected == actual
        if (expected.sampleCount != actual.sampleCount) return false
        return listOf(expected.coverageRatio to actual.coverageRatio, expected.mean to actual.mean,
            expected.median to actual.median, expected.min to actual.min, expected.max to actual.max,
            expected.end to actual.end).all { (a, b) -> abs(a - b) <= 1e-8 }
    }
}

internal class HistoricalWorkloadReader(private val db: SQLiteDatabase) {
    private data class Source(val id: String, val owner: String?, val linked: Boolean,
        val archive: String, val hash: String, val flags: Long, val activeMs: Long?, val endedMs: Long?)
    private fun sources(): List<Source> = db.rawQuery(
        "SELECT w.session_id,w.source_athlete_id,w.archive_sha256,w.row_sha256,w.quality_flags,w.active_ms,w.ended_ms," +
            "EXISTS(SELECT 1 FROM athlete_identity a WHERE a.slot=1 AND a.athlete_id=o.native_athlete_id) " +
            "FROM imported_workout w JOIN imported_workout_ownership o ON o.session_id=w.session_id " +
            "WHERE o.native_athlete_id IS NULL OR o.native_athlete_id=(SELECT athlete_id FROM athlete_identity WHERE slot=1) ORDER BY w.session_id",
        null).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(Source(cursor.getString(0), if (cursor.isNull(1)) null else cursor.getString(1),
                    cursor.getInt(7) != 0, cursor.getString(2), cursor.getString(3), cursor.getLong(4),
                    if (cursor.isNull(5)) null else cursor.getLong(5), if (cursor.isNull(6)) null else cursor.getLong(6)))
            }
        }
    }

    fun read(): HistoricalWorkloadComparison {
        val snapshot = sources()
        val groups = sortedMapOf<String, MutableList<PassiveObservation>>()
        val rejected = sortedMapOf<String, Int>()
        var candidates = 0
        var reconciled = 0
        val audit = HistoricalPolicyAuditBuilder()
        fun reject(reason: String) { rejected[reason] = (rejected[reason] ?: 0) + 1 }
        for (source in snapshot) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val owner = source.owner
            if (owner == null) {
                reject(if (source.linked) "assigned_without_original_athlete" else "ownership_mismatch")
                continue
            }
            val record = UnifiedHistoryRepository(db).importedWorkout(HistoryKey(HistoryOrigin.IMPORTED, source.id))
            if (record == null) continue
            try {
                val summary = HistoryJson.parse(record.raw).historyObject()["summary"].historyObject()
                val qualified = audit.add(summary, owner, source.linked)
                if (!source.linked) {
                    reject("ownership_mismatch")
                    continue
                }
                val ended = HistoricalPassiveEvidence.canonicalTime(summary["endedAt"])
                if (ended == null || HistoryQuality.instant(ended) != source.endedMs ||
                    summary["external_session_id"] != source.id || summary["athlete_id"] != owner) {
                    reject("invalid_summary")
                    continue
                }
                if (qualified.observations.isEmpty()) {
                    qualified.reasons.forEach(::reject)
                    continue
                }
                val row = summary["workout_response"].historyObject()
                val completion = row["completion"].historyObject()
                val bike = row["evidence"].historyObject()["bike"].historyObject()
                candidates++
                val duration = HistoricalPassiveEvidence.responseSecond(completion["completedActiveSec"])
                if (source.activeMs != duration * 1000 || source.flags and (HistoryQuality.INVALID_TIMING or
                    HistoryQuality.UNKNOWN_ACTIVE_TIME or HistoryQuality.OVERLAPPING_SESSION or
                    HistoryQuality.INCOMPLETE_EVIDENCE or HistoryQuality.ATHLETE_MISMATCH) != 0L) {
                    reject("timing_or_evidence_warning")
                    continue
                }
                val machine = HistoricalPassiveEvidence.reportedMachine(summary, source.id)
                if (machine == null) {
                    reject("machine_provenance_unavailable")
                    continue
                }
                if (bike["wattsProvenance"] != "measured_watts" ||
                    qualified.observations.any { it.workloadSource != "measured_watts" }) {
                    reject("calibration_or_mixed_source_unverified")
                    continue
                }
                if (!reconcile(source, row, duration)) {
                    reject("raw_response_mismatch")
                    continue
                }
                reconciled++
                groups.getOrPut(machine) { mutableListOf() }.addAll(qualified.observations)
            } catch (_: HistoryFormatException) {
                reject("malformed_raw_evidence")
            }
        }
        val selection = groups.mapNotNull { (machine, observations) ->
            PassiveFitness.rebuild(observations)?.let { machine to it }
        }.sortedWith(compareBy<Pair<String, PassiveTrend>> { it.second.firstAt }.thenBy { it.first }).firstOrNull()
        check(snapshot == sources()) { "History changed during comparison; refresh required" }
        val native = db.rawQuery("SELECT COUNT(*) FROM workout_summary WHERE athlete_id=(SELECT athlete_id FROM athlete_identity WHERE slot=1)", null).use {
            check(it.moveToFirst())
            it.getInt(0)
        }
        return HistoricalWorkloadComparison(selection?.second, selection?.first, candidates, reconciled, rejected, native, audit.result())
    }

    private fun reconcile(source: Source, response: Map<*, *>, duration: Long): Boolean {
        val phaseRows = response["phases"].historyArray().map { it.historyObject() }
        val hrValues = Array(phaseRows.size) { mutableListOf<Double>() }
        val watts = Array(phaseRows.size) { mutableListOf<Double>() }
        val cadence = Array(phaseRows.size) { mutableListOf<Double>() }
        val resistance = Array(phaseRows.size) { mutableListOf<Double>() }
        val desired = Array(phaseRows.size) { mutableListOf<Double>() }
        val commanded = Array(phaseRows.size) { mutableListOf<Double>() }
        fun phaseIndex(second: Long): Int = phaseRows.indexOfFirst {
            second >= HistoricalPassiveEvidence.responseSecond(it["activeStartSec"]) &&
                second < HistoricalPassiveEvidence.responseSecond(it["activeStartSec"]) + HistoricalPassiveEvidence.responseSecond(it["completedDurationSec"])
        }
        var hrCount = 0L
        var fresh = 0L
        var stale = 0L
        var unavailable = 0L
        val sourceIds = hashSetOf<String>()
        val repository = UnifiedHistoryRepository(db)
        val key = HistoryKey(HistoryOrigin.IMPORTED, source.id)
        for (store in listOf(HistoryStore.HR, HistoryStore.BIKE)) {
            var after = -1L
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val page = repository.importedSamples(key, store, after, 100)
                if (page.isEmpty()) break
                for (record in page) {
                    val second = requireNotNull(record.key.second)
                    after = second
                    if (second >= duration) continue
                    val raw = HistoryJson.parse(record.raw).historyObject()
                    if (raw["session_id"] != source.id) return false
                    val index = phaseIndex(second)
                    if (store == HistoryStore.HR) {
                        if (record.qualityFlags != 0L || !HistoryQuality.validHr(raw["hr"])) continue
                        if (raw["timestamp_sec"] != second) return false
                        hrCount++
                        if (index >= 0) hrValues[index].add((raw["hr"] as Number).toDouble())
                        continue
                    }
                    val sample = raw["sample"].historyObject()
                    if (sample["schemaVersion"] != 1L || raw["athlete_id"] != source.owner ||
                        sample["athleteId"] != source.owner || sample["sessionId"] != source.id ||
                        raw["active_sec"] != second || sample["activeSec"] != second) return false
                    if (record.qualityFlags and HistoryQuality.UNAVAILABLE_BIKE.inv() != 0L) continue
                    if (HistoricalPassiveEvidence.canonicalTime(sample["observedAt"]) == null) return false
                    val availability = sample["availability"]
                    val sourceId = sample["sourceSampleId"] as? String
                    val freshness = HistoryQuality.nonnegative(sample["freshnessMs"])
                    if (sample.containsKey("sourceSampleId") && (sourceId.isNullOrBlank() || sourceId.length > 256)) return false
                    if (sample.containsKey("freshnessMs") && freshness == null) return false
                    when (availability) {
                        "fresh" -> if (sourceId == null || freshness == null || freshness > 2500) return false
                        "stale" -> if ((sourceId == null) != (freshness == null)) return false
                        "unavailable" -> if (sourceId != null || freshness != null) return false
                        else -> return false
                    }
                    if (sourceId != null && !sourceIds.add(sourceId)) continue
                    fun metric(name: String, expectedSource: String, max: Double): Double? {
                        if (!sample.containsKey(name)) return null
                        val field = sample[name].historyObject()
                        val value = HistoryQuality.nonnegative(field["value"])
                        historyRequire(availability == "fresh" && field["source"] == expectedSource &&
                            HistoryQuality.nonnegative(field["freshnessMs"]) == freshness &&
                            value != null && value <= max, "Invalid raw metric")
                        return value
                    }
                    val w = metric("watts", "measured_watts", 5000.0)
                    val c = metric("cadenceRpm", "measured", 300.0)
                    val r = metric("observedResistance", "observed", 100.0)
                    fun setting(name: String): Double? {
                        if (!sample.containsKey(name)) return null
                        val value = HistoryQuality.nonnegative(sample[name])
                        historyRequire(value != null && value <= 100.0, "Invalid raw setting")
                        return value
                    }
                    val d = setting("desiredResistance")
                    val cmd = setting("commandedResistance")
                    when (availability) {
                        "fresh" -> fresh++
                        "stale" -> stale++
                        else -> unavailable++
                    }
                    if (index >= 0) {
                        w?.let { watts[index].add(it) }
                        c?.let { cadence[index].add(it) }
                        r?.let { resistance[index].add(it) }
                        d?.let { desired[index].add(it) }
                        cmd?.let { commanded[index].add(it) }
                    }
                }
            }
        }
        val evidence = response["evidence"].historyObject()
        val hr = evidence["hr"].historyObject()
        val bike = evidence["bike"].historyObject()
        if (HistoricalPassiveEvidence.responseSecond(hr["validSampleCount"]) != hrCount ||
            HistoricalPassiveEvidence.responseSecond(bike["freshSampleCount"]) != fresh ||
            HistoricalPassiveEvidence.responseSecond(bike["staleSampleCount"]) != stale ||
            HistoricalPassiveEvidence.responseSecond(bike["unavailableSampleCount"]) != unavailable) return false
        for ((index, phase) in phaseRows.withIndex()) {
            val completed = HistoricalPassiveEvidence.responseSecond(phase["completedDurationSec"])
            for ((name, values) in listOf("hr" to hrValues[index], "watts" to watts[index],
                "cadenceRpm" to cadence[index], "observedResistance" to resistance[index],
                "desiredResistance" to desired[index], "commandedResistance" to commanded[index])) {
                if (!HistoricalPassiveEvidence.sameScalar(HistoricalPassiveEvidence.scalar(phase[name]), values, completed)) return false
            }
            val reportedWatts = phase["watts"] as? Map<*, *>
            if (reportedWatts != null && reportedWatts["provenance"] != "measured_watts") return false
        }
        return true
    }
}
