// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.bikebridge.protocol.BridgeMachineJson
import com.fitbaus.bikebridge.protocol.BridgeMetricJson
import com.fitbaus.bikebridge.protocol.NativeTelemetrySnapshot
import com.fitbaus.bikebridge.protocol.PairingToken
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.atomic.AtomicLong

class BridgeUiStateTest {
    private val streaming = NativeTelemetrySnapshot(
        connected = true,
        initialized = true,
        snapshotAt = "2026-11-09T20:00:00.000Z",
        resistance = BridgeMetricJson(0, "2026-11-09T20:00:00.000Z", true),
        rpm = BridgeMetricJson(0, "2026-11-09T20:00:00.000Z", true),
        watts = BridgeMetricJson(0, "2026-11-09T20:00:00.000Z", true),
        machine = BridgeMachineJson(type = "Bike", canSetResistance = true, maxResistanceLevel = 22.0),
    )

    @Test
    fun streamingMatchesLegacyReferenceScreen() {
        val state = BridgeUiStateMapper.map(UsbPhase.Streaming, "polling warm-state primary=7 maxR=22", streaming)
        assertEquals("Streaming telemetry", BridgeUiStateMapper.statusRow(state))
        assertEquals("Connected (VID 8508 PID 2)", state.usbText)
        assertEquals("Initialized", state.initText)
        assertEquals("Bike", state.machineText)
        assertEquals("Connected / Initialized", BridgeUiStateMapper.bikeRow(streaming))
        assertEquals("Available", BridgeUiStateMapper.controlRow(streaming))
        assertEquals("0", BridgeUiStateMapper.formatGrid(BridgeUiStateMapper.currentValue(streaming.resistance)))
        assertEquals("—", BridgeUiStateMapper.formatGrid(streaming.requestedResistance))
    }

    @Test
    fun startingMatchesLegacyStartingState() {
        val state = BridgeUiStateMapper.starting()
        assertEquals("Starting - Application starting", BridgeUiStateMapper.statusRow(state))
        assertEquals("Disconnected", state.usbText)
        assertEquals("Not initialized", state.initText)
        assertEquals("Unknown", state.machineText)
        assertEquals("Not connected / Not initialized", BridgeUiStateMapper.bikeRow(null))
        assertEquals("Unavailable", BridgeUiStateMapper.controlRow(null))
    }

    @Test
    fun noOperatorStringMentionsShire() {
        for (phase in UsbPhase.values()) {
            val state = BridgeUiStateMapper.map(phase, "usb rejected: no normal-mode brainboard device found", streaming)
            val all = listOf(state.statusText, state.usbText, state.initText, state.machineText, state.detail)
            assertFalse(all.any { it.contains("shire", ignoreCase = true) }, "$phase $all")
        }
    }

    @Test
    fun permissionAndNotFoundUseLegacyWording() {
        val offline = streaming.copy(connected = false)
        val permission = BridgeUiStateMapper.map(UsbPhase.PermissionRequired, "usb permission required", offline)
        assertEquals("USB permission required - USB permission required", BridgeUiStateMapper.statusRow(permission))
        assertEquals("Permission required (VID 8508 PID 2)", permission.usbText)
        val missing = BridgeUiStateMapper.map(
            UsbPhase.DeviceNotFound,
            "usb rejected: no normal-mode brainboard device found",
            offline,
        )
        assertEquals("USB device not found - no normal-mode brainboard device found", BridgeUiStateMapper.statusRow(missing))
        assertEquals("Not found", missing.usbText)
        val bootloader = BridgeUiStateMapper.map(
            UsbPhase.DeviceNotFound,
            "usb rejected: bootloader PID 0x99 for VID 0x213c present; opening refused",
            offline,
        )
        assertEquals("Bootloader VID 8508 PID 153", bootloader.usbText)
        val disconnected = BridgeUiStateMapper.map(UsbPhase.Disconnected, "usb detached", offline)
        assertEquals("Console disconnected - usb detached", BridgeUiStateMapper.statusRow(disconnected))
        assertEquals("Disconnected", disconnected.usbText)
        assertEquals("Disconnected", disconnected.initText)
    }

    @Test
    fun staleMetricsRenderAsUnknownLikeLegacyDisconnect() {
        val stale = streaming.copy(
            connected = false,
            rpm = BridgeMetricJson(55, "2026-11-09T20:00:00.000Z", false),
        )
        assertNull(BridgeUiStateMapper.currentValue(stale.rpm))
        assertEquals("—", BridgeUiStateMapper.formatGrid(BridgeUiStateMapper.currentValue(stale.rpm)))
        assertEquals("Unavailable", BridgeUiStateMapper.controlRow(stale))
    }

