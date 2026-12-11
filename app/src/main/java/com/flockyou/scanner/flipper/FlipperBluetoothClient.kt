package com.flockyou.scanner.flipper

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import java.util.*

/**
 * Represents a discovered Bluetooth device during scanning.
 */
data class DiscoveredFlipperDevice(
    val address: String,
    val name: String,
    val rssi: Int,
    val lastSeen: Long = System.currentTimeMillis()
)

/**
 * Bluetooth LE client for communicating with Flipper Zero.
 *
 * The Flock Bridge FAP starts the Flipper's stock serial profile (`ble_profile_serial`,
 * flipper_app/flock_bridge/helpers/bt_serial.c), so the framed Flock protocol runs over the
 * Flipper serial service. The same service is present while the Flipper desktop is running
 * (it then carries the protobuf RPC), so finding the service does not mean the FAP is up:
 * after subscribing, the client asks for a status frame and only reports READY once a
 * framed reply arrives. Over Bluetooth the FAP cannot be started from the phone (the serial
 * service is not a text CLI); the user has to open Flock Bridge on the Flipper.
 */
@SuppressLint("MissingPermission")
class FlipperBluetoothClient(private val context: Context) {

    companion object {
        private const val TAG = "FlipperBleClient"

        // Flipper Zero serial service. UUIDs and properties are from the official firmware,
        // flipperzero-firmware 1.5.1: targets/f7/ble_glue/services/serial_service_uuid.inc and
        // ble_svc_serial_chars[] in serial_service.c, and match the little-endian byte arrays
        // in the firmware.elf of the SDK this FAP is built with (ufbt release 1.5.1).
        //   service                 8fe5b3d5-2e7f-4a98-2a48-7acc60fe0000
        //   "RX"   ...62fe0000  write | write without response | read   (phone -> Flipper)
        //   "TX"   ...61fe0000  read | indicate                         (Flipper -> phone)
        //   flow control ...63fe0000 (read | notify) and RPC status ...64fe0000: not used.
        //     The firmware only logs when the flow-control budget is exceeded; the bytes
        //     are still handed to the FAP.
        // There is no Nordic UART service anywhere in the firmware or the FAP.
        val SERVICE_UUID: UUID = UUID.fromString("8fe5b3d5-2e7f-4a98-2a48-7acc60fe0000")
        /** Firmware "RX" characteristic: the phone writes to it. */
        private val TX_CHAR_UUID = UUID.fromString("19ed82ae-ed21-4c9d-4145-228e62fe0000")
        /** Firmware "TX" characteristic: the Flipper sends on it, by indication (it has no notify property). */
        private val RX_CHAR_UUID = UUID.fromString("19ed82ae-ed21-4c9d-4145-228e61fe0000")
        private val CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /** Shown when the serial service is there but nothing answers the Flock protocol. */
        const val FAP_NOT_RUNNING_MESSAGE =
            "The Flock Bridge app is not answering. Open Flock Bridge on the Flipper " +
                "(Apps > Tools > Flock Bridge), then connect again."

        // Requested before subscribing. The FAP sizes its indications for this value
        // (BT_SERIAL_TX_PACKET_SIZE = 244 - 3 in flipper_app/flock_bridge/helpers/bt_serial.c):
        // an indication carries at most MTU - 3 bytes and anything longer is cut off on the
        // air, so do not lower this without lowering that.
        private const val MAX_MTU = 244
        private const val DEFAULT_ATT_MTU = 23
        private const val ATT_WRITE_OVERHEAD = 3

        // Receive reassembly: largest frame the protocol allows is well under this
        private const val MAX_RECEIVE_BUFFER_BYTES = 32 * 1024
        private const val MESSAGE_QUEUE_CAPACITY = 256

        // Write queue limits
        private const val MAX_WRITE_QUEUE_CHUNKS = 512
        private const val WRITE_ACK_TIMEOUT_MS = 3_000L
        private const val MAX_WRITE_START_RETRIES = 5
        private const val WRITE_RETRY_DELAY_MS = 50L
        private const val CONNECTION_TIMEOUT_MS = 15_000L
        /** Extra time while Android is pairing: the user has to type the PIN the Flipper shows. */
        private const val PAIRING_TIMEOUT_MS = 60_000L
        private const val SCAN_TIMEOUT_MS = 10_000L

        // "Is the FAP running" check: status requests sent after subscribing
        private const val FAP_PROBE_ATTEMPTS = 3
        private const val FAP_PROBE_INTERVAL_MS = 1_500L
        private const val PAIRING_POLL_MS = 500L

        // GATT status codes not named by the SDK on every API level
        private const val GATT_STATUS_INSUFFICIENT_AUTHENTICATION = 0x05
        private const val GATT_STATUS_INSUFFICIENT_ENCRYPTION = 0x0F

        // Flipper device name patterns
        private val FLIPPER_NAME_PATTERNS = listOf("Flipper", "flipper", "FLIPPER")
    }

