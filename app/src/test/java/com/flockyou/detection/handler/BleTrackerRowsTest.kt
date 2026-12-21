package com.flockyou.detection.handler

import android.content.Context
import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectionDeduplicator
import com.flockyou.data.repository.EphemeralDetectionRepository
import com.flockyou.data.repository.OwnDeviceMatcher
import com.flockyou.data.repository.UpsertResult
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.detection.framework.TrackerDeviceKey
import com.flockyou.detection.framework.TrackerFollowingLedger
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.runBlocking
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
 * One row per rotating tracker (ledger key), "this is mine" by key, held passer-by rows, the
 * class 0 wording and the "sat with the phone, then travelled" line. Addresses, payloads and
 * positions are made up.
 */
class BleTrackerRowsTest {

    private lateinit var handler: BleDetectionHandler
    private var now = 1_700_000_000_000L
    private val min = 60_000L
    private val step = 31_000L // just over the 30 s rate limit per address
    private val tileUuid = UUID.fromString("0000FEED-0000-1000-8000-00805F9B34FB")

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

    private fun tile(mac: String, rssi: Int = -60, place: Int = 0) = BleDetectionContext(
        macAddress = mac,
        deviceName = null,
        rssi = rssi,
        serviceUuids = listOf(tileUuid),
        manufacturerData = emptyMap(),
        advertisingRate = 1f,
        timestamp = now,
        latitude = 10.0 + place * 0.01,
        longitude = 20.0
    )

    private fun apple(mac: String, payload: String, rssi: Int = -60) = BleDetectionContext(
        macAddress = mac,
        deviceName = null,
        rssi = rssi,
        serviceUuids = emptyList(),
        manufacturerData = mapOf(DetectionConstants.Ble.MANUFACTURER_ID_APPLE to payload),
        advertisingRate = 1f,
        timestamp = now,
        latitude = 10.0,
        longitude = 20.0
    )

    // ---- one rotating device = one row ----

    @Test
    fun `a rotation chain of five addresses is one row and one alert and escalates once`() = runBlocking {
        val repo = EphemeralDetectionRepository(DetectionDeduplicator())
        val outcomes = mutableListOf<UpsertResult.Outcome>()
        // Public (not locally administered) made-up addresses: the repository throttle then keys on the address
        val macs = (0..4).map { "C0:00:00:00:01:0$it" }

        // First address: heard twice
        handler.handleDetection(tile(macs[0]))?.let { outcomes.add(repo.upsertDetectionWithResult(it.detection).outcome) }
        now += step
        handler.handleDetection(tile(macs[0]))?.let { outcomes.add(repo.upsertDetectionWithResult(it.detection).outcome) }

        for (mac in macs.drop(1)) {
            // The new address starts while the old one's silence is not confirmed yet: held
            now += step
            assertNull(handler.handleDetection(tile(mac)))
            now += step
            assertNull(handler.handleDetection(tile(mac)))
            // Old address silent for over 90 s: linked, stored under the device's key
            now += step
            val linked = handler.handleDetection(tile(mac))!!
            assertEquals(TrackerDeviceKey.of(macs[0]), linked.detection.deviceKey)
            outcomes.add(repo.upsertDetectionWithResult(linked.detection).outcome)
        }
        assertEquals(1, outcomes.count { it == UpsertResult.Outcome.NEW })
        assertEquals(0, outcomes.count { it == UpsertResult.Outcome.ESCALATED })
        val rows = repo.getAllDetectionsSnapshot()
        assertEquals(1, rows.size)
        assertEquals(macs[4], rows.single().macAddress)
        assertTrue(rows.single().previousAddresses!!.contains(macs[0]))

        // The last address goes on to two more places: following, one more alert
        now += 6 * min
        handler.handleDetection(tile(macs[4], place = 1))?.let { repo.upsertDetectionWithResult(it.detection) }
        now += 6 * min
        val following = handler.handleDetection(tile(macs[4], place = 2))!!
        assertEquals(DetectionMethod.TRACKER_FOLLOWING, following.detection.detectionMethod)
        assertEquals(UpsertResult.Outcome.ESCALATED, repo.upsertDetectionWithResult(following.detection).outcome)
        assertEquals(1, repo.getAllDetectionsSnapshot().size)
    }

