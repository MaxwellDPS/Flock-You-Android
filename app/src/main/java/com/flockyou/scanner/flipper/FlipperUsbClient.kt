package com.flockyou.scanner.flipper

import androidx.core.content.ContextCompat
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import com.hoho.android.usbserial.driver.CdcAcmSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.hoho.android.usbserial.util.SerialInputOutputManager
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import java.util.concurrent.Executors

/**
 * USB Serial Client for communicating with Flipper Zero via USB CDC.
 * Implements AutoCloseable to ensure proper resource cleanup.
 */
class FlipperUsbClient(private val context: Context) : AutoCloseable {

    companion object {
        private const val TAG = "FlipperUsbClient"
        private const val FLIPPER_VENDOR_ID = 0x0483  // STMicroelectronics
        private const val FLIPPER_PRODUCT_ID = 0x5740 // Flipper Zero CDC
        private const val ACTION_USB_PERMISSION = "com.flockyou.USB_PERMISSION"
        private const val BAUD_RATE = 115200

        // FAP launch configuration
        private const val FAP_PATH = "/ext/apps/Tools/flock_bridge.fap"
        private const val FAP_LAUNCH_COMMAND = "loader open $FAP_PATH\r\n"
        private const val FAP_LAUNCH_DELAY_MS = 3000L
        private const val FAP_RECONNECT_DELAY_MS = 500L
        // After a FAP launch the device re-enumerates; wait for the second CDC interface
        private const val FAP_REENUMERATE_ATTEMPTS = 3
        private const val FAP_REENUMERATE_DELAY_MS = 1_500L
        /** Port of the Flock protocol: the second CDC interface (port 0 is the Flipper CLI). */
        private const val FLOCK_PORT_INDEX = 1
        private const val MESSAGE_QUEUE_CAPACITY = 256
    }

    private val usbManager: UsbManager? = context.getSystemService(Context.USB_SERVICE) as? UsbManager

    private var usbConnection: UsbDeviceConnection? = null
    @Volatile private var serialPort: UsbSerialPort? = null
    @Volatile private var ioManager: SerialInputOutputManager? = null

    // The one connection attempt in progress (open, FAP launch, re-enumeration waits).
    // connectJob and the three fields above are guarded by connectLock.
    private val connectLock = Any()
    private var connectJob: Job? = null

    // True while runConnect waits for the Flipper to come back after a FAP launch; the
    // detach broadcast of that re-enumeration must not cancel the connect.
    @Volatile private var expectingReenumeration = false

    /**
     * Whether plugging a Flipper in connects to it. Off until the owner says otherwise: the
     * attach broadcast arrives whatever the Flipper settings are, so the manager sets this
     * from them (integration switch, "Auto-connect USB", connection preference).
     */
    @Volatile var autoConnectOnAttach: Boolean = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val executor = Executors.newSingleThreadExecutor()

    private val _connectionState = MutableStateFlow(FlipperConnectionState.DISCONNECTED)
    val connectionState: StateFlow<FlipperConnectionState> = _connectionState.asStateFlow()

    private val _messages = MutableSharedFlow<FlipperMessage>(extraBufferCapacity = 64)
    val messages: SharedFlow<FlipperMessage> = _messages.asSharedFlow()

