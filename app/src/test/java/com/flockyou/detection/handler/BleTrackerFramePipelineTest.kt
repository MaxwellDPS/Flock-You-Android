package com.flockyou.detection.handler

import android.content.Context
import android.util.Log
import com.flockyou.data.BlePattern
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.detection.framework.TrackerFollowingLedger
import com.flockyou.service.DetectionSettingsGate
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Decoded tracker frames, beacon frames, phone-motion evidence and the trackers toggle through
 * [BleDetectionHandler.handleDetection]. Addresses and payloads are made up.
 */
class BleTrackerFramePipelineTest {

    private lateinit var handler: BleDetectionHandler
    private var now = 1_700_000_000_000L
    private val min = 60_000L
    private val key = "AB".repeat(24)

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        handler = BleDetectionHandler(mockk<Context>(relaxed = true))
        handler.trackerClock = { now }
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun advert(
        mac: String,
        rssi: Int = -70,
        apple: String? = null,
        serviceData: Map<Int, String> = emptyMap(),
        place: Int? = 0,
        lastMotionAtMs: Long? = null,
        motionMonitoredSinceMs: Long? = null
    ) = BleDetectionContext(
        macAddress = mac,
        deviceName = null,
        rssi = rssi,
        serviceUuids = emptyList(),
        manufacturerData = apple?.let { mapOf(DetectionConstants.Ble.MANUFACTURER_ID_APPLE to it) } ?: emptyMap(),
        advertisingRate = 1f,
        timestamp = now,
        latitude = place?.let { 10.0 + it * 0.01 },
        longitude = place?.let { 20.0 },
        lastMotionAtMs = lastMotionAtMs,
        serviceData16 = serviceData,
        motionMonitoredSinceMs = motionMonitoredSinceMs
    )

    // ---- Apple Find My ----

    @Test
    fun `a separated AirTag is an AirTag and ranks above a near-owner one`() {
        val separated = handler.handleDetection(advert("D8:00:00:00:10:01", apple = "121910$key"))!!.detection
        assertEquals(DeviceType.AIRTAG, separated.deviceType)
        assertEquals(DetectionMethod.AIRTAG_DETECTED, separated.detectionMethod)
        assertEquals("Apple AirTag", separated.deviceName)
        assertEquals(65, separated.threatScore)
        assertTrue(separated.matchedPatterns!!.contains("Owner state: Separated from its owner"))
        assertTrue(separated.matchedPatterns!!.contains("Battery: full"))

        val nearOwner = handler.handleDetection(advert("D8:00:00:00:10:02", apple = "12029000"))!!.detection
        assertEquals(DetectionMethod.AIRTAG_DETECTED, nearOwner.detectionMethod)
        // Heard once at -70 dBm near its owner, nothing else known: LOW until it stays 15 minutes
        // or turns up elsewhere (TrackerRows.UNASSESSED_SCORE); the separated one keeps its 65
        assertEquals(TrackerRows.UNASSESSED_SCORE, nearOwner.threatScore)
        assertTrue(nearOwner.matchedPatterns!!.contains("held at low"))
        assertTrue(nearOwner.matchedPatterns!!.contains("Owner state: Owner's device is nearby"))
        assertTrue(nearOwner.matchedPatterns!!.contains("Battery: low"))
    }

