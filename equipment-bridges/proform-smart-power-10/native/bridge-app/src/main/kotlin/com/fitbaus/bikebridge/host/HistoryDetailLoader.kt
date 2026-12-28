// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.workout.WorkoutMetric
import com.fitbaus.workout.FinishReason

internal class HistoryDetailLoader(private val database: NativeWorkoutDatabase) {
    private fun summary(record: ImportedHistoryRecord): Map<*, *> =
        HistoryJson.parse(record.raw).historyObject()["summary"].historyObject()

    fun list(offset: Int, limit: Int): List<HistoryListRow> =
        database.unifiedHistory(offset, limit).map { entry ->
            val parts = mutableListOf<String>()
            if (entry.key.origin == HistoryOrigin.IMPORTED) {
                entry.importedSubtitle?.let { parts.add(it) }
                if (entry.cancelled == true) parts.add("Ended early")
                if (entry.qualityFlags and HistoryQuality.UNVERIFIED_ZONES != 0L) parts.add("Unverified zones")
                if (entry.qualityFlags and HistoryQuality.LONG_SESSION != 0L) parts.add("Long session")
            } else if (entry.unknownGap == true) parts.add("Interrupted")
            HistoryListRow(entry, parts.joinToString(" · "))
        }

    fun detail(entry: UnifiedHistoryListing): HistoryDetail {
        val lines = mutableListOf(
            "Started: ${HistoryPresentation.date(entry.startedMs)}",
            "Ended: ${HistoryPresentation.date(entry.endedMs)}",
            "Active: ${HistoryPresentation.duration(entry.activeMs)}",
            "Paused: ${HistoryPresentation.duration(entry.pausedMs)}",
            "Activity: ${HistoryPresentation.label(entry.activity)}",
        )
        if (entry.key.origin == HistoryOrigin.NATIVE) {
            val native = requireNotNull(database.nativeWorkout(entry.key))
            lines.add(when (native.summary.finishReason) {
                FinishReason.PLAN_COMPLETED -> "Planned workout completed"
                FinishReason.EARLY_COOLDOWN_COMPLETED -> "Completed with early cooldown"
                FinishReason.USER_FINISHED -> "Finished by rider"
                FinishReason.INTERRUPTED_FINISHED -> "Finished after interruption"
            })
            native.summary.frozenPlan?.adaptiveReceipt?.let { receipt ->
                lines.add("Adaptive prescription (${receipt.algorithm}): ${receipt.explanation}")
                lines.add("Evidence ended: ${HistoryPresentation.date(receipt.evidence.endedMs)}")
            }
            lines.add("Observed work: " + (native.observedWorkKj?.let { HistoryPresentation.number(it) + " kJ" } ?: "Unknown"))
            database.nativeWorkoutResponse(native.summary)?.let { response ->
                lines.add("Workout response v${response.schemaVersion}: ${HistoryPresentation.number(response.completionFraction * 100)}% of planned active time")
                lines.add("Phase observations (descriptive; workload not calibrated):")
                for (phase in response.phases.filter { it.completedDurationSec > 0 }) {
                    val name = phase.phase.detailName ?: HistoryPresentation.label(phase.phase.kind.name.lowercase(java.util.Locale.US))
                    val metrics = listOf(WorkoutMetric.HR, WorkoutMetric.RPM, WorkoutMetric.WATTS, WorkoutMetric.RESISTANCE)
                        .mapNotNull { metric ->
                            val scalar = phase.metrics[metric] ?: return@mapNotNull null
                            val label = if (metric == WorkoutMetric.RESISTANCE) "Level readback" else HistoryPresentation.metricLabel(metric)
                            "$label ${HistoryPresentation.observationLabel(metric, scalar.mean)} avg (${HistoryPresentation.number(scalar.coverageRatio * 100)}%)"
                        }
                    lines.add("$name · ${phase.completedDurationSec}s: " +
                        metrics.ifEmpty { listOf("No observations") }.joinToString(" · "))
                }
            }
            val warnings = if (native.summary.unknownGap) listOf("Unobserved downtime excluded.") else emptyList()
            val recovery = RecoveryCollector(native.summary.activeMs / 1000,
                HistoryRecoveryBoundary.native(native.summary), native.summary.frozenPlan == null && !native.summary.unknownGap,
                native.summary.pausedMs > 0 || native.summary.unknownGap)
            val plots = database.nativeHistoryPlots(entry.key, native.summary.activeMs, recovery)
            return HistoryDetail(entry, lines, warnings, plots, null, recovery.result())
        }
        val record = requireNotNull(database.importedWorkout(entry.key))
        val summary = summary(record)
        lines.add("Reported duration: ${HistoryPresentation.number(entry.durationMinutes)} min")
        lines.add("Reported primary zone: ${HistoryPresentation.zone(summary)}")
        lines.add("Reported stress: ${HistoryPresentation.label(summary["stress_profile"] as? String)}")
        lines.add("Local ownership: " + database.importedOwnershipLabel(entry.key))
        lines.add("Original athlete: " + if (HistoryQuality.string(summary["athlete_id"]) == null) "Unknown" else "Recorded")
        if (entry.cancelled == true) lines.add("Ended early")
        val zones = summary["zone_minutes"] as? Map<*, *>
        if (zones != null) lines.add("Reported zone minutes: " + (1..5).joinToString(" · ") { zone ->
            "Z$zone ${HistoryPresentation.number((zones["z$zone"] as? Number)?.toDouble())}"
        })
        HistoryPresentation.reportedVo2(summary)?.let { lines.add(it) }
        val assessment = summary["vo2_assessment"] as? Map<*, *>
        if (assessment != null) {
            lines.add("Reported VO₂ fit: " + HistoryPresentation.label(assessment["fit_quality"] as? String))
            lines.add("Eligible stages: " + HistoryPresentation.number((assessment["eligible_stage_count"] as? Number)?.toDouble()))
            val diagnostics = assessment["diagnostics"] as? Map<*, *>
            val stages = (diagnostics?.get("stage_points") as? List<*>)
                ?: (diagnostics?.get("accepted_points") as? List<*>)
            for (value in stages.orEmpty().take(32)) {
                val stage = value as? Map<*, *> ?: continue
                val name = HistoryQuality.string(stage["stage_id"]) ?: "Stage"
                val watts = HistoryPresentation.number((stage["watts"] as? Number)?.toDouble())
                val bpm = HistoryPresentation.number((stage["steady_state_bpm"] as? Number)?.toDouble())
                val eligibility = when (stage["estimator_eligible"]) {
                    true -> "eligible"
                    false -> "not eligible"
                    else -> "eligibility unknown"
                }
                lines.add("$name: $watts W · $bpm BPM · $eligibility")
            }
        }
        HistoricalVo2Reader.replay(summary)?.let { lines.add(it.message) }
        val historicalOwner = HistoryQuality.string(summary["athlete_id"])
        if (historicalOwner != null && summary["external_session_id"] == entry.key.sessionId) {
            when (HistoricalPersonalization.evaluation(summary, historicalOwner, entry.key.sessionId)) {
                ReportedEvaluation.CHARACTERIZED -> lines.add("Reported personalization evaluation: characterized workload candidate (historical, diagnostic only).")
                ReportedEvaluation.RECORDED -> lines.add("Reported personalization evaluation: no characterized workload candidate.")
                ReportedEvaluation.UNSUPPORTED -> lines.add("Reported personalization record: unsupported or mismatched.")
                ReportedEvaluation.MISSING -> Unit
            }
        }
        val freestyle = summary["freestyle_ride_response"] as? Map<*, *>
        val workload = freestyle?.get("workload") as? Map<*, *>
        if (workload != null) {
            lines.add("Reported Freestyle work: " +
                HistoryPresentation.number((workload["observedWorkKj"] as? Number)?.toDouble()) + " kJ")
            lines.add("Reported workload status: " + HistoryPresentation.label(workload["workStatus"] as? String))
        }
        val response = summary["workout_response"]
        if (response != null) {
            val owner = HistoryQuality.string(summary["athlete_id"])
            val valid = owner != null && summary["external_session_id"] == entry.key.sessionId &&
                HistoricalResponseReader.valid(response, owner, entry.key.sessionId)
            lines.add(if (valid) "Historical workout response: valid v1 structure; raw consistency and machine provenance unverified"
                else "Historical workout response: unsupported or invalid contract")
        }
        val evidence = listOf(
            "resolved_prescription" to "Frozen prescription",
            "workout_response" to "Workout response",
            "freestyle_ride_response" to "Freestyle response",
            "freestyle_stable_observation" to "Freestyle observations",
            "vo2_evidence" to "VO₂ evidence",
            "shadow_prescription_evaluation" to "Personalization evaluation",
            "shadow_prescription_characterization" to "Personalization characterization",
            "athlete_fitness_snapshot" to "Athlete fitness snapshot",
            "execution_provenance" to "Execution provenance",
            "machine_guidance_trace" to "Machine guidance trace",
            "machine_decision_audit" to "Machine decision audit",
        ).filter { summary[it.first] != null }.map { it.second }
        if (evidence.isNotEmpty()) lines.add("Additional recorded metadata: " + evidence.joinToString(", "))
        val wall = if (entry.startedMs != null && entry.endedMs != null &&
            entry.startedMs >= 0 && entry.endedMs >= entry.startedMs) entry.endedMs - entry.startedMs else null
        val bound = listOfNotNull(entry.activeMs, wall).minOrNull()
        val seconds = bound?.let { it / 1000 + if (it % 1000 == 0L) 0 else 1 } ?: 0
        val recoverySeconds = if (entry.activeMs == null) 0L else bound?.let { it / 1000 } ?: 0L
        val traceInterval = ((summary["hr_trace"] as? Map<*, *>)?.get("sampling_interval_seconds") as? Number)
            ?.toLong()?.takeIf { it in 1L..60L } ?: 60L
        val recovery = RecoveryCollector(recoverySeconds,
            HistoryRecoveryBoundary.imported(summary, entry.key.sessionId, recoverySeconds),
            entry.activeMs != null && HistoryRecoveryBoundary.isFreestyle(summary) &&
                record.qualityFlags and HistoryQuality.INVALID_TIMING == 0L,
            entry.activeMs == null || entry.pausedMs == null || entry.pausedMs > 0 ||
                record.qualityFlags and HistoryQuality.INVALID_TIMING != 0L, traceInterval)
        val plots = importedPlots(entry.key, summary, seconds, recovery)
        if (entry.activeMs == null && seconds > 0) lines.add("Graph time axis uses recorded wall duration as an upper bound; active duration is unknown.")
        return HistoryDetail(entry, lines, HistoryPresentation.warnings(record.qualityFlags),
            plots, record.raw.toString(Charsets.UTF_8), recovery.result())
    }