    private val bluetoothManager: BluetoothManager? = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager?.adapter

    // Connection bookkeeping, guarded by connectLock. Every connect() and disconnect() takes a
    // new generation; an attempt that is no longer the current one must not touch the GATT.
    private val connectLock = Any()
    @Volatile private var connectGeneration = 0L
    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var txCharacteristic: BluetoothGattCharacteristic? = null
    @Volatile private var rxCharacteristic: BluetoothGattCharacteristic? = null

    // FAP presence check (see class comment)
    private var fapProbeJob: Job? = null
    private val fapAnswered = MutableStateFlow(false)

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val receiveBuffer = mutableListOf<Byte>()

    // Parsed frames in arrival order. One coroutine drains it, so subscribers see messages
    // in the order the Flipper sent them (a coroutine per message did not guarantee that).
    private val incomingMessages = Channel<FlipperMessage>(
        capacity = MESSAGE_QUEUE_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    // Outgoing write queue. Android allows one GATT write at a time; a second
    // writeCharacteristic() before onCharacteristicWrite() is rejected as busy.
    private val writeLock = Any()
    private val writeQueue = java.util.ArrayDeque<ByteArray>()
    private var writeInFlight = false
    private var writeGeneration = 0L
    private var writeStartFailures = 0
    @Volatile private var negotiatedMtu = DEFAULT_ATT_MTU

    // State flows
    private val _connectionState = MutableStateFlow(FlipperConnectionState.DISCONNECTED)
    val connectionState: StateFlow<FlipperConnectionState> = _connectionState.asStateFlow()

    private val _messages = MutableSharedFlow<FlipperMessage>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val messages: SharedFlow<FlipperMessage> = _messages.asSharedFlow()

    private val _wipsEvents = MutableSharedFlow<FlipperWipsEvent>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val wipsEvents: SharedFlow<FlipperWipsEvent> = _wipsEvents.asSharedFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _connectedDevice = MutableStateFlow<String?>(null)
    val connectedDevice: StateFlow<String?> = _connectedDevice.asStateFlow()

    private val _flipperStatus = MutableStateFlow<FlipperStatusResponse?>(null)
    val flipperStatus: StateFlow<FlipperStatusResponse?> = _flipperStatus.asStateFlow()

    // Device scanning state
    private val _discoveredDevices = MutableStateFlow<List<DiscoveredFlipperDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<DiscoveredFlipperDevice>> = _discoveredDevices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _currentRssi = MutableStateFlow<Int?>(null)
    val currentRssi: StateFlow<Int?> = _currentRssi.asStateFlow()

    private var bleScanner: android.bluetooth.le.BluetoothLeScanner? = null
    private var scanCallback: android.bluetooth.le.ScanCallback? = null
    private var scanTimeoutJob: Job? = null
    private var rssiReadJob: Job? = null
    private var servicesDiscoveryStarted = false  // Guard against duplicate discoverServices calls

    init {
        scope.launch {
            for (message in incomingMessages) {
                _messages.emit(message)
                handleMessage(message)
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            synchronized(connectLock) {
                // A callback from a GATT we already let go of (superseded attempt, disconnect)
                // must not touch the current connection.
                if (isStaleGatt(gatt)) {
                    Log.d(TAG, "Ignoring connection state $newState from a previous GATT")
                    if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        try { gatt.close() } catch (e: Exception) { Log.w(TAG, "GATT close failed: ${e.message}") }
                    }
                    return
                }
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        Log.i(TAG, "Connected to Flipper GATT server")
                        _connectionState.value = FlipperConnectionState.CONNECTED
                        _connectedDevice.value = gatt.device.address
                        gatt.requestMtu(MAX_MTU)
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        Log.i(TAG, "Disconnected from Flipper (status $status)")
                        cleanup()
                        _connectionState.value = FlipperConnectionState.DISCONNECTED
                        _connectedDevice.value = null
                    }
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (isStaleGatt(gatt)) return
            Log.i(TAG, "MTU changed to $mtu (status: $status)")
            if (status == BluetoothGatt.GATT_SUCCESS && mtu > ATT_WRITE_OVERHEAD) {
                negotiatedMtu = mtu
            }
            // Guard against duplicate discoverServices calls (onMtuChanged can fire multiple times)
            if (!servicesDiscoveryStarted) {
                servicesDiscoveryStarted = true
                _connectionState.value = FlipperConnectionState.DISCOVERING_SERVICES
                gatt.discoverServices()
            } else {
                Log.d(TAG, "Service discovery already started, skipping duplicate call")
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (isStaleGatt(gatt)) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                Log.i(TAG, "Services discovered")
                setupCharacteristics(gatt)
            } else {
                Log.e(TAG, "Service discovery failed: $status")
                failAttempt(gatt, "Service discovery failed")
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            if (isStaleGatt(gatt)) return
            if (characteristic.uuid == RX_CHAR_UUID) {
                handleReceivedData(value)
            }
        }

        @Deprecated("Deprecated in API 33")
        @Suppress("DEPRECATION") // pre-33 callback: the value is only available on the characteristic
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (isStaleGatt(gatt)) return
            if (characteristic.uuid == RX_CHAR_UUID) {
                characteristic.value?.let { handleReceivedData(it) }
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (isStaleGatt(gatt)) return
            if (characteristic.uuid != TX_CHAR_UUID) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.w(TAG, "Characteristic write failed: status $status")
                _lastError.value = "Bluetooth write failed (status $status)"
            }
            synchronized(writeLock) {
                writeInFlight = false
                writeGeneration++
            }
            pumpWriteQueue()
        }

        override fun onReadRemoteRssi(gatt: BluetoothGatt, rssi: Int, status: Int) {
            if (isStaleGatt(gatt)) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                _currentRssi.value = rssi
                Log.d(TAG, "RSSI read: $rssi dBm")
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (isStaleGatt(gatt)) return
            if (descriptor.uuid != CCCD_UUID) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                Log.i(TAG, "Subscribed to the Flipper serial characteristic, checking for Flock Bridge")
                startFapProbe(gatt)
            } else {
                Log.e(TAG, "Failed to subscribe to the serial characteristic: status $status")
                val pairingProblem = status == GATT_STATUS_INSUFFICIENT_AUTHENTICATION ||
                    status == GATT_STATUS_INSUFFICIENT_ENCRYPTION
                failAttempt(
                    gatt,
                    if (pairingProblem) {
                        "Pairing with the Flipper failed. Pair again and enter the PIN shown on the Flipper."
                    } else {
                        "Failed to subscribe to the Flipper serial service (status $status)"
                    }
                )
            }
        }
    }

