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
    fun codeIsTemporaryScopedRevocableAndIndependentOfEquipmentPairing() {
        var now = 100L
        val access = ProgressionAccess { now }
        assertFalse(access.accepts(a, "ABCDEFGH"))
        val code = access.grant(a)
        assertEquals(12, code.length)
        assertTrue(access.accepts(a, code))
        assertFalse(access.accepts(b, code))
        assertFalse(access.accepts(a.copy(token = "new"), code))
        now += 3_600_000L
        assertFalse(access.accepts(a, code))
        val next = access.grant(a)
        access.revokeOtherScope(b)
        assertFalse(access.accepts(a, next))
        val last = access.grant(b)
        access.revoke()
        assertFalse(access.accepts(b, last))
    }

    @Test
    fun authorizationPrecedesDataAccessAndRechecksAfterCalculation() {
        val access = ProgressionAccess { 0L }
        var selected = a
        var reads = 0
        val code = access.grant(a)
        fun call(method: String = "GET", path: String = "/api/v1/progression", token: String? = null,
            switch: Boolean = false) = ProgressionHttpRoutes.dispatch(method, path, token, access, { selected }) {
            reads++
            if (switch) selected = b
            BridgeHttpResult(200, "OK", """{"private":"value"}""")
        }
        assertEquals(401, call().statusCode)
        assertEquals(405, call("POST", token = code).statusCode)
        assertEquals(405, call("OPTIONS", token = code).statusCode)
        assertEquals(404, call(path = "/api/v1/progression?code=$code").statusCode)
        val page = call(path = "/progression")
        assertEquals(200, page.statusCode)
        assertTrue(page.contentType.startsWith("text/html"))
        assertFalse(page.body.contains(code))
        assertEquals(0, reads)
        val result = call(token = code)
        assertEquals(200, result.statusCode)
        assertEquals("no-store", result.headers["Cache-Control"])
        assertFalse(result.headers.keys.any { it.startsWith("Access-Control") })
        assertEquals(401, call(token = code, switch = true).statusCode)
        assertEquals(2, reads)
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