    // Parsed frames in arrival order. One coroutine drains it, so subscribers see messages
    // in the order the Flipper sent them (a coroutine per message did not guarantee that).
    private val incomingMessages = Channel<FlipperMessage>(
        capacity = MESSAGE_QUEUE_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    // Dynamic receive buffer with max size limit to handle large messages
    private val maxBufferSize = 65536 // 64KB max
    // Guarded by receiveLock. (It used to lock on receiveBuffer itself, which is reassigned
    // when the buffer grows, so two threads could hold "the" lock on different arrays.)
    private val receiveLock = Any()
    private var receiveBuffer = ByteArray(4096)
    private var receiveBufferPosition = 0

    private val usbPermissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (ACTION_USB_PERMISSION == intent.action) {
                synchronized(this) {
                    val device: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    }

                    if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                        Log.i(TAG, "USB permission granted")
                        device?.let { connectToDevice(it) }
                    } else {
                        Log.w(TAG, "USB permission denied")
                        synchronized(connectLock) {
                            // Not while a link is up: a late denial must not mark it broken
                            if (serialPort == null && connectJob?.isActive != true) {
                                _connectionState.value = FlipperConnectionState.ERROR
                            }
                        }
                    }
                }
            }
        }
    }

    private val usbStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    val device: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    }
                    if (isFlipperDevice(device)) {
                        if (autoConnectOnAttach) {
                            Log.i(TAG, "Flipper Zero attached via USB")
                            device?.let { connect(it) }
                        } else {
                            Log.i(TAG, "Flipper Zero attached via USB; auto-connect is off")
                        }
                    }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val device: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    }
                    if (isFlipperDevice(device)) {
                        if (expectingReenumeration) {
                            // Starting the FAP switches the Flipper to dual CDC, which drops it
                            // off the bus for a moment. That detach is part of the launch:
                            // cancelling the connect here would leave the first connect
                            // DISCONNECTED every time.
                            Log.i(TAG, "Flipper Zero re-enumerating after FAP launch")
                        } else {
                            Log.i(TAG, "Flipper Zero detached")
                            disconnect()
                        }
                    }
                }
            }
        }
    }

    private var receiversRegistered = false
    @Volatile private var isInitialized = false

    init {
        // Delay receiver registration to avoid race conditions
        // Receivers will be registered on first use
        isInitialized = true
        scope.launch {
            for (message in incomingMessages) {
                _messages.emit(message)
            }
        }
    }

    /**
     * Ensures receivers are registered. Safe to call multiple times.
     * Must be called before any USB operations.
     */
    fun ensureReceiversRegistered() {
        if (!isInitialized) return
        registerReceivers()
    }

    private fun registerReceivers() {
        if (receiversRegistered) return

        val permissionFilter = IntentFilter(ACTION_USB_PERMISSION)
        val stateFilter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }

        // Not exported on every API level (ContextCompat applies the flag where it exists). USB
        // attach/detach are system broadcasts, delivered regardless of the export flag.
        ContextCompat.registerReceiver(context, usbPermissionReceiver, permissionFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(context, usbStateReceiver, stateFilter, ContextCompat.RECEIVER_NOT_EXPORTED)

        receiversRegistered = true
    }

    fun findFlipperDevices(): List<UsbDevice> {
        Log.i(TAG, "findFlipperDevices called")
        ensureReceiversRegistered()
        return try {
            val deviceList = usbManager?.deviceList
            Log.i(TAG, "USB device count: ${deviceList?.size ?: 0}")
            val flippers = deviceList?.values?.filter { isFlipperDevice(it) } ?: emptyList()
            Log.i(TAG, "Found ${flippers.size} Flipper device(s)")
            flippers
        } catch (e: Exception) {
            Log.e(TAG, "Error finding Flipper devices: ${e.message}", e)
            emptyList()
        }
    }

    private fun isFlipperDevice(device: UsbDevice?): Boolean {
        if (device == null) return false
        return device.vendorId == FLIPPER_VENDOR_ID && device.productId == FLIPPER_PRODUCT_ID
    }

    fun connect(device: UsbDevice) {
        ensureReceiversRegistered()
        synchronized(connectLock) {
            // One attempt at a time. The attach receiver, the reconnect loop and a manual
            // connect can all ask at once (a FAP launch re-enumerates the device, which looks
            // like a new attach); a second attempt used to overwrite the first one's
            // connection without closing it.
            if (connectJob?.isActive == true) {
                Log.d(TAG, "USB connection attempt already in progress, ignoring another request")
                return
            }
            if (serialPort != null && _connectionState.value == FlipperConnectionState.READY) {
                Log.d(TAG, "Already connected via USB, ignoring another request")
                return
            }
            try {
                val manager = usbManager
                if (manager == null) {
                    Log.e(TAG, "USB Manager not available")
                    _connectionState.value = FlipperConnectionState.ERROR
                    return
                }

                Log.i(TAG, "Connecting to Flipper Zero: ${device.deviceName}")
                _connectionState.value = FlipperConnectionState.CONNECTING

                if (!manager.hasPermission(device)) {
                    requestPermission(manager, device)
                    return
                }

                startConnectJobLocked(device)
            } catch (e: Exception) {
                Log.e(TAG, "Error connecting to device", e)
                _connectionState.value = FlipperConnectionState.ERROR
            }
        }
    }

    private fun requestPermission(manager: UsbManager, device: UsbDevice) {
        Log.i(TAG, "Requesting USB permission")
        // Create explicit intent with package to satisfy Android 14+ requirements
        val intent = Intent(ACTION_USB_PERMISSION).apply {
            setPackage(context.packageName)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE
        } else {
            0
        }
        val permissionIntent = PendingIntent.getBroadcast(context, 0, intent, flags)
        manager.requestPermission(device, permissionIntent)
    }

    /** Permission was granted for [device]: carry on with the connection. */
    private fun connectToDevice(device: UsbDevice) {
        synchronized(connectLock) {
            if (connectJob?.isActive == true) return
            if (serialPort != null && _connectionState.value == FlipperConnectionState.READY) return
            startConnectJobLocked(device)
        }
    }

    /** Start the single connection job. Call with connectLock held and no job active. */
    private fun startConnectJobLocked(device: UsbDevice) {
        connectJob = scope.launch { runConnect(device) }
    }

    /**
     * One whole connection attempt, including the FAP launch and the waits for the device to
     * re-enumerate. It runs in [connectJob], so disconnect() cancels every pending step, and
     * every connection it opens is closed again unless it became the live link.
     */
    private suspend fun runConnect(initialDevice: UsbDevice) {
        val job = currentCoroutineContext()[Job]
        var device = initialDevice
        var fapLaunched = false
        var reenumerateAttempts = 0
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val manager = usbManager
                if (manager == null) {
                    Log.e(TAG, "USB Manager not available")
                    failAttempt(job)
                    return
                }
                if (!manager.hasPermission(device)) {
                    // After a re-enumeration the device can need permission again. The
                    // permission receiver starts a new attempt when it is granted.
                    requestPermission(manager, device)
                    return
                }
                val driver = findDriver(device)
                if (driver == null) {
                    Log.e(TAG, "No driver found for device")
                    failAttempt(job)
                    return
                }
                val connection = manager.openDevice(device)
                if (connection == null) {
                    Log.e(TAG, "Failed to open USB connection")
                    failAttempt(job)
                    return
                }

                var handedOver = false
                try {
                    val portCount = driver.ports.size
                    Log.i(TAG, "Found $portCount CDC port(s)")
                    if (portCount == 0) {
                        Log.e(TAG, "No serial ports found for device")
                        failAttempt(job)
                        return
                    }

                    if (portCount > FLOCK_PORT_INDEX) {
                        handedOver = openFlockPort(job, driver, connection, portCount)
                        return
                    }

                    // The Flock protocol runs on the second CDC interface. With only one
                    // interface, port 0 is the Flipper CLI: frames sent there would go to the
                    // Flipper shell. Launch the FAP once, then wait for the device to
                    // re-enumerate with both interfaces.
                    if (!fapLaunched) {
                        Log.i(TAG, "Single CDC port detected - FAP not running, launching it")
                        publishIfCurrent(job, FlipperConnectionState.LAUNCHING_FAP)
                        sendFapLaunchCommand(driver, connection)
                        fapLaunched = true
                    } else if (reenumerateAttempts < FAP_REENUMERATE_ATTEMPTS) {
                        reenumerateAttempts++
                        Log.w(TAG, "Only $portCount CDC port(s) after FAP launch, re-enumerating " +
                            "(attempt $reenumerateAttempts/$FAP_REENUMERATE_ATTEMPTS)")
                    } else {
                        Log.e(TAG, "Flock Bridge FAP did not start: the Flipper still exposes only the CLI port. " +
                            "Check that $FAP_PATH exists on the Flipper.")
                        failAttempt(job)
                        return
                    }
                } finally {
                    if (!handedOver) closeQuietly(connection)
                }

                // Cancelled by disconnect(): the wait ends here and nothing reconnects.
                expectingReenumeration = true
                try {
                    delay(if (reenumerateAttempts == 0) FAP_LAUNCH_DELAY_MS + FAP_RECONNECT_DELAY_MS else FAP_REENUMERATE_DELAY_MS)
                } finally {
                    expectingReenumeration = false
                }

                // The device re-enumerates when the FAP switches to dual CDC, so look it up
                // again: the old UsbDevice still describes the single-interface configuration.
                device = findFlipperDevices().firstOrNull() ?: device
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Connection failed", e)
            failAttempt(job)
        }
    }

    /** Publish ERROR for the attempt running in [job], unless it was cancelled meanwhile. */
    private fun failAttempt(job: Job?) = publishIfCurrent(job, FlipperConnectionState.ERROR)

    private fun publishIfCurrent(job: Job?, state: FlipperConnectionState) {
        synchronized(connectLock) {
            if (job?.isActive == true && connectJob === job) _connectionState.value = state
        }
    }

    /**
     * Open the Flock protocol port on [connection] and make it the live link.
     * @return true if [connection] now belongs to the live link; false if it must be closed.
     */
    private fun openFlockPort(
        job: Job?,
        driver: com.hoho.android.usbserial.driver.UsbSerialDriver,
        connection: UsbDeviceConnection,
        portCount: Int
    ): Boolean {
        val port = driver.ports[FLOCK_PORT_INDEX]
        Log.i(TAG, "Using port $FLOCK_PORT_INDEX")
        try {
            port.open(connection)
            port.setParameters(BAUD_RATE, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            port.dtr = true
            port.rts = true
        } catch (e: Exception) {
            Log.e(TAG, "Could not open the Flock serial port", e)
            try { port.close() } catch (_: Exception) {}
            failAttempt(job)
            return false
        }

        synchronized(connectLock) {
            if (job?.isActive != true || connectJob !== job) {
                // disconnect() ran while the port was being opened
                try { port.close() } catch (_: Exception) {}
                return false
            }
            // Nothing should be live here; close it rather than leak it if something is.
            closeLinkLocked()

            lateinit var manager: SerialInputOutputManager
            val listener = object : SerialInputOutputManager.Listener {
                override fun onNewData(data: ByteArray) {
                    if (ioManager === manager) handleReceivedData(data)
                }

                override fun onRunError(e: Exception) {
                    Log.e(TAG, "USB I/O error", e)
                    scope.launch {
                        // Only the live link may report its failure: an old reader that
                        // stops late must not tear down a newer connection.
                        synchronized(connectLock) {
                            if (ioManager !== manager) return@launch
                            closeLinkLocked()
                            _connectionState.value = FlipperConnectionState.ERROR
                        }
                    }
                }
            }
            manager = SerialInputOutputManager(port, listener)
            usbConnection = connection
            serialPort = port
            ioManager = manager
            synchronized(receiveLock) { receiveBufferPosition = 0 }
            executor.submit(manager)

            _connectionState.value = FlipperConnectionState.READY
            Log.i(TAG, "Connected to Flipper Zero via USB on port $FLOCK_PORT_INDEX of $portCount")
            return true
        }
    }

    private fun closeQuietly(connection: UsbDeviceConnection) {
        try {
            connection.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing USB connection", e)
        }
    }

    /** Ask the Flipper CLI (port 0) to start the FAP. The caller closes [connection]. */
    private fun sendFapLaunchCommand(
        driver: com.hoho.android.usbserial.driver.UsbSerialDriver,
        connection: UsbDeviceConnection
    ) {
        Log.i(TAG, "Launching FAP via CLI: $FAP_LAUNCH_COMMAND")
        val cliPort = driver.ports[0]
        try {
            cliPort.open(connection)
            cliPort.setParameters(BAUD_RATE, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            cliPort.dtr = true
            cliPort.rts = true
            cliPort.write(FAP_LAUNCH_COMMAND.toByteArray(Charsets.UTF_8), 1000)
            Log.i(TAG, "FAP launch command sent, waiting for FAP to start...")
        } finally {
            try { cliPort.close() } catch (_: Exception) {}
        }
    }

    private fun findDriver(device: UsbDevice): com.hoho.android.usbserial.driver.UsbSerialDriver? {
        Log.i(TAG, "findDriver: device=${device.deviceName}, vendor=${device.vendorId}, product=${device.productId}")
        Log.i(TAG, "findDriver: interfaceCount=${device.interfaceCount}")

        return try {
            // For Flipper Zero, prefer CdcAcmSerialDriver directly
            // The default prober might select wrong driver for STM devices
            if (isFlipperDevice(device)) {
                Log.i(TAG, "Creating CdcAcmSerialDriver for Flipper Zero")
                val driver = CdcAcmSerialDriver(device)
                Log.i(TAG, "CdcAcmSerialDriver created, ports=${driver.ports.size}")
                return driver
            }

            // For other devices, try default prober first
            Log.i(TAG, "Trying default prober")
            val defaultDrivers = UsbSerialProber.getDefaultProber().probeDevice(device)
            if (defaultDrivers != null) {
                Log.i(TAG, "Default prober found driver: ${defaultDrivers.javaClass.simpleName}")
                return defaultDrivers
            }
            Log.i(TAG, "Default prober returned null, creating CdcAcmSerialDriver")
            CdcAcmSerialDriver(device)
        } catch (e: Exception) {
            Log.e(TAG, "Error finding driver for device: ${e.message}", e)
            null
        } catch (e: Error) {
            Log.e(TAG, "Fatal error finding driver for device: ${e.message}", e)
            null
        }
    }

    private fun handleReceivedData(data: ByteArray) {
        Log.d(TAG, "Received ${data.size} bytes: ${data.take(8).joinToString(" ") { "%02X".format(it) }}")
        synchronized(receiveLock) {
            // Check if we need to grow the buffer
            val requiredSize = receiveBufferPosition + data.size
            if (requiredSize > receiveBuffer.size) {
                if (requiredSize > maxBufferSize) {
                    // Buffer would exceed max size - log warning and drop oldest data
                    Log.w(TAG, "Receive buffer overflow, dropping old data (required: $requiredSize, max: $maxBufferSize)")
                    val keepSize = (maxBufferSize - data.size).coerceAtLeast(0)
                    if (keepSize > 0) {
                        val dropSize = receiveBufferPosition - keepSize
                        System.arraycopy(receiveBuffer, dropSize, receiveBuffer, 0, keepSize)
                        receiveBufferPosition = keepSize
                    } else {
                        receiveBufferPosition = 0
                    }
                } else {
                    // Grow buffer to accommodate new data (double size or required size, whichever is larger)
                    val newSize = maxOf(receiveBuffer.size * 2, requiredSize).coerceAtMost(maxBufferSize)
                    val newBuffer = ByteArray(newSize)
                    System.arraycopy(receiveBuffer, 0, newBuffer, 0, receiveBufferPosition)
                    receiveBuffer = newBuffer
                }
            }

            val toCopy = data.size.coerceAtMost(receiveBuffer.size - receiveBufferPosition)
            System.arraycopy(data, 0, receiveBuffer, receiveBufferPosition, toCopy)
            receiveBufferPosition += toCopy
            processBuffer()
        }
    }

    private fun processBuffer() {
        while (receiveBufferPosition >= 4) {
            val expectedSize = FlipperProtocol.getExpectedMessageSize(receiveBuffer.copyOf(receiveBufferPosition))

            // Invalid header (wrong version, garbage data) - skip one byte and try again
            if (expectedSize < 0) {
                System.arraycopy(receiveBuffer, 1, receiveBuffer, 0, receiveBufferPosition - 1)
                receiveBufferPosition--
                continue
            }

            // Not enough data for complete message - wait for more
            if (receiveBufferPosition < expectedSize) break

            val messageData = receiveBuffer.copyOf(expectedSize)
            val message = FlipperProtocol.parseMessage(messageData)

            System.arraycopy(receiveBuffer, expectedSize, receiveBuffer, 0, receiveBufferPosition - expectedSize)
            receiveBufferPosition -= expectedSize

            if (message != null) {
                // Never blocks: the queue drops its oldest entry when full
                incomingMessages.trySend(message)
            }
        }
    }

    fun send(data: ByteArray): Boolean {
        val port = serialPort ?: return false
        return try {
            port.write(data, 1000)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send data", e)
            false
        }
    }

    fun requestWifiScan(): Boolean {
        Log.d(TAG, "Sending WiFi scan request")
        return send(FlipperProtocol.createWifiScanRequest())
    }
    fun requestSubGhzScan(freqStart: Long = 300_000_000L, freqEnd: Long = 928_000_000L): Boolean {
        Log.d(TAG, "Sending Sub-GHz scan request")
        return send(FlipperProtocol.createSubGhzScanRequest(freqStart, freqEnd))
    }
    fun requestBleScan(): Boolean {
        Log.d(TAG, "Sending BLE scan request")
        return send(FlipperProtocol.createBleScanRequest())
    }
    fun requestIrScan(): Boolean {
        Log.d(TAG, "Sending IR scan request")
        return send(FlipperProtocol.createIrScanRequest())
    }
    fun requestNfcScan(): Boolean {
        Log.d(TAG, "Sending NFC scan request")
        return send(FlipperProtocol.createNfcScanRequest())
    }
    fun requestStatus(): Boolean {
        Log.d(TAG, "Sending status request")
        return send(FlipperProtocol.createStatusRequest())
    }
    fun sendHeartbeat(): Boolean = send(FlipperProtocol.createHeartbeat())

    fun disconnect() {
        Log.i(TAG, "Disconnecting from Flipper Zero USB")
        synchronized(connectLock) {
            // Cancels a pending FAP launch / re-enumeration wait too, so nothing reconnects later
            connectJob?.cancel()
            connectJob = null
            closeLinkLocked()
            _connectionState.value = FlipperConnectionState.DISCONNECTED
        }
    }

    /** Close the live link, if any. Call with connectLock held. */
    private fun closeLinkLocked() {
        ioManager?.let {
            it.listener = null
            try { it.stop() } catch (_: Exception) {}
        }
        ioManager = null

        try { serialPort?.close() } catch (_: Exception) {}
        serialPort = null

        try { usbConnection?.close() } catch (_: Exception) {}
        usbConnection = null

        synchronized(receiveLock) { receiveBufferPosition = 0 }
    }

    fun destroy() {
        disconnect()

        if (receiversRegistered) {
            try {
                context.unregisterReceiver(usbPermissionReceiver)
                context.unregisterReceiver(usbStateReceiver)
            } catch (_: Exception) {}
            receiversRegistered = false
        }

        incomingMessages.close()
        scope.cancel()
        executor.shutdown()
    }

    /**
     * AutoCloseable implementation - delegates to destroy().
     * Ensures proper resource cleanup when used with use {} block or try-with-resources.
     */
    override fun close() {
        destroy()
    }
}
