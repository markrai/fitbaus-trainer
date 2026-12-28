// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.fitbaus.arcade.ExternalWebcamPreview
import com.fitbaus.arcade.UvcZoomCapability
import com.fitbaus.arcade.UvcZoomPreference
import com.fitbaus.bikebridge.host.controller.ControllerDevices
import com.fitbaus.bikebridge.host.controller.GameControlCatalog
import com.fitbaus.bikebridge.host.controller.GameControlBindings
import com.fitbaus.bikebridge.host.arcade.ArcadeMode
import com.fitbaus.bikebridge.host.books.TranscriberSettingsPanel
import com.fitbaus.bikebridge.host.controller.ExclusiveHid
import com.fitbaus.bikebridge.host.controller.AutoControllerOwnership
import com.fitbaus.bikebridge.host.controller.ExclusiveHidPolicy
import com.fitbaus.bikebridge.host.controller.HidBinding
import com.fitbaus.bikebridge.host.controller.HidReport
import com.fitbaus.bikebridge.host.uvc.UvcCameraHost
import com.fitbaus.bikebridge.host.uvc.UvcDeviceInfo
import com.fitbaus.bikebridge.host.uvc.UvcDeviceSelector
import com.fitbaus.bikebridge.host.uvc.UvcProcess
import com.fitbaus.bikebridge.host.uvc.WebcamZoomStore
import com.fitbaus.bikebridge.protocol.BridgeHttpJson
import com.fitbaus.bikebridge.protocol.BridgeHttpRouter
import com.fitbaus.bikebridge.protocol.PairingToken
import java.util.concurrent.atomic.AtomicInteger

internal const val CONTROLLER_GAME_CONTEXT = "com.fitbaus.bikebridge.CONTROLLER_GAME"

class PairingActivity : Activity() {
    private enum class SettingsTab { Basic, Webcams, Controllers, Analytics, Transcriber, Diagnostics }

    private val uiHandler = Handler(Looper.getMainLooper())
    private lateinit var brightnessSeek: SeekBar
    private lateinit var brightnessValue: TextView
    private lateinit var endpointValue: TextView
    private lateinit var tokenValue: TextView
    private lateinit var strapStatus: TextView
    private lateinit var strapScan: Button
    private lateinit var strapChoose: Button
    private lateinit var strapReconnect: Button
    private lateinit var strapForget: Button
    private lateinit var basicPanel: View
    private lateinit var webcamPanel: View
    private lateinit var controllerPanel: View
    private lateinit var analyticsPanel: CyclingAnalyticsPanel
    private lateinit var basicTab: TextView
    private lateinit var webcamTab: TextView
    private lateinit var controllerTab: TextView
    private lateinit var analyticsTab: TextView
    private lateinit var transcriberPanel: TranscriberSettingsPanel
    private lateinit var transcriberTab: TextView
    private lateinit var diagnosticsPanel: BridgeDiagnosticsView
    private lateinit var diagnosticsTab: TextView
    private lateinit var controllerList: TextView
    private lateinit var controllerSelection: TextView
    private lateinit var controllerEvents: TextView
    private lateinit var controllerMappingPanel: LinearLayout
    private var gameContext: ArcadeMode? = null
    private var awaitingGameButton: String? = null
    private var renderedMappingState = ""
    private val gameBindings by lazy { GameControlBindings(getSharedPreferences(ControllerDevices.PREFS, MODE_PRIVATE)) }
    private lateinit var hidStatus: TextView
    private lateinit var hidReports: TextView
    private val exclusiveHid by lazy { ExclusiveHid(this) }
    private var rawLearningRequested = false
    private var rawNeutralPending = false
    private val controllerOwnership by lazy {
        AutoControllerOwnership(this, exclusiveHid, canClaim = { rawLearningRequested })
    }
    private var learnSide: String? = null
    private var learnBaselines: Map<Pair<Int, Int>, HidReport> = emptyMap()
    private var learnSignature: String? = null
    private var learnStable = 0
    private lateinit var cameraList: TextView
    private lateinit var statusText: TextView
    private lateinit var zoomStatus: TextView
    private lateinit var previewImage: ImageView
    private lateinit var zoomSeek: SeekBar
    private lateinit var widestButton: Button
    private lateinit var defaultButton: Button
    private lateinit var authorizeButton: Button

    private var activeTab = SettingsTab.Basic
    private var preview: ExternalWebcamPreview? = null
    private var previewSessionId: Int = 0
    private var liveCapability: UvcZoomCapability = UvcZoomCapability.UNSUPPORTED
    private var openedZoomIdentity: String? = null
    private var openedAttachmentKey: String? = null
    private var selectedDevice: UvcDeviceInfo? = null
    private var updatingSeek = false
    private var destroyed = false
    private val zoomRequestSeq = AtomicInteger(0)
    private val diagnosticsPoll = object : Runnable {
        override fun run() {
            if (!uiAlive(SettingsTab.Diagnostics)) return
            diagnosticsPanel.refresh()
            uiHandler.postDelayed(this, 500L)
        }
    }
    private val strapPoll = object : Runnable {
        override fun run() {
            if (!uiAlive(SettingsTab.Basic)) return
            refreshChestStrap()
            uiHandler.postDelayed(this, 500L)
        }
    }
    private val controllerPoll = object : Runnable {
        override fun run() {
            if (!uiAlive(SettingsTab.Controllers)) return
            refreshControllers()
            uiHandler.postDelayed(this, 250L)
        }
    }
    private var pendingZoomRequestId: Int = -1
    private var uiBitmap: Bitmap? = null
    private var uiPixels: IntArray? = null

