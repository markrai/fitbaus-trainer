// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.bikebridge.protocol.BridgeHttpResult

internal object ProgressionHttpRoutes {
    private val privateHeaders = mapOf("Cache-Control" to "no-store",
        "Referrer-Policy" to "no-referrer", "X-Content-Type-Options" to "nosniff",
        "X-Frame-Options" to "DENY",
        "Content-Security-Policy" to "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'")

    fun matches(path: String): Boolean {
        val route = path.substringBefore('?')
        return route == "/" || route == "/progression" || route.startsWith("/progression/") ||
            route == "/api/v1/progression" || route.startsWith("/api/v1/progression/")
    }

    private fun reply(status: Int, reason: String, body: String, type: String = "application/json; charset=utf-8",
        extra: Map<String, String> = emptyMap()) = BridgeHttpResult(status, reason, body, type, privateHeaders + extra)

    fun unavailable() = reply(503, "Service Unavailable", """{"status":"unavailable"}""")

    fun handle(method: String, path: String, runtime: NativeWorkoutRuntime?,
        asset: (String) -> String): BridgeHttpResult =
        dispatch(method, path, { runtime?.athleteScope() }, asset) { scope ->
            val target = runtime ?: return@dispatch unavailable()
            when (target.requestProgression(scope)) {
                ProgressionRequestState.UNAVAILABLE -> unavailable()
                ProgressionRequestState.FAILED -> reply(503, "Service Unavailable", """{"status":"failed"}""")
                ProgressionRequestState.LOADING -> reply(202, "Accepted", """{"status":"loading"}""",
                    extra = mapOf("Retry-After" to "2"))
                ProgressionRequestState.READY -> {
                    val snapshot = target.currentProgression(scope) ?: return@dispatch unavailable()
                    val athlete = target.activeAthlete() ?: return@dispatch unavailable()
                    if (athlete.id != scope.athleteId) return@dispatch unavailable()
                    target.requestRecommendation()
                    val body = ProgressionHttpJson.snapshot(snapshot, athlete.name, ProgressionHttpJson.learning(target, scope))
                    val result = when (path) {
                        "/api/v1/progression/export.csv" -> reply(200, "OK", ProgressionCsv.encode(body),
                            "text/csv; charset=utf-8", exportHeaders(snapshot, "csv"))
                        "/api/v1/progression/export.json" -> reply(200, "OK", body,
                            extra = exportHeaders(snapshot, "json"))
                        else -> reply(200, "OK", body)
                    }
                    if (target.currentProgression(scope) !== snapshot || target.athleteScope() != scope) unavailable()
                    else result
                }
            }
        }

    private fun exportHeaders(snapshot: AthleteProgressionSnapshot, extension: String) = mapOf(
        "Content-Disposition" to "attachment; filename=\"fitbaus-progression.$extension\"",
        "X-Fitbaus-Snapshot-Revision" to snapshot.revision.toString(),
        "X-Fitbaus-Snapshot-Generated" to snapshot.generatedWallMs.toString(),
    )

    fun forbidden() = reply(403, "Forbidden", """{"status":"local_address_required"}""")

    internal fun dispatch(method: String, path: String, selected: () -> AthleteScope?,
        asset: (String) -> String, data: (AthleteScope) -> BridgeHttpResult): BridgeHttpResult {
        if (method != "GET") return reply(405, "Method Not Allowed", """{"status":"method_not_allowed"}""",
            extra = mapOf("Allow" to "GET"))
        val file = when (path) {
            "/", "/progression", "/progression/" -> "index.html" to "text/html; charset=utf-8"
            "/progression/dashboard.js" -> "dashboard.js" to "application/javascript; charset=utf-8"
            "/progression/dashboard.css" -> "dashboard.css" to "text/css; charset=utf-8"
            else -> null
        }
        if (file != null) return try { reply(200, "OK", asset(file.first), file.second) }
            catch (_: Exception) { unavailable() }
        if (path !in setOf("/api/v1/progression", "/api/v1/progression/export.csv",
                "/api/v1/progression/export.json")) return reply(404, "Not Found", """{"status":"not_found"}""")
        val scope = selected() ?: return unavailable()
        val result = try { data(scope) } catch (_: Exception) { unavailable() }
        if (selected() != scope) return unavailable()
        return result.copy(headers = result.headers + privateHeaders)
    }
}
