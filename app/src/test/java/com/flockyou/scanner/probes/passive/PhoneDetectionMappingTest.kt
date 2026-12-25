package com.flockyou.scanner.probes.passive

import com.flockyou.data.BlePattern
import com.flockyou.data.WifiPattern
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionAddress
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.MatchedPatterns
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.remoteid.RemoteIdSnapshot
import com.flockyou.scanner.probes.passive.PhoneDetectionMapping.BLUE_CANARY
import com.flockyou.scanner.probes.passive.PhoneDetectionMapping.DRONE_ID
import com.flockyou.scanner.probes.passive.PhoneDetectionMapping.MDT_PROFILER
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneDetectionMappingTest {

    private fun detection(
        protocol: DetectionProtocol = DetectionProtocol.BLUETOOTH_LE,
        method: DetectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        type: DeviceType = DeviceType.BODY_CAMERA,
        name: String? = "Axon Body 3",
        mac: String? = "00:25:DF:11:22:33",
        rssi: Int = -61,
        strength: SignalStrength = SignalStrength.GOOD,
        patterns: String? = null,
        rawData: String? = null,
        seen: Int = 1,
        lastSeen: Long = 2_000,
        manufacturer: String? = null
    ) = Detection(
        id = "id-$lastSeen-$type-$method",
        timestamp = 1_000,
        protocol = protocol,
        detectionMethod = method,
        deviceType = type,
        deviceName = name,
        macAddress = mac,
        rssi = rssi,
        signalStrength = strength,
        latitude = 1.5,
        longitude = 2.5,
        threatLevel = ThreatLevel.HIGH,
        threatScore = 80,
        manufacturer = manufacturer,
        matchedPatterns = patterns,
        rawData = rawData,
        seenCount = seen,
        lastSeenTimestamp = lastSeen
    )

    private val probeRow = detection(
        protocol = DetectionProtocol.WIFI,
        method = DetectionMethod.WIFI_PROBE_REQUEST_MATCH,
        type = DeviceType.UNKNOWN_SURVEILLANCE,
        name = "Device looking for a Police Vehicle network",
        mac = DetectionAddress.PROBE_ROW_PREFIX + "POLICE_VEHICLE",
        rssi = 0,
        strength = SignalStrength.UNKNOWN,
        patterns = MatchedPatterns.toJson(
            listOf(
                "A nearby device asked by name for a network that matches a Police Vehicle signature. It is a client",
                "Network names asked for: \"UNIT 12\"",
                "Signature: Police vehicle hotspot",
                "Devices asking in the last capture window: 2",
                "The address of the asking device is not stored",
                "Seen directly in raw WiFi frames"
            )
        ),
        seen = 4
    )

    private val droneRow = detection(
        method = DetectionMethod.DRONE_REMOTE_ID,
        type = DeviceType.DRONE,
        name = "Drone 1581F4XYZ",
        mac = "AA:BB:CC:DD:EE:FF",
        rawData = RemoteIdSnapshot(
            uasId = "1581F4XYZ",
            droneLatitude = 52.5,
            droneLongitude = 13.4,
            operatorLatitude = 52.51,
            operatorLongitude = 13.41,
            operatorId = "OP\u0000-1"
        ).toRawData()
    )

    // ---- predicates ----

    @Test
    fun `blue canary takes Bluetooth body camera, Axon and Motorola Solutions rows only`() {
        assertTrue(PhoneDetectionMapping.matches(BLUE_CANARY, detection(type = DeviceType.BODY_CAMERA)))
        assertTrue(PhoneDetectionMapping.matches(BLUE_CANARY, detection(type = DeviceType.AXON_POLICE_TECH)))
        assertTrue(PhoneDetectionMapping.matches(BLUE_CANARY, detection(type = DeviceType.MOTOROLA_POLICE_TECH)))
        // The same types heard as a WiFi hotspot are not Bluetooth detections
        assertFalse(PhoneDetectionMapping.matches(BLUE_CANARY, detection(protocol = DetectionProtocol.WIFI)))
        assertFalse(PhoneDetectionMapping.matches(BLUE_CANARY, detection(type = DeviceType.POLICE_RADIO)))
        assertFalse(PhoneDetectionMapping.matches(BLUE_CANARY, detection(type = DeviceType.AIRTAG)))
        assertFalse(PhoneDetectionMapping.matches(BLUE_CANARY, droneRow))
        assertFalse(PhoneDetectionMapping.matches(BLUE_CANARY, probeRow))
    }

    @Test
    fun `mdt profiler takes probe-request matches only`() {
        assertTrue(PhoneDetectionMapping.matches(MDT_PROFILER, probeRow))
        // A Flock camera heard as a station is stored under PROBE_REQUEST: not a probed name
        assertFalse(
            PhoneDetectionMapping.matches(
                MDT_PROFILER,
                probeRow.copy(detectionMethod = DetectionMethod.PROBE_REQUEST, deviceType = DeviceType.FLOCK_SAFETY_CAMERA)
            )
        )
        assertFalse(PhoneDetectionMapping.matches(MDT_PROFILER, probeRow.copy(detectionMethod = DetectionMethod.SSID_PATTERN)))
        assertFalse(PhoneDetectionMapping.matches(MDT_PROFILER, detection()))
    }

    @Test
    fun `drone id takes Remote ID rows including the flight patterns, not other drone detections`() {
        for (method in listOf(
            DetectionMethod.DRONE_REMOTE_ID, DetectionMethod.DRONE_INTERCEPT,
            DetectionMethod.DRONE_CIRCLING, DetectionMethod.DRONE_FOLLOWING
        )) {
            assertTrue(method.name, PhoneDetectionMapping.matches(DRONE_ID, droneRow.copy(detectionMethod = method)))
            assertTrue(method.name, method in PhoneDetectionMapping.REMOTE_ID_METHODS)
        }
        assertTrue(PhoneDetectionMapping.matches(DRONE_ID, droneRow.copy(protocol = DetectionProtocol.WIFI)))
        // A drone guessed from its WiFi name or RF is not a Remote ID broadcast
        assertFalse(PhoneDetectionMapping.matches(DRONE_ID, droneRow.copy(detectionMethod = DetectionMethod.RF_DRONE)))
        assertFalse(PhoneDetectionMapping.matches(DRONE_ID, droneRow.copy(detectionMethod = DetectionMethod.SSID_PATTERN)))
        assertFalse(PhoneDetectionMapping.matches(DRONE_ID, detection()))
    }

    @Test
    fun `an unknown probe matches nothing`() {
        assertFalse(PhoneDetectionMapping.matches("tpms_listener", detection()))
        assertTrue(PhoneDetectionMapping.toHits("tpms_listener", listOf(detection(), droneRow, probeRow), 10).isEmpty())
    }

    // ---- hits ----

    @Test
    fun `hits are filtered, newest first and bounded`() {
        val rows = listOf(
            detection(lastSeen = 10_000, name = "old"),
            droneRow,
            detection(lastSeen = 30_000, name = "new"),
            probeRow,
            detection(lastSeen = 20_000, name = "middle")
        )
        assertEquals(listOf("new", "middle", "old"), PhoneDetectionMapping.toHits(BLUE_CANARY, rows, 10).map { it.title })
        assertEquals(listOf("new", "middle"), PhoneDetectionMapping.toHits(BLUE_CANARY, rows, 2).map { it.title })
    }

    @Test
    fun `a body camera hit carries name, address, signal, position and no recording claim`() {
        val hit = PhoneDetectionMapping.toHit(
            BLUE_CANARY, detection(type = DeviceType.AXON_POLICE_TECH, manufacturer = "Axon Enterprise", seen = 3)
        )
        assertEquals(BLUE_CANARY, hit.probeId)
        assertEquals("Axon Body 3", hit.title)
        assertEquals(2_000L, hit.timestampMs)
        assertEquals("00:25:DF:11:22:33", hit.identifier)
        assertEquals(-61, hit.rssi)
        assertEquals(1.5, hit.latitude!!, 0.0)
        assertEquals(2.5, hit.longitude!!, 0.0)
        assertTrue(hit.detail.contains("Axon Police Tech (Axon Enterprise)"))
        assertTrue(hit.detail.contains("Seen 3 times."))
        assertTrue(hit.detail.contains("Threat level HIGH (score 80)"))
        assertFalse(hit.detail.contains("recording", ignoreCase = true))
    }

    @Test
    fun `a nameless row is titled by its type and a Motorola row says it may be a radio`() {
        val hit = PhoneDetectionMapping.toHit(
            BLUE_CANARY, detection(type = DeviceType.MOTOROLA_POLICE_TECH, name = null)
        )
        assertEquals("Motorola Solutions Device", hit.title)
        assertTrue(hit.detail.contains("may be a radio"))
        assertTrue(hit.detail.contains("Seen once."))
    }

    @Test
    fun `the first-seen time is used when the last-seen time is older`() {
        assertEquals(1_000L, PhoneDetectionMapping.toHit(BLUE_CANARY, detection(lastSeen = 5)).timestampMs)
    }

    @Test
    fun `a probe match shows the asked names and count, never an address or a fake signal`() {
        val hit = PhoneDetectionMapping.toHit(MDT_PROFILER, probeRow)
        assertEquals("Device looking for a Police Vehicle network", hit.title)
        assertNull(hit.identifier)
        assertNull(hit.rssi)
        assertEquals(
            listOf(
                "Network names asked for: \"UNIT 12\"",
                "Signature: Police vehicle hotspot",
                "Devices asking in the last capture window: 2",
                "Seen 4 times.",
                "The address of the asking device is not stored."
            ),
            hit.detail.split("\n")
        )
    }

    @Test
    fun `a drone hit shows the reported positions and uses the UAS id`() {
        val hit = PhoneDetectionMapping.toHit(DRONE_ID, droneRow)
        assertEquals("Drone 1581F4XYZ", hit.title)
        assertEquals("1581F4XYZ", hit.identifier)
        assertEquals(-61, hit.rssi)
        assertTrue(hit.detail, hit.detail.contains("Drone position: 52.50000, 13.40000"))
        assertTrue(hit.detail.contains("Operator position: 52.51000, 13.41000"))
        // Control characters of the operator's own text are removed
        assertTrue(hit.detail.contains("Operator ID: OP-1"))
        assertFalse(hit.detail.contains("Source:"))
        assertFalse(hit.detail.contains("Drone Remote ID\n"))
    }

    @Test
    fun `a flight pattern row names the pattern and a row without snapshot falls back to its patterns`() {
        val circling = PhoneDetectionMapping.toHit(DRONE_ID, droneRow.copy(detectionMethod = DetectionMethod.DRONE_CIRCLING))
        assertEquals(DetectionMethod.DRONE_CIRCLING.displayName, circling.detail.split("\n").first())

        val bare = PhoneDetectionMapping.toHit(
            DRONE_ID,
            droneRow.copy(rawData = "garbage", deviceName = null, signalStrength = SignalStrength.UNKNOWN, rssi = -100,
                matchedPatterns = MatchedPatterns.toJson(listOf("ASTM F3411 Remote ID broadcast")))
        )
        assertEquals("Drone (Remote ID)", bare.title)
        assertEquals("AA:BB:CC:DD:EE:FF", bare.identifier)
        assertNull(bare.rssi)
        assertEquals("ASTM F3411 Remote ID broadcast\nSeen once.", bare.detail)
    }

    @Test
    fun `test-mode rows are marked`() {
        val hit = PhoneDetectionMapping.toHit(BLUE_CANARY, detection(patterns = "[TEST_MODE] Axon"))
        assertEquals("[Test data] Axon Body 3", hit.title)
    }

    @Test
    fun `clean strips control and format characters and caps the length`() {
        assertEquals("ab", PhoneDetectionMapping.clean(" a\u0007‎b\n"))
        assertNull(PhoneDetectionMapping.clean("\u0000 "))
        assertNull(PhoneDetectionMapping.clean(null))
        assertEquals(PhoneDetectionMapping.MAX_NAME_CHARS, PhoneDetectionMapping.clean("x".repeat(500))!!.length)
    }

    // ---- state ----

    private val allOn = PhoneDetectionMapping.ScannerInputs(
        scanning = true,
        bleEnabled = true,
        wifiEnabled = true,
        enabledBlePatterns = BlePattern.values().toSet(),
        enabledWifiPatterns = WifiPattern.values().toSet(),
        monitorModeAvailable = true,
        monitorModeSwitchedOn = true,
        snifferBoardSupported = true,
        snifferBoardWifiSwitchedOn = true,
        sdkInt = 34
    )

    private fun off(probeId: String, s: PhoneDetectionMapping.ScannerInputs): String =
        (PhoneDetectionMapping.status(probeId, s) as PhoneSourceStatus.ScannerOff).reason

    @Test
    fun `everything on is ScannerOn for all three and an unknown probe is unavailable`() {
        for (id in listOf(BLUE_CANARY, MDT_PROFILER, DRONE_ID)) {
            assertEquals(id, PhoneSourceStatus.ScannerOn, PhoneDetectionMapping.status(id, allOn))
        }
        assertTrue(PhoneDetectionMapping.status("the_chirper", allOn) is PhoneSourceStatus.Unavailable)
    }

    @Test
    fun `a stopped scanner is off for all three`() {
        for (id in listOf(BLUE_CANARY, MDT_PROFILER, DRONE_ID)) {
            assertEquals(id, PhoneDetectionMapping.SCANNING_OFF, off(id, allOn.copy(scanning = false)))
        }
    }

    @Test
    fun `blue canary follows the Bluetooth switch only`() {
        assertEquals(PhoneDetectionMapping.BLE_OFF, off(BLUE_CANARY, allOn.copy(bleEnabled = false)))
        assertEquals(
            PhoneSourceStatus.ScannerOn,
            PhoneDetectionMapping.status(BLUE_CANARY, allOn.copy(wifiEnabled = false, monitorModeAvailable = false))
        )
    }

    @Test
    fun `mdt profiler is unavailable on a build that can never capture raw frames`() {
        val s = allOn.copy(monitorModeAvailable = false, snifferBoardSupported = false)
        assertEquals(
            PhoneSourceStatus.Unavailable(PhoneDetectionMapping.NO_RAW_FRAMES_IN_BUILD),
            PhoneDetectionMapping.status(MDT_PROFILER, s)
        )
        // Also when the scanner is stopped: starting it would change nothing
        assertTrue(PhoneDetectionMapping.status(MDT_PROFILER, s.copy(scanning = false)) is PhoneSourceStatus.Unavailable)
    }

    @Test
    fun `mdt profiler needs WiFi, its pattern and one raw-frame source switched on`() {
        assertEquals(PhoneDetectionMapping.WIFI_OFF, off(MDT_PROFILER, allOn.copy(wifiEnabled = false)))
        assertEquals(
            PhoneDetectionMapping.PROBE_PATTERN_OFF,
            off(MDT_PROFILER, allOn.copy(enabledWifiPatterns = allOn.enabledWifiPatterns - WifiPattern.PROBE_REQUEST_MATCH))
        )
        // Either source is enough
        assertEquals(PhoneSourceStatus.ScannerOn, PhoneDetectionMapping.status(MDT_PROFILER, allOn.copy(monitorModeSwitchedOn = false)))
        assertEquals(PhoneSourceStatus.ScannerOn, PhoneDetectionMapping.status(MDT_PROFILER, allOn.copy(snifferBoardWifiSwitchedOn = false)))
        // Neither: says which switch, depending on what the image has
        val none = allOn.copy(monitorModeSwitchedOn = false, snifferBoardWifiSwitchedOn = false)
        assertEquals(PhoneDetectionMapping.RAW_CAPTURE_OFF, off(MDT_PROFILER, none))
        assertEquals(PhoneDetectionMapping.NEEDS_SNIFFER_BOARD, off(MDT_PROFILER, none.copy(monitorModeAvailable = false)))
        // The monitor switch left on does not count on an image without the daemon
        assertEquals(
            PhoneDetectionMapping.NEEDS_SNIFFER_BOARD,
            off(MDT_PROFILER, allOn.copy(monitorModeAvailable = false, snifferBoardWifiSwitchedOn = false))
        )
        // Nor does the board switch on a build without board support
        assertEquals(
            PhoneDetectionMapping.RAW_CAPTURE_OFF,
            off(MDT_PROFILER, allOn.copy(snifferBoardSupported = false, monitorModeSwitchedOn = false))
        )
    }

    @Test
    fun `drone id needs one Remote ID receiver`() {
        val noBle = allOn.copy(bleEnabled = false)
        assertEquals(PhoneSourceStatus.ScannerOn, PhoneDetectionMapping.status(DRONE_ID, noBle))
        assertEquals(PhoneSourceStatus.ScannerOn, PhoneDetectionMapping.status(DRONE_ID, allOn.copy(wifiEnabled = false)))
        assertEquals(PhoneDetectionMapping.REMOTE_ID_OFF, off(DRONE_ID, noBle.copy(wifiEnabled = false)))
        assertEquals(
            PhoneDetectionMapping.REMOTE_ID_OFF,
            off(
                DRONE_ID,
                allOn.copy(
                    enabledBlePatterns = allOn.enabledBlePatterns - BlePattern.DRONE_REMOTE_ID,
                    enabledWifiPatterns = allOn.enabledWifiPatterns - WifiPattern.DRONE_REMOTE_ID - WifiPattern.DRONE_REMOTE_ID_NAN
                )
            )
        )
        // WiFi beacons carry Remote ID to apps from Android 11 only; WiFi Aware still counts
        val wifiBeaconOnly = noBle.copy(enabledWifiPatterns = setOf(WifiPattern.DRONE_REMOTE_ID))
        assertEquals(PhoneSourceStatus.ScannerOn, PhoneDetectionMapping.status(DRONE_ID, wifiBeaconOnly.copy(sdkInt = 30)))
        assertEquals(PhoneDetectionMapping.REMOTE_ID_OFF, off(DRONE_ID, wifiBeaconOnly.copy(sdkInt = 29)))
        assertEquals(
            PhoneSourceStatus.ScannerOn,
            PhoneDetectionMapping.status(DRONE_ID, noBle.copy(sdkInt = 29, enabledWifiPatterns = setOf(WifiPattern.DRONE_REMOTE_ID_NAN)))
        )
    }
}
