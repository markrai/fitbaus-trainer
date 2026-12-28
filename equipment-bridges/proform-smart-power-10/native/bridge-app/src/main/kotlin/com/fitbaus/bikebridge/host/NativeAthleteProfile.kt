// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

internal data class AthleteDemographics(
    val ageYears: Double? = null,
    val bodyMassLbs: Double? = null,
    val heightInches: Double? = null,
    val sex: String? = null,
    val userVo2: Double? = null,
) {
    init {
        require(ageYears == null || ageYears in 10.0..100.0) { "Age must be 10–100 years" }
        require(bodyMassLbs == null || bodyMassLbs * 0.45359237 in 20.0..250.0) { "Weight must be 20–250 kg (entered in lb)" }
        require(heightInches == null || heightInches in 24.0..108.0) { "Height must be 24–108 inches" }
        require(sex == null || sex in setOf("male", "female")) { "Invalid sex selection" }
        require(userVo2 == null || userVo2 in 10.0..100.0) { "VO₂ must be 10–100 mL/kg/min" }
    }

    companion object {
        fun parse(age: String, mass: String, height: String, sex: String?, vo2: String): AthleteDemographics {
            fun optional(text: String, field: String): Double? {
                if (text.isBlank()) return null
                val number = text.trim().toDoubleOrNull()
                require(number != null && number.isFinite()) { "$field must be a number" }
                return number
            }
            return AthleteDemographics(optional(age, "Age"), optional(mass, "Weight"),
                optional(height, "Height"), sex, optional(vo2, "VO₂"))
        }
    }
}

internal data class NativeAthleteProfile(
    val athleteId: String,
    val demographics: AthleteDemographics,
    val createdMs: Long,
    val updatedMs: Long,
    val vo2ObservedMs: Long?,
) {
    init {
        require(athleteId.isNotBlank() && createdMs > 0 && updatedMs >= createdMs)
        require((demographics.userVo2 == null) == (vo2ObservedMs == null))
        require(vo2ObservedMs == null || vo2ObservedMs in createdMs..updatedMs)
    }

    fun edited(values: AthleteDemographics, now: Long): NativeAthleteProfile {
        if (values == demographics) return this
        val time = maxOf(now, updatedMs)
        val observed = when {
            values.userVo2 == null -> null
            values.userVo2 == demographics.userVo2 -> vo2ObservedMs
            else -> time
        }
        return copy(demographics = values, updatedMs = time, vo2ObservedMs = observed)
    }
}

internal data class ReportedVo2(val value: Double, val endedMs: Long, val fitQuality: String?)

internal data class ProfileEvidenceInventory(
    val nativeCount: Int,
    val nativeWithHr: Int,
    val nativeWithPower: Int,
    val importedCount: Int,
    val linkedCount: Int,
    val unknownCount: Int,
    val unlinkedCount: Int,
    val importedWithHr: Int,
    val importedWithBike: Int,
    val rawHrRows: Long,
    val rawBikeRows: Long,
    val responseVersions: Map<String, Int>,
    val phaseKinds: Map<String, Int>,
    val workloadSources: Map<String, Int>,
    val screeningReasons: Map<String, Int>,
    val latestReportedVo2: ReportedVo2?,
    val claimedCount: Int = 0,
    val originalUnknownCount: Int = 0,
)

internal class ProfileInventoryBuilder {
    var importedCount = 0
        private set
    var linkedCount = 0
        private set
    var unknownCount = 0
        private set
    var unlinkedCount = 0
        private set
    var importedWithHr = 0
        private set
    var importedWithBike = 0
        private set
    var rawHrRows = 0L
        private set
    var rawBikeRows = 0L
        private set
    private var claimedCount = 0
    private var originalUnknownCount = 0
    private val versions = sortedMapOf<String, Int>()
    private val kinds = sortedMapOf<String, Int>()
    private val sources = sortedMapOf<String, Int>()
    private val reasons = sortedMapOf<String, Int>()
    private var latest: ReportedVo2? = null

    private fun increment(map: MutableMap<String, Int>, key: String) {
        map[key] = (map[key] ?: 0) + 1
    }