    fun isBluetoothAvailable(): Boolean = bluetoothAdapter?.isEnabled == true

    /** True when [g] is not the GATT this client currently uses. */
    private fun isStaleGatt(g: BluetoothGatt): Boolean = g !== gatt

    /** Report [message] as the failure of the attempt that owns [g]; connect() then releases the GATT. */
    private fun failAttempt(g: BluetoothGatt, message: String) {
        synchronized(connectLock) {
            if (isStaleGatt(g)) return
            _lastError.value = message
            _connectionState.value = FlipperConnectionState.ERROR
        }
    }

    /**
     * Connect to the Flipper at [deviceAddress] and suspend until the attempt has finished.
     *
     * A newer connect() or a disconnect() supersedes an attempt that is still waiting: the
     * older call then returns false without touching the newer attempt's GATT (its timeout
     * used to close it).
     *
     * @return true if this attempt reached READY.
     */
    suspend fun connect(deviceAddress: String): Boolean {
        if (!isBluetoothAvailable()) {
            _lastError.value = "Bluetooth not available"
            return false
        }

        val generation = beginAttempt(deviceAddress) ?: return false
        val reached = awaitAttemptOutcome(generation)

        synchronized(connectLock) {
            if (generation != connectGeneration) {
                Log.d(TAG, "Connection attempt $generation was superseded")
                return false
            }
            when (reached) {
                FlipperConnectionState.READY -> return true
                FlipperConnectionState.ERROR -> {
                    // Failed: release the GATT but keep the ERROR state and its message for the UI
                    closeCurrentGatt()
                    _connectedDevice.value = null
                }
                FlipperConnectionState.DISCONNECTED -> {
                    // The link dropped before it was usable; the callback already cleaned up
                    if (_lastError.value == null) _lastError.value = "Could not connect to the Flipper"
                }
                else -> {
                    // Timed out: do not leave a half-open GATT behind
                    Log.w(TAG, "Connection attempt timed out (state=${_connectionState.value}), closing GATT")
                    _lastError.value = "Connection timed out"
                    closeCurrentGatt()
                    _connectedDevice.value = null
                    _connectionState.value = FlipperConnectionState.DISCONNECTED
                }
            }
            return false
        }
    }