    @Test
    fun gridValueSizeMatchesLegacyFormulaOnConsole() {
        val sp = BridgeUiStateMapper.gridValueSp(1280, 800, 1f, 1f)
        assertEquals(159.083f, sp, 0.01f)
        assertEquals(sp, BridgeUiStateMapper.gridValueSp(1280, 752, 1f, 1f), 0.001f)
        assertEquals(56f, BridgeUiStateMapper.gridValueSp(1280, 100, 1f, 1f), 0.001f)
        assertEquals(168f, BridgeUiStateMapper.gridValueSp(10_000, 2_000, 1f, 1f), 0.001f)
        assertEquals(24f, BridgeUiStateMapper.gridValueSp(100, 800, 1f, 1f), 0.001f)
    }

    @Test
    fun versionLabelFormatsRepresentativeProductVersions() {
        val cases = listOf(
            "1.0.0" to "v1.0.0",
            "1.0.1" to "v1.0.1",
            "1.4.7" to "v1.4.7",
            "2.0.0" to "v2.0.0",
            "2.12.35" to "v2.12.35",
            "v1.0.0" to "v1.0.0",
            "V2.0.0" to "v2.0.0",
            " 1.0.1 " to "v1.0.1",
            " v2.12.35 " to "v2.12.35",
        )
        for ((input, expected) in cases) {
            val label = BridgeUiStateMapper.versionLabel(input)
            assertEquals(expected, label, input)
            assertEquals('v', label.first(), input)
            assertFalse(label.substring(1).startsWith("v", ignoreCase = true), input)
        }
    }

    @Test
    fun versionLabelRejectsEmptyOrMalformedProductVersions() {
        for (input in listOf("", "   ", "v", "V", "1.0", "1.0.0.0", "v1.0", "10.0.0-rc.1", "latest", "vv1.0.0", "1.100.0", "1.0.100")) {
            assertThrows(IllegalArgumentException::class.java, { BridgeUiStateMapper.versionLabel(input) }, input)
        }
    }

    @Test
    fun versionLabelMatchesInstalledBuildConfigContract() {
        val installed = BuildConfig.VERSION_NAME.trim()
        assertTrue(Regex("""^\d+\.\d+\.\d+$""").matches(installed), installed)
        val minor = installed.split('.')[1].toLong()
        val patch = installed.split('.')[2].toLong()
        assertTrue(minor in 0L..99L, installed)
        assertTrue(patch in 0L..99L, installed)
        val expected = "v$installed"
        assertEquals(expected, BridgeUiStateMapper.versionLabel(BuildConfig.VERSION_NAME))
        assertEquals(expected, BridgeUiStateMapper.versionLabel("v$installed"))
        assertEquals(expected, BridgeUiStateMapper.versionLabel("V$installed"))
        assertEquals(expected, BridgeUiStateMapper.versionLabel(" $installed "))
    }

    @Test
    fun legacyDpRounding() {
        assertEquals(16, BridgeUiStateMapper.dp(16, 1f))
        assertEquals(108, BridgeUiStateMapper.dp(108, 1f))
        assertEquals(24, BridgeUiStateMapper.dp(16, 1.5f))
        assertEquals(2, BridgeUiStateMapper.dp(1, 1.5f))
    }

    @Test
    fun lanEndpointPrefersRoutableIpv4() {
        val candidates = listOf(
            LanIpv4Candidate("127.0.0.1", isUp = true, isLoopback = true),
            LanIpv4Candidate("169.254.3.4", isUp = true, isLoopback = false),
            LanIpv4Candidate("10.0.0.9", isUp = false, isLoopback = false),
            LanIpv4Candidate("192.168.1.226", isUp = true, isLoopback = false),
        )
        assertEquals("192.168.1.226:8765", LanEndpointDisplay.format(8765, candidates))
        assertEquals("169.254.3.4:8765", LanEndpointDisplay.format(8765, candidates.take(3)))
        assertEquals("0.0.0.0:8765", LanEndpointDisplay.format(8765, emptyList()))
    }