    @Test
    fun `AirPods and other Find My devices are not called AirTags`() {
        val airPods = handler.handleDetection(advert("D8:00:00:00:10:03", apple = "121930$key"))!!.detection
        assertEquals(DetectionMethod.UNKNOWN_TRACKER, airPods.detectionMethod)
        assertEquals("AirPods (Find My)", airPods.deviceName)
        assertFalse(airPods.matchedPatterns!!.contains("AirTag"))
        // Its own device type (shown as "Apple Find My Network Device", not "Apple AirTag"),
        // still a tracker of the Find My family: same toggle and quiet switch, still MEDIUM
        assertEquals(DeviceType.APPLE_FIND_MY_DEVICE, airPods.deviceType)
        assertFalse(airPods.deviceType.displayName.contains("AirTag"))
        assertEquals(BlePattern.CONSUMER_TRACKERS, DetectionSettingsGate.blePattern(airPods.deviceType))
        assertEquals(60, airPods.threatScore)
        assertEquals(ThreatLevel.MEDIUM, airPods.threatLevel)

        val appleDevice = handler.handleDetection(advert("D8:00:00:00:10:04", apple = "12020000"))!!.detection
        assertEquals(DetectionMethod.UNKNOWN_TRACKER, appleDevice.detectionMethod)
        assertEquals(DeviceType.APPLE_FIND_MY_DEVICE, appleDevice.deviceType)
        assertEquals("Apple device (Find My)", appleDevice.deviceName)
        assertEquals(TrackerRows.UNASSESSED_SCORE, appleDevice.threatScore)
        assertFalse(appleDevice.matchedPatterns!!.contains("Battery"))
    }

    @Test
    fun `a Find My frame without a status octet is reported as before`() {
        val result = handler.handleDetection(advert("D8:00:00:00:10:05", apple = "1202"))!!.detection
        assertEquals(DeviceType.AIRTAG, result.deviceType)
        assertEquals(DetectionMethod.AIRTAG_DETECTED, result.detectionMethod)
        assertEquals(TrackerRows.UNASSESSED_SCORE, result.threatScore)
        // A strong one keeps the AirTag base
        val strong = handler.handleDetection(advert("D8:00:00:00:10:15", rssi = -55, apple = "1202"))!!.detection
        assertEquals(60, strong.threatScore)
    }

    @Test
    fun `AirPods seen at three places are following like any tracker`() {
        val mac = "D8:00:00:00:10:06"
        handler.handleDetection(advert(mac, apple = "121930$key", place = 0))
        now += 6 * min
        handler.handleDetection(advert(mac, apple = "121930$key", place = 1))
        now += 6 * min
        val result = handler.handleDetection(advert(mac, apple = "121930$key", place = 2))!!.detection
        assertEquals(DetectionMethod.TRACKER_FOLLOWING, result.detectionMethod)
        assertEquals(DeviceType.APPLE_FIND_MY_DEVICE, result.deviceType)
        assertTrue(result.matchedPatterns!!.contains("Detected at 3 distinct locations"))
    }

    @Test
    fun `an AirTag that also sends the unwanted-tracking frame stays an AirTag`() {
        val mac = "D8:00:00:00:10:07"
        // Near-owner Find My frame of an AirTag plus a separated 0xFCB2 frame of the Apple network
        val both = advert(mac, apple = "12021000", serviceData = mapOf(0xFCB2 to "0100A1B2"))
        val row = handler.handleDetection(both)!!.detection
        assertEquals(DeviceType.AIRTAG, row.deviceType)
        assertEquals(DetectionMethod.AIRTAG_DETECTED, row.detectionMethod)
        assertEquals("Apple", row.manufacturer)
        // The standard frame's evidence is kept on the AirTag row: separated wins, +5
        assertTrue(row.matchedPatterns!!.contains("Unwanted-tracking advertisement: Apple Find My network - Separated from its owner"))
        assertTrue(row.matchedPatterns!!.contains("Owner state: Separated from its owner"))
        assertEquals(65, row.threatScore)
        // Recorded in the AirTag family, not as a generic tracker
        assertTrue(trackerAdvertFamily(both, DeviceType.AIRTAG).startsWith("AIRTAG|"))
        assertNotNull(handler.trackerLedger.summary(mac))
        // The quiet-AirTags switch applies to it
        assertTrue(DeviceType.AIRTAG in com.flockyou.data.QuietTrackerPolicy.quietableDeviceTypes)
    }

    @Test
    fun `a Tile or SmartTag that also sends a standard frame keeps its make`() {
        val tile = handler.handleDetection(
            advert("D8:00:00:00:10:08", serviceData = mapOf(0xFCB2 to "0200")).copy(
                manufacturerData = mapOf(DetectionConstants.Ble.MANUFACTURER_ID_TILE to "0102")
            )
        )!!.detection
        assertEquals(DeviceType.TILE_TRACKER, tile.deviceType)
        assertEquals(60, tile.threatScore)
        assertTrue(tile.matchedPatterns!!.contains("Unwanted-tracking advertisement: Google Find My Device network - Separated from its owner"))
    }

