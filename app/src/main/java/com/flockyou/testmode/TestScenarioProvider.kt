package com.flockyou.testmode

import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.VendorBleSignatures
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/**
 * Provides mock data for test scenarios.
 *
 * This class returns realistic mock detection data based on actual device signatures
 * documented in DetectionPatterns.kt, including:
 * - Real MAC address OUI prefixes for surveillance equipment manufacturers
 * - Authentic SSID patterns for Flock Safety, police equipment, etc.
 * - BLE service UUIDs for AirTags, Tiles, and other trackers
 * - Realistic signal strengths and cellular anomaly indicators
 */
@Singleton
class TestScenarioProvider @Inject constructor() {

    /**
     * Get all available test scenarios.
     */
    fun getAllScenarios(): List<TestScenario> = TestScenario.all()

    /**
     * Get a scenario by its ID.
     */
    fun getScenario(id: String): TestScenario? = TestScenario.fromId(id)

    /**
     * Get realistic mock data for a specific scenario.
     *
     * This method returns TestScenarioData populated with realistic device
     * signatures that match actual surveillance equipment patterns.
     *
     * @param scenario The scenario to get data for
     * @return TestScenarioData with mock devices
     */
    fun getScenarioData(scenario: TestScenario): TestScenarioData {
        return getScenarioDataById(scenario.id)
    }

    /**
     * Get scenario data by ID.
     */
    fun getScenarioDataById(scenarioId: String): TestScenarioData {
        return when (scenarioId) {
            "tracker_following" -> createTrackerFollowingData()
            "cell_site_simulator" -> createStingrayData()
            "gnss_spoofing" -> createGnssSpoofingData()
            "surveillance_camera" -> createSurveillanceCameraData()
            "ultrasonic_beacon" -> createUltrasonicBeaconData()
            "high_threat_environment" -> createHighThreatEnvironmentData()
            "normal_environment" -> createNormalEnvironmentData()
            "drone_surveillance" -> createDroneSurveillanceData()
            "camera_glasses_alpr" -> createCameraGlassesAlprData()
            "tpms_vehicle_tail" -> createTpmsVehicleTailData()
            else -> TestScenarioData()
        }
    }

    // ==================== Scenario Data Generators ====================

    /**
     * Creates mock data for tracker following scenario.
     * Includes AirTag, Tile, and SmartTag trackers.
     */
    private fun createTrackerFollowingData(): TestScenarioData {
        return TestScenarioData(
            bleDevices = listOf(
                // Apple AirTag - uses Find My network
                MockBleDevice(
                    name = null,  // AirTags don't broadcast names
                    macAddress = generateAppleMac(),
                    rssi = -65,  // Strong signal = close proximity
                    serviceUuids = listOf(
                        "7DFC9000-7D1C-4951-86AA-8D9728F8D66C"  // Apple Find My service UUID
                    ),
                    manufacturerId = MockBleDevice.MANUFACTURER_APPLE,
                    manufacturerData = generateAirTagManufacturerData(),
                    deviceType = DeviceType.AIRTAG
                ),
                // Tile Pro Tracker
                MockBleDevice(
                    name = "Tile",
                    macAddress = generateRandomMac("F4:CE:36"),  // Nordic Semiconductor
                    rssi = -70,
                    serviceUuids = listOf(
                        "0000FEED-0000-1000-8000-00805F9B34FB"  // Tile service UUID
                    ),
                    manufacturerId = MockBleDevice.MANUFACTURER_TILE,
                    manufacturerData = null,
                    deviceType = DeviceType.TILE_TRACKER
                )
            )
        )
    }

    /**
     * Creates mock data for StingRay/IMSI catcher scenario.
     */
    private fun createStingrayData(): TestScenarioData {
        return TestScenarioData(
            cellularState = MockCellularState(
                cellId = 999999,  // Suspicious cell ID
                lac = 65535,  // Maximum LAC - suspicious
                mcc = 310,  // USA
                mnc = 260,  // T-Mobile
                signalStrength = -45,  // Unusually strong
                networkType = "GSM",  // Forced 2G downgrade
                anomalyType = CellularAnomalyType.ENCRYPTION_DOWNGRADE
            )
        )
    }