    @Test
    fun dashboardKeepsTelemetryCaptionsAndPaletteWithoutDiagnosticRows() {
        val activity = File("src/main/kotlin/com/fitbaus/bikebridge/host/NativeBridgeActivity.kt").readText()
        val source = File("src/main/kotlin/com/fitbaus/bikebridge/host/BridgeDashboardView.kt").readText()
        val diagnostics = File("src/main/kotlin/com/fitbaus/bikebridge/host/BridgeDiagnosticsView.kt").readText()
        for (caption in listOf("\"RPM\"", "\"WATTS\"", "\"RESISTANCE\"", "\"HR\"")) {
            assertTrue(source.contains(caption), caption)
        }
        for (caption in listOf(
            "\"DIAGNOSTICS\"", "\"STATUS\"", "\"USB\"", "\"INIT\"", "\"BIKE\"", "\"CONTROL\"",
            "\"REQUESTED\"", "\"OBSERVED\"", "\"MACHINE\"", "\"BRIDGE\"", "\"HTTP\"",
        )) {
            assertFalse(source.contains(caption), caption)
            assertTrue(diagnostics.contains(caption), caption)
        }
        assertFalse(source.contains("\"SHIRE\""))
        assertTrue(source.contains("setWorkoutContent"))
        assertFalse(activity.contains("bindHttpEndpoint("))
        for (color in listOf(
            "Color.rgb(180, 180, 180)", "Color.rgb(140, 140, 140)", "Color.rgb(48, 48, 48)",
            "Color.rgb(255, 0, 255)", "Color.rgb(0, 150, 255)", "Color.rgb(255, 140, 0)", "Color.rgb(255, 40, 40)",
        )) {
            assertTrue(source.contains(color), color)
        }
        val header = File("src/main/kotlin/com/fitbaus/bikebridge/host/BridgeNavigationHeader.kt").readText()
        assertTrue(header.contains("\"FITBAUS\""))
        assertTrue(activity.contains("FLAG_KEEP_SCREEN_ON"))
    }

    @Test
    fun dashboardNoticePreservesEquipmentAndHttpProblemsButHidesNormalDiagnostics() {
        val ready = BridgeUiStateMapper.map(UsbPhase.Streaming, "polling", streaming)
        assertNull(BridgeUiStateMapper.dashboardNotice(ready, streaming, null))
        assertEquals("Bridge unavailable. See Settings > Diagnostics.",
            BridgeUiStateMapper.dashboardNotice(ready, streaming, "bind failed"))
        val consoleOnly = streaming.copy(machine = streaming.machine.copy(canSetResistance = false))
        assertNull(BridgeUiStateMapper.dashboardNotice(ready, consoleOnly, null))
        assertEquals("Remote resistance disabled", BridgeUiStateMapper.controlRow(consoleOnly))
        assertEquals("Bike not ready. See Settings > Diagnostics.",
            BridgeUiStateMapper.dashboardNotice(ready, consoleOnly.copy(initialized = false), null))
        assertEquals("Bridge unavailable. See Settings > Diagnostics.",
            BridgeUiStateMapper.dashboardNotice(ready, consoleOnly, "bind failed"))
        assertEquals("Bike not ready. See Settings > Diagnostics.",
            BridgeUiStateMapper.dashboardNotice(ready, streaming.copy(connected = false), null))
        assertEquals("Starting", BridgeUiStateMapper.dashboardNotice(BridgeUiStateMapper.starting(), null, null))
        for (phase in listOf(UsbPhase.DeviceNotFound, UsbPhase.PermissionRequired, UsbPhase.InitializationFailed, UsbPhase.Disconnected)) {
            val state = BridgeUiStateMapper.map(phase, "test failure", streaming)
            assertEquals(state.statusText + ". See Settings > Diagnostics.",
                BridgeUiStateMapper.dashboardNotice(state, streaming, null))
        }
    }

    @Test
    fun dashboardEndpointCachesAddressForTenRefreshesAndForcesOnResume() {
        var lookups = 0
        val endpoint = DashboardEndpointState { "192.168.1.${++lookups}:8765" }
        assertEquals("192.168.1.1:8765", endpoint.refresh(false, null, null))
        repeat(9) {
            assertEquals("192.168.1.1:8765", endpoint.refresh(false, true, null))
        }
        assertEquals(1, lookups)
        assertEquals("192.168.1.2:8765", endpoint.refresh(false, true, null))
        assertEquals("192.168.1.3:8765", endpoint.refresh(true, true, null))
        assertEquals(3, lookups)
    }

    @Test
    fun dashboardEndpointShowsLiveBindErrorWithoutDiscardingCachedAddress() {
        var lookups = 0
        val endpoint = DashboardEndpointState { lookups++; "192.168.1.200:8765" }
        assertEquals("Not listening - bind failed", endpoint.refresh(false, false, "bind failed"))
        assertEquals("Not listening - address in use", endpoint.refresh(false, false, "address in use"))
        assertEquals("192.168.1.200:8765", endpoint.refresh(false, true, "address in use"))
        assertEquals("192.168.1.200:8765", endpoint.refresh(false, false, null))
        assertEquals("192.168.1.200:8765", endpoint.refresh(false, null, null))
        assertEquals(1, lookups)
    }
}