    // ---- Unwanted-tracking standard and Find My Device network ----

    @Test
    fun `a DULT advert is a tracker of its finding network`() {
        val separated = handler.handleDetection(
            advert("D8:00:00:00:11:01", serviceData = mapOf(0xFCB2 to "0200A1B2C3D4E5F6"))
        )!!.detection
        assertEquals(DeviceType.GENERIC_BLE_TRACKER, separated.deviceType)
        assertEquals(DetectionMethod.UNKNOWN_TRACKER, separated.detectionMethod)
        assertEquals(60, separated.threatScore)
        assertTrue(separated.matchedPatterns!!.contains("Finding network: Google Find My Device"))
        assertTrue(separated.matchedPatterns!!.contains("Owner state: Separated from its owner"))

        val nearOwner = handler.handleDetection(
            advert("D8:00:00:00:11:02", serviceData = mapOf(0xFCB2 to "0101"))
        )!!.detection
        assertEquals(TrackerRows.UNASSESSED_SCORE, nearOwner.threatScore)
        assertTrue(nearOwner.matchedPatterns!!.contains("Finding network: Apple Find My"))
    }

    @Test
    fun `a Find My Device network frame is a tracker and protection mode ranks higher`() {
        val normal = handler.handleDetection(
            advert("D8:00:00:00:11:03", serviceData = mapOf(0xFEAA to "40" + "11".repeat(20)))
        )!!.detection
        assertEquals(DeviceType.GENERIC_BLE_TRACKER, normal.deviceType)
        assertEquals(DetectionMethod.UNKNOWN_TRACKER, normal.detectionMethod)
        // Mode off is what a phone, earbuds or a tag sends while its owner is around: LOW
        assertEquals(40, normal.threatScore)
        assertEquals(ThreatLevel.LOW, normal.threatLevel)
        assertTrue(normal.matchedPatterns!!.contains("Unwanted tracking protection mode: off"))

        val protection = handler.handleDetection(
            advert("D8:00:00:00:11:04", serviceData = mapOf(0xFEAA to "41" + "11".repeat(32) + "00"))
        )!!.detection
        assertEquals(60, protection.threatScore)
        assertTrue(protection.matchedPatterns!!.contains("Unwanted tracking protection mode: on"))
    }

    @Test
    fun `standard-frame trackers follow the trackers toggle and the following analysis`() {
        assertEquals(BlePattern.CONSUMER_TRACKERS, DetectionSettingsGate.blePattern(DeviceType.GENERIC_BLE_TRACKER))
        val mac = "D8:00:00:00:11:05"
        val data = mapOf(0xFCB2 to "0200A1B2")
        handler.handleDetection(advert(mac, serviceData = data, place = 0))
        now += 6 * min
        handler.handleDetection(advert(mac, serviceData = data, place = 1))
        now += 6 * min
        val result = handler.handleDetection(advert(mac, serviceData = data, place = 2))!!.detection
        assertEquals(DetectionMethod.TRACKER_FOLLOWING, result.detectionMethod)
    }

    @Test
    fun `trackers of different finding networks are different advert families`() {
        val google = trackerAdvertFamily(advert("D8:00:00:00:11:06", serviceData = mapOf(0xFCB2 to "0200")), DeviceType.GENERIC_BLE_TRACKER)
        val apple = trackerAdvertFamily(advert("D8:00:00:00:11:07", serviceData = mapOf(0xFCB2 to "0100")), DeviceType.GENERIC_BLE_TRACKER)
        val fmdn = trackerAdvertFamily(
            advert("D8:00:00:00:11:08", serviceData = mapOf(0xFEAA to "40" + "11".repeat(20))), DeviceType.GENERIC_BLE_TRACKER
        )
        assertEquals(3, setOf(google, apple, fmdn).size)
    }

    // ---- Beacons ----

