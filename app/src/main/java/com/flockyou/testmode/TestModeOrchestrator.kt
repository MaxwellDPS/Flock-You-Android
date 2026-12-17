package com.flockyou.testmode

import android.content.Context
import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.data.model.scoreToThreatLevel
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.detection.tpms.TpmsDetectionFactory
import com.flockyou.detection.tpms.TpmsEngine
import com.flockyou.detection.tpms.TpmsEvent
import com.flockyou.detection.tpms.TpmsFrameParser
import com.flockyou.detection.tpms.TpmsSighting
import com.flockyou.scanner.CellularAnomaly
import com.flockyou.scanner.CellularAnomalyType
import com.flockyou.testmode.scanner.GnssAnomaly
import com.flockyou.testmode.scanner.GnssAnomalyType
import com.flockyou.testmode.scanner.MockAudioScanner
import com.flockyou.testmode.scanner.MockBleScanner
import com.flockyou.testmode.scanner.MockBleScanResult
import com.flockyou.testmode.scanner.MockCellularScanner
import com.flockyou.testmode.scanner.MockGnssScanner
import com.flockyou.testmode.scanner.MockWifiScanner
import com.flockyou.testmode.scanner.UltrasonicDetection
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Test Mode Orchestrator for the Flock-You Android app.
 *
 * This service coordinates test mode operation by:
 * 1. Managing test mode state (enabled/disabled)
 * 2. Coordinating mock scanners based on active scenario
 * 3. Injecting test data into the detection pipeline
 * 4. Providing a clean API for UI to control test mode
 */