    private fun importedPlots(key: HistoryKey, summary: Map<*, *>, seconds: Long,
        recovery: RecoveryCollector): List<HistoryPlot> {
        val builders = WorkoutMetric.values().associateWith { HistoryPlotBuilder(it, seconds) }
        for (store in listOf(HistoryStore.HR, HistoryStore.BIKE)) {
            var after = -1L
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val page = database.importedSamples(key, store, after, 100)
                if (page.isEmpty()) break
                for (record in page) {
                    val second = requireNotNull(record.key.second)
                    after = second
                    if (record.qualityFlags != 0L) continue
                    val row = HistoryJson.parse(record.raw).historyObject()
                    if (store == HistoryStore.HR) {
                        val value = (row["hr"] as? Number)?.toDouble() ?: continue
                        builders.getValue(WorkoutMetric.HR).add(second, value)
                        recovery.observe(WorkoutMetric.HR, second, value)
                    } else {
                        val sample = row["sample"].historyObject()
                        for ((metric, field, source) in listOf(
                            Triple(WorkoutMetric.RPM, "cadenceRpm", setOf("measured")),
                            Triple(WorkoutMetric.WATTS, "watts", setOf("measured_watts", "calibrated_watts")),
                            Triple(WorkoutMetric.RESISTANCE, "observedResistance", setOf("observed")),
                        )) {
                            val item = sample[field] as? Map<*, *> ?: continue
                            if (item["source"] !in source) continue
                            val freshness = (item["freshnessMs"] as? Number)?.toDouble() ?: continue
                            if (freshness !in 0.0..2500.0) continue
                            val value = (item["value"] as? Number)?.toDouble() ?: continue
                            builders.getValue(metric).add(second, value)
                            recovery.observe(metric, second, value)
                        }
                    }
                }
            }
        }
        val raw = builders.getValue(WorkoutMetric.HR).result()
        val trace = HistoryPlotBuilder(WorkoutMetric.HR, seconds)
        val samples = (summary["hr_trace"] as? Map<*, *>)?.get("samples") as? List<*>
        for (value in samples.orEmpty()) {
            val item = value as? Map<*, *> ?: continue
            val second = (item["t"] as? Number)?.toDouble() ?: continue
            if (!second.isFinite() || second < 0 || second % 1 != 0.0 || second >= seconds.toDouble()) continue
            val bpm = (item["hr"] as? Number)?.toDouble() ?: continue
            recovery.observe(WorkoutMetric.HR, second.toLong(), bpm, trace = true)
            if (raw.count == 0L) trace.add(second.toLong(), bpm)
        }
        val hr = if (raw.count > 0) raw else trace.result(trace = true)
        return listOf(hr) + WorkoutMetric.values().filter { it != WorkoutMetric.HR }.map { builders.getValue(it).result() }
    }
}