    @Test
    fun `iBeacon and Eddystone frames are informational beacons under the beacons toggle`() {
        val iBeaconData = "0215" + "00112233445566778899AABBCCDDEEFF" + "0001" + "0002" + "C5"
        val eddystoneData = mapOf(0xFEAA to "00EE" + "11".repeat(16))
        // A beacon is held back until it recurs (BeaconSightingGate): first sighting, nothing
        assertNull(handler.handleDetection(advert("D8:00:00:00:12:01", apple = iBeaconData)))
        assertNull(handler.handleDetection(advert("D8:00:00:00:12:02", serviceData = eddystoneData)))
        now += BeaconSightingGate.PRESENCE_MS
        val iBeacon = handler.handleDetection(
            advert("D8:00:00:00:12:01", apple = iBeaconData)
        )!!.detection
        assertEquals(DeviceType.BLUETOOTH_BEACON, iBeacon.deviceType)
        assertEquals(DetectionMethod.RETAIL_BEACON_DETECTED, iBeacon.detectionMethod)
        assertEquals(ThreatLevel.INFO, iBeacon.threatLevel)
        assertTrue(iBeacon.matchedPatterns!!.contains("Beacon ID: 00112233-4455-6677-8899-AABBCCDDEEFF major 1 minor 2"))
        assertEquals(BlePattern.BEACONS, DetectionSettingsGate.blePattern(iBeacon.deviceType))

        val eddystone = handler.handleDetection(
            advert("D8:00:00:00:12:02", serviceData = eddystoneData)
        )!!.detection
        assertEquals(DetectionMethod.RETAIL_BEACON_DETECTED, eddystone.detectionMethod)
        assertEquals("Eddystone-UID beacon", eddystone.deviceName)
        // A beacon is not recorded as a tracker
        assertNull(handler.trackerLedger.summary("D8:00:00:00:12:01"))
    }

    @Test
    fun `Eddystone telemetry alone and unknown service data are nothing`() {
        assertNull(handler.handleDetection(advert("D8:00:00:00:12:03", serviceData = mapOf(0xFEAA to "20000C80"))))
        assertNull(handler.handleDetection(advert("D8:00:00:00:12:04", serviceData = mapOf(0x180F to "64"))))
    }

    // ---- Phone motion ----

    @Test
    fun `presence next to a phone that did not move counts less than presence of unknown kind`() {
        val start = now
        val still = "D8:00:00:00:13:01"
        val unknown = "D8:00:00:00:13:02"
        var a: BleDetectionContext? = null
        var b: BleDetectionContext? = null
        repeat(8) {
            // Watched since an hour before; the sensor last fired ten minutes before the tracker appeared
            a = advert(still, apple = "12021000", lastMotionAtMs = start - 10 * min, motionMonitoredSinceMs = start - 60 * min)
            b = advert(unknown, apple = "12021000")
            handler.handleDetection(a!!)
            handler.handleDetection(b!!)
            now += 5 * min
        }
        now -= 5 * min
        val stillAnalysis = handler.analyzeTracker(a!!, DeviceType.AIRTAG)
        val unknownAnalysis = handler.analyzeTracker(b!!, DeviceType.AIRTAG)
        assertEquals(TrackerMotionEvidence.PhoneMotion.STATIONARY, stillAnalysis.phoneMotion)
        assertEquals(TrackerMotionEvidence.PhoneMotion.UNKNOWN, unknownAnalysis.phoneMotion)
        assertEquals(10, stillAnalysis.suspicionScore)
        assertEquals(25, unknownAnalysis.suspicionScore)
        assertTrue(stillAnalysis.suspicionReasons.any { it.contains("this phone has not moved") })
    }

    @Test
    fun `once the phone moves the presence counts in full`() {
        val start = now
        val mac = "D8:00:00:00:13:03"
        var last: BleDetectionContext? = null
        repeat(8) { i ->
            // The sensor fires 20 minutes in
            val motion = if (i >= 4) start + 20 * min else start - 10 * min
            last = advert(mac, apple = "12021000", lastMotionAtMs = motion, motionMonitoredSinceMs = start - 60 * min)
            handler.handleDetection(last!!)
            now += 5 * min
        }
        now -= 5 * min
        val analysis = handler.analyzeTracker(last!!, DeviceType.AIRTAG)
        assertEquals(TrackerMotionEvidence.PhoneMotion.MOVED, analysis.phoneMotion)
        assertEquals(25, analysis.suspicionScore)
    }

