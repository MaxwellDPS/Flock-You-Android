package com.flockyou.scanner.flipper

import android.content.Context
import android.hardware.usb.UsbDevice
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/**
 * Unified Flipper Zero client that supports both Bluetooth LE and USB connections.
 */
class FlipperClient(private val context: Context) {

    companion object {
        private const val TAG = "FlipperClient"
    }

    enum class ConnectionType {
        NONE, BLUETOOTH, USB
    }

    private var bleClient: FlipperBluetoothClient? = null
    private var usbClient: FlipperUsbClient? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _connectionState = MutableStateFlow(FlipperConnectionState.DISCONNECTED)
    val connectionState: StateFlow<FlipperConnectionState> = _connectionState.asStateFlow()

    private val _connectionType = MutableStateFlow(ConnectionType.NONE)
    val connectionType: StateFlow<ConnectionType> = _connectionType.asStateFlow()

    private val _transportGeneration = MutableStateFlow(0L)
    val transportGeneration: StateFlow<Long> = _transportGeneration.asStateFlow()

    private val _messages = MutableSharedFlow<FlipperMessage>(extraBufferCapacity = 64)
    val messages: SharedFlow<FlipperMessage> = _messages.asSharedFlow()

    private val _wipsEvents = MutableSharedFlow<FlipperWipsEvent>(extraBufferCapacity = 32)
    val wipsEvents: SharedFlow<FlipperWipsEvent> = _wipsEvents.asSharedFlow()

    private val _status = MutableStateFlow<FlipperStatusResponse?>(null)
    val status: StateFlow<FlipperStatusResponse?> = _status.asStateFlow()

    // RSSI of the active Bluetooth connection (null when not on Bluetooth)
    private val _connectionRssi = MutableStateFlow<Int?>(null)
    val connectionRssi: StateFlow<Int?> = _connectionRssi.asStateFlow()

    // Why the last connection attempt failed, when the transport can say (null otherwise)
    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    init {
        initializeClients()
    }

    /** Every new attempt/switch/disconnect invalidates all wire-correlation state immediately. */
    private fun advanceTransportGeneration() {
        _transportGeneration.value++
        _status.value = null // never report a previous peer as this generation's capabilities
    }

    /** Whether plugging a Flipper in over USB connects to it (see [FlipperUsbClient.autoConnectOnAttach]). */
    fun setUsbAutoConnectOnAttach(enabled: Boolean) {
        usbClient?.autoConnectOnAttach = enabled
    }

