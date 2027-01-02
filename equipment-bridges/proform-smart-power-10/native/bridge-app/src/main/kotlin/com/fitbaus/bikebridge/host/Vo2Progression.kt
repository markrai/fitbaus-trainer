// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

internal enum class Vo2ReplayStatus { AGREES, DIFFERS, UNSUPPORTED, INCONSISTENT }

internal data class HistoricalVo2Observation(
    val endedMs: Long,
    val reportedEstimate: Double?,
    val estimatorVersion: Int?,
    val protocolVersion: Int?,
    val fitQuality: String?,
    val eligibleStages: Int?,
    val replay: Vo2ReplayStatus,
)

internal data class ManualVo2(val value: Double, val observedMs: Long)

internal data class Vo2Progression(
    val historical: List<HistoricalVo2Observation> = emptyList(),
    val absent: Int = 0,
    val rejected: Int = 0,
    val manual: ManualVo2? = null,
)

internal object HistoricalVo2Projection {
    private fun number(value: Any?): Double? = (value as? Number)?.toDouble()?.takeIf { it.isFinite() }

    private fun integer(value: Any?): Int? = number(value)?.takeIf { it in 1.0..100.0 && it % 1 == 0.0 }?.toInt()

    fun observation(summary: Map<*, *>, owner: String?, session: String, endedMs: Long?): HistoricalVo2Observation? {
        if (owner.isNullOrBlank() || summary["athlete_id"] != owner ||
            summary["external_session_id"] != session || endedMs == null || endedMs <= 0) return null
        val recorded = summary["vo2_assessment"] as? Map<*, *> ?: return null
        val snapshot = recorded["input_snapshot"] as? Map<*, *>
        val value = number(recorded["estimate_ml_kg_min"])?.takeIf {
            recorded["status"] == "estimated" && it in 10.0..100.0
        }
        val replay = HistoricalVo2Reader.replay(summary) ?: return null
        return HistoricalVo2Observation(endedMs, value, integer(recorded["estimator_version"]),
            integer(snapshot?.get("protocol_version")), (recorded["fit_quality"] as? String)
                ?.takeIf { it in setOf("low", "moderate", "high") },
            number(recorded["eligible_stage_count"])?.takeIf { it in 0.0..12.0 && it % 1 == 0.0 }?.toInt(),
            replay.status)
    }

    fun manual(profile: NativeAthleteProfile?): ManualVo2? {
        val value = profile?.demographics?.userVo2?.takeIf { it.isFinite() && it > 0 } ?: return null
        val observed = profile.vo2ObservedMs?.takeIf { it > 0 } ?: return null
        return ManualVo2(value, observed)
    }
}