class BridgeStoresTest {
    @Test
    fun heartRateIsFreshForThreeSeconds() {
        val now = AtomicLong(1_000_000L)
        val store = HeartRateStore { now.get() }
        assertNull(store.displayBpm())
        store.record(142)
        assertEquals(142, store.displayBpm())
        now.addAndGet(3_000L)
        assertEquals(142, store.displayBpm())
        now.addAndGet(1L)
        assertNull(store.displayBpm())
        assertEquals(HeartRateView(142, false), store.view())
        store.record(150)
        now.addAndGet(-10L)
        assertNull(store.displayBpm())
        assertNull(store.view())
    }

    @Test
    fun brightnessPersistsAndRejectsOutOfRange() {
        val persisted = MemoryInt()
        val store = BrightnessStore(persisted)
        assertNull(store.percent())
        store.record(35)
        assertEquals(35, store.percent())
        assertEquals(35, persisted.value)
        val revision = store.revision
        store.record(101)
        assertEquals(35, store.percent())
        assertEquals(revision, store.revision)
        assertEquals(35, BrightnessStore(persisted).percent())
        persisted.value = 400
        assertNull(BrightnessStore(persisted).percent())
    }

    @Test
    fun brightnessLatestSelectionSurvivesStoreRecreationIncludingMinimumAndMaximum() {
        val persisted = MemoryInt(65)
        val store = BrightnessStore(persisted)
        assertEquals(65, store.percent())
        for (percent in listOf(30, 75, 0, 100, 42)) {
            store.record(percent)
            assertEquals(percent, BrightnessStore(persisted).percent())
            assertEquals(percent, persisted.value)
        }
    }

    @Test
    fun brightnessWindowMappingMatchesLegacy() {
        assertEquals(0.01f, BrightnessLimits.toWindowBrightness(0), 0.0001f)
        assertEquals(0.01f, BrightnessLimits.toWindowBrightness(1), 0.0001f)
        assertEquals(0.5f, BrightnessLimits.toWindowBrightness(50), 0.0001f)
        assertEquals(1f, BrightnessLimits.toWindowBrightness(100), 0.0001f)
    }

    @Test
    fun pairingTokenIsCreatedOncePersistedAndRegenerated() {
        val persisted = MemoryString()
        val store = PairingTokenStore(persisted)
        val token = store.token()
        assertEquals(8, token.length)
        assertEquals(token, persisted.value)
        assertEquals(token, PairingTokenStore(persisted).token())
        val fresh = store.regenerate()
        assertNotEquals(token, fresh)
        assertEquals(fresh, persisted.value)
        persisted.value = "corrupt"
        val repaired = PairingTokenStore(persisted).token()
        assertEquals(8, repaired.length)
        assertNotEquals("corrupt", repaired)
    }

    @Test
    fun storedLegacyHexTokenIsReplacedWithShortCode() {
        val persisted = MemoryString()
        persisted.value = "00112233445566778899aabbccddeeff"
        val token = PairingTokenStore(persisted).token()
        assertEquals(8, token.length)
        assertTrue(token.all { it in PairingToken.GENERATED_ALPHABET }, token)
        assertEquals(token, persisted.value)
    }

    @Test
    fun storedShortCodeIsKeptAcrossRestarts() {
        val persisted = MemoryString()
        persisted.value = "XB5G5132"
        assertEquals("XB5G5132", PairingTokenStore(persisted).token())
        assertEquals("XB5G5132", persisted.value)
    }

    private class MemoryInt(var value: Int? = null) : IntPersistence {
        override fun load(): Int? = value
        override fun save(value: Int) {
            this.value = value
        }
    }

    private class MemoryString(var value: String? = null) : StringPersistence {
        override fun load(): String? = value
        override fun save(value: String) {
            this.value = value
        }
    }

    @Test
    fun dashboardHrvIsOnlyACompactHeartRateCornerOverlay() {
        val root = java.io.File("src/main/kotlin/com/fitbaus/bikebridge/host")
        val source = root.resolve("BridgeDashboardView.kt").readText()
        val strap = root.resolve("NativeChestStrap.kt").readText()
        assertTrue(source.contains("label(\"\", 10f, LABEL_COLOR)"))
        assertTrue(source.contains("addStatTile(grid, \"HR\", valueSp, labelSp, false, hrvValue)"))
        assertTrue(source.contains("Gravity.BOTTOM or Gravity.END"))
        assertTrue(source.contains("if (hrv == null) View.GONE else View.VISIBLE"))
        assertTrue(source.contains("heartRate?.takeIf { it.fresh }?.hrv?.displayValue"))
        assertTrue(strap.contains("hrv.connect(token, SystemClock.elapsedRealtime())"))
        assertTrue(strap.contains("hrv.receive(token, parsed, received)"))
        assertTrue(strap.contains("hrv.disconnect()"))
    }

}