    /**
     * Creates mock data for GNSS spoofing scenario.
     */
    private fun createGnssSpoofingData(): TestScenarioData {
        return TestScenarioData(
            gnssState = MockGnssState(
                satellites = listOf(
                    // One transmitter: every satellite arrives at the same strength, from
                    // the zenith down to the horizon (a real sky varies by 10 dB or more)
                    MockSatellite(1, "GPS", 48.0, 78f, 90f),
                    MockSatellite(3, "GPS", 47.5, 64f, 180f),
                    MockSatellite(6, "GPS", 48.2, 51f, 270f),
                    MockSatellite(9, "GPS", 47.8, 43f, 20f),
                    MockSatellite(11, "GPS", 48.1, 35f, 135f),
                    MockSatellite(14, "GPS", 47.6, 27f, 225f),
                    MockSatellite(17, "GPS", 48.0, 19f, 315f),
                    MockSatellite(22, "GPS", 47.9, 12f, 60f)
                ),
                cn0Average = 47.9,  // Suspiciously uniform
                hdop = 0.8,
                isJammed = false,
                isSpoofed = true
            )
        )
    }

    /**
     * Creates mock data for surveillance camera detection.
     * Based on real Flock Safety and similar camera patterns.
     */
    private fun createSurveillanceCameraData(): TestScenarioData {
        return TestScenarioData(
            wifiNetworks = listOf(
                // Flock Safety ALPR camera
                MockWifiNetwork(
                    ssid = "Flock-${generateHexString(6).uppercase()}",
                    bssid = generateRandomMac("B4:1E:52"),  // Flock Safety IEEE OUI (B4:A3:82 is Hikvision)
                    rssi = -55,
                    frequency = 2437,
                    capabilities = "[WPA2-PSK-CCMP][ESS]",
                    isHidden = false,
                    deviceType = DeviceType.FLOCK_SAFETY_CAMERA
                ),
                // Penguin camera
                MockWifiNetwork(
                    ssid = "PENGUIN_CAM_${generateHexString(4).uppercase()}",
                    bssid = generateRandomMac("00:1A:2B"),
                    rssi = -60,
                    frequency = 5180,
                    capabilities = "[WPA2-PSK-CCMP][ESS]",
                    isHidden = false,
                    deviceType = DeviceType.PENGUIN_SURVEILLANCE
                )
            ),
            bleDevices = listOf(
                // Camera BLE beacon
                MockBleDevice(
                    name = "CAM-${generateHexString(4).uppercase()}",
                    macAddress = generateRandomMac("B4:1E:52"),
                    rssi = -60,
                    serviceUuids = emptyList(),
                    manufacturerId = null,
                    manufacturerData = null,
                    deviceType = DeviceType.FLOCK_SAFETY_CAMERA
                )
            )
        )
    }

    /**
     * Creates mock data for ultrasonic beacon detection.
     */
    private fun createUltrasonicBeaconData(): TestScenarioData {
        return TestScenarioData(
            audioBeacons = listOf(
                // Short burst: 18.0 kHz, on for 3 s, then off (stored as a short ultrasonic burst)
                MockAudioBeacon(
                    frequencyHz = 18000,
                    amplitudeDb = -25.0,
                    durationMs = 3000,
                    beaconType = MockAudioBeacon.TYPE_AD_TRACKING
                ),
                // Coded signal: 19.5 kHz, on for 5 s (stored as a coded ultrasonic signal)
                MockAudioBeacon(
                    frequencyHz = 19500,
                    amplitudeDb = -30.0,
                    durationMs = 5000,
                    beaconType = MockAudioBeacon.TYPE_TV_ATTRIBUTION
                ),
                // Repeating carrier: 20.0 kHz, 2 s on-runs that keep returning (stored as a repeating beacon)
                MockAudioBeacon(
                    frequencyHz = 20000,
                    amplitudeDb = -28.0,
                    durationMs = 2000,
                    beaconType = MockAudioBeacon.TYPE_RETAIL_ANALYTICS
                )
            )
        )
    }

