// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import com.fitbaus.workout.HeartRateMeasurementParser
import com.fitbaus.workout.HeartRateReconnectBudget
import com.fitbaus.workout.NativeHeartRateEvidence
import com.fitbaus.workout.NativeHeartRateObservation
import com.fitbaus.workout.NativeHrvSession
import com.fitbaus.workout.NativeHrvSnapshot
import java.util.UUID

internal data class ChestStrapDevice(val address: String, val name: String)
internal data class ChestStrapView(
    val name: String?,
    val status: String,
    val scanning: Boolean,
    val scanStatus: String?,
    val devices: List<ChestStrapDevice>,
)

@Suppress("DEPRECATION")
internal class NativeChestStrap private constructor(context: Context) : AutoCloseable {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("native_chest_strap", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val adapter get() = (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    private val epoch = UUID.randomUUID().toString()
    private val evidence = NativeHeartRateEvidence { epoch }
    private val hrv = NativeHrvSession()
    private val retries = HeartRateReconnectBudget()
    @Volatile private var boundScope: AthleteScope? = null
    private var address: String? = null
    private var name: String? = null
    @Volatile private var hasSelection = false
    private var status = "No native strap selected"
    private var scanStatus: String? = null
    private var scanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private val devices = linkedMapOf<String, ChestStrapDevice>()
    private var gatt: BluetoothGatt? = null
    private var generation = evidence.begin()
    private var subscribed = false
    private var pendingTimeout: Runnable? = null
    private var pendingRetry: Runnable? = null
    private var scanTimeout: Runnable? = null
    private var closed = false

    fun athleteScope(): AthleteScope? = boundScope

    fun bindAthlete(scope: AthleteScope, onlyAthlete: Boolean) {
        if (closed || boundScope == scope) return
        val athleteId = scope.athleteId
        boundScope = null
        stopScan()
        devices.clear()
        scanStatus = null
        cancelRetry()
        disconnectGatt()
        retries.reset()
        address = null
        name = null
        hasSelection = false
        if (!prefs.getBoolean("athlete_scoping_initialized", false)) {
            val editor = prefs.edit().putBoolean("athlete_scoping_initialized", true)
            if (AthletePreferenceKeys.adoptLegacyStrap(false, onlyAthlete)) {
                prefs.getString("address", null)?.let { editor.putString(AthletePreferenceKeys.strapAddress(athleteId), it) }
                prefs.getString("name", null)?.let { editor.putString(AthletePreferenceKeys.strapName(athleteId), it) }
            }
            editor.apply()
        }
        address = prefs.getString(AthletePreferenceKeys.strapAddress(athleteId), null)
        name = prefs.getString(AthletePreferenceKeys.strapName(athleteId), null)
        hasSelection = address != null
        status = "No native strap selected for this athlete"
        boundScope = scope
        if (address != null) connect()
    }

    fun selected(): Boolean = boundScope != null && hasSelection

    fun readingFor(scope: AthleteScope?): NativeHeartRateObservation? {
        if (scope == null || boundScope != scope) return null
        val observation = evidence.fresh(SystemClock.elapsedRealtime())
        return observation?.takeIf { boundScope == scope }
    }

    fun reading(): NativeHeartRateObservation? = readingFor(boundScope)

    fun hrvFor(scope: AthleteScope?): NativeHrvSnapshot? {
        if (scope == null || boundScope != scope) return null
        val snapshot = hrv.snapshot(SystemClock.elapsedRealtime())
        return snapshot.takeIf { boundScope == scope }
    }

    fun view(): ChestStrapView = ChestStrapView(
        if (address == null) null else name ?: "Remembered chest strap",
        status, scanCallback != null, scanStatus, devices.values.toList(),
    )

    fun scan() {
        if (closed || boundScope == null || scanCallback != null) return
        devices.clear()
        try {
            val radio = adapter
            if (radio == null || !radio.isEnabled) {
                scanStatus = "Bluetooth is off or unavailable"
                return
            }
            val activeScanner = radio.bluetoothLeScanner
            if (activeScanner == null) {
                scanStatus = "BLE scanning unavailable"
                return
            }
            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    handler.post {
                        if (closed || scanCallback !== this || devices.size >= 20) return@post
                        try {
                            val device = result.device
                            val label = result.scanRecord?.deviceName ?: device.name ?: "Heart-rate sensor"
                            devices[device.address] = ChestStrapDevice(device.address, label.take(80))
                            scanStatus = "Scanning: ${devices.size} found"
                        } catch (_: Exception) {
                            stopScan()
                            scanStatus = "Unable to read scan results"
                        }
                    }
                }

                override fun onScanFailed(errorCode: Int) {
                    handler.post {
                        if (scanCallback !== this) return@post
                        stopScan()
                        scanStatus = "Scan failed ($errorCode)"
                    }
                }
            }
            scanner = activeScanner
            scanCallback = callback
            scanStatus = "Scanning for heart-rate straps"
            activeScanner.startScan(listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(HR_SERVICE)).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build(), callback)
            scanTimeout = Runnable { stopScan() }.also { handler.postDelayed(it, 12_000) }
        } catch (_: Exception) {
            stopScan()
            scanStatus = "Unable to scan; check Bluetooth"
        }
    }

    fun stopScan() {
        scanTimeout?.let(handler::removeCallbacks)
        scanTimeout = null
        val callback = scanCallback ?: return
        scanCallback = null
        val activeScanner = scanner
        scanner = null
        try { activeScanner?.stopScan(callback) } catch (_: Exception) { }
        scanStatus = if (devices.isEmpty()) "No advertised heart-rate straps found" else "${devices.size} strap(s) found"
    }

    fun select(deviceAddress: String) {
        if (closed) return
        val owner = boundScope?.athleteId ?: return
        val device = devices[deviceAddress] ?: return
        stopScan()
        address = device.address
        name = device.name
        hasSelection = true
        prefs.edit().putString(AthletePreferenceKeys.strapAddress(owner), address).putString(AthletePreferenceKeys.strapName(owner), name).apply()
        reconnect()
    }

    fun reconnect() {
        if (closed || boundScope == null || address == null) return
        cancelRetry()
        retries.reset()
        connect()
    }

    fun forget() {
        if (closed) return
        val owner = boundScope?.athleteId ?: return
        stopScan()
        cancelRetry()
        disconnectGatt()
        address = null
        name = null
        hasSelection = false
        prefs.edit().remove(AthletePreferenceKeys.strapAddress(owner)).remove(AthletePreferenceKeys.strapName(owner)).apply()
        status = "No native strap selected"
    }

    private fun connect() {
        if (closed) return
        val target = address ?: return
        disconnectGatt()
        val token = generation
        try {
            val radio = adapter
            if (radio == null || !radio.isEnabled) {
                failed("Bluetooth is off or unavailable")
                return
            }
            status = "Connecting"
            val device: BluetoothDevice = radio.getRemoteDevice(target)
            gatt = device.connectGatt(app, false, callbacks(token))
            if (gatt == null) {
                failed("Connection unavailable")
                return
            }
            armTimeout("Connection or notification setup timed out", 15_000)
        } catch (_: Exception) {
            failed("Unable to connect")
        }
    }

    private fun callbacks(token: Long): BluetoothGattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(connection: BluetoothGatt, result: Int, newState: Int) {
            handler.post {
                if (!current(token, connection)) return@post
                try {
                    if (result != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                        failed("Disconnected")
                    } else if (newState == BluetoothProfile.STATE_CONNECTED) {
                        status = "Discovering heart-rate service"
                        if (!connection.discoverServices()) failed("Service discovery could not start")
                    }
                } catch (_: Exception) { failed("Service discovery failed") }
            }
        }

        override fun onServicesDiscovered(connection: BluetoothGatt, result: Int) {
            handler.post {
                if (!current(token, connection)) return@post
                try {
                    val measurement = connection.getService(HR_SERVICE)?.getCharacteristic(HR_MEASUREMENT)
                    val descriptor = measurement?.getDescriptor(CCCD)
                    if (result != BluetoothGatt.GATT_SUCCESS || measurement == null || descriptor == null ||
                        measurement.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY == 0 ||
                        !connection.setCharacteristicNotification(measurement, true)) {
                        failed("Heart-rate notifications unavailable")
                        return@post
                    }
                    descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    if (!connection.writeDescriptor(descriptor)) failed("Notification subscription could not start")
                    else status = "Subscribing"
                } catch (_: Exception) { failed("Notification setup failed") }
            }
        }

        override fun onDescriptorWrite(connection: BluetoothGatt, descriptor: BluetoothGattDescriptor, result: Int) {
            handler.post {
                if (!current(token, connection) || descriptor.uuid != CCCD ||
                    descriptor.characteristic.uuid != HR_MEASUREMENT ||
                    descriptor.characteristic.service?.uuid != HR_SERVICE) return@post
                if (result != BluetoothGatt.GATT_SUCCESS) {
                    failed("Notification subscription rejected")
                    return@post
                }
                subscribed = true
                hrv.connect(token, SystemClock.elapsedRealtime())
                status = "Waiting for heart rate"
                armTimeout("No valid heart-rate notifications", 15_000)
            }
        }

        @Suppress("OVERRIDE_DEPRECATION")
        override fun onCharacteristicChanged(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (characteristic.uuid != HR_MEASUREMENT || characteristic.service?.uuid != HR_SERVICE) return
            val bytes = characteristic.value?.copyOf() ?: return
            val received = SystemClock.elapsedRealtime()
            handler.post {
                if (!current(token, connection) || !subscribed) return@post
                val parsed = try { HeartRateMeasurementParser.parse(bytes) } catch (_: IllegalArgumentException) {
                    hrv.receive(token, null, received)
                    return@post
                }
                if (!evidence.accept(token, parsed.bpm, received)) {
                    hrv.receive(token, null, received)
                    return@post
                }
                retries.reset()
                status = "Connected"
                armTimeout("Heart-rate notifications stopped", 15_000)
                hrv.receive(token, parsed, received)
            }
        }
    }

    private fun current(token: Long, connection: BluetoothGatt): Boolean =
        !closed && token == generation && gatt === connection

    private fun armTimeout(reason: String, delayMs: Long) {
        pendingTimeout?.let(handler::removeCallbacks)
        pendingTimeout = Runnable { failed(reason) }.also { handler.postDelayed(it, delayMs) }
    }

    private fun failed(reason: String) {
        disconnectGatt()
        cancelRetry()
        if (closed || address == null) return
        val delay = retries.nextDelayMs()
        if (delay == null) {
            status = "$reason; press Reconnect"
            return
        }
        status = "$reason; retrying"
        pendingRetry = Runnable {
            pendingRetry = null
            connect()
        }.also { handler.postDelayed(it, delay) }
    }

    private fun cancelRetry() {
        pendingRetry?.let(handler::removeCallbacks)
        pendingRetry = null
    }

    private fun disconnectGatt() {
        pendingTimeout?.let(handler::removeCallbacks)
        pendingTimeout = null
        generation = evidence.begin()
        hrv.disconnect()
        subscribed = false
        val old = gatt
        gatt = null
        try { old?.disconnect() } catch (_: Exception) { }
        try { old?.close() } catch (_: Exception) { }
    }

    override fun close() {
        boundScope = null
        closed = true
        stopScan()
        cancelRetry()
        disconnectGatt()
    }

    companion object {
        private val HR_SERVICE = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")
        private val HR_MEASUREMENT = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb")
        private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        fun create(context: Context): NativeChestStrap? =
            if (Build.VERSION.SDK_INT == 22) NativeChestStrap(context) else null
    }
}
