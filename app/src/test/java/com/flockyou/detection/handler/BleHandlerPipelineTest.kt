package com.flockyou.detection.handler

import android.content.Context
import android.util.Log
import com.flockyou.data.BleThresholds
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.detection.framework.TrackerFollowingLedger
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

/**
 * The handler's own pipeline through [BleDetectionHandler.handleDetection]: signal threshold,
 * per-address rate limit, check order, Axon burst gating, Tile UUIDs, tracker signal rules and
 * the stale-fix rule. Addresses are made up.
 */
class BleHandlerPipelineTest {

    private lateinit var handler: BleDetectionHandler
    private var now = 1_700_000_000_000L
    private val min = 60_000L

    private val tileUuid = UUID.fromString("0000FEED-0000-1000-8000-00805F9B34FB")
    private val nordic = mapOf(DetectionConstants.Ble.MANUFACTURER_ID_NORDIC to "0102030405")
    private val apple = mapOf(DetectionConstants.Ble.MANUFACTURER_ID_APPLE to "1005031C6A7B8C")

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
        name: String? = null,
        rssi: Int = -60,
        uuids: List<UUID> = emptyList(),
        manufacturerData: Map<Int, String> = emptyMap(),
        rate: Float = 1f,
        place: Int? = 0,
        locationAgeMs: Long? = null,
        lastMotionAtMs: Long? = null
    ) = BleDetectionContext(
        macAddress = mac,
        deviceName = name,
        rssi = rssi,
        serviceUuids = uuids,
        manufacturerData = manufacturerData,
        advertisingRate = rate,
        timestamp = now,
        latitude = place?.let { 10.0 + it * 0.01 },
        longitude = place?.let { 20.0 },
        lastMotionAtMs = lastMotionAtMs,
        locationAgeMs = locationAgeMs
    )

    private fun noRateLimit() = handler.updateConfig(BleDetectionHandler.BleHandlerConfig(rateLimitMs = 0))

    // ---- threshold and rate limit ----

    @Test
    fun `an advert below the signal threshold is ignored`() {
        assertNull(handler.handleDetection(advert("D8:00:00:00:00:01", uuids = listOf(tileUuid), rssi = -95)))
        assertNotNull(handler.handleDetection(advert("D8:00:00:00:00:01", uuids = listOf(tileUuid), rssi = -85)))
    }

    @Test
    fun `the minimum signal slider moves the threshold`() {
        val defaults = BleThresholds()
        handler.applyThresholds(defaults.copy(minRssiForAlert = defaults.minRssiForAlert + 20))
        assertNull(handler.handleDetection(advert("D8:00:00:00:00:02", uuids = listOf(tileUuid), rssi = -85)))
        handler.applyThresholds(defaults)
        assertNotNull(handler.handleDetection(advert("D8:00:00:00:00:02", uuids = listOf(tileUuid), rssi = -85)))
    }

    @Test
    fun `one address is reported once per rate limit period`() {
        val mac = "D8:00:00:00:00:03"
        assertNotNull(handler.handleDetection(advert(mac, uuids = listOf(tileUuid))))
        now += 5_000L
        assertNull(handler.handleDetection(advert(mac, uuids = listOf(tileUuid))))
        assertEquals(1, handler.rateLimitedAddressCount)
        // Another address is not held back by the first one's rate limit. (At a signal close to
        // the first one's it could be that address rotated, and is held until the first one's
        // silence is confirmed - TrackerRows.holdsForHandover - so a clearly different signal.)
        assertNotNull(handler.handleDetection(advert("D8:00:00:00:00:04", uuids = listOf(tileUuid), rssi = -80)))
        now += DetectionConstants.Common.DETECTION_RATE_LIMIT_MS
        assertNotNull(handler.handleDetection(advert(mac, uuids = listOf(tileUuid))))
    }

    @Test
    fun `an advert that matches nothing is not reported and not rate limited`() {
        assertNull(handler.handleDetection(advert("D8:00:00:00:00:05", name = "Kitchen speaker")))
        assertEquals(0, handler.rateLimitedAddressCount)
    }

    @Test
    fun `clearing the history forgets rate limits and the ledger`() {
        handler.handleDetection(advert("D8:00:00:00:00:06", uuids = listOf(tileUuid)))
        handler.clearHistory()
        assertEquals(0, handler.rateLimitedAddressCount)
        assertNull(handler.trackerLedger.summary("D8:00:00:00:00:06"))
    }

    // ---- Tile member UUIDs ----

    @Test
    fun `each of the three Tile member UUIDs is a Tile tracker`() {
        assertEquals(3, BleDetectionHandler.TILE_SERVICE_UUIDS.size)
        listOf("FEED", "FEEC", "FD84").forEachIndexed { i, short ->
            val uuid = UUID.fromString("0000$short-0000-1000-8000-00805F9B34FB")
            val result = handler.handleDetection(advert("D8:00:00:00:01:0$i", uuids = listOf(uuid)))
            assertEquals(short, DeviceType.TILE_TRACKER, result?.detection?.deviceType)
            assertEquals(short, DetectionMethod.TILE_DETECTED, result?.detection?.detectionMethod)
        }
    }

    // ---- Axon advertising burst ----

    @Test
    fun `a burst from a nameless Nordic chip is an unconfirmed medium finding not a critical one`() {
        val result = handler.handleDetection(advert("D8:00:00:00:02:01", manufacturerData = nordic, rate = 25f))!!
        assertEquals(DetectionMethod.AXON_SIGNAL_ACTIVATION, result.detection.detectionMethod)
        assertEquals(DeviceType.AXON_POLICE_TECH, result.detection.deviceType)
        assertEquals(AxonSpikeEvidence.UNCONFIRMED_SCORE, result.detection.threatScore)
        assertEquals(ThreatLevel.MEDIUM, result.detection.threatLevel)
        assertTrue(result.detection.deviceName!!.contains("unconfirmed"))
        assertTrue(result.detection.matchedPatterns!!.contains("UNCONFIRMED"))
        assertFalse(result.detection.manufacturer!!.contains("Axon"))
    }

    @Test
    fun `0xFD83 belongs to another company and is not a Tile`() {
        // Bluetooth SIG member UUIDs: 0xFD83 is iNFORM Technology GmbH
        val uuid = UUID.fromString("0000FD83-0000-1000-8000-00805F9B34FB")
        assertNull(handler.handleDetection(advert("D8:00:00:00:01:09", uuids = listOf(uuid))))
    }

    @Test
    fun `a burst from a device named Axon is confirmed and critical`() {
        val result = handler.handleDetection(
            advert("D8:00:00:00:02:02", name = "Axon Body 3 X81234567", manufacturerData = nordic, rate = 25f)
        )!!
        assertEquals(DetectionMethod.AXON_SIGNAL_ACTIVATION, result.detection.detectionMethod)
        assertTrue("score ${result.detection.threatScore}", result.detection.threatScore >= 95)
        assertEquals(ThreatLevel.CRITICAL, result.detection.threatLevel)
        assertEquals("Axon Enterprise", result.detection.manufacturer)
    }

    @Test
    fun `a burst from an address in the Axon block is confirmed without a name`() {
        val result = handler.handleDetection(advert("00:25:DF:00:00:01", manufacturerData = apple, rate = 25f))!!
        assertEquals(DetectionMethod.AXON_SIGNAL_ACTIVATION, result.detection.detectionMethod)
        assertEquals(ThreatLevel.CRITICAL, result.detection.threatLevel)
    }

    @Test
    fun `a rate below the spike threshold is no activation`() {
        val result = handler.handleDetection(advert("D8:00:00:00:02:03", manufacturerData = nordic, rate = 19f))
        assertNull(result)
    }

    @Test
    fun `a burst from a consumer sensor or from a nameless Apple device is no activation`() {
        val sensor = handler.handleDetection(
            advert("D8:00:00:00:02:04", name = "Temp Sensor 12", manufacturerData = nordic, rate = 30f)
        )
        assertNotEquals(DetectionMethod.AXON_SIGNAL_ACTIVATION, sensor?.detection?.detectionMethod)
        val phone = handler.handleDetection(advert("D8:00:00:00:02:05", manufacturerData = apple, rate = 30f))
        assertNotEquals(DetectionMethod.AXON_SIGNAL_ACTIVATION, phone?.detection?.detectionMethod)
        assertTrue(handler.axonActivations.isEmpty())
    }

    @Test
    fun `an unconfirmed burst does not hide what the device is identified as`() {
        val result = handler.handleDetection(
            advert("D8:00:00:00:02:06", uuids = listOf(tileUuid), manufacturerData = nordic, rate = 25f)
        )!!
        assertEquals(DeviceType.TILE_TRACKER, result.detection.deviceType)
    }

    @Test
    fun `the activation history counts earlier bursts of the same unit`() {
        noRateLimit()
        val mac = "00:25:DF:00:00:02"
        handler.handleDetection(advert(mac, manufacturerData = nordic, rate = 25f, place = null))
        now += min
        val second = handler.handleDetection(advert(mac, manufacturerData = nordic, rate = 25f, place = null))!!
        assertTrue(second.detection.matchedPatterns!!.contains("2 activations in past 24h"))
        assertEquals(2, handler.axonActivations[mac]?.size)
    }

    // ---- tracker signal rules ----

    @Test
    fun `a tracker with a strong signal that varies as a carried tag does is a possession signal`() {
        noRateLimit()
        val mac = "D8:00:00:00:03:01"
        // Spread of about 4.5 dB: over the old limit of 10 dB^2, inside the new one
        val first = handler.handleDetection(advert(mac, uuids = listOf(tileUuid), rssi = -50))!!
        assertFalse(first.detection.matchedPatterns!!.contains("may be in your possession"))
        now += 30_000L
        handler.handleDetection(advert(mac, uuids = listOf(tileUuid), rssi = -56))
        now += 30_000L
        val third = handler.handleDetection(advert(mac, uuids = listOf(tileUuid), rssi = -45))!!
        assertTrue(third.detection.matchedPatterns!!.contains("may be in your possession"))
        // One possession line: the "PROXIMITY: ..." repetition of it is gone
        assertFalse(third.detection.matchedPatterns!!.contains("PROXIMITY"))
        assertTrue(handler.analyzeTracker(advert(mac, uuids = listOf(tileUuid), rssi = -45), DeviceType.TILE_TRACKER).isPossessionSignal)
    }

    @Test
    fun `a weak tracker heard once is passing by and capped`() {
        val result = handler.handleDetection(advert("D8:00:00:00:03:02", uuids = listOf(tileUuid), rssi = -85))!!
        assertTrue("score ${result.detection.threatScore}", result.detection.threatScore <= 30)
    }

    @Test
    fun `a weak tracker seen at a second place is no longer passing by`() {
        noRateLimit()
        val mac = "D8:00:00:00:03:03"
        handler.handleDetection(advert(mac, uuids = listOf(tileUuid), rssi = -85, place = 0))
        now += 6 * min
        val result = handler.handleDetection(advert(mac, uuids = listOf(tileUuid), rssi = -85, place = 1))!!
        assertTrue("score ${result.detection.threatScore}", result.detection.threatScore >= 55)
    }

    @Test
    fun `signal rules`() {
        assertEquals(0.0, BleTrackerSignal.variance(listOf(-50)), 0.0)
        assertEquals(4.0, BleTrackerSignal.variance(listOf(-52, -48)), 1e-9)
        // Possession needs three readings, a strong average and a spread under 6 dB
        assertFalse(BleTrackerSignal.isPossession(-50, 0.0, readings = 2, possessionRssi = -55))
        assertTrue(BleTrackerSignal.isPossession(-50, 25.0, readings = 3, possessionRssi = -55))
        assertFalse(BleTrackerSignal.isPossession(-50, 36.0, readings = 3, possessionRssi = -55))
        assertFalse(BleTrackerSignal.isPossession(-56, 4.0, readings = 3, possessionRssi = -55))
        // Passing by: one place, short, and weak or wildly varying
        assertTrue(BleTrackerSignal.isPassingBy(-80, 4.0, distinctPlaces = 1, presenceMinutes = 2))
        assertTrue(BleTrackerSignal.isPassingBy(-60, 70.0, distinctPlaces = 0, presenceMinutes = 2))
        assertFalse(BleTrackerSignal.isPassingBy(-60, 30.0, distinctPlaces = 1, presenceMinutes = 2))
        assertFalse(BleTrackerSignal.isPassingBy(-80, 70.0, distinctPlaces = 2, presenceMinutes = 2))
        assertFalse(BleTrackerSignal.isPassingBy(-80, 70.0, distinctPlaces = 1, presenceMinutes = 15))
    }

    // ---- stale position fix ----

    @Test
    fun `fix age rule`() {
        val limit = BleDetectionHandler.MAX_TRACKER_FIX_AGE_MS
        assertTrue(BleTrackerSignal.isFixUsable(null, lastMotionAt = now, now = now))
        assertTrue(BleTrackerSignal.isFixUsable(limit, lastMotionAt = now, now = now))
        // Old, and the phone moved after the fix was taken: stale
        assertFalse(BleTrackerSignal.isFixUsable(10 * min, lastMotionAt = now - min, now = now))
        // Old, but the phone has not moved since: still where the phone is
        assertTrue(BleTrackerSignal.isFixUsable(10 * min, lastMotionAt = now - 20 * min, now = now))
        // No motion sensor: used as before
        assertTrue(BleTrackerSignal.isFixUsable(10 * min, lastMotionAt = null, now = now))
    }

    @Test
    fun `a sighting with a stale fix is recorded without a place but keeps its position on the detection`() {
        val mac = "D8:00:00:00:04:01"
        val result = handler.handleDetection(
            advert(mac, uuids = listOf(tileUuid), locationAgeMs = 10 * min, lastMotionAtMs = now - min)
        )!!
        assertNotNull(result.detection.latitude)
        val record = handler.trackerLedger.records().single()
        assertNull(record.latitude)
        assertNull(record.longitude)
        assertEquals(0, handler.trackerLedger.summary(mac)!!.distinctPlaces)
    }

    @Test
    fun `a sighting with a fresh fix is recorded with its place`() {
        handler.handleDetection(
            advert("D8:00:00:00:04:02", uuids = listOf(tileUuid), locationAgeMs = 5_000L, lastMotionAtMs = now - 1_000L)
        )
        assertEquals(10.0, handler.trackerLedger.records().single().latitude!!, 1e-9)
    }

    // ---- sighting listener (persistence) ----

    @Test
    fun `every recorded tracker sighting is handed to the listener`() {
        val seen = mutableListOf<TrackerFollowingLedger.SightingRecord>()
        handler.onTrackerSightingRecorded = { seen.add(it) }
        handler.handleDetection(advert("d8:00:00:00:05:01", uuids = listOf(tileUuid), rssi = -61))
        handler.handleDetection(advert("D8:00:00:00:05:02", name = "Kitchen speaker"))

        assertEquals(1, seen.size)
        assertEquals("D8:00:00:00:05:01", seen[0].mac)
        assertEquals(DeviceType.TILE_TRACKER.name, seen[0].type)
        assertEquals(-61, seen[0].rssi)
        assertEquals(now, seen[0].timestamp)
        assertEquals(handler.trackerLedger.records(), seen)
    }

    @Test
    fun `a failing listener does not lose the detection`() {
        handler.onTrackerSightingRecorded = { throw IllegalStateException("store closed") }
        assertNotNull(handler.handleDetection(advert("D8:00:00:00:05:03", uuids = listOf(tileUuid))))
    }

    // ---- advertised name ----

    @Test
    fun `the name of the scan record wins over the cached name`() {
        assertEquals("New", BleDetectionHandler.advertisedName("New", "Old"))
        assertEquals("Old", BleDetectionHandler.advertisedName(null, "Old"))
        assertEquals("Old", BleDetectionHandler.advertisedName("  ", "Old"))
        assertNull(BleDetectionHandler.advertisedName(null, null))
    }

    // ---- Field-drive cases (made-up addresses and payloads of the same structure) ----

    @Test
    fun `a Meta Quest headset is not typed as camera glasses, an unnamed Meta advert still is`() {
        val meta = mapOf(com.flockyou.data.model.VendorBleSignatures.COMPANY_META_TECHNOLOGIES to "3132333435")
        val quest = handler.handleDetection(advert("5A:01:02:03:04:05", name = "Quest 3S", manufacturerData = meta))
        assertTrue(quest == null || quest.detection.deviceType != DeviceType.SMART_GLASSES)
        val unnamed = handler.handleDetection(
            advert("5A:01:02:03:04:06", manufacturerData = mapOf(com.flockyou.data.model.VendorBleSignatures.COMPANY_META_PLATFORMS to "800201FF14"))
        )!!.detection
        assertEquals(DeviceType.SMART_GLASSES, unnamed.deviceType)
    }

    @Test
    fun `a ten digit name on an Apple Continuity advert is not a Flock battery pack`() {
        val nearbyInfo = mapOf(DetectionConstants.Ble.MANUFACTURER_ID_APPLE to "1007111F2233445566")
        val result = handler.handleDetection(advert("4C:01:02:03:04:05", name = "0102000000", manufacturerData = nearbyInfo))
        assertTrue(result == null || result.detection.deviceType != DeviceType.FLOCK_SAFETY_CAMERA)
        // Without Apple data the bare serial is still recorded, as INFO
        val bare = handler.handleDetection(advert("4C:01:02:03:04:06", name = "2302200077"))!!.detection
        assertEquals(DeviceType.FLOCK_SAFETY_CAMERA, bare.deviceType)
        assertEquals(ThreatLevel.INFO, bare.threatLevel)
    }

    @Test
    fun `a Raven name without the Raven services is a HIGH alert`() {
        val result = handler.handleDetection(advert("5B:01:02:03:04:05", name = "Raven 9ABC000000001"))!!.detection
        assertEquals(DeviceType.RAVEN_GUNSHOT_DETECTOR, result.deviceType)
        assertEquals(ThreatLevel.HIGH, result.threatLevel)
    }

    @Test
    fun `a passing car phone key is held back, a recurring one is labelled as a vehicle`() {
        val key = mapOf(
            DetectionConstants.Ble.MANUFACTURER_ID_APPLE to "0215" + "74278BDAB64445208F0C720EAF059935" + "0000" + "1234" + "C5"
        )
        assertNull(handler.handleDetection(advert("6A:01:02:03:04:05", name = "S0123456789abcdefC", manufacturerData = key)))
        now += BeaconSightingGate.PRESENCE_MS
        val row = handler.handleDetection(advert("6A:01:02:03:04:05", name = "S0123456789abcdefC", manufacturerData = key))!!.detection
        assertEquals(DeviceType.BLUETOOTH_BEACON, row.deviceType)
        assertEquals(ThreatLevel.INFO, row.threatLevel)
        assertTrue(row.manufacturer!!.startsWith("Tesla"))
        assertTrue(row.matchedPatterns!!.contains("vehicle phone key"))
    }

    @Test
    fun `weak Flock forms do not take the place of a stronger match`() {
        val xuntong = mapOf(DetectionConstants.Ble.MANUFACTURER_ID_XUNTONG to "0102")
        // Name pattern (95) and Flock's own address block (90) win over the weak forms (60, 18)
        assertEquals(95, handler.handleDetection(advert("4C:01:02:03:05:01", name = "Flock-1234", manufacturerData = xuntong))!!.detection.threatScore)
        assertEquals(90, handler.handleDetection(advert("B4:1E:52:03:05:02", name = "2302200077"))!!.detection.threatScore)
        val alone = handler.handleDetection(advert("4C:01:02:03:05:03", manufacturerData = xuntong))!!.detection
        assertEquals(ThreatLevel.MEDIUM, alone.threatLevel)
        assertNull(alone.manufacturer)
    }

    @Test
    fun `a burst right after the unit was listed is not lost to the rate limit`() {
        val mac = "D8:00:00:00:03:01"
        val listed = handler.handleDetection(advert(mac, name = "Axon Body 3"))!!.detection
        assertEquals(DetectionMethod.BLE_DEVICE_NAME, listed.detectionMethod)
        now += 5_000L
        val burst = handler.handleDetection(advert(mac, name = "Axon Body 3", rate = 40f))?.detection
        assertEquals(DetectionMethod.AXON_SIGNAL_ACTIVATION, burst?.detectionMethod)
        // The same burst again within the period stays rate limited
        now += 1_000L
        assertNull(handler.handleDetection(advert(mac, name = "Axon Body 3", rate = 40f)))
        // An ordinary device's fast adverts are still rate limited
        handler.handleDetection(advert("D8:00:00:00:03:02", uuids = listOf(tileUuid)))
        now += 1_000L
        assertNull(handler.handleDetection(advert("D8:00:00:00:03:02", uuids = listOf(tileUuid), rate = 40f)))
    }

    @Test
    fun `one long burst is one activation`() {
        val mac = "00:25:DF:00:00:03"
        var last = handler.handleDetection(advert(mac, manufacturerData = nordic, rate = 25f))!!.detection
        repeat(14) {
            now += 30_000L
            last = handler.handleDetection(advert(mac, manufacturerData = nordic, rate = 25f))!!.detection
        }
        assertEquals(ThreatLevel.CRITICAL, last.threatLevel)
        assertFalse(last.matchedPatterns!!.contains("activations in past 24h"))
        assertFalse(last.matchedPatterns!!.contains("RECURRING"))
        // A second burst at the same place later is the second activation, and recurring
        now += 10 * min
        val later = handler.handleDetection(advert(mac, manufacturerData = nordic, rate = 25f))!!.detection
        assertTrue(later.matchedPatterns!!.contains("2 activations in past 24h"))
        assertTrue(later.matchedPatterns!!.contains("RECURRING"))
    }

    @Test
    fun `a clock set back does not silence known addresses`() {
        val mac = "D8:00:00:00:03:03"
        assertNotNull(handler.handleDetection(advert(mac, uuids = listOf(tileUuid))))
        now -= 60 * min
        assertNotNull(handler.handleDetection(advert(mac, uuids = listOf(tileUuid))))
    }

    @Test
    fun `an AirTag whose random address falls into an address block is still an AirTag`() {
        // D8:1F:65 is a body camera block, D4:11:D6 a gunshot detector one
        for (mac in listOf("D8:1F:65:00:00:01", "D4:11:D6:00:00:01")) {
            val frame = mapOf(DetectionConstants.Ble.MANUFACTURER_ID_APPLE to "121910" + "5A".repeat(24))
            val row = handler.handleDetection(advert(mac, manufacturerData = frame))!!.detection
            assertEquals(mac, DeviceType.AIRTAG, row.deviceType)
            assertNotNull(mac, handler.trackerLedger.summary(mac))
        }
        // Without a tracker frame the block still counts
        assertEquals(DeviceType.BODY_CAMERA,
            handler.handleDetection(advert("D8:1F:65:00:00:02"))!!.detection.deviceType)
    }

    @Test
    fun `a spam row carries nothing of the advert that happened to trigger it`() {
        val uuid = UUID.fromString("12345678-1234-1234-1234-123456789abc")
        val trigger = advert("D8:00:00:00:03:04").copy(
            serviceData128 = mapOf(uuid to "42574344"), isConnectable = true, advertiseFlags = 6
        )
        val analysis = BleSpamAnalysis(true, "Apple/iOS Popup", 50, 20, 5f, listOf("x"), 75)
        val raw = handler.createBleSpamDetection(
            trigger, BleSpamType.APPLE_POPUP, analysis,
            BleSpamAttribution.Attribution(null, null, -60, 20)
        ).detection.rawData!!
        assertFalse(raw.contains(uuid.toString()))
        assertFalse(raw.contains(TagAdvert.RAW_FLAGS))
        assertFalse(raw.contains(TagAdvert.RAW_CONNECTABLE))
    }
}