    @Test
    fun `a signal that stays strong while the phone moves is possession whatever its variance`() {
        val start = now
        val withMotion = "D8:00:00:00:13:04"
        val withoutSensor = "D8:00:00:00:13:05"
        var a: BleDetectionContext? = null
        var b: BleDetectionContext? = null
        listOf(-40, -60, -40).forEach { rssi ->
            a = advert(withMotion, rssi = rssi, apple = "12021000", lastMotionAtMs = now - 10_000, motionMonitoredSinceMs = start - 60 * min)
            b = advert(withoutSensor, rssi = rssi, apple = "12021000")
            handler.handleDetection(a!!)
            handler.handleDetection(b!!)
            now += 4 * min
        }
        now -= 4 * min
        val moving = handler.analyzeTracker(a!!, DeviceType.AIRTAG)
        val noSensor = handler.analyzeTracker(b!!, DeviceType.AIRTAG)
        assertTrue(moving.isPossessionSignal)
        assertFalse(moving.isPassingBy)
        // The same readings without motion data: the variance rule decides, as before
        assertFalse(noSensor.isPossessionSignal)
        assertTrue(noSensor.isPassingBy)
    }

    // ---- Trackers toggle ----

    @Test
    fun `with the trackers toggle off no sighting is recorded or handed on`() {
        val handed = mutableListOf<TrackerFollowingLedger.SightingRecord>()
        handler.onTrackerSightingRecorded = { handed.add(it) }
        handler.trackerHistoryEnabled = false
        // The detection is still produced; the settings gate is what drops it
        assertNotNull(handler.handleDetection(advert("D8:00:00:00:14:01", apple = "121910$key")))
        assertNull(handler.trackerLedger.summary("D8:00:00:00:14:01"))
        assertTrue(handed.isEmpty())

        handler.trackerHistoryEnabled = true
        assertNotNull(handler.handleDetection(advert("D8:00:00:00:14:02", apple = "121910$key")))
        assertNotNull(handler.trackerLedger.summary("D8:00:00:00:14:02"))
        assertEquals(1, handed.size)
    }

    @Test
    fun `a Chipolo tag does not take over the history of a lost Samsung phone`() {
        val phone = "D8:00:00:00:12:01"
        val chipolo = "D8:00:00:00:12:02"
        handler.handleDetection(advert(phone, serviceData = mapOf(0xFD69 to "11".repeat(13))))
        repeat(5) {
            now += 31_000L
            handler.handleDetection(advert(chipolo, serviceData = mapOf(0xFE33 to "0001")))
        }
        assertEquals(1, handler.trackerLedger.summary(chipolo)!!.addresses.size)
    }

    @Test
    fun `a Tile by service data alone is a Tile`() {
        val row = handler.handleDetection(advert("D8:00:00:00:12:03", serviceData = mapOf(0xFEED to "0200")))?.detection
        assertEquals(DeviceType.TILE_TRACKER, row?.deviceType)
    }

    @Test
    fun `a separated state is kept for a tag matched by its Tile service or its name`() {
        val separated = mapOf(0xFCB2 to "0200")
        val tileUuid = java.util.UUID.fromString("0000FEED-0000-1000-8000-00805F9B34FB")
        val byService = advert("D8:00:00:00:12:04", serviceData = separated).copy(serviceUuids = listOf(tileUuid))
        val byName = advert("D8:00:00:00:12:05", serviceData = separated).copy(deviceName = "Pebblebee Clip")
        val findMy = advert("D8:00:00:00:12:06", apple = "121920$key").copy(deviceName = "Chipolo ONE Spot")
        for (context in listOf(byService, byName, findMy)) {
            val row = handler.handleDetection(context)!!.detection
            assertTrue(row.matchedPatterns!!, row.matchedPatterns!!.contains("Owner state: Separated from its owner"))
        }
    }

