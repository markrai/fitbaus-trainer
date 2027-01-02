// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.bikebridge.protocol.BridgeHttpResult
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ProgressionHttpTest {
    private val a = AthleteScope("private-athlete", "private-scope-token")
    private val b = AthleteScope("other-athlete", "other-scope")
    private val day = LocalDate.of(2026, 12, 28)
    private fun data() = HistoricalProgression(2, listOf(HistoricalWeek(day, 30.5, 5.0, 2, 1, 25.0)),
        listOf(0.0, 1.0, 2.0, 3.0, 4.0), 1, HistoricalSeries("native", listOf(HistoricalPoint(day, 123.0))),
        null, null, mapOf("recovery" to listOf(HistoricalPoint(day, 12.0))), 1, mapOf("excluded" to 1),
        true, 1, 1, ObservedBands(listOf(ObservedBandSeries("native", 80,
            listOf(ObservedBandPoint(day, "native", 80, 130.0, 100))))))

    @Test
    fun openReadOnlyRoutesRecheckAthleteScope() {
        var selected: AthleteScope? = a
        var reads = 0
        fun call(method: String = "GET", path: String = "/api/v1/progression",
            switch: Boolean = false) = ProgressionHttpRoutes.dispatch(method, path, { selected }, { "asset:$it" }) {
            reads++
            if (switch) selected = b
            BridgeHttpResult(200, "OK", """{"progression":"value"}""")
        }
        assertEquals(405, call("POST").statusCode)
        assertEquals(405, call("OPTIONS").statusCode)
        assertEquals(404, call(path = "/api/v1/progression?athlete=other").statusCode)
        assertEquals(405, call("POST", path = "/api/v1/progression/export.csv").statusCode)
        assertTrue(ProgressionHttpRoutes.matches("/"))
        val root = call(path = "/")
        assertEquals(200, root.statusCode)
        assertEquals("asset:index.html", root.body)
        assertEquals(405, call("POST", path = "/").statusCode)
        val page = call(path = "/progression")
        assertEquals(200, page.statusCode)
        assertTrue(page.contentType.startsWith("text/html"))
        assertEquals("asset:index.html", page.body)
        assertEquals("asset:dashboard.js", call(path = "/progression/dashboard.js").body)
        assertEquals("asset:dashboard.css", call(path = "/progression/dashboard.css").body)
        assertEquals(404, call(path = "/progression/../anything").statusCode)
        assertEquals(0, reads)
        val result = call()
        assertEquals(200, result.statusCode)
        assertEquals("no-store", result.headers["Cache-Control"])
        assertFalse(result.headers.keys.any { it.startsWith("Access-Control") })
        assertEquals(200, call(path = "/api/v1/progression/export.csv").statusCode)
        assertEquals(200, call(path = "/api/v1/progression/export.json").statusCode)
        assertEquals(503, call(path = "/api/v1/progression/export.csv", switch = true).statusCode)
        assertEquals(4, reads)
        selected = null
        assertEquals(503, call().statusCode)
        assertEquals(4, reads)
    }

    @Test
    fun dashboardAssetsUseSharedMetricsWithoutExternalDependenciesOrCredentials() {
        val folder = java.io.File("src/main/assets/progression")
        val html = folder.resolve("index.html").readText()
        val js = folder.resolve("dashboard.js").readText()
        assertTrue(html.contains("/progression/dashboard.js"))
        assertTrue(html.contains("/progression/dashboard.css"))
        assertTrue(html.contains("id=\"loading-spinner\""))
        assertTrue(folder.resolve("dashboard.css").readText().contains("@keyframes progression-spin"))
        assertTrue(js.contains("setStatus('Analyzing training history. Please wait…',true)"))
        assertTrue(js.contains("byId('loading-spinner').hidden=!loading"))
        assertTrue(js.contains("setStatus('Progression temporarily unavailable. Refresh to retry.')"))
        assertTrue(html.contains("id=\"export-csv\" disabled"))
        assertTrue(html.contains("id=\"export-json\" disabled"))
        assertTrue(js.contains("fetch('/api/v1/progression/export.'+format"))
        assertTrue(js.contains("X-Fitbaus-Snapshot-Revision"))
        assertFalse(html.contains("Access code"))
        assertFalse(js.contains("X-Fitbaus-Progression-Code"))
        assertFalse(js.contains("innerHTML"))
        assertTrue(js.contains("fetch('/api/v1/progression'"))
        for (field in listOf("weeks", "trainingDays", "longestActiveMinutes", "heartRate", "power",
            "recovery", "hrAtLoad", "loadAtHr", "drift", "zoneMinutes", "reasons", "learning")) {
            assertTrue(js.contains(field), field)
        }
    }

    @Test
    fun dashboardGroupsUserQuestionsAndKeepsRecoveryProvenance() {
        val folder = java.io.File("src/main/assets/progression")
        val html = folder.resolve("index.html").readText()
        val js = folder.resolve("dashboard.js").readText()
        assertTrue(html.contains("<h1>My Fitness</h1>"))
        assertTrue(html.indexOf("id=\"summary\"") < html.indexOf("id=\"primary\""))
        assertTrue(html.indexOf("id=\"primary\"") < html.indexOf("id=\"learning\""))
        assertTrue(html.indexOf("id=\"learning\"") < html.indexOf("id=\"diagnostics\""))
        assertTrue(js.contains("aerobicPanel(primary,value.aerobicPerformance)"))
        assertTrue(js.contains("endurancePanel(primary,weeks)"))
        assertTrue(js.contains("consistencyPanel(primary,weeks)"))
        assertTrue(js.contains("recoveryPanel(primary,value.recovery)"))
        assertTrue(js.contains("hrvPanel(primary,value.hrv)"))
        assertTrue(js.contains("vo2Panel(primary,value.vo2)"))
        assertTrue(js.contains("hrvDiagnostics(diag,value.hrv)"))
        assertTrue(js.contains("'Clinical',ref.low"))
        assertTrue(js.contains("'Typical',ref.typical"))
        assertTrue(js.contains("'Athletic',ref.higher"))
        assertTrue(js.contains("recoveryDiagnostics(diag,value.recovery)"))
        assertTrue(js.contains("observed(diag,'Observed HR at reported power'"))
        assertTrue(js.contains("observed(diag,'Observed power at heart rate'"))
        assertTrue(js.contains("a.planId===rec.planId"))
        assertTrue(js.contains("Daily medians, not necessarily from one ride"))
        assertTrue(js.contains("recoveryAge(date)"))
        assertTrue(js.contains("utcDay(),value.athleteName"))
        assertTrue(js.contains("age.title=date+' (UTC)'"))
        assertTrue(js.contains("Illustrative ranges, not clinical classifications"))
        assertTrue(js.contains("if(known){"))
        assertTrue(js.contains("No reading"))
        assertTrue(js.contains("values.get(minute)"))
        assertTrue(folder.resolve("dashboard.css").readText().contains(".recovery-legend{display:grid"))
        assertTrue(js.contains("No fitness trend or percentage change is established"))
    }

    @Test
    fun snapshotSerializesExistingMetricsWithoutInternalIdentityOrCredentials() {
        val snapshot = AthleteProgressionSnapshot(a, 7, 123L, data())
        val text = ProgressionHttpJson.snapshot(snapshot, "Athlete <name>", JSONObject().put("adaptiveEnabled", false))
        val json = JSONObject(text)
        assertEquals(1, json.getInt("schemaVersion"))
        assertEquals(7, json.getInt("revision"))
        assertEquals("Athlete <name>", json.getString("athleteName"))
        assertEquals(30.5, json.getJSONArray("weeks").getJSONObject(0).getDouble("activeMinutes"))
        assertEquals(25.0, json.getJSONArray("weeks").getJSONObject(0).getDouble("longestActiveMinutes"))
        assertEquals(100, json.getJSONObject("observed").getJSONArray("heartRate").getJSONObject(0)
            .getJSONArray("points").getJSONObject(0).getInt("seconds"))
        assertTrue(json.isNull("loadAtHr"))
        assertFalse(text.contains(a.athleteId))
        assertFalse(text.contains(a.token))
    }

    @Test
    fun hrvSnapshotAndCsvPreserveCompletedObservationAndMissingBaseline() {
        val row = StoredPreWorkoutHrv(1798675200000L, 42.0, 75.0, 60000.0, 75, 74, 2,
            PreWorkoutHrvCapture.ALGORITHM)
        val snapshot = AthleteProgressionSnapshot(a, 8, 1798848000000L,
            data().copy(hrv = HrvProgression.build(listOf(row))))
        val encoded = ProgressionHttpJson.snapshot(snapshot, "Athlete", JSONObject())
        val hrv = JSONObject(encoded).getJSONObject("hrv")
        assertEquals(42.0, hrv.getJSONArray("daily").getJSONObject(0).getDouble("rmssdMs"))
        assertEquals(75.0, hrv.getJSONArray("observations").getJSONObject(0).getDouble("meanHrBpm"))
        assertTrue(hrv.getJSONObject("baseline").isNull("lowerMs"))
        assertTrue(hrv.getJSONArray("daily").getJSONObject(0).isNull("rollingMs"))
        val csv = ProgressionCsv.encode(encoded)
        assertTrue(csv.contains("\"hrvObservation\",\"rmssdMs\""))
        assertTrue(csv.contains("\"hrvDaily\",\"meanHrBpm\""))
        assertFalse(csv.contains("\"hrvBaseline\",\"lowerMs\""))
        assertFalse(encoded.contains(a.athleteId))
        assertFalse(encoded.contains(a.token))
    }

    @Test
    fun vo2ExportsKeepHistoricalAndManualSourcesSeparate() {
        val history = HistoricalVo2Observation(1798675200000L, 42.0, 2, 3, "high", 3, Vo2ReplayStatus.AGREES)
        val snapshot = AthleteProgressionSnapshot(a, 9, 1798848000000L,
            data().copy(vo2 = Vo2Progression(listOf(history), 1, 0, ManualVo2(35.0, 1798761600000L))))
        val encoded = ProgressionHttpJson.snapshot(snapshot, "Athlete", JSONObject())
        val vo2 = JSONObject(encoded).getJSONObject("vo2")
        assertEquals(35.0, vo2.getJSONObject("manual").getDouble("value"))
        assertEquals(42.0, vo2.getJSONArray("historical").getJSONObject(0).getDouble("reportedEstimate"))
        assertEquals("AGREES", vo2.getJSONArray("historical").getJSONObject(0).getString("replay"))
        val csv = ProgressionCsv.encode(encoded)
        assertTrue(csv.contains("\"vo2Manual\",\"value\""))
        assertTrue(csv.contains("\"vo2Historical\",\"reportedEstimate\""))
        assertFalse(encoded.contains(a.athleteId))
    }

    @Test
    fun asyncRequestDoesNotWaitForAnalysisAndSharesNativeResult() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        AthleteProgressionService({ it == a }, {
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            data()
        }).use { service ->
            assertEquals(ProgressionRequestState.LOADING, service.request(a))
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertEquals(ProgressionRequestState.LOADING, service.request(a))
            assertNull(service.current(a))
            release.countDown()
            val result = service.read(a)
            assertEquals(ProgressionRequestState.READY, service.request(a))
            assertSame(result, service.current(a))
        }
    }
}
