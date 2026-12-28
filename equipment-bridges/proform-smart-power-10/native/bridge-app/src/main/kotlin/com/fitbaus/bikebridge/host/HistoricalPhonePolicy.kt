// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.PassiveFitness
import com.fitbaus.workout.PassiveQualification

internal data class HistoricalPolicyAudit(
    val knownOwners: Int,
    val qualified: Int,
    val rejected: Map<String, Int>,
    val missingResponses: Int,
    val invalidResponses: Int,
    val qualifiedButUnlinked: Int,
)

internal object HistoricalPhonePolicy {
    fun qualify(summary: Map<*, *>, owner: String): PassiveQualification {
        fun reject(reason: String) = PassiveQualification(emptyList(), setOf(reason))
        val session = summary["external_session_id"] as? String ?: return reject("invalid_summary")
        val ended = HistoricalPassiveEvidence.canonicalTime(summary["endedAt"]) ?: return reject("invalid_summary")
        val response = summary["workout_response"] as? Map<*, *> ?: return reject("invalid_response")
        val responseOwner = response["athleteId"] as? String ?: return reject("invalid_response")
        val responseSession = response["sessionId"] as? String ?: return reject("invalid_response")
        if (!HistoricalResponseReader.valid(response, responseOwner, responseSession)) return reject("invalid_response")
        if (summary["athlete_id"] != owner || responseOwner != owner || responseSession != session)
            return reject("ownership_mismatch")
        if (summary["activity"] != "bike") return reject("activity_not_bike")
        val completion = response["completion"].historyObject()
        val evidence = response["evidence"].historyObject()
        val hr = evidence["hr"].historyObject()
        val bike = evidence["bike"].historyObject()
        return PassiveFitness.qualify(session, ended,
            summary["cancelled"] == true || completion["cancelled"] == true,
            (completion["completionFraction"] as Number).toDouble(),
            (hr["coverageRatio"] as Number).toDouble(), (bike["freshRowCoverageRatio"] as Number).toDouble(),
            HistoricalPassiveEvidence.phases(response))
    }
}

internal class HistoricalPolicyAuditBuilder {
    private var knownOwners = 0
    private var qualified = 0
    private var missing = 0
    private var invalid = 0
    private var unlinked = 0
    private val reasons = sortedMapOf<String, Int>()

    fun add(summary: Map<*, *>, owner: String, linked: Boolean): PassiveQualification {
        knownOwners++
        val outcome = HistoricalPhonePolicy.qualify(summary, owner)
        if (outcome.observations.isNotEmpty()) {
            qualified++
            if (!linked) unlinked++
        } else {
            outcome.reasons.forEach { reasons[it] = (reasons[it] ?: 0) + 1 }
            if ("invalid_response" in outcome.reasons) {
                if (!summary.containsKey("workout_response")) missing++ else invalid++
            }
        }
        return outcome
    }

    fun result() = HistoricalPolicyAudit(knownOwners, qualified, reasons.toMap(), missing, invalid, unlinked)
}
