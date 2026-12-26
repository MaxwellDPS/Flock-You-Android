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

    // ========================================================================
    // Active Probes - Infrastructure & Utilities
    // ========================================================================

    // ========================================================================
    // Active Probes - Physical Access
    // ========================================================================

    // ========================================================================
    // Active Probes - Digital Peripherals
    // ========================================================================

    // ========================================================================
    // Passive Scan Configuration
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
}