    /**
     * Creates mock data for high-threat environment.
     * Combines multiple threat types for stress testing.
     */
    private fun createHighThreatEnvironmentData(): TestScenarioData {
        return TestScenarioData(
            wifiNetworks = listOf(
                // Flock camera
                MockWifiNetwork(
                    ssid = "Flock-${generateHexString(6).uppercase()}",
                    bssid = generateRandomMac("B4:1E:52"),
                    rssi = -50,
                    frequency = 2437,
                    capabilities = "[WPA2-PSK-CCMP][ESS]",
                    isHidden = false,
                    deviceType = DeviceType.FLOCK_SAFETY_CAMERA
                ),
                // Police body camera
                MockWifiNetwork(
                    ssid = "Axon_Body_${generateHexString(4).uppercase()}",
                    bssid = generateRandomMac("00:1A:2B"),
                    rssi = -55,
                    frequency = 5180,
                    capabilities = "[WPA2-PSK-CCMP][ESS]",
                    isHidden = true,
                    deviceType = DeviceType.AXON_POLICE_TECH
                )
            ),
            bleDevices = listOf(
                // Following AirTag
                MockBleDevice(
                    name = null,
                    macAddress = generateAppleMac(),
                    rssi = -60,
                    serviceUuids = listOf("7DFC9000-7D1C-4951-86AA-8D9728F8D66C"),
                    manufacturerId = MockBleDevice.MANUFACTURER_APPLE,
                    manufacturerData = generateAirTagManufacturerData(),
                    deviceType = DeviceType.AIRTAG
                ),
                // Police radio
                MockBleDevice(
                    name = "APX",
                    macAddress = generateRandomMac("00:1E:C0"),  // Motorola OUI
                    rssi = -55,
                    serviceUuids = emptyList(),
                    manufacturerId = null,
                    manufacturerData = null,
                    deviceType = DeviceType.MOTOROLA_POLICE_TECH
                )
            ),
            cellularState = MockCellularState(
                cellId = 999999,
                lac = 65535,
                mcc = 310,
                mnc = 260,
                signalStrength = -50,
                networkType = "GSM",
                anomalyType = CellularAnomalyType.ENCRYPTION_DOWNGRADE
            ),
            gnssState = MockGnssState(
                satellites = listOf(
                    MockSatellite(1, "GPS", 20.0, 45f, 90f),
                    MockSatellite(3, "GPS", 18.0, 30f, 180f),
                    MockSatellite(6, "GPS", 15.0, 60f, 270f)
                ),
                cn0Average = 17.7,
                hdop = 8.5,
                isJammed = true,
                isSpoofed = false,
                // Healthy reception first, then the collapse with the receiver gain pushed down
                baselineSatellites = listOf(
                    MockSatellite(2, "GPS", 44.0, 72f, 40f),
                    MockSatellite(5, "GPS", 41.5, 55f, 130f),
                    MockSatellite(7, "GPS", 38.0, 33f, 250f),
                    MockSatellite(13, "GPS", 31.0, 12f, 310f),
                    MockSatellite(15, "GPS", 35.5, 24f, 85f),
                    MockSatellite(4, "GALILEO", 42.0, 64f, 200f),
                    MockSatellite(11, "GALILEO", 36.0, 28f, 345f),
                    MockSatellite(19, "GALILEO", 33.0, 17f, 160f)
                ),
                agcDropDb = 8.0
            )
        )
    }

    /**
     * Creates mock data for normal/benign environment.
     * Used for false positive testing.
     */
    private fun createNormalEnvironmentData(): TestScenarioData {
        return TestScenarioData(
            wifiNetworks = listOf(
                MockWifiNetwork(
                    ssid = "xfinitywifi",
                    bssid = generateRandomMac("44:E5:17"),  // Comcast OUI
                    rssi = -70,
                    frequency = 2437,
                    capabilities = "[WPA2-PSK-CCMP][ESS]",
                    isHidden = false,
                    deviceType = DeviceType.UNKNOWN_SURVEILLANCE
                ),
                MockWifiNetwork(
                    ssid = "Starbucks WiFi",
                    bssid = generateRandomMac("00:1A:2B"),
                    rssi = -65,
                    frequency = 5180,
                    capabilities = "[WPA2-PSK-CCMP][ESS]",
                    isHidden = false,
                    deviceType = DeviceType.UNKNOWN_SURVEILLANCE
                )
            ),
            bleDevices = listOf(
                MockBleDevice(
                    name = "JBL Flip 6",
                    macAddress = generateRandomMac("20:74:CF"),
                    rssi = -50,
                    serviceUuids = listOf("0000111E-0000-1000-8000-00805F9B34FB"),
                    manufacturerId = null,
                    manufacturerData = null,
                    deviceType = DeviceType.UNKNOWN_SURVEILLANCE
                ),
                MockBleDevice(
                    name = "Fitbit Versa",
                    macAddress = generateRandomMac("D0:B0:CD"),
                    rssi = -60,
                    serviceUuids = emptyList(),
                    manufacturerId = null,
                    manufacturerData = null,
                    deviceType = DeviceType.UNKNOWN_SURVEILLANCE
                )
            )
        )
    }