    /**
     * Tear down whatever is connected and open a GATT to [deviceAddress].
     * @return the generation of the new attempt, or null if it could not be started.
     */
    private fun beginAttempt(deviceAddress: String): Long? = synchronized(connectLock) {
        val generation = ++connectGeneration
        closeCurrentGatt()
        _connectedDevice.value = null
        _lastError.value = null
        _connectionState.value = FlipperConnectionState.CONNECTING
        try {
            val device = bluetoothAdapter?.getRemoteDevice(deviceAddress)
            if (device == null) {
                _lastError.value = "Device not found"
                _connectionState.value = FlipperConnectionState.ERROR
                return@synchronized null
            }
            Log.i(TAG, "Connecting to Flipper at $deviceAddress")
            val newGatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            if (newGatt == null) {
                _lastError.value = "Could not open a Bluetooth connection"
                _connectionState.value = FlipperConnectionState.ERROR
                return@synchronized null
            }
            gatt = newGatt
            generation
        } catch (e: Exception) {
            Log.e(TAG, "Connection failed", e)
            _lastError.value = e.message ?: "Connection failed"
            _connectionState.value = FlipperConnectionState.ERROR
            null
        }
    }

    /**
     * Wait until attempt [generation] is READY, failed, dropped or superseded.
     * @return the state reached, or null on timeout.
     */
    private suspend fun awaitAttemptOutcome(generation: Long): FlipperConnectionState? {
        suspend fun await(timeoutMs: Long) = withTimeoutOrNull(timeoutMs) {
            _connectionState.first {
                generation != connectGeneration ||
                    it == FlipperConnectionState.READY ||
                    it == FlipperConnectionState.ERROR ||
                    it == FlipperConnectionState.DISCONNECTED
            }
        }
        val reached = await(CONNECTION_TIMEOUT_MS)
        if (reached != null || generation != connectGeneration || !isBonding()) return reached
        // First connection: Android is showing the pairing dialog. Do not cut the user off.
        Log.i(TAG, "Pairing in progress, waiting for the user to enter the PIN")
        return await(PAIRING_TIMEOUT_MS)
    }

    private fun isBonding(): Boolean = try {
        gatt?.device?.bondState == BluetoothDevice.BOND_BONDING
    } catch (e: SecurityException) {
        false
    }

    fun disconnect() {
        synchronized(connectLock) {
            // Supersedes any attempt still in progress, so it cannot bring the link back
            connectGeneration++
            closeCurrentGatt()
            // The GATT is closed, so onConnectionStateChange will not fire
            rssiReadJob?.cancel()
            rssiReadJob = null
            _currentRssi.value = null
            _connectedDevice.value = null
            _connectionState.value = FlipperConnectionState.DISCONNECTED
        }
    }

    /**
     * Releases all resources and cancels the CoroutineScope.
     * Call this when the client is no longer needed.
     */
    fun destroy() {
        stopDeviceScan()
        disconnect()
        incomingMessages.close()
        scope.cancel()
    }

    /** Disconnect and close the current GATT, then reset the per-connection state. Call under connectLock. */
    private fun closeCurrentGatt() {
        try { gatt?.disconnect() } catch (e: Exception) { Log.w(TAG, "GATT disconnect failed: ${e.message}") }
        cleanup()
    }

    private fun cleanup() {
        fapProbeJob?.cancel()
        fapProbeJob = null
        try { gatt?.close() } catch (e: Exception) { Log.w(TAG, "GATT close failed: ${e.message}") }
        gatt = null
        txCharacteristic = null
        rxCharacteristic = null
        servicesDiscoveryStarted = false
        negotiatedMtu = DEFAULT_ATT_MTU
        synchronized(receiveBuffer) { receiveBuffer.clear() }
        synchronized(writeLock) {
            writeQueue.clear()
            writeInFlight = false
            writeGeneration++
            writeStartFailures = 0
        }
    }