    private val detachListener = UvcCameraHost.DetachListener { deviceName, deviceKey ->
        uiHandler.post {
            if (!uiAlive(SettingsTab.Webcams)) return@post
            if (!UvcProcess.detachAffectsOpened(openedAttachmentKey, deviceName, deviceKey)) {
                // Unrelated UVC removal — refresh the list but keep the live preview.
                refreshWebcams(startPreview = false)
                return@post
            }
            stopPreview()
            statusText.text = getString(R.string.webcam_status_disconnected)
            setZoomUnsupported(getString(R.string.webcam_zoom_unsupported))
            refreshWebcams(startPreview = false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        gameContext = GameControlCatalog.fromContext(intent.getStringExtra(CONTROLLER_GAME_CONTEXT))
        UvcProcess.acquire(this, this).addDetachListener(detachListener)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyStoredBrightness()
        setContentView(buildUi())
        showTab(if (gameContext != null) SettingsTab.Controllers else SettingsTab.Basic)
    }

    override fun onResume() {
        super.onResume()
        applyStoredBrightness()
        refreshBrightnessSlider()
        controllerOwnership.onHostResume()
        bindPairing()
        if (activeTab == SettingsTab.Basic) startStrapPolling()
        if (activeTab == SettingsTab.Webcams) refreshWebcams(startPreview = true)
        if (activeTab == SettingsTab.Controllers) startControllerPolling()
        if (activeTab == SettingsTab.Analytics) refreshAnalytics()
        if (activeTab == SettingsTab.Transcriber) transcriberPanel.start()
        if (activeTab == SettingsTab.Diagnostics) startDiagnosticsPolling()
    }

    override fun onPause() {
        uiHandler.removeCallbacks(diagnosticsPoll)
        stopStrapPolling()
        transcriberPanel.stop()
        controllerOwnership.onHostPause()
        uiHandler.removeCallbacks(controllerPoll)
        stopPreview()
        super.onPause()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(diagnosticsPoll)
        stopStrapPolling()
        transcriberPanel.destroy()
        controllerOwnership.onHostPause()
        destroyed = true
        uiHandler.removeCallbacks(controllerPoll)
        stopPreview()
        UvcProcess.hostOrNull()?.removeDetachListener(detachListener)
        UvcProcess.release(this)
        super.onDestroy()
    }

    private fun uiAlive(requiredTab: SettingsTab? = null): Boolean {
        if (destroyed || isFinishing) return false
        if (requiredTab != null && activeTab != requiredTab) return false
        return true
    }

    private fun applyStoredBrightness() {
        val percent = BridgeProcess.brightness(this).percent() ?: return
        val attrs = window.attributes
        attrs.screenBrightness = BrightnessLimits.toWindowBrightness(percent)
        window.attributes = attrs
    }

    private fun brightnessPercent(): Int =
        BridgeProcess.brightness(this).percent()
            ?: (Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
                .coerceIn(0, 255) * 100 / 255)

    private fun refreshBrightnessSlider() {
        val percent = brightnessPercent()
        brightnessSeek.progress = percent
        brightnessValue.text = getString(R.string.settings_brightness_percent, percent)
    }

    private fun buildBrightnessRow(): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        val heading = label(getString(R.string.settings_brightness), 13f, Color.WHITE)
        row.addView(heading, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        brightnessSeek = SeekBar(this).apply {
            max = BrightnessLimits.MAX_PERCENT
            contentDescription = getString(R.string.settings_brightness)
        }
        row.addView(brightnessSeek, LinearLayout.LayoutParams(0, dp(44), 1f))
        brightnessValue = label("", 13f, Color.WHITE).apply { gravity = Gravity.END }
        row.addView(brightnessValue, LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.WRAP_CONTENT))
        refreshBrightnessSlider()
        brightnessSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val store = BridgeProcess.brightness(this@PairingActivity)
                if (store.percent() != progress) store.record(progress)
                brightnessValue.text = getString(R.string.settings_brightness_percent, progress)
                applyStoredBrightness()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
        })
        return row
    }

    private fun bindPairing() {
        endpointValue.text = "http://" + LanEndpointDisplay.format(BridgeHttpJson.DEFAULT_PORT)
        tokenValue.text = PairingToken.grouped(BridgeProcess.pairing(this).token())
    }

    private fun confirmRegenerate() {
        AlertDialog.Builder(this)
            .setTitle(R.string.pairing_regenerate_title)
            .setMessage(R.string.pairing_regenerate_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.pairing_regenerate) { _, _ ->
                BridgeProcess.pairing(this).regenerate()
                bindPairing()
            }
            .show()
    }

    private fun showTab(tab: SettingsTab) {
        activeTab = tab
        if (tab == SettingsTab.Basic) startStrapPolling() else stopStrapPolling()
        basicPanel.visibility = if (tab == SettingsTab.Basic) View.VISIBLE else View.GONE
        webcamPanel.visibility = if (tab == SettingsTab.Webcams) View.VISIBLE else View.GONE
        controllerPanel.visibility = if (tab == SettingsTab.Controllers) View.VISIBLE else View.GONE
        analyticsPanel.visibility = if (tab == SettingsTab.Analytics) View.VISIBLE else View.GONE
        transcriberPanel.visibility = if (tab == SettingsTab.Transcriber) View.VISIBLE else View.GONE
        diagnosticsPanel.visibility = if (tab == SettingsTab.Diagnostics) View.VISIBLE else View.GONE
        if (tab == SettingsTab.Diagnostics) startDiagnosticsPolling() else uiHandler.removeCallbacks(diagnosticsPoll)
        if (tab == SettingsTab.Transcriber) transcriberPanel.start() else transcriberPanel.stop()
        styleTab(basicTab, tab == SettingsTab.Basic)
        styleTab(webcamTab, tab == SettingsTab.Webcams)
        styleTab(controllerTab, tab == SettingsTab.Controllers)
        styleTab(analyticsTab, tab == SettingsTab.Analytics)
        styleTab(transcriberTab, tab == SettingsTab.Transcriber)
        styleTab(diagnosticsTab, tab == SettingsTab.Diagnostics)
        uiHandler.removeCallbacks(controllerPoll)
        if (tab != SettingsTab.Controllers) {
            awaitingGameButton = null
            learnSide = null
            rawNeutralPending = false
            rawLearningRequested = false
            controllerOwnership.refreshNow()
        }
        if (tab == SettingsTab.Webcams) {
            refreshWebcams(startPreview = true)
        } else {
            stopPreview()
        }
        if (tab == SettingsTab.Controllers) startControllerPolling()
        if (tab == SettingsTab.Analytics) refreshAnalytics()
    }

    private fun startDiagnosticsPolling() {
        uiHandler.removeCallbacks(diagnosticsPoll)
        if (!uiAlive(SettingsTab.Diagnostics)) return
        diagnosticsPanel.refresh(force = true)
        uiHandler.postDelayed(diagnosticsPoll, 500L)
    }

    private fun refreshAnalytics() {
        analyticsPanel.showLoading()
        BridgeProcess.cyclingAnalytics(this).readSnapshot { result ->
            uiHandler.post {
                if (!uiAlive(SettingsTab.Analytics)) return@post
                result.fold(
                    onSuccess = { analyticsPanel.showSnapshot(it) },
                    onFailure = { analyticsPanel.showError() },
                )
            }
        }
    }

    private fun startControllerPolling() {
        uiHandler.removeCallbacks(controllerPoll)
        if (!uiAlive(SettingsTab.Controllers)) return
        refreshControllers()
        uiHandler.postDelayed(controllerPoll, 250L)
    }

    private fun refreshControllers() {
        refreshExclusiveHid()
        refreshGameMappings()
        val devices = ControllerDevices.visible()
        controllerList.text = if (devices.isEmpty()) {
            "No controllers or pointers detected"
        } else devices.joinToString("\n\n") { device ->
            val kind = ControllerDevices.category(device)
            val playable = if (ControllerDevices.supportsGames(device)) "Game input available" else "Pointer only; no game input"
            device.name + "\n" + device.vendorId.toString(16) + ":" + device.productId.toString(16) +
                " | " + kind + "\n" + playable
        }
        val selected = getSharedPreferences(ControllerDevices.PREFS, MODE_PRIVATE)
            .getString(ControllerDevices.SELECTED, null)
        val active = ControllerDevices.chosen(devices, selected)
        controllerSelection.text = when {
            selected == ControllerDevices.DISABLED -> "Game controls disabled"
            active != null -> "Selected: " + active.name
            selected == null -> "Auto-select: " + (
                if (devices.any(ControllerDevices::supportsGames)) "choose a device if multiple are connected"
                else "no game controller available"
            )
            else -> "Selected controller disconnected; reconnect it or choose another"
        }
    }

    private fun controllerPrefs() = getSharedPreferences(ControllerDevices.PREFS, MODE_PRIVATE)

    private fun beginHidLearn(side: String) {
        learnSide = side
        learnBaselines = emptyMap()
        learnSignature = null
        learnStable = 0
        rawNeutralPending = true
        rawLearningRequested = true
        controllerOwnership.refreshNow()
        hidStatus.text = "Preparing raw HID learning; keep all controls neutral until ready"
    }

    private fun prepareRawNeutral() {
        val baselines = exclusiveHid.snapshots()
        if (!exclusiveHid.isActive() || baselines.isEmpty()) {
            hidStatus.text = "Waiting for USB access and neutral HID reports; keep controls released"
            return
        }
        val candidate = exclusiveHid.activeCandidate() ?: return
        val prefs = controllerPrefs()
        if (prefs.getString(ExclusiveHidPolicy.PREF_KEY, null) != candidate.key) {
            prefs.edit()
                .putString(ExclusiveHidPolicy.PREF_KEY, candidate.key)
                .remove(ExclusiveHidPolicy.PREF_LEFT)
                .remove(ExclusiveHidPolicy.PREF_RIGHT)
                .apply()
        }
        learnBaselines = baselines
        rawNeutralPending = false
        hidStatus.text = "Press and HOLD " + learnSide + " steadily; avoid other controls"
    }

    private fun refreshExclusiveHid() {
        if (!::hidStatus.isInitialized || !::hidReports.isInitialized) return
        val selected = exclusiveHid.selected()
        val raw = exclusiveHid.latest()
        val prefs = controllerPrefs()
        val left = HidBinding.decode(prefs.getString(ExclusiveHidPolicy.PREF_LEFT, null))
        val right = HidBinding.decode(prefs.getString(ExclusiveHidPolicy.PREF_RIGHT, null))
        if (learnSide == null) {
            hidStatus.text = controllerOwnership.status()
        } else if (rawNeutralPending) {
            prepareRawNeutral()
        } else if (raw != null) {
            val baseline = learnBaselines[raw.interfaceIndex to raw.endpointIndex]
            val binding = if (baseline == null || baseline.sequence == raw.sequence) null else HidBinding.learn(baseline, raw)
            if (binding != null) {
                if (binding.encode() == learnSignature) learnStable++ else {
                    learnSignature = binding.encode()
                    learnStable = 1
                }
                if (learnStable >= 2) {
                    val side = learnSide
                    val key = if (side == "LEFT") ExclusiveHidPolicy.PREF_LEFT else ExclusiveHidPolicy.PREF_RIGHT
                    prefs.edit().putString(key, binding.encode()).apply()
                    learnSide = null
                    hidStatus.text = side + " learned from raw HID. Release the button and test it."
                }
            }
        }
        val leftText = if (left == null) "not learned" else if (exclusiveHid.isBindingPressed(left)) "PRESSED" else "released"
        val rightText = if (right == null) "not learned" else if (exclusiveHid.isBindingPressed(right)) "PRESSED" else "released"
        hidReports.text = "USB HID: " + (selected?.label ?: "none selected") +
            "\n" + (raw?.let { "IF " + it.interfaceIndex + " EP " + it.endpointIndex + " packet #" + it.sequence + ": " + it.hex() } ?: "No raw reports received") +
            "\nLeft: " + leftText + " | Right: " + rightText
    }

    private fun mappingDevice() = ControllerDevices.chosen(
        ControllerDevices.visible(),
        controllerPrefs().getString(ControllerDevices.SELECTED, null),
    )

    private fun refreshGameMappings() {
        if (!::controllerMappingPanel.isInitialized) return
        val mode = gameContext
        controllerMappingPanel.visibility = if (mode == null) View.GONE else View.VISIBLE
        if (mode == null) return
        val selected = mappingDevice()
        val descriptor = selected?.descriptor
        val actions = GameControlCatalog.actions(mode)
        val snapshot = listOf(
            mode.name, descriptor ?: "unselected", awaitingGameButton ?: "",
        ).plus(actions.map { if (descriptor == null) "none" else gameBindings.describe(mode, descriptor, it) }).joinToString("|")
        if (snapshot == renderedMappingState) return
        renderedMappingState = snapshot
        controllerMappingPanel.removeAllViews()
        val heading = label(mode.caption + " CONTROLS", 13f, Color.WHITE)
        heading.setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
        controllerMappingPanel.addView(heading, marginBottom(dp(8)))
        val description = if (descriptor == null) {
            "Choose a single game controller above before assigning buttons."
        } else {
            "Tap an action, then press ANY button on the selected controller. Assignments are saved separately for each game and controller."
        }
        controllerMappingPanel.addView(label(description, 12f, MUTE), marginBottom(dp(8)))
        for (action in actions) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            val button = Button(this)
            val current = if (descriptor == null) "No controller" else gameBindings.describe(mode, descriptor, action)
            button.text = if (awaitingGameButton == action.id) "PRESS BUTTON: " + action.label else action.label + ": " + current
            button.isEnabled = descriptor != null
            button.setOnClickListener {
                awaitingGameButton = action.id
                renderedMappingState = ""
                refreshGameMappings()
            }
            row.addView(button, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val clear = Button(this)
            clear.text = "Clear"
            clear.isEnabled = descriptor != null
            clear.setOnClickListener {
                if (descriptor != null) gameBindings.unbind(mode, descriptor, action.id)
                awaitingGameButton = null
                renderedMappingState = ""
                refreshGameMappings()
            }
            row.addView(clear)
            controllerMappingPanel.addView(row, marginBottom(dp(3)))
        }
        val reset = Button(this)
        reset.text = "Restore defaults for " + mode.caption
        reset.isEnabled = descriptor != null
        reset.setOnClickListener {
            if (descriptor != null) gameBindings.reset(mode, descriptor)
            awaitingGameButton = null
            renderedMappingState = ""
            refreshGameMappings()
        }
        controllerMappingPanel.addView(reset)
    }

    private fun chooseController() {
        val devices = ControllerDevices.visible().filter(ControllerDevices::supportsGames)
        val options = listOf("Auto-select (one controller only)", "Disable controller steering") +
            devices.map { it.name + " (" + ControllerDevices.category(it) + ")" }
        AlertDialog.Builder(this)
            .setTitle("Game controller")
            .setItems(options.toTypedArray()) { _, index ->
                val descriptor = when (index) {
                    0 -> null
                    1 -> ControllerDevices.DISABLED
                    else -> devices[index - 2].descriptor
                }
                getSharedPreferences(ControllerDevices.PREFS, MODE_PRIVATE).edit()
                    .putString(ControllerDevices.SELECTED, descriptor)
                    .apply()
                renderedMappingState = ""
                refreshControllers()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val device = InputDevice.getDevice(event.deviceId)
        if (ControllerDevices.belongsToController(device)) {
            if (activeTab == SettingsTab.Controllers) {
                val action = when (event.action) {
                    KeyEvent.ACTION_DOWN -> "pressed"
                    KeyEvent.ACTION_UP -> "released"
                    else -> "multiple"
                }
                controllerEvents.text = device!!.name + ": " + KeyEvent.keyCodeToString(event.keyCode) + " " + action
                val mode = gameContext
                val selected = mappingDevice()
                val pending = awaitingGameButton
                if (mode != null && selected != null && pending != null &&
                    event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
                    selected.vendorId == device.vendorId && selected.productId == device.productId
                ) {
                    val saved = gameBindings.assign(mode, selected.descriptor, pending, event.keyCode)
                    controllerEvents.text = if (saved) "Saved " + KeyEvent.keyCodeToString(event.keyCode) +
                        " for " + pending + " in " + mode.caption else "Unable to save mapping"
                    awaitingGameButton = null
                    renderedMappingState = ""
                    refreshGameMappings()
                }
            }
            if (exclusiveHid.isActive() && exclusiveHid.belongsTo(device)) exclusiveHid.noteAndroidEvent()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val device = InputDevice.getDevice(event.deviceId)
        if (ControllerDevices.belongsToController(device)) {
            if (activeTab == SettingsTab.Controllers && event.isFromSource(InputDevice.SOURCE_JOYSTICK)) {
                val x = event.getAxisValue(MotionEvent.AXIS_X)
                val y = event.getAxisValue(MotionEvent.AXIS_Y)
                val hat = event.getAxisValue(MotionEvent.AXIS_HAT_X)
                controllerEvents.text = device!!.name + ": stick X=" + "%.2f".format(x) +
                    " Y=" + "%.2f".format(y) + "  D-pad axis=" + "%.2f".format(hat)
            }
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_MOUSE) &&
            ControllerDevices.belongsToController(event.device)
        ) return true
        return super.dispatchTouchEvent(event)
    }

    private fun styleTab(tab: TextView, selected: Boolean) {
        tab.setTextColor(if (selected) Color.WHITE else MUTE)
        tab.setBackgroundColor(if (selected) Color.rgb(40, 40, 40) else Color.TRANSPARENT)
    }

    private fun refreshWebcams(startPreview: Boolean) {
        val host = UvcProcess.acquire(this, this)
        val devices = host.listDevices().filter(UvcDeviceSelector::isExternalUvc).sortedBy { it.deviceName }
        val selected = UvcProcess.selectedDevice(this)
        selectedDevice = selected
        if (devices.isEmpty()) {
            cameraList.text = getString(R.string.webcam_none)
            statusText.text = getString(R.string.webcam_status_disconnected)
            setZoomUnsupported(getString(R.string.webcam_zoom_unsupported))
            previewImage.setImageDrawable(null)
            stopPreview()
            return
        }
        val lines = devices.joinToString("\n") { device ->
            val perm = if (host.hasPermission(device.deviceName)) "authorized" else "needs USB permission"
            val marker = if (selected != null && selected.key == device.key) "▶ " else "  "
            String.format(
                "%s%04X:%04X  %s\n   %s",
                marker,
                device.vendorId and 0xffff,
                device.productId and 0xffff,
                device.serial?.takeIf { it.isNotBlank() } ?: "(no serial)",
                perm,
            )
        }
        cameraList.text = lines
        authorizeButton.isEnabled = selected != null && !host.hasPermission(selected.deviceName)
        if (!startPreview) return
        if (selected == null) {
            statusText.text = getString(R.string.webcam_status_disconnected)
            setZoomUnsupported(getString(R.string.webcam_zoom_unsupported))
            return
        }
        if (!host.hasPermission(selected.deviceName)) {
            statusText.text = getString(R.string.webcam_status_needs_permission)
            setZoomUnsupported(getString(R.string.webcam_zoom_unsupported))
            stopPreview()
            host.promptUsbPermission()
            return
        }
        startPreviewSession()
    }

    private fun startPreviewSession() {
        stopPreview()
        statusText.text = getString(R.string.webcam_status_opening)
        openedZoomIdentity = null
        val session = ExternalWebcamPreview(
            external = UvcProcess.acquire(this, this),
            zoomHook = UvcProcess.zoomHook(this),
        )
        preview = session
        session.start(object : ExternalWebcamPreview.Listener {
            override fun onStatus(sessionId: Int, message: String) {
                uiHandler.post {
                    if (!previewMatches(session, sessionId)) return@post
                    statusText.text = message
                }
            }

            override fun onReady(
                sessionId: Int,
                width: Int,
                height: Int,
                capability: UvcZoomCapability,
                zoomIdentity: String?,
                attachmentKey: String?,
            ) {
                uiHandler.post {
                    if (!previewMatches(session, sessionId)) return@post
                    previewSessionId = sessionId
                    openedZoomIdentity = zoomIdentity
                    openedAttachmentKey = attachmentKey
                    // Keep list marker aligned with the device that produced this stream.
                    selectedDevice = selectedDevice?.takeIf { it.key == attachmentKey }
                        ?: UvcProcess.selectedDevice(this@PairingActivity)
                    liveCapability = capability
                    statusText.text = getString(R.string.webcam_status_live, width, height)
                    bindZoomControls(capability)
                    refreshWebcams(startPreview = false)
                }
            }

            override fun onFrame(frame: ExternalWebcamPreview.PreviewFrame) {
                uiHandler.post {
                    if (!previewMatches(session, frame.sessionId)) {
                        session.releaseFrame(frame)
                        return@post
                    }
                    try {
                        presentFrame(frame)
                    } finally {
                        session.releaseFrame(frame)
                    }
                }
            }

            override fun onFailed(sessionId: Int, reason: String) {
                uiHandler.post {
                    if (!previewMatches(session, sessionId)) return@post
                    statusText.text = reason
                    setZoomUnsupported(getString(R.string.webcam_zoom_unsupported))
                    previewImage.setImageDrawable(null)
                }
            }

            override fun onStopped(sessionId: Int) {
                uiHandler.post {
                    if (preview === session && previewSessionId == sessionId) {
                        preview = null
                    }
                }
            }

            override fun onZoomResult(result: ExternalWebcamPreview.ZoomResult) {
                uiHandler.post {
                    if (!previewMatches(session, result.sessionId)) return@post
                    if (result.requestId != pendingZoomRequestId) return@post
                    val preference = pendingPreference
                    pendingPreference = null
                    pendingZoomRequestId = -1
                    if (!result.ok) {
                        statusText.text = getString(R.string.webcam_zoom_failed)
                        return@post
                    }
                    val identity = openedZoomIdentity
                    if (identity != null && preference != null) {
                        WebcamZoomStore.save(this@PairingActivity, identity, preference)
                    }
                    if (result.readbackOk && result.capability.supported) {
                        // Display device-reported GET_CUR, not the requested value.
                        liveCapability = result.capability
                        bindZoomControls(liveCapability)
                        statusText.text = getString(R.string.webcam_zoom_applied, result.capability.current)
                    } else {
                        // Write succeeded but state is unverified — do not present as confirmed FOV.
                        statusText.text = getString(R.string.webcam_zoom_unverified, result.value)
                    }
                }
            }
        })
        previewSessionId = session.sessionId()
    }

    private fun previewMatches(session: ExternalWebcamPreview, sessionId: Int): Boolean =
        uiAlive(SettingsTab.Webcams) && preview === session && session.sessionId() == sessionId

    private fun presentFrame(frame: ExternalWebcamPreview.PreviewFrame) {
        val count = frame.width * frame.height
        if (frame.pixels.size < count) return
        var pixels = uiPixels
        if (pixels == null || pixels.size != count) {
            pixels = IntArray(count)
            uiPixels = pixels
        }
        System.arraycopy(frame.pixels, 0, pixels, 0, count)
        var bitmap = uiBitmap
        if (bitmap == null || bitmap.width != frame.width || bitmap.height != frame.height) {
            bitmap = Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888)
            uiBitmap = bitmap
        }
        bitmap.setPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
        previewImage.setImageBitmap(bitmap)
    }

    private fun stopPreview() {
        pendingZoomRequestId = -1
        val session = preview
        preview = null
        previewSessionId = 0
        openedZoomIdentity = null
        openedAttachmentKey = null
        session?.stop()
        previewImage.setImageDrawable(null)
    }

    private fun bindZoomControls(capability: UvcZoomCapability) {
        if (!capability.supported) {
            setZoomUnsupported(getString(R.string.webcam_zoom_unsupported))
            return
        }
        zoomSeek.isEnabled = true
        widestButton.isEnabled = true
        defaultButton.isEnabled = true
        zoomSeek.max = ((capability.max - capability.min) / capability.step).coerceAtLeast(0)
        updatingSeek = true
        zoomSeek.progress = ((capability.current - capability.min) / capability.step).coerceIn(0, zoomSeek.max)
        updatingSeek = false
        zoomStatus.text = getString(
            R.string.webcam_zoom_range,
            capability.min,
            capability.max,
            capability.step,
            capability.default,
            capability.current,
        )
    }

    private fun setZoomUnsupported(message: String) {
        liveCapability = UvcZoomCapability.UNSUPPORTED
        zoomSeek.isEnabled = false
        widestButton.isEnabled = false
        defaultButton.isEnabled = false
        updatingSeek = true
        zoomSeek.progress = 0
        updatingSeek = false
        zoomStatus.text = message
    }

    private fun applyZoomPreference(preference: UvcZoomPreference) {
        val session = preview ?: return
        if (!liveCapability.supported) {
            setZoomUnsupported(getString(R.string.webcam_zoom_unsupported))
            return
        }
        val value = preference.resolve(liveCapability) ?: return
        val requestId = zoomRequestSeq.incrementAndGet()
        pendingZoomRequestId = requestId
        pendingPreference = preference
        session.requestSetZoom(value, requestId)
    }

    private var pendingPreference: UvcZoomPreference? = null

    private fun buildUi(): View {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.BLACK)
        val pad = dp(16)
        root.setPadding(pad, dp(10), pad, dp(10))

        val title = label("FITBAUS", 16f, Color.WHITE)
        title.setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
        title.letterSpacing = 0.18f
        root.addView(title, marginBottom(dp(4)))

        root.addView(buildBrightnessRow(), marginBottom(dp(4)))
        root.addView(buildTabs(), marginBottom(dp(8)))

        val rule = View(this)
        rule.setBackgroundColor(DIVIDER)
        root.addView(rule, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))

        val body = LinearLayout(this)
        body.orientation = LinearLayout.VERTICAL
        basicPanel = buildBasicPanel()
        webcamPanel = buildWebcamPanel()
        controllerPanel = buildControllerPanel()
        analyticsPanel = CyclingAnalyticsPanel(this)
        transcriberPanel = TranscriberSettingsPanel(this)
        diagnosticsPanel = BridgeDiagnosticsView(this)
        body.addView(basicPanel)
        body.addView(webcamPanel)
        body.addView(controllerPanel)
        body.addView(analyticsPanel)
        body.addView(transcriberPanel)
        body.addView(diagnosticsPanel)
        val scroll = ScrollView(this)
        scroll.isFillViewport = true
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val doneRow = LinearLayout(this)
        doneRow.orientation = LinearLayout.HORIZONTAL
        doneRow.gravity = Gravity.END
        val done = Button(this)
        done.setText(R.string.pairing_done)
        done.setOnClickListener { finish() }
        doneRow.addView(done)
        val doneLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        doneLp.topMargin = dp(8)
        root.addView(doneRow, doneLp)
        return root
    }

    private fun buildTabs(): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        val outline = GradientDrawable()
        outline.setStroke(dp(1), DIVIDER)
        outline.cornerRadius = dp(4).toFloat()
        row.background = outline
        basicTab = tabLabel(getString(R.string.settings_tab_basic)) {
            showTab(SettingsTab.Basic)
        }
        webcamTab = tabLabel(getString(R.string.settings_tab_webcams)) {
            showTab(SettingsTab.Webcams)
        }
        controllerTab = tabLabel(getString(R.string.settings_tab_controllers)) {
            showTab(SettingsTab.Controllers)
        }
        analyticsTab = tabLabel(getString(R.string.settings_tab_analytics)) {
            showTab(SettingsTab.Analytics)
        }
        transcriberTab = tabLabel("Transcriber") { showTab(SettingsTab.Transcriber) }
        diagnosticsTab = tabLabel(getString(R.string.settings_tab_diagnostics)) { showTab(SettingsTab.Diagnostics) }
        row.addView(basicTab, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(webcamTab, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(controllerTab, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(analyticsTab, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(transcriberTab, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(diagnosticsTab, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    private fun tabLabel(text: String, onClick: () -> Unit): TextView {
        val tab = label(text, 12f, MUTE)
        tab.setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
        tab.letterSpacing = 0.05f
        tab.gravity = Gravity.CENTER
        tab.setPadding(dp(6), dp(8), dp(6), dp(8))
        tab.isClickable = true
        tab.setOnClickListener { onClick() }
        return tab
    }

    private fun buildBasicPanel(): View {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(0, dp(8), 0, 0)

        val heading = label(getString(R.string.pairing_heading), 11f, MUTE)
        heading.setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
        heading.letterSpacing = 0.12f
        root.addView(heading, marginBottom(dp(4)))

        endpointValue = addRow(root, "ENDPOINT", 12f)
        addRow(root, "HEADER", 12f).text = BridgeHttpRouter.PAIRING_HEADER
        tokenValue = addRow(root, "TOKEN", 24f)

        val note = label(getString(R.string.pairing_note), 12f, MUTE)
        val noteLp = marginBottom(dp(16))
        noteLp.topMargin = dp(12)
        root.addView(note, noteLp)

        val regenerate = Button(this)
        regenerate.setText(R.string.pairing_regenerate)
        regenerate.setOnClickListener { confirmRegenerate() }
        root.addView(regenerate)
        val hrHeading = label("HEART-RATE CHEST STRAP", 11f, MUTE)
        hrHeading.setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
        val hrHeadingLp = marginBottom(dp(4))
        hrHeadingLp.topMargin = dp(18)
        root.addView(hrHeading, hrHeadingLp)
        strapStatus = label("Chest strap unavailable", 14f, Color.WHITE)
        root.addView(strapStatus, marginBottom(dp(8)))
        root.addView(label("Connect a strap for the selected athlete. Each athlete remembers their own strap; verify the rider is wearing it.", 12f, MUTE), marginBottom(dp(8)))
        val strapActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        strapScan = Button(this).apply {
            text = "Find straps"
            setOnClickListener {
                NativeBridgeService.instance?.chestStrap()?.scan()
                refreshChestStrap()
            }
        }
        strapChoose = Button(this).apply {
            text = "Choose strap"
            setOnClickListener { chooseChestStrap() }
        }
        strapActions.addView(strapScan, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        strapActions.addView(strapChoose, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(strapActions)
        val connectionActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        strapReconnect = Button(this).apply {
            text = "Reconnect"
            setOnClickListener {
                NativeBridgeService.instance?.chestStrap()?.reconnect()
                refreshChestStrap()
            }
        }
        strapForget = Button(this).apply {
            text = "Disconnect / forget"
            setOnClickListener {
                NativeBridgeService.instance?.chestStrap()?.forget()
                refreshChestStrap()
            }
        }
        connectionActions.addView(strapReconnect, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        connectionActions.addView(strapForget, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(connectionActions)
        return root
    }

    private fun startStrapPolling() {
        uiHandler.removeCallbacks(strapPoll)
        refreshChestStrap()
        uiHandler.postDelayed(strapPoll, 500L)
    }

    private fun stopStrapPolling() {
        uiHandler.removeCallbacks(strapPoll)
        NativeBridgeService.instance?.chestStrap()?.stopScan()
    }

    private fun refreshChestStrap() {
        if (!::strapStatus.isInitialized) return
        val strap = NativeBridgeService.instance?.chestStrap()
        val state = strap?.view()
        val bpm = strap?.reading()?.bpm
        strapStatus.text = if (state == null) "Direct chest strap unavailable on this device"
            else listOfNotNull(state.name, state.status, bpm?.let { "$it BPM" },
                state.scanStatus).joinToString("  |  ")
        strapScan.isEnabled = state != null && !state.scanning
        strapChoose.isEnabled = state != null && state.devices.isNotEmpty()
        strapReconnect.isEnabled = state?.name != null
        strapForget.isEnabled = state?.name != null
    }

    private fun chooseChestStrap() {
        val strap = NativeBridgeService.instance?.chestStrap() ?: return
        val owner = strap.athleteScope() ?: return
        val devices = strap.view().devices
        if (devices.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("Choose heart-rate chest strap")
            .setItems(devices.map { it.name + " (" + it.address + ")" }.toTypedArray()) { _, index ->
                if (uiAlive(SettingsTab.Basic) && NativeBridgeService.instance?.chestStrap() === strap && strap.athleteScope() == owner) {
                    strap.select(devices[index].address)
                    refreshChestStrap()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun buildControllerPanel(): View {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(0, dp(8), 0, 0)
        val heading = label("CONNECTED INPUT DEVICES", 11f, MUTE)
        heading.setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
        root.addView(heading, marginBottom(dp(8)))

        controllerList = label("", 13f, Color.WHITE)
        root.addView(controllerList, marginBottom(dp(12)))

        controllerSelection = label("", 13f, Color.WHITE)
        root.addView(controllerSelection, marginBottom(dp(8)))

        val choose = Button(this)
        choose.text = "Choose game controller"
        choose.setOnClickListener { chooseController() }
        root.addView(choose, marginBottom(dp(12)))

        val hint = label(
            "Use the D-pad or left stick to steer the paddle in BRICKS. In other games, camera and bike controls are unchanged. Pointer-only USB devices can navigate Android but do not supply gamepad buttons.",
            13f,
            MUTE,
        )
        root.addView(hint, marginBottom(dp(12)))

        val eventLabel = label("LIVE INPUT DIAGNOSTICS", 11f, MUTE)
        eventLabel.setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
        root.addView(eventLabel, marginBottom(dp(6)))
        controllerEvents = label("Press D-pad buttons or move the stick to test input", 13f, Color.WHITE)
        root.addView(controllerEvents, marginBottom(dp(14)))

        controllerMappingPanel = LinearLayout(this)
        controllerMappingPanel.orientation = LinearLayout.VERTICAL
        controllerMappingPanel.visibility = View.GONE
        root.addView(controllerMappingPanel, marginBottom(dp(16)))

        val rawLabel = label("USB HID CONTROLLER (AUTOMATIC)", 11f, MUTE)
        rawLabel.setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
        root.addView(rawLabel, marginBottom(dp(6)))
        val warning = label(
            "Connected gamepads are claimed automatically when Android USB permission is granted. The Android permission dialog may appear once for a new attachment. Keyboard, bike control and webcams are not claimed. System-level keys may remain Android-owned. The interface is released when FitBaus leaves the foreground.",
            12f,
            MUTE,
        )
        root.addView(warning, marginBottom(dp(8)))

        hidStatus = label("Released", 12f, Color.WHITE)
        root.addView(hidStatus, marginBottom(dp(6)))
        hidReports = label("No USB HID reports", 12f, Color.WHITE)
        hidReports.setTypeface(Typeface.MONOSPACE, Typeface.NORMAL)
        root.addView(hidReports, marginBottom(dp(6)))
        val learn = LinearLayout(this)
        learn.orientation = LinearLayout.HORIZONTAL
        val left = Button(this)
        left.text = "Learn LEFT"
        left.setOnClickListener { beginHidLearn("LEFT") }
        learn.addView(left)
        val right = Button(this)
        right.text = "Learn RIGHT"
        right.setOnClickListener { beginHidLearn("RIGHT") }
        learn.addView(right)
        root.addView(learn)
        return root
    }

    private fun buildWebcamPanel(): View {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(0, dp(8), 0, 0)

        val heading = label(getString(R.string.webcam_heading), 11f, MUTE)
        heading.setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
        heading.letterSpacing = 0.12f
        root.addView(heading, marginBottom(dp(4)))

        cameraList = label("", 12f, Color.WHITE)
        cameraList.setTypeface(Typeface.MONOSPACE, Typeface.NORMAL)
        root.addView(cameraList, marginBottom(dp(8)))

        statusText = label(getString(R.string.webcam_status_idle), 12f, MUTE)
        root.addView(statusText, marginBottom(dp(8)))

        val previewRow = LinearLayout(this)
        previewRow.orientation = LinearLayout.HORIZONTAL
        previewRow.gravity = Gravity.CENTER_VERTICAL
        previewImage = ImageView(this)
        previewImage.scaleType = ImageView.ScaleType.FIT_CENTER
        previewImage.setBackgroundColor(Color.rgb(24, 24, 24))
        previewRow.addView(previewImage, LinearLayout.LayoutParams(dp(240), dp(180)))

        val controls = LinearLayout(this)
        controls.orientation = LinearLayout.VERTICAL
        controls.setPadding(dp(12), 0, 0, 0)
        zoomStatus = label(getString(R.string.webcam_zoom_unsupported), 11f, MUTE)
        controls.addView(zoomStatus, marginBottom(dp(6)))
        zoomSeek = SeekBar(this)
        zoomSeek.isEnabled = false
        zoomSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {}
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                if (updatingSeek || !liveCapability.supported) return
                val value = liveCapability.min + zoomSeek.progress * liveCapability.step
                applyZoomPreference(UvcZoomPreference.Absolute(value))
            }
        })
        controls.addView(zoomSeek, marginBottom(dp(6)))

        val buttons = LinearLayout(this)
        buttons.orientation = LinearLayout.HORIZONTAL
        widestButton = Button(this)
        widestButton.setText(R.string.webcam_widest)
        widestButton.isEnabled = false
        widestButton.setOnClickListener { applyZoomPreference(UvcZoomPreference.Widest) }
        buttons.addView(widestButton)
        defaultButton = Button(this)
        defaultButton.setText(R.string.webcam_camera_default)
        defaultButton.isEnabled = false
        defaultButton.setOnClickListener { applyZoomPreference(UvcZoomPreference.CameraDefault) }
        val defaultLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        defaultLp.leftMargin = dp(8)
        buttons.addView(defaultButton, defaultLp)
        controls.addView(buttons, marginBottom(dp(6)))

        authorizeButton = Button(this)
        authorizeButton.setText(R.string.webcam_authorize)
        authorizeButton.setOnClickListener { refreshWebcams(startPreview = true) }
        controls.addView(authorizeButton)

        previewRow.addView(controls, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(previewRow)
        return root
    }

    private fun addRow(parent: LinearLayout, caption: String, valueSp: Float): TextView {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        val cap = label(caption, 12f, MUTE)
        cap.setTypeface(Typeface.DEFAULT_BOLD, Typeface.NORMAL)
        row.addView(cap, LinearLayout.LayoutParams(dp(108), ViewGroup.LayoutParams.WRAP_CONTENT))
        val value = label("", valueSp, Color.WHITE)
        value.setTypeface(Typeface.MONOSPACE, Typeface.NORMAL)
        value.setTextIsSelectable(true)
        row.addView(value, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        parent.addView(row, marginBottom(dp(2)))
        return value
    }

    private fun marginBottom(px: Int): LinearLayout.LayoutParams {
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        lp.bottomMargin = px
        return lp
    }

    private fun label(text: String, sizeSp: Float, color: Int): TextView {
        val view = TextView(this)
        view.text = text
        view.textSize = sizeSp
        view.setTextColor(color)
        return view
    }

    private fun dp(value: Int): Int = BridgeUiStateMapper.dp(value, resources.displayMetrics.density)

    private companion object {
        val MUTE: Int = Color.rgb(140, 140, 140)
        val DIVIDER: Int = Color.rgb(48, 48, 48)
    }
}