    /**
     * Creates mock data for drone surveillance scenario.
     */
    private fun createDroneSurveillanceData(): TestScenarioData {
        return TestScenarioData(
            wifiNetworks = listOf(
                // DJI drone WiFi
                MockWifiNetwork(
                    ssid = "DJI_Mavic3_${generateHexString(4).uppercase()}",
                    bssid = generateRandomMac("60:60:1F"),  // DJI OUI
                    rssi = -50,
                    frequency = 5745,
                    capabilities = "[WPA2-PSK-CCMP][ESS]",
                    isHidden = false,
                    deviceType = DeviceType.DRONE
                )
            ),
            bleDevices = listOf(
                // DJI controller BLE
                MockBleDevice(
                    name = "RC-N1",
                    macAddress = generateRandomMac("60:60:1F"),
                    rssi = -55,
                    serviceUuids = emptyList(),
                    manufacturerId = null,
                    manufacturerData = null,
                    deviceType = DeviceType.DRONE
                )
            )
        )
    }

    /**
     * Camera smart glasses, a non-Flock ALPR, an enterprise camera and a Sidewalk endpoint.
     * Identifiers are the real Bluetooth SIG / IEEE values the detectors match on
     * (VendorBleSignatures.kt, DetectionPatternsVendorOuis.kt).
     */
    private fun createCameraGlassesAlprData(): TestScenarioData {
        val metaService = VendorBleSignatures.fromShort(VendorBleSignatures.UUID16_META_TECHNOLOGIES).toString()
        val amaService = VendorBleSignatures.fromShort(VendorBleSignatures.UUID16_AMAZON_AMA).toString()
        return TestScenarioData(
            wifiNetworks = listOf(
                // Genetec AutoVu ALPR hotspot
                MockWifiNetwork(
                    ssid = "AutoVu-SharpV-${generateHexString(4)}",
                    bssid = generateRandomMac("0C:BF:15"),  // Genetec Inc. IEEE OUI
                    rssi = -62,
                    frequency = 2437,
                    capabilities = "[WPA2-PSK-CCMP][ESS]",
                    deviceType = DeviceType.LICENSE_PLATE_READER
                ),
                // Hikvision camera in AP / setup mode (matched by OUI)
                MockWifiNetwork(
                    ssid = "",
                    bssid = generateRandomMac("BC:AD:28"),  // Hangzhou Hikvision IEEE OUI
                    rssi = -70,
                    frequency = 2412,
                    capabilities = "[WPA2-PSK-CCMP][ESS]",
                    isHidden = true,
                    deviceType = DeviceType.CCTV_CAMERA
                )
            ),
            bleDevices = listOf(
                // Ray-Ban Meta: Luxottica company ID + Meta service UUID, no name
                MockBleDevice(
                    name = null,
                    macAddress = generateRandomMac(),
                    rssi = -58,
                    serviceUuids = listOf(metaService),
                    manufacturerId = VendorBleSignatures.COMPANY_LUXOTTICA,
                    manufacturerData = byteArrayOf(0x01, 0x00, Random.nextInt(256).toByte()),
                    deviceType = DeviceType.SMART_GLASSES
                ),
                // Snap Spectacles by name
                MockBleDevice(
                    name = "Spectacles ${generateHexString(4)}",
                    macAddress = generateRandomMac(),
                    rssi = -66,
                    serviceUuids = emptyList(),
                    manufacturerId = VendorBleSignatures.COMPANY_SNAPCHAT,
                    manufacturerData = byteArrayOf(0x00),
                    deviceType = DeviceType.SMART_GLASSES
                ),
                // Amazon Sidewalk endpoint (sdk-sidewalk advertising layout, app ID 0x21)
                MockBleDevice(
                    name = null,
                    macAddress = generateRandomMac(),
                    rssi = -75,
                    serviceUuids = listOf(amaService),
                    manufacturerId = VendorBleSignatures.COMPANY_AMAZON,
                    manufacturerData = byteArrayOf(0x21, 0x13, 0x80.toByte(), 0xA0.toByte(), 0x01, 0x02, 0x03, 0x04),
                    deviceType = DeviceType.AMAZON_SIDEWALK
                )
            )
        )
    }