    private fun setupCharacteristics(gatt: BluetoothGatt) {
        val service = gatt.getService(SERVICE_UUID)
        if (service == null) {
            Log.e(TAG, "Flipper serial service not found")
            failAttempt(gatt, "Flipper serial service not found. Is this a Flipper Zero?")
            return
        }
        val tx = service.getCharacteristic(TX_CHAR_UUID)
        val rx = service.getCharacteristic(RX_CHAR_UUID)
        if (tx == null || rx == null) {
            Log.e(TAG, "Flipper serial characteristics not found")
            failAttempt(gatt, "Flipper serial characteristics not found")
            return
        }
        txCharacteristic = tx
        rxCharacteristic = rx

        // The Flipper sends by indication; a subscription for notifications alone delivers
        // nothing. Follow the properties the characteristic declares.
        val cccdValue = when {
            rx.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0 ->
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            rx.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0 ->
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            else -> {
                failAttempt(gatt, "Flipper serial characteristic cannot notify")
                return
            }
        }
        val descriptor = rx.getDescriptor(CCCD_UUID)
        if (descriptor == null) {
            failAttempt(gatt, "Flipper serial characteristic has no subscription descriptor")
            return
        }

        gatt.setCharacteristicNotification(rx, true)
        Log.i(TAG, "Subscribing to the Flipper serial characteristic...")
        // The result arrives in onDescriptorWrite. The characteristics need an authenticated
        // link, so on a first connection Android pairs here (PIN shown on the Flipper).
        val started = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeDescriptor(descriptor, cccdValue) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                descriptor.value = cccdValue
                @Suppress("DEPRECATION")
                gatt.writeDescriptor(descriptor)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Descriptor write failed", e)
            false
        }
        if (!started) failAttempt(gatt, "Failed to subscribe to the Flipper serial service")
    }

    /**
     * Ask the FAP for a status frame and report READY when any valid frame comes back.
     * Without an answer the serial service belongs to the Flipper's own RPC (the FAP is not
     * open), which is reported as an error the user can act on.
     */
    private fun startFapProbe(g: BluetoothGatt) {
        synchronized(connectLock) {
            if (isStaleGatt(g)) return
            fapProbeJob?.cancel()
            fapAnswered.value = false
            fapProbeJob = scope.launch {
                var answered = false
                var attempt = 1
                // The Flipper asks for pairing on every connection and its RX characteristic
                // needs an authenticated link, so on a first connection the probe write cannot
                // complete until the user has entered the PIN. Time spent pairing is not counted
                // against the probe (bounded by PAIRING_TIMEOUT_MS).
                val pairingDeadline = SystemClock.elapsedRealtime() + PAIRING_TIMEOUT_MS
                fun pairing() = isBonding() && SystemClock.elapsedRealtime() < pairingDeadline
                while (attempt <= FAP_PROBE_ATTEMPTS) {
                    if (isStaleGatt(g)) return@launch
                    if (pairing()) {
                        delay(PAIRING_POLL_MS)
                        continue
                    }
                    send(FlipperProtocol.createStatusRequest())
                    answered = withTimeoutOrNull(FAP_PROBE_INTERVAL_MS) { fapAnswered.first { it } } == true
                    if (answered) break
                    // Pairing started while waiting: this attempt says nothing about the FAP
                    if (pairing()) continue
                    Log.d(TAG, "No Flock protocol reply yet (attempt $attempt/$FAP_PROBE_ATTEMPTS)")
                    attempt++
                }
                synchronized(connectLock) {
                    if (isStaleGatt(g) || !isActive) return@launch
                    if (answered) {
                        Log.i(TAG, "Flock Bridge answered - connection ready")
                        _connectionState.value = FlipperConnectionState.READY
                    } else {
                        Log.e(TAG, "No Flock protocol reply: Flock Bridge is not running on the Flipper")
                        _lastError.value = FAP_NOT_RUNNING_MESSAGE
                        _connectionState.value = FlipperConnectionState.ERROR
                    }
                }
            }
        }
    }

    private fun handleReceivedData(data: ByteArray) {
        synchronized(receiveBuffer) {
            receiveBuffer.addAll(data.toList())
            processBuffer()
        }
    }

    private fun processBuffer() {
        while (receiveBuffer.size >= 4) {
            val headerBytes = receiveBuffer.take(4).toByteArray()
            val expectedSize = FlipperProtocol.getExpectedMessageSize(headerBytes)

            if (expectedSize <= 0) {
                // Invalid header (bad version or type byte, impossible length): drop one
                // byte and resynchronise instead of stalling on it forever.
                receiveBuffer.removeAt(0)
                continue
            }
            if (receiveBuffer.size < expectedSize) break

            val messageData = receiveBuffer.take(expectedSize).toByteArray()
            repeat(expectedSize) { receiveBuffer.removeAt(0) }

            val message = FlipperProtocol.parseMessage(messageData)
            if (message != null) {
                Log.d(TAG, "Parsed message: ${message::class.simpleName}")
                // Negative error codes are this parser rejecting a frame, not a reply
                if (message !is FlipperMessage.Error || message.code >= 0) fapAnswered.value = true
                // Never blocks: the queue drops its oldest entry when full
                incomingMessages.trySend(message)
            } else {
                Log.w(TAG, "Failed to parse message of size $expectedSize")
            }
        }

        // Safety net: never let a stalled partial frame grow without bound
        if (receiveBuffer.size > MAX_RECEIVE_BUFFER_BYTES) {
            Log.w(TAG, "Receive buffer exceeded $MAX_RECEIVE_BUFFER_BYTES bytes, discarding")
            receiveBuffer.clear()
        }
    }

    private suspend fun handleMessage(message: FlipperMessage) {
        when (message) {
            is FlipperMessage.StatusResponse -> _flipperStatus.value = message.status
            is FlipperMessage.WipsAlert -> {
                val event = FlipperWipsEvent(
                    type = message.alert.alertType.toWipsEventType(),
                    ssid = message.alert.ssid,
                    bssid = message.alert.bssids.firstOrNull() ?: "",
                    description = message.alert.description,
                    severity = message.alert.severity,
                    timestamp = message.alert.timestamp
                )
                _wipsEvents.emit(event)
            }
            else -> {}
        }
    }

    /**
     * Queue [data] for transmission to the Flipper.
     *
     * The payload is split into ATT-sized chunks (MTU - 3) and written one chunk at a
     * time, each waiting for onCharacteristicWrite before the next is issued.
     *
     * @return true if the whole message was accepted into the write queue, false if
     *         there is no ready connection or the queue is full.
     */
    fun send(data: ByteArray): Boolean {
        if (txCharacteristic == null || gatt == null) return false
        if (data.isEmpty()) return false

        val chunkSize = (negotiatedMtu - ATT_WRITE_OVERHEAD).coerceAtLeast(1)
        val chunkCount = (data.size + chunkSize - 1) / chunkSize

        synchronized(writeLock) {
            if (writeQueue.size + chunkCount > MAX_WRITE_QUEUE_CHUNKS) {
                Log.w(TAG, "Write queue full (${writeQueue.size} chunks), dropping ${data.size} byte message")
                return false
            }
            // Enqueue all chunks of one message atomically so frames never interleave
            var offset = 0
            while (offset < data.size) {
                val end = minOf(offset + chunkSize, data.size)
                writeQueue.addLast(data.copyOfRange(offset, end))
                offset = end
            }
        }
        pumpWriteQueue()
        return true
    }

    /**
     * Start the next queued write if none is in flight.
     */
    private fun pumpWriteQueue() {
        val generation: Long = synchronized(writeLock) {
            if (writeInFlight) return
            val chunk = writeQueue.peekFirst() ?: return
            val tx = txCharacteristic
            val g = gatt
            if (tx == null || g == null) {
                writeQueue.clear()
                return
            }

            val started = try {
                startGattWrite(g, tx, chunk)
            } catch (e: Exception) {
                Log.e(TAG, "Send failed", e)
                false
            }

            if (started) {
                writeQueue.pollFirst()
                writeInFlight = true
                writeStartFailures = 0
                ++writeGeneration
            } else {
                writeStartFailures++
                if (writeStartFailures > MAX_WRITE_START_RETRIES) {
                    Log.e(TAG, "GATT write could not be started after $writeStartFailures attempts, dropping ${writeQueue.size} queued chunks")
                    _lastError.value = "Bluetooth write failed"
                    writeQueue.clear()
                    writeStartFailures = 0
                    return
                }
                // Stack busy: retry shortly
                scope.launch {
                    delay(WRITE_RETRY_DELAY_MS)
                    pumpWriteQueue()
                }
                return
            }
        }

        // Watchdog: if the stack never calls onCharacteristicWrite, do not stall forever
        scope.launch {
            delay(WRITE_ACK_TIMEOUT_MS)
            val timedOut = synchronized(writeLock) {
                if (writeInFlight && writeGeneration == generation) {
                    writeInFlight = false
                    writeGeneration++
                    true
                } else {
                    false
                }
            }
            if (timedOut) {
                Log.w(TAG, "Timed out waiting for write acknowledgement, continuing queue")
                pumpWriteQueue()
            }
        }
    }

    private fun startGattWrite(
        g: BluetoothGatt,
        tx: BluetoothGattCharacteristic,
        chunk: ByteArray
    ): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(tx, chunk, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) ==
                BluetoothStatusCodes.SUCCESS
        } else {
            tx.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            tx.value = chunk
            @Suppress("DEPRECATION")
            g.writeCharacteristic(tx)
        }
    }

    suspend fun requestWifiScan(): Boolean = send(FlipperProtocol.createWifiScanRequest())
    suspend fun requestSubGhzScan(freqStart: Long, freqEnd: Long): Boolean = send(FlipperProtocol.createSubGhzScanRequest(freqStart, freqEnd))
    suspend fun requestStatus(): FlipperStatusResponse? {
        _flipperStatus.value = null
        send(FlipperProtocol.createStatusRequest())
        return withTimeoutOrNull(2000) { _flipperStatus.first { it != null } }
    }
    fun sendHeartbeat(): Boolean = send(FlipperProtocol.createHeartbeat())

    // ========== Bluetooth Device Scanning ==========

    /**
     * Start scanning for Flipper Zero devices via Bluetooth LE.
     * Results are emitted to discoveredDevices flow.
     * @param timeoutMs How long to scan in milliseconds (default 10s)
     */
    fun startDeviceScan(timeoutMs: Long = SCAN_TIMEOUT_MS) {
        if (!isBluetoothAvailable()) {
            Log.w(TAG, "Bluetooth not available for device scan")
            return
        }

        if (_isScanning.value) {
            Log.d(TAG, "Already scanning for devices")
            return
        }

        bleScanner = bluetoothAdapter?.bluetoothLeScanner
        if (bleScanner == null) {
            Log.e(TAG, "BLE scanner not available")
            return
        }

        // Clear previous results
        _discoveredDevices.value = emptyList()
        _isScanning.value = true

        // Create scan callback
        scanCallback = object : android.bluetooth.le.ScanCallback() {
            override fun onScanResult(callbackType: Int, result: android.bluetooth.le.ScanResult) {
                val device = result.device
                val name = scanResultName(result)
                val hasSerial = hasFlipperSerialService(result)

                // Debug: log devices with names or the Flipper serial service
                if (name != null || hasSerial) {
                    Log.d(TAG, "BLE scan found: '$name' (${device.address}) RSSI: ${result.rssi} hasSerial: $hasSerial")
                }

                // Likely a Flipper: Flipper name pattern, or the Flipper serial service in the advertisement
                val isLikelyFlipper = isFlipperDevice(name) || (hasSerial && name != null)

                // Always show devices with names (user may have custom Flipper name like "Ruciro")
                if (name == null) return

                val displayName = if (isLikelyFlipper) {
                    name
                } else {
                    "$name (select if Flipper)"
                }
                Log.i(TAG, "Found BLE device: $displayName (${device.address}) isFlipper=$isLikelyFlipper")

                val discovered = DiscoveredFlipperDevice(
                    address = device.address,
                    name = displayName,
                    rssi = result.rssi,
                    lastSeen = System.currentTimeMillis()
                )

                // Update or add to list
                val currentList = _discoveredDevices.value.toMutableList()
                val existingIndex = currentList.indexOfFirst { it.address == discovered.address }
                if (existingIndex >= 0) {
                    currentList[existingIndex] = discovered
                } else {
                    currentList.add(discovered)
                }
                _discoveredDevices.value = currentList.sortedByDescending { it.rssi }

                Log.d(TAG, "Found Flipper device: ${discovered.name} (${discovered.address}) RSSI: ${discovered.rssi}")
            }

            override fun onScanFailed(errorCode: Int) {
                Log.e(TAG, "BLE scan failed with error code: $errorCode")
                _isScanning.value = false
            }
        }

        // Configure scan settings
        val scanSettings = android.bluetooth.le.ScanSettings.Builder()
            .setScanMode(android.bluetooth.le.ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setReportDelay(0)
            .build()

        try {
            bleScanner?.startScan(null, scanSettings, scanCallback)
            Log.i(TAG, "Started BLE device scan")

            // Auto-stop after timeout. Tracked, so the timer of an earlier scan cannot stop this one.
            scanTimeoutJob?.cancel()
            scanTimeoutJob = scope.launch {
                delay(timeoutMs)
                stopDeviceScan()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start BLE scan", e)
            _isScanning.value = false
        }
    }

    /**
     * The device name for a scan result. BluetoothDevice.getName() needs BLUETOOTH_CONNECT on
     * API 31+; without it, fall back to the name in the advertisement, which needs no extra
     * permission.
     */
    @android.annotation.SuppressLint("MissingPermission")
    private fun scanResultName(result: android.bluetooth.le.ScanResult): String? {
        val advertised = result.scanRecord?.deviceName
        val canConnect = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.BLUETOOTH_CONNECT
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!canConnect) return advertised
        return try {
            result.device.name ?: advertised
        } catch (e: SecurityException) {
            advertised
        }
    }

    /**
     * Stop scanning for Bluetooth devices.
     */
    fun stopDeviceScan() {
        // Also when called from the timer itself: the rest of this function does not suspend
        scanTimeoutJob?.cancel()
        scanTimeoutJob = null
        if (!_isScanning.value) return

        try {
            scanCallback?.let { callback ->
                bleScanner?.stopScan(callback)
            }
            Log.i(TAG, "Stopped BLE device scan")
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping BLE scan", e)
        } finally {
            _isScanning.value = false
            scanCallback = null
        }
    }

    /**
     * Check if a device name matches Flipper Zero patterns.
     */
    private fun isFlipperDevice(name: String?): Boolean {
        if (name == null) return false
        return FLIPPER_NAME_PATTERNS.any { pattern -> name.contains(pattern, ignoreCase = true) }
    }

    /**
     * True when the advertisement lists the Flipper serial service. (The Flipper normally
     * advertises a 16-bit service UUID, so the name is the usual way to recognise it.)
     */
    private fun hasFlipperSerialService(result: android.bluetooth.le.ScanResult): Boolean {
        val serviceUuids = result.scanRecord?.serviceUuids ?: return false
        return serviceUuids.any { it.uuid == SERVICE_UUID }
    }

    /**
     * Clear discovered devices list.
     */
    fun clearDiscoveredDevices() {
        _discoveredDevices.value = emptyList()
    }

    // ========== Connection Quality (RSSI) ==========

    /**
     * Start periodic RSSI reading for connection quality indication.
     * @param intervalMs How often to read RSSI (default 2000ms)
     */
    fun startRssiMonitoring(intervalMs: Long = 2000L) {
        rssiReadJob?.cancel()
        rssiReadJob = scope.launch {
            while (_connectionState.value == FlipperConnectionState.READY) {
                readRssi()
                delay(intervalMs)
            }
            _currentRssi.value = null
        }
    }

    /**
     * Stop RSSI monitoring.
     */
    fun stopRssiMonitoring() {
        rssiReadJob?.cancel()
        rssiReadJob = null
        _currentRssi.value = null
    }

    /**
     * Request a single RSSI reading from the connected device.
     */
    private fun readRssi() {
        val g = gatt ?: return
        if (_connectionState.value != FlipperConnectionState.READY) return

        try {
            g.readRemoteRssi()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read RSSI", e)
        }
    }

    /**
     * Get signal strength as a level (0-4) based on RSSI.
     */
    fun getSignalLevel(rssi: Int? = _currentRssi.value): Int {
        return when {
            rssi == null -> 0
            rssi >= -50 -> 4  // Excellent
            rssi >= -60 -> 3  // Good
            rssi >= -70 -> 2  // Fair
            rssi >= -80 -> 1  // Weak
            else -> 0         // Very weak
        }
    }
}