    fun add(sessionId: String, originalOwner: String?, linked: Boolean, endedMs: Long?, flags: Long,
        raw: ByteArray, hrRows: Long, bikeRows: Long, claimed: Boolean = false) {
        importedCount++
        if (originalOwner == null) originalUnknownCount++
        if (claimed && linked) claimedCount++
        when {
            linked -> linkedCount++
            originalOwner == null -> unknownCount++
            else -> unlinkedCount++
        }
        if (hrRows > 0) importedWithHr++
        if (bikeRows > 0) importedWithBike++
        rawHrRows += hrRows
        rawBikeRows += bikeRows
        val summary = try {
            HistoryJson.parse(raw).historyObject()["summary"].historyObject()
        } catch (_: HistoryFormatException) {
            increment(reasons, "Malformed summary")
            return
        }
        val response = summary["workout_response"] as? Map<*, *>
        val version = response?.get("schemaVersion")
        increment(versions, when (version) {
            1L -> "v1"
            null -> "Missing"
            else -> "Unsupported"
        })
        val ownerMatches = originalOwner != null && summary["athlete_id"] == originalOwner &&
            summary["external_session_id"] == sessionId
        if (linked && ownerMatches && endedMs != null) {
            val assessment = summary["vo2_assessment"] as? Map<*, *>
            val value = (assessment?.get("estimate_ml_kg_min") as? Number)?.toDouble()
            if (assessment != null && assessment["status"] == "estimated" && value != null && value in 10.0..100.0 &&
                (latest == null || endedMs > requireNotNull(latest).endedMs)) {
                val fit = (assessment["fit_quality"] as? String)?.take(40)
                latest = ReportedVo2(value, endedMs, fit)
            }
        }
        val phases = (response?.get("phases") as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
        val bike = (response?.get("evidence") as? Map<*, *>)?.get("bike") as? Map<*, *>
        val provenance = bike?.get("wattsProvenance")
        increment(sources, when (provenance) {
            "measured_watts", "calibrated_watts", "mixed", "unavailable" -> provenance.toString()
            else -> "Unknown"
        })
        for (phase in phases) {
            val kind = phase["kind"]
            increment(kinds, when (kind) {
                "warmup", "work", "recovery", "cooldown" -> kind.toString()
                else -> "Unknown"
            })
        }
        val reason = when {
            linked && originalOwner == null -> "Assigned history; original athlete evidence absent"
            !linked || !ownerMatches -> "Unlinked or mismatched owner"
            response == null || version != 1L -> "Missing or unsupported response"
            response["athleteId"] != originalOwner || response["sessionId"] != sessionId -> "Response ownership mismatch"
            !HistoricalResponseReader.valid(response, requireNotNull(originalOwner), sessionId) -> "Invalid response contract"
            summary["activity"] != "bike" -> "Not cycling"
            summary["cancelled"] == true || (response["completion"] as? Map<*, *>)?.get("cancelled") == true -> "Cancelled"
            flags and (HistoryQuality.INVALID_TIMING or HistoryQuality.UNKNOWN_ACTIVE_TIME or
                HistoryQuality.OVERLAPPING_SESSION or HistoryQuality.INCOMPLETE_EVIDENCE or HistoryQuality.ATHLETE_MISMATCH) != 0L -> "Timing or evidence warning"
            hrRows == 0L || bikeRows == 0L -> "Missing valid raw HR or bike observations"
            phases.none { it["kind"] == "work" && it["intensityId"] in setOf("aerobic_base", "threshold") } -> "No supported work phase"
            else -> "Valid response; raw consistency and machine provenance unverified"
        }
        increment(reasons, reason)
    }

    fun result(nativeCount: Int, nativeWithHr: Int, nativeWithPower: Int): ProfileEvidenceInventory =
        ProfileEvidenceInventory(nativeCount, nativeWithHr, nativeWithPower, importedCount, linkedCount,
            unknownCount, unlinkedCount, importedWithHr, importedWithBike, rawHrRows, rawBikeRows,
            versions.toMap(), kinds.toMap(), sources.toMap(), reasons.toMap(), latest, claimedCount, originalUnknownCount)
}