    @Test
    fun `an ambiguous rotation is not linked and keeps separate keys`() {
        val ledger = TrackerFollowingLedger()
        val t0 = now
        fun TrackerFollowingLedger.at(mac: String, t: Long, rssi: Int = -60) =
            record(mac, "TILE_TRACKER", "test", rssi, 10.0, 20.0, t)
        ledger.at("C0:00:00:00:02:00", t0)
        ledger.at("C0:00:00:00:02:00", t0 + 30_000)
        // Two new addresses that both fit the hand-over of the silent one
        ledger.at("C0:00:00:00:02:01", t0 + 60_000)
        ledger.at("C0:00:00:00:02:02", t0 + 70_000, rssi = -61)
        ledger.at("C0:00:00:00:02:01", t0 + 150_000)
        ledger.at("C0:00:00:00:02:02", t0 + 155_000, rssi = -61)
        val keys = listOf("C0:00:00:00:02:00", "C0:00:00:00:02:01", "C0:00:00:00:02:02")
            .map { ledger.rowIdentity(it, t0 + 155_000)!!.deviceKey }
        assertEquals(3, keys.toSet().size)
    }

    @Test
    fun `an old address heard again after a link splits off with a key of its own`() {
        val ledger = TrackerFollowingLedger()
        val t0 = now
        fun TrackerFollowingLedger.at(mac: String, t: Long) = record(mac, "TILE_TRACKER", "test", -60, 10.0, 20.0, t)
        ledger.at("C0:00:00:00:03:00", t0)
        ledger.at("C0:00:00:00:03:01", t0 + 30_000)
        ledger.at("C0:00:00:00:03:01", t0 + 130_000)
        assertEquals(
            ledger.rowIdentity("C0:00:00:00:03:00", t0 + 130_000)!!.deviceKey,
            ledger.rowIdentity("C0:00:00:00:03:01", t0 + 130_000)!!.deviceKey
        )
        ledger.at("C0:00:00:00:03:00", t0 + 160_000)
        assertNotEquals(
            ledger.rowIdentity("C0:00:00:00:03:00", t0 + 160_000)!!.deviceKey,
            ledger.rowIdentity("C0:00:00:00:03:01", t0 + 160_000)!!.deviceKey
        )
    }

    // ---- "this is mine" by key ----

    private fun row(mac: String, key: String?, type: DeviceType = DeviceType.TILE_TRACKER,
                    method: DetectionMethod = DetectionMethod.TILE_DETECTED,
                    protocol: DetectionProtocol = DetectionProtocol.BLUETOOTH_LE) = Detection(
        protocol = protocol,
        detectionMethod = method,
        deviceType = type,
        macAddress = mac,
        rssi = -60,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = ThreatLevel.MEDIUM,
        threatScore = 55,
        deviceKey = key
    )

    @Test
    fun `an own device key quiets only that device`() {
        val mine = TrackerDeviceKey.of("C0:00:00:00:04:00")
        val own = setOf(OwnDeviceMatcher.key(OwnDeviceMatcher.TYPE_DEVICE_KEY, mine))
        // Its rotated address, still linked: the handler states the same key
        assertTrue(TrackerDeviceKey.isOwnByKey(row("C0:00:00:00:04:07", mine), own))
        assertTrue(TrackerDeviceKey.isOwnByKey(
            row("C0:00:00:00:04:07", mine, method = DetectionMethod.TRACKER_FOLLOWING), own))
        // Another device, or the same address after a split (new key): not quieted
        assertFalse(TrackerDeviceKey.isOwnByKey(row("C0:00:00:00:04:01", TrackerDeviceKey.of("C0:00:00:00:04:01")), own))
        assertFalse(TrackerDeviceKey.isOwnByKey(row("C0:00:00:00:04:07", null), own))
        assertFalse(TrackerDeviceKey.isOwnByKey(row("C0:00:00:00:04:07", mine), emptySet()))
        // A key of another producer, or a detection that is not about a tracker
        assertFalse(TrackerDeviceKey.isOwnByKey(row("C0:00:00:00:04:07", "other:" + mine),
            setOf(OwnDeviceMatcher.key(OwnDeviceMatcher.TYPE_DEVICE_KEY, "other:" + mine))))
        assertFalse(TrackerDeviceKey.isOwnByKey(
            row("C0:00:00:00:04:07", mine, protocol = DetectionProtocol.WIFI), own))
    }

    // ---- passers-by ----

    @Test
    fun `a single weak sighting is not stored but is recorded and can still become following`() {
        val mac = "C0:00:00:00:05:00"
        assertNull(handler.handleDetection(tile(mac, rssi = -88, place = 0)))
        assertNotNull(handler.trackerLedger.summary(mac))
        now += 6 * min
        // Heard again, at another place: stored, and the first sighting counts as a place
        assertNotNull(handler.handleDetection(tile(mac, rssi = -80, place = 1)))
        now += 6 * min
        val result = handler.handleDetection(tile(mac, rssi = -80, place = 2))!!
        assertEquals(DetectionMethod.TRACKER_FOLLOWING, result.detection.detectionMethod)
    }