enum class FlipperWipsEventType {
    EVIL_TWIN_DETECTED,
    DEAUTH_DETECTED,
    KARMA_DETECTED,
    HIDDEN_NETWORK_STRONG,
    SUSPICIOUS_OPEN_NETWORK,
    WEAK_ENCRYPTION,
    MAC_SPOOFING,
    ROGUE_AP,
    CHANNEL_INTERFERENCE,
    SIGNAL_ANOMALY,
    BEACON_FLOOD,
    /** An alert type this app does not know. Never reported as a specific attack. */
    UNKNOWN_ANOMALY
}

/**
 * The app-side event for a WIPS alert type. Every firmware type has its own event; a type
 * the app does not know becomes [FlipperWipsEventType.UNKNOWN_ANOMALY] (it used to be
 * reported as a deauth attack).
 */
fun WipsAlertType.toWipsEventType(): FlipperWipsEventType = when (this) {
    WipsAlertType.EVIL_TWIN -> FlipperWipsEventType.EVIL_TWIN_DETECTED
    WipsAlertType.DEAUTH_ATTACK -> FlipperWipsEventType.DEAUTH_DETECTED
    WipsAlertType.KARMA_ATTACK -> FlipperWipsEventType.KARMA_DETECTED
    WipsAlertType.HIDDEN_NETWORK_STRONG -> FlipperWipsEventType.HIDDEN_NETWORK_STRONG
    WipsAlertType.SUSPICIOUS_OPEN_NETWORK -> FlipperWipsEventType.SUSPICIOUS_OPEN_NETWORK
    WipsAlertType.WEAK_ENCRYPTION -> FlipperWipsEventType.WEAK_ENCRYPTION
    WipsAlertType.CHANNEL_INTERFERENCE -> FlipperWipsEventType.CHANNEL_INTERFERENCE
    WipsAlertType.MAC_SPOOFING -> FlipperWipsEventType.MAC_SPOOFING
    WipsAlertType.ROGUE_AP -> FlipperWipsEventType.ROGUE_AP
    WipsAlertType.SIGNAL_ANOMALY -> FlipperWipsEventType.SIGNAL_ANOMALY
    WipsAlertType.BEACON_FLOOD -> FlipperWipsEventType.BEACON_FLOOD
    WipsAlertType.UNKNOWN -> FlipperWipsEventType.UNKNOWN_ANOMALY
}

data class FlipperWipsEvent(
    val type: FlipperWipsEventType,
    val ssid: String,
    val bssid: String,
    val description: String,
    val severity: WipsSeverity,
    val timestamp: Long = System.currentTimeMillis()
)