    @Test
    fun `after a restart the presence term stays capped only for a short unwatched gap`() {
        val start = now
        fun analysisAfterRestart(mac: String, watchedAgainMin: Int): TrackerAnalysis {
            now = start
            var last: BleDetectionContext? = null
            for (i in 0..7) {
                now = start + i * 5 * min
                last = if (i < 4) {
                    advert(mac, apple = "12021000", lastMotionAtMs = start - 10 * min, motionMonitoredSinceMs = start - 60 * min)
                } else {
                    advert(mac, apple = "12021000", lastMotionAtMs = 0L, motionMonitoredSinceMs = start + watchedAgainMin * min)
                }
                handler.handleDetection(last)
            }
            return handler.analyzeTracker(last!!, DeviceType.AIRTAG)
        }
        val short = analysisAfterRestart("D8:00:00:00:13:06", watchedAgainMin = 16)
        assertEquals(TrackerMotionEvidence.PhoneMotion.STATIONARY_BUT_FOR_GAP, short.phoneMotion)
        assertEquals(10, short.suspicionScore)
        assertTrue(short.suspicionReasons.any { it.contains("not watched") })

        handler = BleDetectionHandler(mockk<Context>(relaxed = true)).also { it.trackerClock = { now } }
        val long = analysisAfterRestart("D8:00:00:00:13:07", watchedAgainMin = 19)
        assertEquals(TrackerMotionEvidence.PhoneMotion.UNKNOWN, long.phoneMotion)
        assertEquals(25, long.suspicionScore)
    }

    // ---- Online Apple device near a phone that lies still ----

    /** Heard every 5 minutes for 35 minutes; the row of the last sighting. */
    private fun present(
        mac: String,
        apple: String = "12020000",
        rssi: Int = -65,
        motionAt: (start: Long, i: Int) -> Long? = { start, _ -> start - 10 * min },
        place: (Int) -> Int = { 0 },
        serviceData: Map<Int, String> = emptyMap()
    ): com.flockyou.data.model.Detection {
        val start = now
        var last: BleDetectionResult? = null
        repeat(8) { i ->
            now = start + i * 5 * min
            last = handler.handleDetection(advert(
                mac, rssi = rssi, apple = apple, serviceData = serviceData, place = place(i),
                lastMotionAtMs = motionAt(start, i), motionMonitoredSinceMs = start - 60 * min
            ))
        }
        now += 60 * min
        return last!!.detection
    }

    @Test
    fun `an online Apple device near a still phone stays low after fifteen minutes`() {
        val row = present("D8:00:00:00:15:01")
        assertEquals(TrackerRows.UNASSESSED_SCORE, row.threatScore)
        assertEquals(ThreatLevel.LOW, row.threatLevel)
        assertTrue(row.matchedPatterns!!.contains(TrackerRows.ONLINE_APPLE_DEVICE_NOTE))
    }

    @Test
    fun `motion, a second place, a strong signal, an offline frame or unknown motion rate it as before`() {
        val rows = mapOf(
            "moved" to present("D8:00:00:00:15:02", motionAt = { start, i -> if (i >= 4) start + 20 * min else start - 10 * min }),
            "second place" to present("D8:00:00:00:15:03", place = { if (it < 4) 0 else 1 }),
            "strong" to present("D8:00:00:00:15:04", rssi = -50),
            "offline" to present("D8:00:00:00:15:05", apple = "121900$key"),
            "unknown motion" to present("D8:00:00:00:15:06", motionAt = { _, _ -> null }),
            "separated by the standard frame" to present("D8:00:00:00:15:07", serviceData = mapOf(0xFCB2 to "0200"))
        )
        for ((what, row) in rows) {
            assertTrue("$what: ${row.threatScore}", row.threatLevel.severity >= ThreatLevel.MEDIUM.severity)
            assertFalse(what, row.matchedPatterns!!.contains(TrackerRows.ONLINE_APPLE_DEVICE_NOTE))
        }
    }
}