    /**
     * Creates mock data for the TPMS vehicle tail scenario: a 75 minute drive on which the
     * user's own four sensors are heard throughout, several cars pass once, and one foreign
     * sensor turns up at three places and then again after a 50 minute gap.
     */
    private fun createTpmsVehicleTailData(): TestScenarioData {
        fun frame(id: String, minute: Int, meters: Int, rssi: Int, own: Boolean = false, bar: Double = 2.3) =
            MockTpmsFrame(
                protocolName = "Schrader GG4",
                decoderText = "Schrader GG4\r\nId:0x$id\r\nTemp:24 C Bar:$bar",
                frequencyHz = 433_920_000L,
                rssi = rssi,
                minutesIntoDrive = minute,
                metersAlongRoute = meters,
                ownVehicle = own
            )

        val own = listOf("0A11C0DE", "0A11C0DF", "0A11C0E0", "0A11C0E1")
        val tail = "5E7A11C3"
        return TestScenarioData(
            tpmsFrames = listOf(
                frame(own[0], 0, 0, -48, own = true),
                frame(own[1], 1, 300, -50, own = true),
                frame(tail, 2, 900, -74, bar = 2.6),
                frame("71C4D210", 4, 2_000, -80),              // passing car
                frame(own[2], 6, 3_500, -49, own = true),
                frame(tail, 9, 5_000, -77, bar = 2.6),
                frame("2B90F3A7", 11, 6_500, -83),             // passing car
                frame(own[3], 13, 8_000, -51, own = true),
                frame(tail, 17, 10_500, -72, bar = 2.6),       // third place: following
                frame("9D03E5B8", 20, 12_000, -85),            // passing car
                frame(own[0], 60, 13_000, -48, own = true),
                frame(tail, 72, 16_000, -70, bar = 2.6)        // again after 55 minutes apart
            )
        )
    }

    // ==================== Helper Methods ====================

    private fun generateRandomMac(prefix: String? = null): String {
        val bytes = if (prefix != null) {
            val prefixBytes = prefix.split(":").map { it.toInt(16) }
            prefixBytes + (0 until (6 - prefixBytes.size)).map { Random.nextInt(256) }
        } else {
            (0 until 6).map { Random.nextInt(256) }
        }
        return bytes.joinToString(":") { it.toString(16).padStart(2, '0').uppercase() }
    }

    private fun generateAppleMac(): String {
        val prefixes = listOf("AC:BC:32", "BC:52:B7", "DC:A9:04", "F0:18:98")
        return generateRandomMac(prefixes.random())
    }

    private fun generateHexString(length: Int): String {
        return (0 until length).map {
            "0123456789ABCDEF"[Random.nextInt(16)]
        }.joinToString("")
    }

    private fun generateAirTagManufacturerData(): ByteArray {
        // Simplified AirTag manufacturer data structure
        return byteArrayOf(
            0x12, 0x19,  // AirTag identifier
            Random.nextInt(256).toByte(),
            Random.nextInt(256).toByte(),
            Random.nextInt(256).toByte(),
            Random.nextInt(256).toByte()
        )
    }

    // Signal values above are the scenario's exact base values. Per-emission jitter is applied
    // by the mock scanners (SignalVariation) when TestModeConfig.simulateSignalVariation is on.
}
