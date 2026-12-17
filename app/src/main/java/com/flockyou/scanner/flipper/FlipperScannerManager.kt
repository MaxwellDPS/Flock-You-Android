package com.flockyou.scanner.flipper

import android.content.Context
import android.hardware.usb.UsbDevice
import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.SurveillancePattern
import com.flockyou.data.patterns.PatternUpdateService
import com.flockyou.detection.tpms.TpmsMonitor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages Flipper Zero scanning operations, coordinating between the Flipper client,
 * detection adapter, and app repositories.
 */
@Singleton
class FlipperScannerManager @Inject constructor(
    @ApplicationContext private val context: Context,
    /** Every detection goes through here: the scanning service's detection processing. */
    private val detectionSink: FlipperDetectionSink,
    private val settingsRepository: FlipperSettingsRepository,
    private val patternUpdateService: PatternUpdateService,
    /** TPMS tail detection: fed with decoded Sub-GHz frames, also read by the Flipper tab. */
    val tpmsMonitor: TpmsMonitor,
    /**
     * Read for the trackers toggle only (BlePattern.CONSUMER_TRACKERS): whether the adapter may
     * keep BLE sightings. Null in tests; the adapter then keeps none.
     */
    private val detectionSettingsRepository: com.flockyou.data.DetectionSettingsRepository? = null
) {
    companion object {
        private const val TAG = "FlipperScannerManager"

        // How long to let an in-progress reconnect (incl. FAP launch) settle
        private const val RECONNECT_SETTLE_TIMEOUT_MS = 45_000L

        // How long after a manual scan request its results are still accepted for a scan
        // type that is switched off (the Flipper answers within a few seconds)
        private const val MANUAL_SCAN_RESULT_WINDOW_MS = 60_000L

        private const val PROBE_DECODED_FRAME_CAPACITY = 32
        private const val RUN_DECODED_FRAME_CACHE_SIZE = PROBE_DECODED_FRAME_CAPACITY * 2
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Stores run off the message reader, in order (FlipperStoreQueue.kt)
    private val storeQueue = FlipperStoreQueue(scope)
    private var flipperClient: FlipperClient? = null
    private val detectionAdapter = FlipperDetectionAdapter()
    // Fed from the single message collector only
    private val floorJammingDetector = SubGhzFloorJammingDetector()
    // Both read and written only by the coroutine that collects the Flipper's messages
    private val heldCarrierEpisodes = HeldCarrierEpisodeTracker()

    // State flows
    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _connectionState = MutableStateFlow(FlipperConnectionState.DISCONNECTED)
    val connectionState: StateFlow<FlipperConnectionState> = _connectionState.asStateFlow()

    private val _connectionType = MutableStateFlow(FlipperClient.ConnectionType.NONE)
    val connectionType: StateFlow<FlipperClient.ConnectionType> = _connectionType.asStateFlow()

    /**
     * Every message from the Flipper, whatever client instance is current. Passive probes
     * (PassiveProbeEngine) read their results and confirmations from here.
     */
    private val _messages = MutableSharedFlow<FlipperMessage>(extraBufferCapacity = 64)
    val messages: SharedFlow<FlipperMessage> = _messages.asSharedFlow()

    private val _flipperStatus = MutableStateFlow<FlipperStatusResponse?>(null)
    val flipperStatus: StateFlow<FlipperStatusResponse?> = _flipperStatus.asStateFlow()

    /** Ordered after ordinary decoder/detection fanout, so a terminal cannot overtake run evidence. */
    private val _probeMessages = MutableSharedFlow<FlipperMessage>(
        extraBufferCapacity = 128,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val probeMessages: SharedFlow<FlipperMessage> = _probeMessages.asSharedFlow()

    private val _probeDecodedFrames = Channel<FlipperProbeDecodedFrame>(
        capacity = PROBE_DECODED_FRAME_CAPACITY,
        onBufferOverflow = BufferOverflow.SUSPEND
    )
    private val runDecodedFrames = LinkedHashMap<FlipperProbeObservation, FlipperProbeDecodedFrame>()

    /**
     * The raw operation packet is an independent fallback for the bounded decoded fanout. Both paths
     * carry the same object, so identity dedupe suppresses a normal duplicate without conflating two
     * equal-looking RF receptions. A new executor subscription does not replay an earlier run.
     */
    val probeDecodedFrames: Flow<FlipperProbeDecodedFrame> = flow {
        val delivered = java.util.Collections.newSetFromMap(
            java.util.IdentityHashMap<FlipperProbeDecodedFrame, Boolean>()
        )
        val deliveryOrder = ArrayDeque<FlipperProbeDecodedFrame>()
        val direct = _probeDecodedFrames.receiveAsFlow().onStart {
            while (_probeDecodedFrames.tryReceive().isSuccess) Unit
        }
        val rawFallback = _probeMessages.mapNotNull { message ->
            val observation = (message as? FlipperMessage.ProbeObservation)?.observation
                ?: return@mapNotNull null
            synchronized(runDecodedFrames) { runDecodedFrames[observation] }
        }
        merge(direct, rawFallback).collect { evidence ->
            if (evidence.sourceObservation != null) {
                if (!delivered.add(evidence)) return@collect
                deliveryOrder.addLast(evidence)
                if (deliveryOrder.size > PROBE_DECODED_FRAME_CAPACITY * 2) {
                    delivered.remove(deliveryOrder.removeFirst())
                }
            }
            emit(evidence)
        }
    }

    /**
     * Decoder evidence stored for an operation-tagged observation, for the executor to map in
     * message order. The cache is bounded, so entries are read and not removed.
     */
    fun decodedFrameFor(observation: FlipperProbeObservation): FlipperProbeDecodedFrame? =
        synchronized(runDecodedFrames) { runDecodedFrames[observation] }

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _detectionCount = MutableStateFlow(0)
    val detectionCount: StateFlow<Int> = _detectionCount.asStateFlow()

    private val _wipsAlertCount = MutableStateFlow(0)
    val wipsAlertCount: StateFlow<Int> = _wipsAlertCount.asStateFlow()

    // Scan scheduler status
    private val _scanSchedulerStatus = MutableStateFlow(ScanSchedulerStatus())
    val scanSchedulerStatus: StateFlow<ScanSchedulerStatus> = _scanSchedulerStatus.asStateFlow()

    // Live Sub-GHz scan status from Flipper (frequency hopping, RSSI, etc.)
    private val _subGhzScanStatus = MutableStateFlow<FlipperSubGhzScanStatus?>(null)
    val subGhzScanStatus: StateFlow<FlipperSubGhzScanStatus?> = _subGhzScanStatus.asStateFlow()

    // Auto-reconnect state
    private val _autoReconnectState = MutableStateFlow(AutoReconnectState())
    val autoReconnectState: StateFlow<AutoReconnectState> = _autoReconnectState.asStateFlow()

    // Discovered Bluetooth devices (from scanning)
    private val _discoveredDevices = MutableStateFlow<List<DiscoveredFlipperDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<DiscoveredFlipperDevice>> = _discoveredDevices.asStateFlow()

    // Device scanning state
    private val _isScanningForDevices = MutableStateFlow(false)
    val isScanningForDevices: StateFlow<Boolean> = _isScanningForDevices.asStateFlow()

    // Connection quality (RSSI)
    private val _connectionRssi = MutableStateFlow<Int?>(null)
    val connectionRssi: StateFlow<Int?> = _connectionRssi.asStateFlow()

    // Recent devices from settings
    val recentDevices: Flow<List<RecentFlipperDevice>> = settingsRepository.recentDevices

    // Current settings cache
    @Volatile private var currentSettings = FlipperSettings()
    @Volatile private var settingsLoaded = false

    // A manual scan stores its results even when that scan type is switched off in the
    // settings; this is until when (per type, wall-clock ms).
    private val manualScanResultsUntil = java.util.concurrent.ConcurrentHashMap<FlipperScanType, Long>()
    private var surveillancePatterns = emptyList<SurveillancePattern>()

    // Auto-reconnect job
    private var autoReconnectJob: Job? = null
    private var lastConnectedAddress: String? = null
    private var lastConnectedName: String? = null
    private var lastConnectionType: FlipperClient.ConnectionType = FlipperClient.ConnectionType.NONE

    // No location here: this process has no fix of its own. Detections are built without
    // coordinates and the scanning service tags them with its current fix when it processes
    // them (service/FlipperIngest.kt).
    private val noLatitude: Double? = null
    private val noLongitude: Double? = null

    // Scan jobs
    private var wifiScanJob: Job? = null
    private var subGhzScanJob: Job? = null
    private var bleScanJob: Job? = null
    private var heartbeatJob: Job? = null
    private var nfcScanJob: Job? = null
    private var irScanJob: Job? = null

    // Pause state
    private val _isPaused = MutableStateFlow(false)

    // Last scan times
    private val _lastWifiScanTime = MutableStateFlow<Long?>(null)
    private val _lastSubGhzScanTime = MutableStateFlow<Long?>(null)
    private val _lastBleScanTime = MutableStateFlow<Long?>(null)
    private val _lastNfcScanTime = MutableStateFlow<Long?>(null)
    private val _lastIrScanTime = MutableStateFlow<Long?>(null)

    // Currently scanning flags
    private val _isWifiScanning = MutableStateFlow(false)
    private val _isSubGhzScanning = MutableStateFlow(false)
    private val _isBleScanning = MutableStateFlow(false)
    private val _isNfcScanning = MutableStateFlow(false)
    private val _isIrScanning = MutableStateFlow(false)

    // Cooldown timestamps
    private val _wifiScanCooldownUntil = MutableStateFlow(0L)
    private val _subGhzScanCooldownUntil = MutableStateFlow(0L)
    private val _bleScanCooldownUntil = MutableStateFlow(0L)
    private val _nfcScanCooldownUntil = MutableStateFlow(0L)
    private val _irScanCooldownUntil = MutableStateFlow(0L)

    // Cooldown duration in milliseconds (3 seconds)
    private val SCAN_COOLDOWN_MS = 3000L

    init {
        // Tracker sightings of the Flipper path follow the trackers toggle (FlipperDetectionAdapter
        // .trackerHistoryEnabled): none are kept until the setting is read, none while it is off
        detectionSettingsRepository?.let { repository ->
            scope.launch {
                try {
                    repository.settings
                        .map { com.flockyou.data.BlePattern.CONSUMER_TRACKERS in it.enabledBlePatterns }
                        .distinctUntilChanged()
                        .collect { detectionAdapter.setTrackerHistoryEnabled(it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Unreadable settings: keep nothing (the adapter's default)
                    detectionAdapter.setTrackerHistoryEnabled(false)
                }
            }
        }
        // Every wipe of the detection history, from whichever process, clears what the adapter
        // holds in this one (TrackerHistoryWipeSignal)
        com.flockyou.detection.framework.TrackerHistoryWipeSignal.register(context) {
            detectionAdapter.clearTrackerHistory()
        }

        // Observe settings changes
        scope.launch {
            settingsRepository.settings.collect { settings ->
                currentSettings = settings
                settingsLoaded = true
                // Plugging a Flipper in only connects when the settings say so
                flipperClient?.setUsbAutoConnectOnAttach(settings.allowsUsbAutoConnect())
                if (_isRunning.value) {
                    restartScanLoops()
                }
            }
        }

        // Auto-start scanning and request status when connection becomes READY
        // Also handle auto-reconnect on disconnection
        scope.launch {
            _connectionState.collect { state ->
                when (state) {
                    FlipperConnectionState.READY -> {
                        // Request status to populate Flipper info (battery, uptime, etc.)
                        // Use a small delay to ensure all collectors are ready, then retry if needed
                        Log.i(TAG, "Connection ready, requesting Flipper status")
                        scope.launch {
                            // Small delay to ensure message collectors are active
                            delay(100)
                            flipperClient?.requestStatus()

                            // Retry if status is still null after 2 seconds
                            delay(2000)
                            if (_flipperStatus.value == null) {
                                Log.w(TAG, "Status still null after initial request, retrying...")
                                flipperClient?.requestStatus()
                            }

                            // Final retry after another 2 seconds
                            delay(2000)
                            if (_flipperStatus.value == null) {
                                Log.w(TAG, "Status still null after retry, making final attempt...")
                                flipperClient?.requestStatus()
                            }
                        }

                        // Cancel any pending auto-reconnect
                        cancelAutoReconnect()

                        // Save to recent devices if we have address info
                        saveConnectionToHistory()

                        // Auto-start scanning if not already running
                        if (!_isRunning.value) {
                            // Load surveillance patterns from PatternUpdateService
                            val patterns = patternUpdateService.getAllPatterns()
                            Log.i(TAG, "Auto-starting Flipper scanning with ${patterns.size} patterns")
                            startScanning(patterns)
                        }

                        // Start RSSI monitoring for Bluetooth connections
                        if (_connectionType.value == FlipperClient.ConnectionType.BLUETOOTH) {
                            startRssiMonitoring()
                        }
                    }
                    FlipperConnectionState.DISCONNECTED -> {
                        // Stop RSSI monitoring
                        stopRssiMonitoring()
                        // The live scanner status belongs to the link that just ended
                        _subGhzScanStatus.update { null }

                        // Start auto-reconnect if enabled and we have a previous connection
                        if (lastConnectedAddress != null || lastConnectionType == FlipperClient.ConnectionType.USB) {
                            scope.launch {
                                val autoReconnectEnabled = settingsRepository.autoReconnectEnabled.first()
                                if (autoReconnectEnabled) {
                                    startAutoReconnect()
                                }
                            }
                        }
                    }
                    FlipperConnectionState.ERROR -> {
                        // Stop RSSI monitoring
                        stopRssiMonitoring()
                        _subGhzScanStatus.update { null }
                    }
                    else -> {}
                }
            }
        }

        // Periodic status refresh to keep Flipper info updated
        scope.launch {
            while (true) {
                delay(30_000) // Every 30 seconds
                if (_connectionState.value == FlipperConnectionState.READY) {
                    flipperClient?.requestStatus()
                }
            }
        }
    }

    /**
     * Initialize the Flipper client
     */
    fun initialize() {
        if (flipperClient != null) return

        try {
            flipperClient = FlipperClient(context).also { client ->
            // Observe connection state
            scope.launch {
                client.connectionState.collect { state ->
                    _connectionState.update { state }
                    if (state == FlipperConnectionState.ERROR) {
                        // The transport's own reason when it has one (e.g. "open Flock Bridge")
                        _lastError.update { client.lastError.value ?: "Connection error" }
                    }
                }
            }

            // The reason can arrive just after the ERROR state
            scope.launch {
                client.lastError.collect { error ->
                    if (error != null && _connectionState.value == FlipperConnectionState.ERROR) {
                        _lastError.update { error }
                    }
                }
            }

            // Observe connection type
            scope.launch {
                client.connectionType.collect { type ->
                    _connectionType.update { type }
                }
            }

            // Observe messages
            scope.launch {
                client.messages.collect { message ->
                    handleFlipperMessage(message)
                    _probeMessages.emit(message)
                }
            }

            // Observe WIPS events
            scope.launch {
                client.wipsEvents.collect { event ->
                    handleWipsEvent(event)
                }
            }

            // Observe status
            scope.launch {
                client.status.collect { status ->
                    Log.d(TAG, "Received status from FlipperClient: ${status != null}")
                    _flipperStatus.update { status?.copy(receivedAtMs = status.receivedAtMs ?: System.currentTimeMillis()) }
                }
            }
        }

            // Until the stored settings have loaded this is "off" (the default)
            flipperClient?.setUsbAutoConnectOnAttach(settingsLoaded && currentSettings.allowsUsbAutoConnect())

            Log.i(TAG, "FlipperScannerManager initialized")
        } catch (e: Exception) {
            Log.e(TAG, "Error initializing FlipperClient", e)
            _lastError.update { "Failed to initialize: ${e.message}" }
            _connectionState.update { FlipperConnectionState.ERROR }
        } catch (e: Error) {
            Log.e(TAG, "Fatal error initializing FlipperClient", e)
            _lastError.update { "Fatal error: ${e.message}" }
            _connectionState.update { FlipperConnectionState.ERROR }
        }
    }

    /**
     * Connect to Flipper via Bluetooth
     */
    fun connectBluetooth(deviceAddress: String, deviceName: String = "Flipper") {
        initialize()
        // A manual connect supersedes any reconnect loop still running
        cancelAutoReconnect()
        lastConnectedAddress = deviceAddress
        lastConnectedName = deviceName
        lastConnectionType = FlipperClient.ConnectionType.BLUETOOTH
        flipperClient?.connectBluetooth(deviceAddress)
    }

    /**
     * Connect to Flipper via USB
     */
    fun connectUsb(device: UsbDevice) {
        initialize()
        lastConnectedAddress = null
        lastConnectedName = "Flipper (USB)"
        lastConnectionType = FlipperClient.ConnectionType.USB
        flipperClient?.connectUsb(device)
    }

    /**
     * Auto-connect to USB Flipper if available
     */
    fun connectUsb(): Boolean {
        initialize()
        lastConnectedAddress = null
        lastConnectedName = "Flipper (USB)"
        lastConnectionType = FlipperClient.ConnectionType.USB
        return flipperClient?.connectUsb() ?: false
    }

    /**
     * Find available USB Flipper devices
     */
    fun findUsbDevices(): List<UsbDevice> {
        initialize()
        return flipperClient?.findUsbDevices() ?: emptyList()
    }

    /**
     * Disconnect from Flipper
     */
    fun disconnect() {
        cancelAutoReconnect()
        stopScanning()
        stopRssiMonitoring()
        // Clear last connected info BEFORE disconnecting so the DISCONNECTED
        // state change cannot kick off an auto-reconnect
        lastConnectedAddress = null
        lastConnectedName = null
        lastConnectionType = FlipperClient.ConnectionType.NONE
        flipperClient?.disconnect()
    }

    /**
     * Connect using preferred method from settings
     */
    fun connect() {
        initialize()
        scope.launch {
            val settings = settingsRepository.settings.first()
            when (settings.preferredConnection) {
                FlipperConnectionPreference.USB_PREFERRED,
                FlipperConnectionPreference.USB_ONLY -> {
                    if (!connectUsb()) {
                        if (settings.preferredConnection == FlipperConnectionPreference.USB_PREFERRED) {
                            settings.savedBluetoothAddress?.let { connectBluetooth(it) }
                        }
                    }
                }
                FlipperConnectionPreference.BLUETOOTH_PREFERRED,
                FlipperConnectionPreference.BLUETOOTH_ONLY -> {
                    settings.savedBluetoothAddress?.let { address ->
                        connectBluetooth(address)
                    } ?: run {
                        if (settings.preferredConnection == FlipperConnectionPreference.BLUETOOTH_PREFERRED) {
                            connectUsb()
                        }
                    }
                }
            }
        }
    }

    /**
     * Start the manager: auto-connect as far as the settings allow. Nothing is tried while
     * the integration switch is off, and each transport follows its own "Auto-connect"
     * switch and the connection preference.
     */
    fun start() {
        initialize()
        scope.launch {
            val settings = settingsRepository.settings.first()
            flipperClient?.setUsbAutoConnectOnAttach(settings.allowsUsbAutoConnect())
            if (_connectionState.value != FlipperConnectionState.DISCONNECTED &&
                _connectionState.value != FlipperConnectionState.ERROR
            ) return@launch
            val hasBluetoothPermission = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S ||
                androidx.core.content.ContextCompat.checkSelfPermission(
                    context, android.Manifest.permission.BLUETOOTH_CONNECT
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            for (transport in settings.autoConnectOrder(hasBluetoothPermission)) {
                val started = when (transport) {
                    // connectUsb() returns false when no Flipper is plugged in
                    FlipperClient.ConnectionType.USB -> connectUsb()
                    FlipperClient.ConnectionType.BLUETOOTH -> {
                        val address = settings.savedBluetoothAddress ?: continue
                        connectBluetooth(address)
                        true
                    }
                    FlipperClient.ConnectionType.NONE -> false
                }
                if (started) break
            }
        }
    }

    /**
     * Stop the manager
     */
    fun stop() {
        stopScanning()
        disconnect()
    }

    /**
     * Upload a file to the connected Flipper Zero.
     *
     * NOT SUPPORTED: the Flock Bridge FAP does not implement the storage-write
     * message types (0x30-0x33). Sending them made the Flipper reject each frame and
     * byte-resync through the raw file contents, which could be misparsed as other
     * commands (including active-probe TX), while this method reported success.
     * Until the FAP implements storage writes with per-chunk ACKs, fail fast and
     * send nothing.
     *
     * @return always false
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun uploadFile(
        localFile: java.io.File,
        remotePath: String,
        onProgress: (Float) -> Unit = {}
    ): Boolean {
        Log.e(TAG, "File upload to Flipper is not supported by the Flock Bridge FAP: $remotePath")
        _lastError.update {
            "Upload over the Flock Bridge link is not supported. " +
                "Install the FAP with qFlipper or copy it to the SD card."
        }
        return false
    }

    /**
     * Check if connected
     */
    fun isConnected(): Boolean = flipperClient?.isConnected() ?: false

    /**
     * Get the FlipperClient for direct probe execution.
     * Returns null if not initialized.
     */
    val client: FlipperClient?
        get() = flipperClient

    /**
     * Start scanning with current settings
     */
    fun startScanning(patterns: List<SurveillancePattern> = emptyList()) {
        if (_isRunning.value) return
        if (!isConnected()) {
            _lastError.update { "Not connected to Flipper" }
            return
        }

        surveillancePatterns = patterns
        _isRunning.update { true }
        _detectionCount.update { 0 }
        _wipsAlertCount.update { 0 }

        startScanLoops()
        tpmsMonitor.setScanning(true)
        Log.i(TAG, "Flipper scanning started")
    }

    /**
     * Stop scanning
     */
    fun stopScanning() {
        if (!_isRunning.value) return

        _isRunning.update { false }
        // A stop ends any pause: otherwise the next start would run no scan loops
        // (they all exit while _isPaused is set) and resume would refuse to run.
        _isPaused.value = false
        cancelScanLoops()
        tpmsMonitor.setScanning(false)
        Log.i(TAG, "Flipper scanning stopped")
    }

    /**
     * Update surveillance patterns for threat detection
     */
    fun updatePatterns(patterns: List<SurveillancePattern>) {
        surveillancePatterns = patterns
    }

    /**
     * Request Flipper status
     */
    fun requestStatus() {
        flipperClient?.requestStatus()
    }

    private fun startScanLoops() {
        // WiFi scan loop
        if (currentSettings.enableWifiScanning) {
            wifiScanJob = scope.launch {
                while (_isRunning.value && !_isPaused.value) {
                    _isWifiScanning.value = true
                    updateScanSchedulerStatus()
                    flipperClient?.requestWifiScan()
                    _lastWifiScanTime.value = System.currentTimeMillis()
                    delay(500) // Brief scanning animation
                    _isWifiScanning.value = false
                    updateScanSchedulerStatus()
                    delay(((currentSettings.wifiScanIntervalSeconds * 1000L) - 500).coerceAtLeast(500L))
                }
            }
        }

        // No Sub-GHz loop: the firmware hops over its frequency list continuously while its
        // Sub-GHz scanner is on and does nothing with a scan request, so a periodic request
        // only made the screen claim scans that did not happen. The last-activity time comes
        // from the scan status the Flipper sends at each hop (handleFlipperMessage).

        // BLE scan loop
        if (currentSettings.enableBleScanning) {
            bleScanJob = scope.launch {
                while (_isRunning.value && !_isPaused.value) {
                    _isBleScanning.value = true
                    updateScanSchedulerStatus()
                    flipperClient?.requestBleScan()
                    _lastBleScanTime.value = System.currentTimeMillis()
                    delay(500) // Brief scanning animation
                    _isBleScanning.value = false
                    updateScanSchedulerStatus()
                    delay(((currentSettings.bleScanIntervalSeconds * 1000L) - 500).coerceAtLeast(500L))
                }
            }
        }

        // IR scan (one-shot if enabled, but can be retriggered). Not while paused: a settings
        // change restarts the loops, and a one-shot must not fire during a pause.
        if (currentSettings.enableIrScanning && !_isPaused.value) {
            irScanJob = scope.launch {
                _isIrScanning.value = true
                updateScanSchedulerStatus()
                flipperClient?.requestIrScan()
                _lastIrScanTime.value = System.currentTimeMillis()
                delay(500)
                _isIrScanning.value = false
                updateScanSchedulerStatus()
            }
        }

        // NFC scan (one-shot if enabled, but can be retriggered); not while paused
        if (currentSettings.enableNfcScanning && !_isPaused.value) {
            nfcScanJob = scope.launch {
                _isNfcScanning.value = true
                updateScanSchedulerStatus()
                flipperClient?.requestNfcScan()
                _lastNfcScanTime.value = System.currentTimeMillis()
                delay(500)
                _isNfcScanning.value = false
                updateScanSchedulerStatus()
            }
        }

        // Heartbeat loop. Cancel any previous one first: pauseScanning() leaves the
        // heartbeat running, so resume/restart must not stack a second sender.
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive && _isRunning.value) {
                flipperClient?.sendHeartbeat()
                delay((currentSettings.heartbeatIntervalSeconds * 1000L).coerceAtLeast(1000L))
            }
        }

        // Update scheduler status after starting loops
        updateScanSchedulerStatus()
    }

    private fun cancelScanLoops() {
        wifiScanJob?.cancel()
        subGhzScanJob?.cancel()
        bleScanJob?.cancel()
        heartbeatJob?.cancel()
        nfcScanJob?.cancel()
        irScanJob?.cancel()
        wifiScanJob = null
        subGhzScanJob = null
        bleScanJob = null
        heartbeatJob = null
        nfcScanJob = null
        irScanJob = null

        // Update scheduler status after canceling loops
        updateScanSchedulerStatus()
    }

    private fun restartScanLoops() {
        cancelScanLoops()
        if (_isRunning.value) {
            startScanLoops()
        }
    }

    private suspend fun handleFlipperMessage(message: FlipperMessage) {
        val timestamp = System.currentTimeMillis()

        // Never suspends this collector: a slow reader loses messages instead of stalling scans
        _messages.tryEmit(message)

        when (message) {
            is FlipperMessage.WifiScanResult -> {
                if (!acceptsResults(FlipperScanType.WIFI)) return
                message.result.networks.forEach { network ->
                    val detection = detectionAdapter.wifiNetworkToDetection(
                        network, timestamp, noLatitude, noLongitude, surveillancePatterns
                    )
                    detection?.let { storeQueue.enqueue { saveDetection(it) } }
                }
            }

            is FlipperMessage.SubGhzScanResult -> {
                if (!acceptsResults(FlipperScanType.SUB_GHZ)) return
                message.result.detections.forEach { subGhzDetection ->
                    // A jamming report belongs to an episode: one row per episode, its level
                    // rising with repetition and spread (SubGhzHeldCarrier.kt)
                    val episode = if (FlipperSubGhzClassifier.kindOf(subGhzDetection) == SubGhzKind.JAMMING) {
                        heldCarrierEpisodes.onReport(subGhzDetection.frequency, timestamp)
                    } else null
                    val detection = detectionAdapter.subGhzDetectionToDetection(
                        subGhzDetection, timestamp, noLatitude, noLongitude, episode
                    )
                    storeQueue.enqueue { saveDetection(detection) }
                }
            }

            is FlipperMessage.SubGhzScanStatus -> {
                // Update live Sub-GHz scan status (frequency, RSSI, hop count, etc.)
                _subGhzScanStatus.update { message.status }
                // Sent at every hop: the time the Flipper's continuous scan was last seen working
                _lastSubGhzScanTime.value = timestamp
                // Noise floor of the visit that just ended: jamming when it is raised on
                // several frequencies for a sustained time (SubGhzFloorJamming.kt)
                val floor = message.status.floor
                if (floor != null && acceptsResults(FlipperScanType.SUB_GHZ)) {
                    floorJammingDetector.onReading(floor, timestamp)?.let { verdict ->
                        val detection = SubGhzFloorJamming.toDetection(verdict, timestamp)
                        storeQueue.enqueue { saveDetection(detection) }
                    }
                }
            }

            is FlipperMessage.SubGhzDecoded -> {
                // TPMS storage waits for the service; a probe run's frames (below) stay inline
                // so their evidence keeps its order with the run's raw messages
                val frame = message.frame
                storeQueue.enqueue { fanOutDecodedFrame(frame, timestamp) }
            }

            is FlipperMessage.BleScanResult -> {
                if (!acceptsResults(FlipperScanType.BLE)) return
                message.result.devices.forEach { bleDevice ->
                    val detection = detectionAdapter.bleDeviceToDetection(
                        bleDevice, timestamp, noLatitude, noLongitude
                    )
                    detection?.let { storeQueue.enqueue { saveDetection(it) } }
                }
            }

            is FlipperMessage.IrScanResult -> {
                if (!acceptsResults(FlipperScanType.IR)) return
                message.result.detections.forEach { irDetection ->
                    val detection = detectionAdapter.irDetectionToDetection(
                        irDetection, timestamp, noLatitude, noLongitude
                    )
                    storeQueue.enqueue { saveDetection(detection) }
                }
            }

            is FlipperMessage.NfcScanResult -> {
                message.result.detections.forEach { nfcDetection ->
                    val detection = detectionAdapter.nfcDetectionToDetection(
                        nfcDetection, timestamp, noLatitude, noLongitude
                    )
                    detection?.let { storeQueue.enqueue { saveDetection(it) } }
                }
            }

            is FlipperMessage.StatusResponse -> {
                Log.i(TAG, "Received StatusResponse via messages flow: battery=${message.status.batteryPercent}%")
                _flipperStatus.update {
                    message.status.copy(receivedAtMs = message.status.receivedAtMs ?: timestamp)
                }
            }

            is FlipperMessage.ProbeObservation -> {
                val decoded = message.observation.data as? FlipperProbeObservationData.SubGhzDecoderText
                if (decoded != null) {
                    fanOutDecodedFrame(
                        FlipperSubGhzDecodedFrame(
                            timestamp = message.observation.observedUptimeMs,
                            frequency = decoded.frequency,
                            rssi = decoded.rssi,
                            protocolId = decoded.protocolId,
                            protocolName = decoded.protocolName,
                            text = decoded.text
                        ),
                        timestamp,
                        sourceObservation = message.observation
                    )
                }
            }

            is FlipperMessage.ProbeDone,
            is FlipperMessage.ProbeResult -> {
                // Consumed by FlipperProbeExecutor; these are not independent detections.
            }

            is FlipperMessage.SubGhzActivity,
            is FlipperMessage.Nrf24Device,
            is FlipperMessage.LoopMeasurement,
            is FlipperMessage.PassiveStatus -> {
                // Passive listener traffic: consumed by PassiveProbeEngine through [messages]
            }

            is FlipperMessage.Error -> {
                // A "probes not armed" refusal is shown as an instruction to arm them on the Flipper
                _lastError.update { FlipperProtocol.describeError(message) }
                Log.e(TAG, "Flipper error: ${message.code} - ${message.message}")
            }

            is FlipperMessage.Heartbeat -> {
                // Connection alive
            }

            is FlipperMessage.WipsAlert -> {
                // Handled via wipsEvents flow
            }
        }
    }

    /** Feed real decoder text once through TPMS storage and then the bounded executor subscription. */
    private suspend fun fanOutDecodedFrame(
        frame: FlipperSubGhzDecodedFrame,
        receivedAtMs: Long,
        sourceObservation: FlipperProbeObservation? = null
    ) {
        val storedIds = mutableListOf<String>()
        // Parked scans must not discard schema-2 run evidence. Legacy ordinary storage gating is
        // unchanged, while its weak run correlation still receives the decoder frame.
        if (sourceObservation != null || acceptsResults(FlipperScanType.SUB_GHZ)) {
            tpmsMonitor.onDecodedFrame(frame, receivedAtMs).forEach { output ->
                val stored = saveDetection(output.detection)
                if (stored != null) {
                    storedIds += stored.id
                    if (output.analysis != null) tpmsMonitor.attachAnalysis(stored.id, output.analysis)
                }
            }
        }
        val evidence = FlipperProbeDecodedFrame(frame, receivedAtMs, sourceObservation, storedIds)
        if (sourceObservation != null) {
            synchronized(runDecodedFrames) {
                runDecodedFrames[sourceObservation] = evidence
                while (runDecodedFrames.size > RUN_DECODED_FRAME_CACHE_SIZE) {
                    val eldest = runDecodedFrames.entries.iterator()
                    eldest.next()
                    eldest.remove()
                }
            }
        }
        publishDecodedFrame(evidence)
    }

    /** Drop one known oldest entry on overflow, retaining its run identity for dropped-accounting. */
    private suspend fun publishDecodedFrame(evidence: FlipperProbeDecodedFrame) {
        while (!_probeDecodedFrames.trySend(evidence).isSuccess) {
            if (_probeDecodedFrames.isClosedForSend) return
            val dropped = _probeDecodedFrames.tryReceive().getOrNull() ?: continue
            val source = dropped.sourceObservation ?: continue

            // FlipperProbeExecutor deliberately suppresses raw decoder packets because their domain
            // mapping normally arrives on probeDecodedFrames. This tracker-only packet has the same
            // run identity and an intentionally over-budget length, so it records a decoded-fanout
            // drop without storing a second observation or changing ordinary detections. The original
            // raw packet follows immediately and supplies the fallback decode if this one was evicted.
            _probeMessages.emit(
                FlipperMessage.ProbeObservation(
                    source.copy(dataLength = FlipperProbeProtocol.MAX_OBSERVATION_AGGREGATE_BYTES + 1)
                )
            )
        }
    }

    /**
     * Whether results of [type] are stored: the scan type is switched on in the settings, or
     * the user just asked for that scan by hand. The Flipper also reports on its own, so
     * without this a scan type the user switched off kept producing detections.
     */
    private fun acceptsResults(type: FlipperScanType): Boolean =
        flipperScanResultsAccepted(
            type, currentSettings, manualScanResultsUntil[type] ?: 0L, System.currentTimeMillis()
        )

    private suspend fun handleWipsEvent(event: FlipperWipsEvent) {
        if (!currentSettings.wipsEnabled) return

        // Check if specific detection is enabled
        val shouldProcess = when (event.type) {
            FlipperWipsEventType.EVIL_TWIN_DETECTED -> currentSettings.wipsEvilTwinDetection
            FlipperWipsEventType.DEAUTH_DETECTED -> currentSettings.wipsDeauthDetection
            FlipperWipsEventType.KARMA_DETECTED -> currentSettings.wipsKarmaDetection
            FlipperWipsEventType.ROGUE_AP -> currentSettings.wipsRogueApDetection
            else -> true
        }

        if (!shouldProcess) return

        _wipsAlertCount.update { it + 1 }

        val detection = detectionAdapter.wipsEventToDetection(
            event, noLatitude, noLongitude
        )
        storeQueue.enqueue { saveDetection(detection) }

        // Type only: the description carries the SSID / BSSID involved
        Log.w(TAG, "WIPS Alert: ${event.type.name}")
    }

    /**
     * Hands [detection] to the detection processing ([FlipperDetectionIngest]); returns the row
     * as stored (it keeps an existing row's id), null when it was suppressed by a pattern
     * toggle or could not be stored.
     */
    private suspend fun saveDetection(detection: Detection): Detection? {
        val result = detectionSink.submit(detection)
        if (result.isNew) _detectionCount.update { it + 1 }
        return result.stored
    }

    /**
     * Cleanup resources
     */
    fun destroy() {
        stopScanning()
        flipperClient?.destroy()
        flipperClient = null
        scope.cancel()
    }

    /**
     * Update scan scheduler status based on current state
     */
    private fun updateScanSchedulerStatus() {
        _scanSchedulerStatus.update {
            ScanSchedulerStatus(
                wifiScanActive = wifiScanJob?.isActive == true && !_isPaused.value,
                wifiScanIntervalSeconds = currentSettings.wifiScanIntervalSeconds,
                // Continuous on the Flipper while its scanner is on and results are taken
                subGhzScanActive = _isRunning.value && currentSettings.enableSubGhzScanning && !_isPaused.value,
                bleScanActive = bleScanJob?.isActive == true && !_isPaused.value,
                bleScanIntervalSeconds = currentSettings.bleScanIntervalSeconds,
                heartbeatActive = heartbeatJob?.isActive == true,
                heartbeatIntervalSeconds = currentSettings.heartbeatIntervalSeconds,
                irScanEnabled = currentSettings.enableIrScanning,
                nfcScanEnabled = currentSettings.enableNfcScanning,
                wipsEnabled = currentSettings.wipsEnabled,
                isPaused = _isPaused.value,
                lastWifiScanTime = _lastWifiScanTime.value,
                lastSubGhzScanTime = _lastSubGhzScanTime.value,
                lastBleScanTime = _lastBleScanTime.value,
                lastNfcScanTime = _lastNfcScanTime.value,
                lastIrScanTime = _lastIrScanTime.value,
                isWifiScanning = _isWifiScanning.value,
                isSubGhzScanning = _isSubGhzScanning.value,
                isBleScanning = _isBleScanning.value,
                isNfcScanning = _isNfcScanning.value,
                isIrScanning = _isIrScanning.value,
                wifiScanCooldownUntil = _wifiScanCooldownUntil.value,
                subGhzScanCooldownUntil = _subGhzScanCooldownUntil.value,
                bleScanCooldownUntil = _bleScanCooldownUntil.value,
                nfcScanCooldownUntil = _nfcScanCooldownUntil.value,
                irScanCooldownUntil = _irScanCooldownUntil.value
            )
        }
    }

    /**
     * Pause all scanning loops (keeps connection alive)
     */
    fun pauseScanning() {
        if (_isPaused.value || !_isRunning.value) return

        Log.i(TAG, "Pausing Flipper scanning")
        _isPaused.value = true

        // Cancel scan loops but keep heartbeat running
        wifiScanJob?.cancel()
        subGhzScanJob?.cancel()
        bleScanJob?.cancel()
        nfcScanJob?.cancel()
        irScanJob?.cancel()
        wifiScanJob = null
        subGhzScanJob = null
        bleScanJob = null
        nfcScanJob = null
        irScanJob = null

        updateScanSchedulerStatus()
    }

    /**
     * Resume scanning after pause
     */
    fun resumeScanning() {
        if (!_isPaused.value || !_isRunning.value) return

        Log.i(TAG, "Resuming Flipper scanning")
        _isPaused.value = false

        startScanLoops()
    }

    /**
     * Toggle pause/resume state
     */
    fun togglePauseScanning() {
        if (_isPaused.value) {
            resumeScanning()
        } else {
            pauseScanning()
        }
    }

    /**
     * Trigger a manual scan for a specific scan type.
     * Returns true if scan was triggered, false if on cooldown or not connected.
     */
    fun triggerManualScan(scanType: FlipperScanType): Boolean {
        if (!isConnected()) {
            Log.w(TAG, "Cannot trigger manual scan: not connected")
            return false
        }

        val now = System.currentTimeMillis()

        // Check cooldown
        val cooldownUntil = when (scanType) {
            FlipperScanType.WIFI -> _wifiScanCooldownUntil.value
            FlipperScanType.SUB_GHZ -> _subGhzScanCooldownUntil.value
            FlipperScanType.BLE -> _bleScanCooldownUntil.value
            FlipperScanType.NFC -> _nfcScanCooldownUntil.value
            FlipperScanType.IR -> _irScanCooldownUntil.value
        }

        if (now < cooldownUntil) {
            Log.d(TAG, "Manual scan on cooldown for $scanType")
            return false
        }

        manualScanResultsUntil[scanType] = now + MANUAL_SCAN_RESULT_WINDOW_MS

        // Set scanning flag and cooldown
        when (scanType) {
            FlipperScanType.WIFI -> {
                _isWifiScanning.value = true
                _wifiScanCooldownUntil.value = now + SCAN_COOLDOWN_MS
            }
            FlipperScanType.SUB_GHZ -> {
                _isSubGhzScanning.value = true
                _subGhzScanCooldownUntil.value = now + SCAN_COOLDOWN_MS
            }
            FlipperScanType.BLE -> {
                _isBleScanning.value = true
                _bleScanCooldownUntil.value = now + SCAN_COOLDOWN_MS
            }
            FlipperScanType.NFC -> {
                _isNfcScanning.value = true
                _nfcScanCooldownUntil.value = now + SCAN_COOLDOWN_MS
            }
            FlipperScanType.IR -> {
                _isIrScanning.value = true
                _irScanCooldownUntil.value = now + SCAN_COOLDOWN_MS
            }
        }

        updateScanSchedulerStatus()

        scope.launch {
            try {
                when (scanType) {
                    FlipperScanType.WIFI -> {
                        flipperClient?.requestWifiScan()
                        _lastWifiScanTime.value = System.currentTimeMillis()
                    }
                    FlipperScanType.SUB_GHZ -> {
                        flipperClient?.requestSubGhzScan()
                        _lastSubGhzScanTime.value = System.currentTimeMillis()
                    }
                    FlipperScanType.BLE -> {
                        flipperClient?.requestBleScan()
                        _lastBleScanTime.value = System.currentTimeMillis()
                    }
                    FlipperScanType.NFC -> {
                        flipperClient?.requestNfcScan()
                        _lastNfcScanTime.value = System.currentTimeMillis()
                    }
                    FlipperScanType.IR -> {
                        flipperClient?.requestIrScan()
                        _lastIrScanTime.value = System.currentTimeMillis()
                    }
                }

                // Reset scanning flag after a brief delay to allow animation
                delay(1500)

                when (scanType) {
                    FlipperScanType.WIFI -> _isWifiScanning.value = false
                    FlipperScanType.SUB_GHZ -> _isSubGhzScanning.value = false
                    FlipperScanType.BLE -> _isBleScanning.value = false
                    FlipperScanType.NFC -> _isNfcScanning.value = false
                    FlipperScanType.IR -> _isIrScanning.value = false
                }

                updateScanSchedulerStatus()
            } catch (e: Exception) {
                Log.e(TAG, "Error during manual scan", e)
                // Reset scanning flag on error
                when (scanType) {
                    FlipperScanType.WIFI -> _isWifiScanning.value = false
                    FlipperScanType.SUB_GHZ -> _isSubGhzScanning.value = false
                    FlipperScanType.BLE -> _isBleScanning.value = false
                    FlipperScanType.NFC -> _isNfcScanning.value = false
                    FlipperScanType.IR -> _isIrScanning.value = false
                }
                updateScanSchedulerStatus()
            }
        }

        Log.i(TAG, "Triggered manual scan: $scanType")
        return true
    }

    /**
     * Check if a scan type is currently on cooldown
     */
    fun isScanOnCooldown(scanType: FlipperScanType): Boolean {
        val now = System.currentTimeMillis()
        return when (scanType) {
            FlipperScanType.WIFI -> now < _wifiScanCooldownUntil.value
            FlipperScanType.SUB_GHZ -> now < _subGhzScanCooldownUntil.value
            FlipperScanType.BLE -> now < _bleScanCooldownUntil.value
            FlipperScanType.NFC -> now < _nfcScanCooldownUntil.value
            FlipperScanType.IR -> now < _irScanCooldownUntil.value
        }
    }

    // ========== Auto-Reconnect ==========

    private fun startAutoReconnect() {
        if (autoReconnectJob?.isActive == true) return

        autoReconnectJob = scope.launch {
            val maxAttempts = settingsRepository.autoReconnectMaxAttempts.first()
            var attemptNumber = 0
            val baseDelayMs = 2000L
            val maxDelayMs = 30000L

            while (attemptNumber < maxAttempts && _connectionState.value != FlipperConnectionState.READY) {
                attemptNumber++
                val delayMs = minOf(baseDelayMs * attemptNumber, maxDelayMs)

                _autoReconnectState.value = AutoReconnectState(
                    isReconnecting = true,
                    attemptNumber = attemptNumber,
                    maxAttempts = maxAttempts,
                    lastAttemptTimestamp = System.currentTimeMillis(),
                    nextAttemptDelayMs = delayMs
                )

                Log.i(TAG, "Auto-reconnect attempt $attemptNumber/$maxAttempts")

                // Attempt reconnection based on last connection type.
                // Bluetooth attempts are awaited: connect() can take 15-30s (longer when
                // it has to launch the FAP), and starting another attempt before it
                // finishes would close the in-flight GATT.
                when (lastConnectionType) {
                    FlipperClient.ConnectionType.BLUETOOTH -> {
                        lastConnectedAddress?.let { address ->
                            flipperClient?.connectBluetoothAndAwait(address)
                        }
                    }
                    FlipperClient.ConnectionType.USB -> {
                        flipperClient?.connectUsb()
                    }
                    FlipperClient.ConnectionType.NONE -> {
                        // Try USB first, then Bluetooth
                        if (flipperClient?.connectUsb() != true) {
                            lastConnectedAddress?.let { address ->
                                flipperClient?.connectBluetoothAndAwait(address)
                            }
                        }
                    }
                }

                // If the attempt is still progressing (e.g. FAP launch + reconnect),
                // let it settle before deciding it failed
                withTimeoutOrNull(RECONNECT_SETTLE_TIMEOUT_MS) {
                    _connectionState.first {
                        it == FlipperConnectionState.READY ||
                            it == FlipperConnectionState.ERROR ||
                            it == FlipperConnectionState.DISCONNECTED
                    }
                }

                if (_connectionState.value == FlipperConnectionState.READY) {
                    Log.i(TAG, "Auto-reconnect successful on attempt $attemptNumber")
                    break
                }

                // Back off before the next attempt
                delay(delayMs)

                if (_connectionState.value == FlipperConnectionState.READY) {
                    Log.i(TAG, "Auto-reconnect successful on attempt $attemptNumber")
                    break
                }
            }

            if (_connectionState.value != FlipperConnectionState.READY) {
                Log.w(TAG, "Auto-reconnect failed after $maxAttempts attempts")
                _lastError.value = "Reconnection failed after $maxAttempts attempts"
            }

            _autoReconnectState.value = AutoReconnectState(isReconnecting = false)
        }
    }

    /**
     * Cancel auto-reconnect attempts.
     */
    fun cancelAutoReconnect() {
        autoReconnectJob?.cancel()
        autoReconnectJob = null
        _autoReconnectState.value = AutoReconnectState(isReconnecting = false)
    }

    private fun saveConnectionToHistory() {
        scope.launch {
            val address = lastConnectedAddress
            val name = lastConnectedName ?: "Flipper"
            val type = lastConnectionType.name

            if (address != null) {
                settingsRepository.addRecentDevice(address, name, type)
                Log.d(TAG, "Saved connection to history")
            }
        }
    }

    // ========== Bluetooth Device Scanning ==========

    // Separate client used only for device discovery (never connected)
    private var bleClient: FlipperBluetoothClient? = null
    private var deviceScanCollectJob: Job? = null

    /**
     * Start scanning for Flipper devices via Bluetooth.
     */
    fun startDeviceScan() {
        val client = bleClient ?: FlipperBluetoothClient(context).also { bleClient = it }

        // Observe discovery results once, not once per scan
        if (deviceScanCollectJob?.isActive != true) {
            deviceScanCollectJob = scope.launch {
                launch {
                    client.discoveredDevices.collect { devices ->
                        _discoveredDevices.value = devices
                    }
                }
                launch {
                    client.isScanning.collect { scanning ->
                        _isScanningForDevices.value = scanning
                    }
                }
            }
        }

        bleClient?.startDeviceScan()
        Log.i(TAG, "Started Bluetooth device scan")
    }

    /**
     * Stop scanning for Bluetooth devices.
     */
    fun stopDeviceScan() {
        bleClient?.stopDeviceScan()
        Log.i(TAG, "Stopped Bluetooth device scan")
    }

    /**
     * Clear discovered devices list.
     */
    fun clearDiscoveredDevices() {
        _discoveredDevices.value = emptyList()
        bleClient?.clearDiscoveredDevices()
    }

    /**
     * Connect to a recently used device from history.
     */
    fun connectToRecentDevice(device: RecentFlipperDevice) {
        when (device.connectionType) {
            "BLUETOOTH" -> connectBluetooth(device.address, device.name)
            "USB" -> connectUsb()
            else -> Log.w(TAG, "Unknown connection type: ${device.connectionType}")
        }
    }

    /**
     * Remove a device from connection history.
     */
    fun removeFromHistory(address: String) {
        scope.launch {
            settingsRepository.removeRecentDevice(address)
        }
    }

    // ========== Connection Quality (RSSI) ==========

    private var rssiMonitorJob: Job? = null

    private fun startRssiMonitoring() {
        rssiMonitorJob?.cancel()
        // Read RSSI from the client that actually holds the connection
        val client = flipperClient ?: return
        rssiMonitorJob = scope.launch {
            client.connectionRssi.collect { rssi ->
                _connectionRssi.value = rssi
            }
        }
        client.startRssiMonitoring()
    }

    private fun stopRssiMonitoring() {
        rssiMonitorJob?.cancel()
        rssiMonitorJob = null
        _connectionRssi.value = null
        flipperClient?.stopRssiMonitoring()
    }

    /**
     * Get signal level (0-4) based on current RSSI.
     */
    fun getSignalLevel(): Int {
        val rssi = _connectionRssi.value ?: return 0
        return when {
            rssi >= -50 -> 4  // Excellent
            rssi >= -60 -> 3  // Good
            rssi >= -70 -> 2  // Fair
            rssi >= -80 -> 1  // Weak
            else -> 0         // Very weak
        }
    }
}

/**
 * Scan type enum for triggering manual scans and tracking last scan times
 */
enum class FlipperScanType {
    WIFI,
    SUB_GHZ,
    BLE,
    NFC,
    IR
}

/**
 * Whether scan results of [type] are stored: its scan is enabled in [settings], or a manual
 * scan of that type is still waiting for its results ([manualUntil] > [now]). WiFi, Sub-GHz
 * and BLE follow the phone's switches (all on by default); IR and NFC are always stored.
 */
internal fun flipperScanResultsAccepted(
    type: FlipperScanType,
    settings: FlipperSettings,
    manualUntil: Long,
    now: Long
): Boolean {
    val enabled = when (type) {
        FlipperScanType.WIFI -> settings.enableWifiScanning
        FlipperScanType.SUB_GHZ -> settings.enableSubGhzScanning
        FlipperScanType.BLE -> settings.enableBleScanning
        // IR and NFC are off by default on the phone AND on the Flipper, and the phone's
        // switch is never pushed to the firmware. A result of these types therefore means
        // the user switched the scanner on at the Flipper itself; dropping it because the
        // phone's default is "off" would discard detections they asked for.
        FlipperScanType.IR, FlipperScanType.NFC -> true
    }
    return enabled || now < manualUntil
}

/**
 * Status of the Flipper scan scheduler showing which scan loops are active
 */
data class ScanSchedulerStatus(
    val wifiScanActive: Boolean = false,
    val wifiScanIntervalSeconds: Int = FlipperSettings.DEFAULT_WIFI_SCAN_INTERVAL_SECONDS,
    val subGhzScanActive: Boolean = false,
    val bleScanActive: Boolean = false,
    val bleScanIntervalSeconds: Int = FlipperSettings.DEFAULT_BLE_SCAN_INTERVAL_SECONDS,
    val heartbeatActive: Boolean = false,
    val heartbeatIntervalSeconds: Int = FlipperSettings.DEFAULT_HEARTBEAT_INTERVAL_SECONDS,
    val irScanEnabled: Boolean = false,
    val nfcScanEnabled: Boolean = false,
    val wipsEnabled: Boolean = true,
    // Pause/Resume state
    val isPaused: Boolean = false,
    // Last scan timestamps (null if never scanned)
    val lastWifiScanTime: Long? = null,
    val lastSubGhzScanTime: Long? = null,
    val lastBleScanTime: Long? = null,
    val lastNfcScanTime: Long? = null,
    val lastIrScanTime: Long? = null,
    // Currently scanning flags for animation
    val isWifiScanning: Boolean = false,
    val isSubGhzScanning: Boolean = false,
    val isBleScanning: Boolean = false,
    val isNfcScanning: Boolean = false,
    val isIrScanning: Boolean = false,
    // Manual scan cooldown tracking
    val wifiScanCooldownUntil: Long = 0L,
    val subGhzScanCooldownUntil: Long = 0L,
    val bleScanCooldownUntil: Long = 0L,
    val nfcScanCooldownUntil: Long = 0L,
    val irScanCooldownUntil: Long = 0L
)