@Singleton
class TestModeOrchestrator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scenarioProvider: TestScenarioProvider,
    private val detectionRepository: DetectionRepository,
    private val configRepository: TestModeConfigRepository,
    private val ephemeralRepository: com.flockyou.data.repository.EphemeralDetectionRepository? = null,
    private val privacySettingsRepository: com.flockyou.data.PrivacySettingsRepository? = null
) {
    companion object {
        private const val TAG = "TestModeOrchestrator"

        /**
         * Marker written into Detection.matchedPatterns for every test-mode detection. The
         * repositories never merge a marked row with an unmarked one (DetectionUpsertPolicy).
         */
        private const val TEST_MODE_MARKER = com.flockyou.data.repository.DetectionUpsertPolicy.TEST_MODE_MARKER
    }

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    /**
     * Store a test-mode detection where real ones go: the database, or in ephemeral mode this
     * process's in-memory list (shown through the service, see MainViewModelEphemeral.kt).
     * Test mode used to write to the database whatever the mode.
     */
    private suspend fun storeTestDetection(detection: com.flockyou.data.model.Detection) {
        val ephemeral = try {
            privacySettingsRepository?.settings?.first()?.ephemeralModeEnabled == true
        } catch (e: Exception) {
            // Unknown: the side that writes nothing to disk
            true
        }
        if (ephemeral && ephemeralRepository != null) {
            ephemeralRepository.upsertDetection(detection)
        } else if (!ephemeral) {
            detectionRepository.upsertDetection(detection)
        }
    }

    // Test mode configuration state
    private val _config = MutableStateFlow(TestModeConfig())
    val config: StateFlow<TestModeConfig> = _config.asStateFlow()

    // Current test mode status
    private val _status = MutableStateFlow(TestModeStatus())
    val status: StateFlow<TestModeStatus> = _status.asStateFlow()

    // Mock scanners (internal so unit tests can check what the config pushed into them)
    internal val mockWifiScanner = MockWifiScanner()
    internal val mockBleScanner = MockBleScanner()
    internal val mockCellularScanner = MockCellularScanner()
    private val mockGnssScanner = MockGnssScanner()
    internal val mockAudioScanner = MockAudioScanner()

    // Active scenario job
    private var scenarioJob: Job? = null

    // Current location for geo-tagging test detections
    private var currentLatitude: Double? = null
    private var currentLongitude: Double? = null

    init {
        // Restore persisted state. Without this, a process restart left the stored
        // config saying "enabled" while nothing was running.
        scope.launch {
            try {
                val persisted = configRepository.getCurrentConfig()
                // Do not clobber anything the user did before the load finished
                if (_config.value == TestModeConfig()) {
                    applyScannerSettings(persisted)
                    if (persisted.enabled) {
                        Log.i(TAG, "Restoring persisted test mode state (scenario=${persisted.activeScenarioId})")
                        _config.value = persisted
                        _status.update { it.copy(isActive = true, startTime = System.currentTimeMillis()) }
                        persisted.activeScenarioId?.let { startScenario(it) }
                    } else {
                        _config.value = persisted.copy(activeScenarioId = null)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to restore test mode config", e)
            }
        }
    }

    /**
     * Enable test mode with optional scenario.
     */
    fun enableTestMode(scenarioId: String? = null) {
        Log.i(TAG, "Enabling test mode${scenarioId?.let { " with scenario: $it" } ?: ""}")

        _config.update { it.copy(enabled = true, activeScenarioId = scenarioId) }
        _status.update { it.copy(isActive = true, startTime = System.currentTimeMillis()) }
        persistConfig()

        if (scenarioId != null) {
            startScenario(scenarioId)
        }
    }

    /**
     * Disable test mode and stop all mock scanners.
     */
    fun disableTestMode() {
        Log.i(TAG, "Disabling test mode")

        scenarioJob?.cancel()
        scenarioJob = null
        stopAllMockScanners()

        _config.update { it.copy(enabled = false, activeScenarioId = null) }
        _status.update { TestModeStatus() }
        persistConfig()

        // Test detections are written to the real store; remove them so simulated
        // threats do not linger in history, the map and exports.
        scope.launch { purgeTestDetections() }
    }

    /**
     * Delete every detection that was generated by test mode.
     * @return number of detections removed
     */
    suspend fun purgeTestDetections(): Int {
        return try {
            val testDetections = detectionRepository.getAllDetectionsSnapshot()
                .filter { com.flockyou.data.repository.DetectionUpsertPolicy.isTestMode(it) }
            testDetections.forEach { detectionRepository.deleteDetection(it) }
            // Ephemeral mode keeps them in this process's memory list; removing them here also
            // removes them from the list the app shows (MainViewModelEphemeral.kt)
            ephemeralRepository?.getAllDetectionsSnapshot()
                ?.filter { com.flockyou.data.repository.DetectionUpsertPolicy.isTestMode(it) }
                ?.forEach { ephemeralRepository.deleteDetection(it) }
            if (testDetections.isNotEmpty()) {
                Log.i(TAG, "Purged ${testDetections.size} test mode detections")
            }
            testDetections.size
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to purge test mode detections", e)
            0
        }
    }

    private fun persistConfig() {
        val snapshot = _config.value
        scope.launch {
            try {
                configRepository.updateConfig(snapshot)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to persist test mode config", e)
            }
        }
    }

    /**
     * Start a specific test scenario.
     */
    fun startScenario(scenarioId: String) {
        val scenario = TestScenario.fromId(scenarioId)
        if (scenario == null) {
            Log.w(TAG, "Unknown scenario ID: $scenarioId")
            return
        }

        Log.i(TAG, "Starting scenario: ${scenario.name}")

        // Stop the previous scenario's mock scanners and drop their data (including replayed
        // emissions), or switching e.g. from "High Threat" to "Normal Environment" kept
        // writing the old scenario's CRITICAL rows.
        scenarioJob?.cancel()
        stopAllMockScanners()
        resetAllMockScanners()
        scenarioJob = scope.launch {
            _config.update { it.copy(activeScenarioId = scenarioId) }
            persistConfig()
            _status.update {
                it.copy(
                    activeScenarioId = scenarioId,
                    activeScenarioName = scenario.name,
                    detectionCount = 0
                )
            }

            // Get mock data for this scenario
            val scenarioData = scenarioProvider.getScenarioData(scenario)

            // Configure mock scanners with scenario data
            configureMockScanners(scenarioData)

            // Start mock scanners
            startMockScanners(scenarioData)

            // Collect and process mock data continuously
            collectAndProcessMockData(scenarioData.tpmsFrames)
        }
    }

    /**
     * Stop the current scenario.
     */
    fun stopScenario() {
        Log.i(TAG, "Stopping current scenario")

        scenarioJob?.cancel()
        scenarioJob = null
        stopAllMockScanners()

        _config.update { it.copy(activeScenarioId = null) }
        _status.update { it.copy(activeScenarioId = null, activeScenarioName = null) }
        persistConfig()
    }

    /**
     * Get list of available scenarios.
     */
    fun getAvailableScenarios(): List<TestScenario> = scenarioProvider.getAllScenarios()

    /**
     * Update test mode configuration.
     */
    fun updateConfig(newConfig: TestModeConfig) {
        _config.value = newConfig
        applyScannerSettings(newConfig)
    }

    /**
     * Push the settings the mock scanners act on (emission interval, signal variation) into
     * them. Used for a config change and for the config restored at start-up; the mock
     * GNSS scanner and the scripted TPMS frames have no signal value to vary.
     */
    private fun applyScannerSettings(config: TestModeConfig) {
        mockWifiScanner.setEmissionInterval(config.dataEmissionIntervalMs)
        mockBleScanner.setEmissionInterval(config.dataEmissionIntervalMs)
        mockCellularScanner.setEmissionInterval(config.dataEmissionIntervalMs)
        mockGnssScanner.setEmissionInterval(config.dataEmissionIntervalMs)
        mockAudioScanner.setEmissionInterval(config.dataEmissionIntervalMs)
        mockWifiScanner.setSignalVariationEnabled(config.simulateSignalVariation)
        mockBleScanner.setRssiVariationEnabled(config.simulateSignalVariation)
        mockCellularScanner.setSignalVariation(config.simulateSignalVariation)
        mockAudioScanner.setAmplitudeVariation(config.simulateSignalVariation)
    }

    /**
     * Update location for test detections.
     */
    fun updateLocation(latitude: Double, longitude: Double) {
        currentLatitude = latitude
        currentLongitude = longitude
    }

    /**
     * Check if test mode is currently enabled.
     */
    fun isEnabled(): Boolean = _config.value.enabled

    /**
     * Check if a scenario is actively running.
     */
    fun isScenarioRunning(): Boolean = scenarioJob?.isActive == true

    /**
     * Get the current scenario ID if one is running.
     */
    fun getCurrentScenarioId(): String? = _status.value.activeScenarioId

    /**
     * Clean up resources.
     */
    fun destroy() {
        scenarioJob?.cancel()
        scenarioJob = null
        stopAllMockScanners()
        scope.cancel()
    }

    // ==================== Private Methods ====================

    private fun configureMockScanners(data: TestScenarioData) {
        Log.d(TAG, "Configuring mock scanners")

        if (data.wifiNetworks.isNotEmpty()) {
            val mockNetworks = data.wifiNetworks.map { network ->
                com.flockyou.testmode.scanner.MockWifiNetwork(
                    ssid = network.ssid,
                    bssid = network.bssid,
                    rssi = network.rssi,
                    frequency = network.frequency,
                    capabilities = network.capabilities
                )
            }
            mockWifiScanner.setMockData(mockNetworks)
        }

        if (data.bleDevices.isNotEmpty()) {
            val mockDevices = data.bleDevices.map { device ->
                val manufacturerDataMap = if (device.manufacturerId != null && device.manufacturerData != null) {
                    mapOf(device.manufacturerId to device.manufacturerData)
                } else {
                    emptyMap()
                }
                com.flockyou.testmode.scanner.MockBleDevice(
                    name = device.name,
                    address = device.macAddress,
                    rssi = device.rssi,
                    manufacturerData = manufacturerDataMap,
                    serviceUuids = device.serviceUuids
                )
            }
            mockBleScanner.setMockData(mockDevices)
        }

        data.cellularState?.let { state ->
            mockCellularScanner.setMockData(state)
        }

        data.gnssState?.let { state ->
            mockGnssScanner.setMockData(state)
        }

        if (data.audioBeacons.isNotEmpty()) {
            mockAudioScanner.setMockBeacons(data.audioBeacons)
        }
    }

    private fun startMockScanners(data: TestScenarioData) {
        Log.d(TAG, "Starting mock scanners")

        if (data.wifiNetworks.isNotEmpty()) {
            mockWifiScanner.start()
        }
        if (data.bleDevices.isNotEmpty()) {
            mockBleScanner.start()
        }
        if (data.cellularState != null) {
            mockCellularScanner.start()
        }
        if (data.gnssState != null) {
            mockGnssScanner.start()
        }
        if (data.audioBeacons.isNotEmpty()) {
            mockAudioScanner.start()
        }
    }

    private fun stopAllMockScanners() {
        Log.d(TAG, "Stopping all mock scanners")
        mockWifiScanner.stop()
        mockBleScanner.stop()
        mockCellularScanner.stop()
        mockGnssScanner.stop()
        mockAudioScanner.stop()
    }

    private fun resetAllMockScanners() {
        mockWifiScanner.reset()
        mockBleScanner.reset()
        mockCellularScanner.reset()
        mockGnssScanner.reset()
        mockAudioScanner.reset()
    }

    private suspend fun collectAndProcessMockData(tpmsFrames: List<MockTpmsFrame> = emptyList()) = coroutineScope {
        // Collectors are children of the calling coroutine (scenarioJob), so cancelling
        // or replacing the scenario stops them. Launching them on the orchestrator
        // scope left a live set behind on every scenario switch.
        launch {
            mockWifiScanner.scanResults.collect { results ->
                try {
                    processWifiResults(results)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Error processing WiFi results", e)
                }
            }
        }

        launch {
            mockBleScanner.mockResults.collect { result ->
                try {
                    processBleResult(result)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Error processing BLE result", e)
                }
            }
        }

        launch {
            mockCellularScanner.anomalies.collect { anomalies ->
                try {
                    processCellularAnomalies(anomalies)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Error processing cellular anomalies", e)
                }
            }
        }

        launch {
            mockGnssScanner.anomalies.collect { anomalies ->
                try {
                    processGnssAnomalies(anomalies)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Error processing GNSS anomalies", e)
                }
            }
        }

        if (tpmsFrames.isNotEmpty()) {
            launch {
                try {
                    playTpmsFrames(tpmsFrames)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Error playing TPMS frames", e)
                }
            }
        }

        launch {
            mockAudioScanner.detections.collect { detection ->
                try {
                    processUltrasonicDetection(detection)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Error processing ultrasonic detection", e)
                }
            }
        }

        // coroutineScope suspends here until the collectors are cancelled
        Unit
    }

    /**
     * Plays the scripted tyre sensor frames of a scenario through the real TPMS pipeline
     * (frame parser, sensor log, following scorer, detection factory), one frame per
     * emission interval. The drive is laid out northwards from the current position and
     * dated so that it ends about now. It uses its own engine: the user's real sensor
     * history and own-vehicle list are not touched.
     */
    private suspend fun playTpmsFrames(frames: List<MockTpmsFrame>) {
        val engine = TpmsEngine()
        engine.setOwnership(
            manual = frames.filter { it.ownVehicle }
                .mapNotNull { TpmsFrameParser.parse(0, it.protocolName, it.decoderText)?.sensorId }.toSet(),
            learned = emptySet(),
            rejected = emptySet()
        )
        val baseLat = currentLatitude ?: 0.0
        val baseLon = currentLongitude ?: 0.0
        val driveStart = System.currentTimeMillis() - (frames.maxOfOrNull { it.minutesIntoDrive } ?: 0) * 60_000L

        for (frame in frames) {
            delay(_config.value.dataEmissionIntervalMs)
            val reading = TpmsFrameParser.parse(0, frame.protocolName, frame.decoderText) ?: continue
            val latitude = baseLat + frame.metersAlongRoute / 111_320.0
            val sighting = TpmsSighting(
                sensorId = reading.sensorId,
                protocol = reading.protocol,
                pressureKpa = reading.pressureKpa,
                temperatureC = reading.temperatureC,
                frequencyHz = frame.frequencyHz,
                rssi = frame.rssi,
                timestamp = driveStart + frame.minutesIntoDrive * 60_000L,
                latitude = latitude,
                longitude = baseLon
            )
            val detection = when (val event = engine.onSighting(sighting)) {
                is TpmsEvent.Following -> TpmsDetectionFactory.following(
                    event.record, event.assessment, latitude, baseLon, testMode = true
                ).also {
                    Log.d(TAG, "TPMS test: ${reading.sensorId} following, score ${event.assessment.score}")
                }
                is TpmsEvent.Passing -> TpmsDetectionFactory.passing(event.record, testMode = true)
                is TpmsEvent.Learned, null -> null
            } ?: continue
            storeTestDetection(detection)
            incrementDetectionCount()
        }
    }

    @Suppress("DEPRECATION") // ScanResult.SSID: getWifiSsid() needs API 33
    private suspend fun processWifiResults(results: List<android.net.wifi.ScanResult>) {
        for (result in results) {
            val match = TestModeClassifier.classifyWifi(result.SSID, result.BSSID ?: "")
            val detection = Detection(
                id = UUID.randomUUID().toString(),
                timestamp = System.currentTimeMillis(),
                protocol = DetectionProtocol.WIFI,
                detectionMethod = match?.method ?: DetectionMethod.SSID_PATTERN,
                deviceType = match?.deviceType ?: com.flockyou.data.model.DeviceType.UNKNOWN_SURVEILLANCE,
                deviceName = result.SSID,
                macAddress = result.BSSID,
                ssid = result.SSID,
                rssi = result.level,
                signalStrength = rssiToSignalStrength(result.level),
                latitude = currentLatitude,
                longitude = currentLongitude,
                threatLevel = match?.let { scoreToThreatLevel(it.threatScore) } ?: ThreatLevel.MEDIUM,
                threatScore = match?.threatScore ?: 50,
                manufacturer = match?.manufacturer,
                firmwareVersion = null,
                serviceUuids = null,
                matchedPatterns = "[TEST_MODE]" + (match?.let { " ${it.description}" } ?: ""),
                rawData = null,
                isActive = true,
                seenCount = 1,
                lastSeenTimestamp = System.currentTimeMillis(),
                detectionSource = DetectionSource.NATIVE_WIFI,
                fpScore = null,
                fpReason = null,
                fpCategory = null,
                analyzedAt = null,
                llmAnalyzed = false
            )

            storeTestDetection(detection)
            incrementDetectionCount()
        }
    }

    private suspend fun processBleResult(result: MockBleScanResult) {
        val match = TestModeClassifier.classifyBle(
            result.device.name, result.device.serviceUuids, result.device.manufacturerData, result.device.address
        )
        val detection = Detection(
            id = UUID.randomUUID().toString(),
            timestamp = System.currentTimeMillis(),
            protocol = DetectionProtocol.BLUETOOTH_LE,
            detectionMethod = match?.method ?: DetectionMethod.BLE_SERVICE_UUID,
            deviceType = match?.deviceType ?: com.flockyou.data.model.DeviceType.UNKNOWN_SURVEILLANCE,
            deviceName = result.device.name,
            macAddress = result.device.address,
            ssid = null,
            rssi = result.rssi,
            signalStrength = rssiToSignalStrength(result.rssi),
            latitude = currentLatitude,
            longitude = currentLongitude,
            threatLevel = match?.let { scoreToThreatLevel(it.threatScore) } ?: ThreatLevel.MEDIUM,
            threatScore = match?.threatScore ?: 50,
            manufacturer = match?.manufacturer,
            firmwareVersion = null,
            serviceUuids = result.device.serviceUuids.joinToString(","),
            matchedPatterns = "[TEST_MODE]" + (match?.let { " ${it.description}" } ?: ""),
            rawData = null,
            isActive = true,
            seenCount = 1,
            lastSeenTimestamp = System.currentTimeMillis(),
            detectionSource = DetectionSource.NATIVE_BLE,
            fpScore = null,
            fpReason = null,
            fpCategory = null,
            analyzedAt = null,
            llmAnalyzed = false
        )

        storeTestDetection(detection)
        incrementDetectionCount()
    }

    private suspend fun processCellularAnomalies(anomalies: List<CellularAnomaly>) {
        for (anomaly in anomalies) {
            val detection = Detection(
                id = UUID.randomUUID().toString(),
                timestamp = anomaly.timestamp,
                protocol = DetectionProtocol.CELLULAR,
                // Each mock anomaly keeps its own method; they used to be stored as a
                // downgrade whatever they were. Test mode writes detections directly and does
                // not run CellularMonitor / CellularDetectionHandler (see TestModeClassifier).
                detectionMethod = when (anomaly.type) {
                    CellularAnomalyType.ENCRYPTION_DOWNGRADE,
                    CellularAnomalyType.PROTOCOL_DOWNGRADE -> DetectionMethod.CELL_ENCRYPTION_DOWNGRADE
                    CellularAnomalyType.FAKE_BASE_STATION,
                    CellularAnomalyType.IMSI_CATCHER_SUSPECTED -> DetectionMethod.CELL_SUSPICIOUS_NETWORK
                    CellularAnomalyType.SIGNAL_TOO_STRONG -> DetectionMethod.CELL_SIGNAL_ANOMALY
                    CellularAnomalyType.UNUSUAL_LAC -> DetectionMethod.CELL_LAC_TAC_ANOMALY
                    CellularAnomalyType.UNEXPECTED_TOWER_CHANGE,
                    CellularAnomalyType.CELL_BROADCAST_DISABLED,
                    CellularAnomalyType.SILENT_SMS,
                    CellularAnomalyType.UNKNOWN -> DetectionMethod.CELL_TOWER_CHANGE
                },
                deviceType = com.flockyou.data.model.DeviceType.STINGRAY_IMSI,
                deviceName = "Cell ${anomaly.cellId}",
                macAddress = null,
                ssid = null,
                rssi = anomaly.signalStrength ?: -70,
                signalStrength = rssiToSignalStrength(anomaly.signalStrength ?: -70),
                latitude = currentLatitude,
                longitude = currentLongitude,
                threatLevel = if (anomaly.type == CellularAnomalyType.IMSI_CATCHER_SUSPECTED ||
                    anomaly.type == CellularAnomalyType.FAKE_BASE_STATION) ThreatLevel.CRITICAL else ThreatLevel.HIGH,
                threatScore = 80,
                manufacturer = null,
                firmwareVersion = null,
                serviceUuids = null,
                matchedPatterns = "[TEST_MODE,${anomaly.type.name}]",
                rawData = anomaly.description,
                isActive = true,
                seenCount = 1,
                lastSeenTimestamp = System.currentTimeMillis(),
                detectionSource = DetectionSource.CELLULAR,
                fpScore = null,
                fpReason = null,
                fpCategory = null,
                analyzedAt = null,
                llmAnalyzed = false
            )

            storeTestDetection(detection)
            incrementDetectionCount()
        }
    }

    private suspend fun processGnssAnomalies(anomalies: List<GnssAnomaly>) {
        for (anomaly in anomalies) {
            val jamming = anomaly.type == GnssAnomalyType.JAMMING || anomaly.type == GnssAnomalyType.FIX_LOST
            val detection = Detection(
                timestamp = anomaly.timestamp,
                protocol = DetectionProtocol.GNSS,
                detectionMethod = if (jamming) DetectionMethod.GNSS_JAMMING else DetectionMethod.GNSS_SPOOFING,
                deviceType = if (jamming) com.flockyou.data.model.DeviceType.GNSS_JAMMER
                    else com.flockyou.data.model.DeviceType.GNSS_SPOOFER,
                deviceName = "GNSS ${anomaly.type.name}",
                // Synthetic key so repeat emissions of one anomaly type update one row
                macAddress = "test_gnss_${anomaly.type.name}",
                rssi = -70,
                signalStrength = SignalStrength.UNKNOWN,
                latitude = currentLatitude,
                longitude = currentLongitude,
                threatLevel = if (anomaly.type == GnssAnomalyType.UNIFORM_CN0) ThreatLevel.HIGH else ThreatLevel.CRITICAL,
                threatScore = 85,
                matchedPatterns = "[TEST_MODE,${anomaly.type.name}]",
                rawData = anomaly.description,
                detectionSource = DetectionSource.GNSS
            )
            storeTestDetection(detection)
            incrementDetectionCount()
        }
    }

    private suspend fun processUltrasonicDetection(beacon: UltrasonicDetection) {
        val method = when (beacon.beaconType) {
            com.flockyou.testmode.MockAudioBeacon.TYPE_AD_TRACKING -> DetectionMethod.ULTRASONIC_AD_BEACON
            com.flockyou.testmode.MockAudioBeacon.TYPE_RETAIL_ANALYTICS -> DetectionMethod.ULTRASONIC_RETAIL_BEACON
            com.flockyou.testmode.MockAudioBeacon.TYPE_CROSS_DEVICE -> DetectionMethod.ULTRASONIC_CROSS_DEVICE
            else -> DetectionMethod.ULTRASONIC_TRACKING_BEACON
        }
        val detection = Detection(
            timestamp = beacon.timestamp,
            protocol = DetectionProtocol.AUDIO,
            detectionMethod = method,
            deviceType = com.flockyou.data.model.DeviceType.ULTRASONIC_BEACON,
            deviceName = "Ultrasonic ${beacon.frequencyHz} Hz",
            // Synthetic key so repeat emissions of one beacon update one row
            macAddress = "test_ultrasonic_${beacon.frequencyHz}",
            rssi = beacon.amplitudeDb.toInt(),
            signalStrength = SignalStrength.UNKNOWN,
            latitude = currentLatitude,
            longitude = currentLongitude,
            threatLevel = ThreatLevel.MEDIUM,
            threatScore = 60,
            matchedPatterns = "[TEST_MODE,${beacon.beaconType}]",
            rawData = "frequency:${beacon.frequencyHz},amplitude:${beacon.amplitudeDb},type:${beacon.beaconType}",
            detectionSource = DetectionSource.AUDIO
        )
        storeTestDetection(detection)
        incrementDetectionCount()
    }

    private fun incrementDetectionCount() {
        _status.update {
            it.copy(
                detectionCount = it.detectionCount + 1,
                lastDetectionTime = System.currentTimeMillis()
            )
        }
    }
}

/**
 * Status of test mode operation.
 */
data class TestModeStatus(
    val isActive: Boolean = false,
    val activeScenarioId: String? = null,
    val activeScenarioName: String? = null,
    val startTime: Long? = null,
    val detectionCount: Int = 0,
    val lastDetectionTime: Long? = null,
    val lastError: String? = null
) {
    val sessionDurationMs: Long?
        get() = startTime?.let { System.currentTimeMillis() - it }

    val hasGeneratedDetections: Boolean
        get() = detectionCount > 0

    val isScenarioActive: Boolean
        get() = activeScenarioId != null
}