    private fun initializeClients() {
        try {
            bleClient = FlipperBluetoothClient(context).also { client ->
                scope.launch {
                    client.connectionState.collect { state ->
                        if (_connectionType.value == ConnectionType.BLUETOOTH) {
                            advanceTransportGeneration()
                            _connectionState.value = state
                        }
                    }
                }
                scope.launch {
                    client.messages.collect { message ->
                        if (_connectionType.value == ConnectionType.BLUETOOTH) {
                            handleMessage(message)
                        }
                    }
                }
                scope.launch {
                    client.currentRssi.collect { rssi ->
                        _connectionRssi.value = rssi
                    }
                }
                scope.launch {
                    client.lastError.collect { error ->
                        if (_connectionType.value == ConnectionType.BLUETOOTH) _lastError.value = error
                    }
                }
                // Note: WIPS events are handled in handleMessage() via WipsAlert messages.
                // Do NOT also collect from client.wipsEvents to avoid duplicate emissions.
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error initializing Bluetooth client", e)
        }

        try {
            usbClient = FlipperUsbClient(context).also { client ->
                scope.launch {
                    client.connectionState.collect { state ->
                        if (_connectionType.value == ConnectionType.USB) {
                            advanceTransportGeneration()
                            _connectionState.value = state
                        }
                        if (state == FlipperConnectionState.READY && _connectionType.value != ConnectionType.USB) {
                            Log.i(TAG, "USB connected, switching to USB mode")
                            advanceTransportGeneration()
                            val previousType = _connectionType.value
                            _connectionType.value = ConnectionType.USB
                            _connectionState.value = state
                            if (previousType == ConnectionType.BLUETOOTH) {
                                // Only one transport at a time: drop the now-ignored BLE link
                                bleClient?.disconnect()
                            }
                        }
                    }
                }
                scope.launch {
                    client.messages.collect { message ->
                        if (_connectionType.value == ConnectionType.USB) {
                            handleMessage(message)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error initializing USB client", e)
        }
    }

    private suspend fun handleMessage(message: FlipperMessage) {
        _messages.emit(message)

        when (message) {
            is FlipperMessage.StatusResponse -> {
                Log.i(TAG, "StatusResponse received: battery=${message.status.batteryPercent}%, updating _status")
                _status.value = message.status
            }
            is FlipperMessage.WipsAlert -> {
                val event = FlipperWipsEvent(
                    type = message.alert.alertType.toWipsEventType(),
                    ssid = message.alert.ssid,
                    bssid = message.alert.bssids.firstOrNull() ?: "",
                    description = message.alert.description,
                    severity = message.alert.severity,
                    // The Flipper reports uptime, not wall-clock time
                    timestamp = System.currentTimeMillis()
                )
                _wipsEvents.emit(event)
            }
            else -> {}
        }
    }

    fun connectBluetooth(deviceAddress: String) {
        Log.i(TAG, "Connecting via Bluetooth")
        releaseUsbIfActive()
        advanceTransportGeneration()
        _connectionType.value = ConnectionType.BLUETOOTH
        scope.launch { bleClient?.connect(deviceAddress) }
    }

    /**
     * Connect via Bluetooth and suspend until the attempt has finished.
     * @return true if the connection reached READY.
     */
    suspend fun connectBluetoothAndAwait(deviceAddress: String): Boolean {
        Log.i(TAG, "Connecting via Bluetooth (awaiting result)")
        releaseUsbIfActive()
        advanceTransportGeneration()
        _connectionType.value = ConnectionType.BLUETOOTH
        return bleClient?.connect(deviceAddress) ?: false
    }

    private fun releaseUsbIfActive() {
        if (_connectionType.value == ConnectionType.USB) {
            advanceTransportGeneration()
            _connectionType.value = ConnectionType.NONE
            usbClient?.disconnect()
        }
    }

    fun startRssiMonitoring() {
        if (_connectionType.value == ConnectionType.BLUETOOTH) {
            bleClient?.startRssiMonitoring()
        }
    }

    fun stopRssiMonitoring() {
        bleClient?.stopRssiMonitoring()
    }

    fun connectUsb(device: UsbDevice) {
        Log.i(TAG, "Connecting via USB to: ${device.deviceName}")
        if (_connectionType.value == ConnectionType.BLUETOOTH) {
            _connectionType.value = ConnectionType.NONE
            bleClient?.disconnect()
        }
        _lastError.value = null
        advanceTransportGeneration()
        _connectionType.value = ConnectionType.USB
        usbClient?.connect(device)
    }

    fun connectUsb(): Boolean {
        val devices = usbClient?.findFlipperDevices() ?: emptyList()
        val device = devices.firstOrNull()
        if (device != null) {
            connectUsb(device)
            return true
        }
        return false
    }

    fun findUsbDevices(): List<UsbDevice> = usbClient?.findFlipperDevices() ?: emptyList()

    fun disconnect() {
        // Both transports, whatever the current type: a USB attempt started by the attach
        // receiver (or still launching the FAP) runs before the type becomes USB, and it
        // must not complete after the user disconnected.
        advanceTransportGeneration()
        _connectionType.value = ConnectionType.NONE
        bleClient?.disconnect()
        usbClient?.disconnect()
        _connectionState.value = FlipperConnectionState.DISCONNECTED
    }

    fun isConnected(): Boolean = _connectionState.value == FlipperConnectionState.READY

    fun requestWifiScan(): Boolean = when (_connectionType.value) {
        ConnectionType.BLUETOOTH -> { scope.launch { bleClient?.requestWifiScan() }; true }
        ConnectionType.USB -> usbClient?.requestWifiScan() ?: false
        ConnectionType.NONE -> false
    }

    fun requestSubGhzScan(freqStart: Long = 300_000_000L, freqEnd: Long = 928_000_000L): Boolean = when (_connectionType.value) {
        ConnectionType.BLUETOOTH -> { scope.launch { bleClient?.requestSubGhzScan(freqStart, freqEnd) }; true }
        ConnectionType.USB -> usbClient?.requestSubGhzScan(freqStart, freqEnd) ?: false
        ConnectionType.NONE -> false
    }

    fun requestBleScan(): Boolean = when (_connectionType.value) {
        ConnectionType.BLUETOOTH -> bleClient?.send(FlipperProtocol.createBleScanRequest()) ?: false
        ConnectionType.USB -> usbClient?.requestBleScan() ?: false
        ConnectionType.NONE -> false
    }

    fun requestIrScan(): Boolean = when (_connectionType.value) {
        ConnectionType.BLUETOOTH -> bleClient?.send(FlipperProtocol.createIrScanRequest()) ?: false
        ConnectionType.USB -> usbClient?.requestIrScan() ?: false
        ConnectionType.NONE -> false
    }

    fun requestNfcScan(): Boolean = when (_connectionType.value) {
        ConnectionType.BLUETOOTH -> bleClient?.send(FlipperProtocol.createNfcScanRequest()) ?: false
        ConnectionType.USB -> usbClient?.requestNfcScan() ?: false
        ConnectionType.NONE -> false
    }

    fun requestStatus(): Boolean = when (_connectionType.value) {
        ConnectionType.BLUETOOTH -> { scope.launch { bleClient?.requestStatus() }; true }
        ConnectionType.USB -> usbClient?.requestStatus() ?: false
        ConnectionType.NONE -> false
    }

    fun sendHeartbeat(): Boolean = when (_connectionType.value) {
        ConnectionType.BLUETOOTH -> bleClient?.sendHeartbeat() ?: false
        ConnectionType.USB -> usbClient?.sendHeartbeat() ?: false
        ConnectionType.NONE -> false
    }

    /**
     * Send a raw command to the Flipper (used for storage operations)
     */
    fun sendRawCommand(data: ByteArray): Boolean = when (_connectionType.value) {
        ConnectionType.BLUETOOTH -> bleClient?.send(data) ?: false
        ConnectionType.USB -> usbClient?.send(data) ?: false
        ConnectionType.NONE -> false
    }

    fun destroy() {
        disconnect()
        bleClient?.destroy()
        usbClient?.destroy()
        scope.cancel()
    }

    // ========================================================================
    // Active Probes - Public Safety & Fleet
    // ========================================================================

    /**
     * Tire Kicker: Send 125kHz LF burst to wake TPMS sensors on parked vehicles.
     * @param durationMs Duration in milliseconds (default 2500, max 5000)
     */
    fun sendTpmsWakeupSignal(durationMs: Int = 2500): Boolean = when (_connectionType.value) {
        ConnectionType.BLUETOOTH -> bleClient?.send(FlipperProtocol.createLfProbeRequest(durationMs)) ?: false
        ConnectionType.USB -> usbClient?.send(FlipperProtocol.createLfProbeRequest(durationMs)) ?: false
        ConnectionType.NONE -> false
    }

    /**
     * Opticom Verifier: Emit IR strobe for traffic infrastructure testing.
     * @param emergencyPriority true for 14Hz (High Priority), false for 10Hz (Low Priority)
     * @param durationMs Strobe duration in milliseconds
     */
    fun sendTrafficInfraTest(emergencyPriority: Boolean, durationMs: Int = 5000): Boolean {
        val freq = if (emergencyPriority) 14 else 10
        val cmd = FlipperProtocol.createIrStrobeRequest(freq, durationMs)
        return when (_connectionType.value) {
            ConnectionType.BLUETOOTH -> bleClient?.send(cmd) ?: false
            ConnectionType.USB -> usbClient?.send(cmd) ?: false
            ConnectionType.NONE -> false
        }
    }

    /**
     * Honey-Potter: Send directed Wi-Fi probe requests for fleet SSIDs.
     * Forces hidden MDT networks to decloak.
     * @param ssid Target SSID to probe for (e.g., "NETMOTION", "UNIT_WIFI")
     */
    fun sendWifiHoneyPot(ssid: String): Boolean = when (_connectionType.value) {
        ConnectionType.BLUETOOTH -> bleClient?.send(FlipperProtocol.createWifiProbeRequest(ssid)) ?: false
        ConnectionType.USB -> usbClient?.send(FlipperProtocol.createWifiProbeRequest(ssid)) ?: false
        ConnectionType.NONE -> false
    }

    /**
     * BlueForce Handshake: Enable active BLE scanning to request SCAN_RSP.
     * Reveals more device information from body cams and holsters.
     */
    fun sendBleActiveScan(active: Boolean = true): Boolean = when (_connectionType.value) {
        ConnectionType.BLUETOOTH -> bleClient?.send(FlipperProtocol.createBleActiveScanRequest(active)) ?: false
        ConnectionType.USB -> usbClient?.send(FlipperProtocol.createBleActiveScanRequest(active)) ?: false
        ConnectionType.NONE -> false
    }

    // ========================================================================
    // Active Probes - Infrastructure & Utilities
    // ========================================================================

    /**
     * Zigbee Knocker: Send Zigbee beacon request to map smart meter mesh.
     * @param channel Zigbee channel (11-26), 0 for channel hop
     */
    fun sendZigbeeBeacon(channel: Int = 0): Boolean = when (_connectionType.value) {
        ConnectionType.BLUETOOTH -> bleClient?.send(FlipperProtocol.createZigbeeBeaconRequest(channel)) ?: false
        ConnectionType.USB -> usbClient?.send(FlipperProtocol.createZigbeeBeaconRequest(channel)) ?: false
        ConnectionType.NONE -> false
    }

    /**
     * Ghost Car: Pulse GPIO coil to spoof inductive loop sensors.
     * @param frequencyHz Resonant frequency of target loop
     * @param durationMs Pulse duration
     * @param pulseCount Number of pulses to simulate vehicle presence
     */
    // pulseCount 0 = pulse for the whole duration. (The old default of 3 capped the
    // train at three pulses, about 75 microseconds at 40 kHz, whatever the duration.)
    fun sendInductiveLoopPulse(frequencyHz: Int, durationMs: Int = 500, pulseCount: Int = 0): Boolean {
        val cmd = FlipperProtocol.createGpioLoopPulseRequest(frequencyHz, durationMs, pulseCount)
        return when (_connectionType.value) {
            ConnectionType.BLUETOOTH -> bleClient?.send(cmd) ?: false
            ConnectionType.USB -> usbClient?.send(cmd) ?: false
            ConnectionType.NONE -> false
        }
    }

    // ========================================================================
    // Active Probes - Physical Access
    // ========================================================================

    /**
     * Sleep Denial: Replay Sub-GHz signal to cause alarm fatigue.
     * @param frequency Target frequency in Hz
     * @param rawData Captured signal data to replay
     * @param repeatCount Number of times to replay
     */
    fun sendSubGhzReplay(frequency: Long, rawData: ByteArray, repeatCount: Int = 5): Boolean {
        val cmd = FlipperProtocol.createSubGhzReplayRequest(frequency, rawData, repeatCount)
        return when (_connectionType.value) {
            ConnectionType.BLUETOOTH -> bleClient?.send(cmd) ?: false
            ConnectionType.USB -> usbClient?.send(cmd) ?: false
            ConnectionType.NONE -> false
        }
    }

    /**
     * Replay Injector: Replay captured Wiegand signal to bypass card reader.
     * @param facilityCode Facility code from captured card
     * @param cardNumber Card number from captured card
     * @param bitLength Wiegand format (26, 34, 37 bits)
     */
    fun sendWiegandReplay(facilityCode: Int, cardNumber: Int, bitLength: Int = 26): Boolean {
        val cmd = FlipperProtocol.createWiegandReplayRequest(facilityCode, cardNumber, bitLength)
        return when (_connectionType.value) {
            ConnectionType.BLUETOOTH -> bleClient?.send(cmd) ?: false
            ConnectionType.USB -> usbClient?.send(cmd) ?: false
            ConnectionType.NONE -> false
        }
    }

    /**
     * MagSpoof: Emulate magstripe via electromagnetic pulses.
     * @param track1 Track 1 data (max 79 chars)
     * @param track2 Track 2 data (max 40 chars)
     */
    fun sendMagSpoof(track1: String?, track2: String?): Boolean {
        val cmd = FlipperProtocol.createMagSpoofRequest(track1, track2)
        return when (_connectionType.value) {
            ConnectionType.BLUETOOTH -> bleClient?.send(cmd) ?: false
            ConnectionType.USB -> usbClient?.send(cmd) ?: false
            ConnectionType.NONE -> false
        }
    }

    /**
     * Master Key: Emulate iButton/Dallas 1-Wire key.
     * @param keyId 8-byte key ID (DS1990A format)
     */
    fun sendIButtonEmulate(keyId: ByteArray): Boolean {
        if (keyId.size != 8) return false
        val cmd = FlipperProtocol.createIButtonEmulateRequest(keyId)
        return when (_connectionType.value) {
            ConnectionType.BLUETOOTH -> bleClient?.send(cmd) ?: false
            ConnectionType.USB -> usbClient?.send(cmd) ?: false
            ConnectionType.NONE -> false
        }
    }

    // ========================================================================
    // Active Probes - Digital Peripherals
    // ========================================================================

    /**
     * MouseJacker: Inject keystrokes into vulnerable wireless HID dongle.
     * @param address 5-byte NRF24 address of target dongle
     * @param keystrokes HID keycodes to inject
     */
    fun sendNrf24Inject(address: ByteArray, keystrokes: ByteArray): Boolean {
        if (address.size != 5) return false
        val cmd = FlipperProtocol.createNrf24InjectRequest(address, keystrokes)
        return when (_connectionType.value) {
            ConnectionType.BLUETOOTH -> bleClient?.send(cmd) ?: false
            ConnectionType.USB -> usbClient?.send(cmd) ?: false
            ConnectionType.NONE -> false
        }
    }

    // ========================================================================
    // Passive Scan Configuration
    // ========================================================================

    /**
     * Select a Sub-GHz listener profile, or stop it with [SubGhzProbeType.STOP]. The Flipper
     * answers with a [FlipperMessage.PassiveStatus]. Listening only.
     * @param probeType one of [SubGhzProbeType]
     * @param frequencyHz one frequency instead of the profile's own list (0 = the profile's list)
     * @param modulation 0=ASK, 1=FSK, 2=GFSK (the profile decides the preset)
     */
    fun configureSubGhzScanner(probeType: Int, frequencyHz: Long = 0, modulation: Int = 0): Boolean {
        if (!SubGhzProbeType.isValid(probeType)) return false
        return sendRawCommand(FlipperProtocol.createSubGhzConfigRequest(probeType, frequencyHz, modulation))
    }

    /** Stop the Sub-GHz listener profile: the Flipper returns to its default hopping. */
    fun stopSubGhzListener(): Boolean = configureSubGhzScanner(SubGhzProbeType.STOP)

    /**
     * Inductive Loop: start or stop the loop frequency measurement (0x26, input only).
     * @param windowMs measurement window, limited to 100-2000 ms
     */
    fun configureLoopMeasurement(
        enable: Boolean,
        windowMs: Int = FlipperProtocol.LOOP_WINDOW_DEFAULT_MS
    ): Boolean = sendRawCommand(FlipperProtocol.createGpioLoopMeasureRequest(enable, windowMs))

    /** Vicinity Tracker: switch ISO 15693 UID reporting on or off (0x27). */
    fun configureNfcV(enable: Boolean): Boolean =
        sendRawCommand(FlipperProtocol.createNfcVConfigRequest(enable))

    /**
     * Configure IR scanner for Opticom detection.
     * @param detectOpticom true to detect 14/10Hz emergency strobes, false to stop
     */
    fun configureIrScanner(detectOpticom: Boolean = true): Boolean {
        val cmd = FlipperProtocol.createIrConfigRequest(detectOpticom)
        return when (_connectionType.value) {
            ConnectionType.BLUETOOTH -> bleClient?.send(cmd) ?: false
            ConnectionType.USB -> usbClient?.send(cmd) ?: false
            ConnectionType.NONE -> false
        }
    }

    /**
     * Configure NRF24 scanner for promiscuous mode.
     * @param promiscuous true to scan all channels for vulnerable devices, false to stop
     */
    fun configureNrf24Scanner(promiscuous: Boolean = true): Boolean {
        val cmd = FlipperProtocol.createNrf24ConfigRequest(promiscuous)
        return when (_connectionType.value) {
            ConnectionType.BLUETOOTH -> bleClient?.send(cmd) ?: false
            ConnectionType.USB -> usbClient?.send(cmd) ?: false
            ConnectionType.NONE -> false
        }
    }
}