    @Test
    fun `a single sighting that is not weak or says separated is stored at once`() {
        assertNotNull(handler.handleDetection(tile("C0:00:00:00:05:01", rssi = -84)))
        // A separated AirTag, faint
        assertNotNull(handler.handleDetection(apple("C0:00:00:00:05:02", "121910" + "AB".repeat(24), rssi = -88)))
    }

    @Test
    fun `hold rules`() {
        fun s(t: Long, rssi: Int) = TrackerFollowingLedger.Sighting("C0:00:00:00:06:00", t, 10.0, 20.0, rssi)
        val weak = listOf(s(0, -88))
        assertTrue(TrackerRows.holdsSingleWeakSighting(weak, ThreatLevel.LOW, separatedTag = false))
        assertFalse(TrackerRows.holdsSingleWeakSighting(weak, ThreatLevel.MEDIUM, separatedTag = false))
        assertFalse(TrackerRows.holdsSingleWeakSighting(weak, ThreatLevel.LOW, separatedTag = true))
        assertFalse(TrackerRows.holdsSingleWeakSighting(listOf(s(0, -85)), ThreatLevel.LOW, separatedTag = false))
        assertFalse(TrackerRows.holdsSingleWeakSighting(
            listOf(s(0, -88), s(TrackerRows.SECOND_SIGHTING_MS, -89)), ThreatLevel.LOW, separatedTag = false))
        assertFalse(TrackerRows.holdsSingleWeakSighting(null, ThreatLevel.LOW, separatedTag = false))

        val waiting = TrackerFollowingLedger.RowIdentity("k", awaitingHandover = true)
        assertTrue(TrackerRows.holdsForHandover(waiting, ThreatLevel.MEDIUM))
        assertFalse(TrackerRows.holdsForHandover(waiting, ThreatLevel.HIGH))
        assertFalse(TrackerRows.holdsForHandover(waiting.copy(awaitingHandover = false), ThreatLevel.LOW))
        assertFalse(TrackerRows.holdsForHandover(null, ThreatLevel.LOW))
    }

    // ---- Apple device class 0 ----

    @Test
    fun `an Apple device frame says online or offline and not owner nearby or separated`() {
        val online = handler.handleDetection(apple("C0:00:00:00:07:00", "12020000"))!!.detection
        assertTrue(online.matchedPatterns!!.contains("Find My frame: short"))
        assertFalse(online.matchedPatterns!!.contains("Owner state"))
        assertTrue(online.matchedPatterns!!.contains("with Find My on"))

        val offline = handler.handleDetection(apple("C0:00:00:00:07:01", "121900" + "AB".repeat(24)))!!.detection
        assertEquals(DeviceType.APPLE_FIND_MY_DEVICE, offline.deviceType)
        assertTrue(offline.matchedPatterns!!.contains("Find My frame: long"))
        assertFalse(offline.matchedPatterns!!.contains("Separated from its owner"))
        assertFalse(offline.matchedPatterns!!.contains("is offline"))

        assertEquals(null, TrackerRows.appleDeviceFrameLine(TrackerOwnerState.UNKNOWN))
    }

    // ---- sat with the phone, then travelled ----

    @Test
    fun `sat with the phone for hours and then travelled gives the line, without it nothing`() {
        val h = 60 * min
        val still = (0..12).map { i ->
            TrackerFollowingLedger.Sighting("C0:00:00:00:08:00", i * 15 * min, 10.0, 20.0, -50, lastMotionAt = -min)
        }
        val trip = listOf(
            TrackerFollowingLedger.Sighting("C0:00:00:00:08:00", 4 * h, 10.1, 20.0, -50, lastMotionAt = 4 * h),
            TrackerFollowingLedger.Sighting("C0:00:00:00:08:00", 5 * h, 10.2, 20.0, -50, lastMotionAt = 5 * h)
        )
        assertEquals(0L to 3 * h, TrackerRows.longestStillStretch(still + trip))
        val line = TrackerRows.satWithPhoneThenTravelledLine(still + trip, places = listOf(still.first()) + trip)
        assertNotNull(line)
        assertTrue(line!!.startsWith("Sat next to this phone for 3 hours"))
        assertFalse(line.contains(","))
        // Not long enough, or no trip after it, or no motion data: no line
        assertNull(TrackerRows.satWithPhoneThenTravelledLine(still.take(4) + trip, listOf(still.first()) + trip))
        assertNull(TrackerRows.satWithPhoneThenTravelledLine(still, listOf(still.first())))
        assertNull(TrackerRows.longestStillStretch(still.map { it.copy(lastMotionAt = null) }))
    }
}
