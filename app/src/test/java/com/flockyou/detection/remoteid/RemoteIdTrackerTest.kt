package com.flockyou.detection.remoteid

import com.flockyou.detection.remoteid.RemoteIdTestVectors as V
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class RemoteIdTrackerTest {

    private lateinit var tracker: RemoteIdTracker
    private val t0 = 1_700_000_000_000L

    private val basicId get() = RemoteIdParser.parseSingle(V.sampleBasicId())!!
    private val location get() = RemoteIdParser.parseSingle(V.sampleLocation())!!
    private val system get() = RemoteIdParser.parseSingle(V.sampleSystem())!!

    private fun basicId(id: String, idType: Int = 1) = RemoteIdParser.parseSingle(V.basicId(idType, 2, id))!!

    @Before
    fun setUp() {
        tracker = RemoteIdTracker()
    }

    @Test
    fun `bluetooth 4 messages arriving one by one build one drone`() {
        // Location first: no identity yet, so nothing is reported during the grace period
        assertNull(tracker.onFrame(RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:00:01", -70, listOf(location), now = t0))

        val update = tracker.onFrame(RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:00:01", -68, listOf(basicId), now = t0 + 400)
        assertNotNull(update)
        assertTrue(update!!.isFirst)
        assertTrue(update.checkStoredRow)
        assertEquals("AA:BB:CC:00:00:01", update.canonicalAddress)
        assertEquals(RemoteIdTransport.BLUETOOTH_LEGACY, update.firstTransport)
        assertEquals(-68, update.rssi)
        assertEquals(V.SERIAL, update.snapshot.uasId)
        assertEquals(RemoteIdIdType.SERIAL_NUMBER, update.snapshot.idTypeEnum)
        assertEquals(V.DRONE_LAT, update.snapshot.droneLatitude!!, 1e-7)
        assertEquals(60.0, update.snapshot.heightM!!, 1e-9)
        assertEquals(12.5, update.snapshot.speedMps!!, 1e-9)
        assertEquals(RemoteIdStatus.AIRBORNE, update.snapshot.statusEnum)
        assertFalse(update.snapshot.hasOperatorPosition)

        // System message one second later: rate limited
        assertNull(tracker.onFrame(RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:00:01", -68, listOf(system), now = t0 + 1400))

        // Next update after the interval carries the operator position
        val later = tracker.onFrame(
            RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:00:01", -66, listOf(location),
            now = t0 + 400 + RemoteIdTracker.EMIT_INTERVAL_MS
        )
        assertNotNull(later)
        assertFalse(later!!.isFirst)
        assertFalse(later.checkStoredRow)
        assertEquals(V.OPERATOR_LAT, later.snapshot.operatorLatitude!!, 1e-7)
        assertEquals(RemoteIdOperatorLocationType.LIVE_GNSS, later.snapshot.operatorLocationTypeEnum)
        assertEquals(1, tracker.droneCount)
    }

    @Test
    fun `same drone on bluetooth and wifi is one record with one row identity`() {
        val ble = tracker.onFrame(RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:00:01", -70, listOf(basicId), now = t0)
        assertEquals("AA:BB:CC:00:00:01", ble!!.canonicalAddress)

        // WiFi beacon from another transmitter address, same UAS ID, inside the rate limit
        assertNull(
            tracker.onFrame(
                RemoteIdTransport.WIFI_BEACON, "60:60:1F:00:00:99", -60,
                listOf(basicId, location, system), now = t0 + 2_000, ssid = "RID-TEST"
            )
        )
        assertEquals(1, tracker.droneCount)

        val wifi = tracker.onFrame(
            RemoteIdTransport.WIFI_BEACON, "60:60:1F:00:00:99", -61,
            listOf(basicId, location, system), now = t0 + RemoteIdTracker.EMIT_INTERVAL_MS + 100
        )
        assertNotNull(wifi)
        // Still the row of the first sighting, still reported as first heard on Bluetooth
        assertEquals("AA:BB:CC:00:00:01", wifi!!.canonicalAddress)
        assertEquals(RemoteIdTransport.BLUETOOTH_LEGACY, wifi.firstTransport)
        assertFalse(wifi.isFirst)
        assertEquals(
            listOf(RemoteIdTransport.BLUETOOTH_LEGACY, RemoteIdTransport.WIFI_BEACON),
            wifi.snapshot.transportEnums
        )
        assertEquals(setOf("AA:BB:CC:00:00:01", "60:60:1F:00:00:99"), wifi.snapshot.addresses.toSet())
        assertEquals("RID-TEST", wifi.snapshot.ssid)
        assertTrue(wifi.snapshot.hasDronePosition)
        assertTrue(wifi.snapshot.hasOperatorPosition)
    }

    @Test
    fun `records that were separate merge when the second one learns its id`() {
        tracker.onFrame(RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:00:01", -70, listOf(basicId), now = t0)
        // Extended advertising from a different (rotated) address: position only at first
        assertNull(tracker.onFrame(RemoteIdTransport.BLUETOOTH_EXTENDED, "11:22:33:44:55:66", -80, listOf(location), now = t0 + 500))
        assertEquals(2, tracker.droneCount)

        tracker.onFrame(RemoteIdTransport.BLUETOOTH_EXTENDED, "11:22:33:44:55:66", -80, listOf(basicId), now = t0 + 900)
        assertEquals(1, tracker.droneCount)

        val update = tracker.onFrame(
            RemoteIdTransport.BLUETOOTH_EXTENDED, "11:22:33:44:55:66", -79, listOf(system),
            now = t0 + RemoteIdTracker.EMIT_INTERVAL_MS + 1
        )
        assertEquals("AA:BB:CC:00:00:01", update!!.canonicalAddress)
        // Position heard under the second address before the merge is kept
        assertEquals(V.DRONE_LAT, update.snapshot.droneLatitude!!, 1e-7)
        assertEquals(2, update.snapshot.transports.size)
    }

    @Test
    fun `two different drones stay separate`() {
        val a = tracker.onFrame(RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:00:01", -70, listOf(basicId("SERIALAAAA0001")), now = t0)
        val b = tracker.onFrame(RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:00:02", -70, listOf(basicId("SERIALBBBB0002")), now = t0 + 10)
        assertEquals("SERIALAAAA0001", a!!.snapshot.uasId)
        assertEquals("SERIALBBBB0002", b!!.snapshot.uasId)
        assertEquals("AA:BB:CC:00:00:02", b.canonicalAddress)
        assertEquals(2, tracker.droneCount)
    }

    @Test
    fun `same address text on wifi and bluetooth are different transmitters`() {
        tracker.onFrame(RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:00:01", -70, listOf(basicId("SERIALAAAA0001")), now = t0)
        tracker.onFrame(RemoteIdTransport.WIFI_BEACON, "AA:BB:CC:00:00:01", -70, listOf(basicId("SERIALBBBB0002")), now = t0)
        assertEquals(2, tracker.droneCount)
    }

    @Test
    fun `drone that never sends an id is reported by address after the grace period`() {
        assertNull(tracker.onFrame(RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:00:01", -70, listOf(location), now = t0))
        assertNull(tracker.onFrame(RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:00:01", -70, listOf(location), now = t0 + 2_000))
        val update = tracker.onFrame(
            RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:00:01", -70, listOf(location),
            now = t0 + RemoteIdTracker.UNIDENTIFIED_GRACE_MS
        )
        assertNotNull(update)
        assertNull(update!!.snapshot.uasId)
        assertNull(update.snapshot.idType)
        assertFalse(update.checkStoredRow)
        assertTrue(update.snapshot.hasDronePosition)

        // The ID turning up later asks for the stored-row check exactly once
        val identified = tracker.onFrame(
            RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:00:01", -70, listOf(basicId),
            now = t0 + RemoteIdTracker.UNIDENTIFIED_GRACE_MS + RemoteIdTracker.EMIT_INTERVAL_MS
        )
        assertTrue(identified!!.checkStoredRow)
        assertFalse(identified.isFirst)
        assertEquals("AA:BB:CC:00:00:01", identified.canonicalAddress)
    }

    @Test
    fun `serial number wins over a session id as the displayed identity`() {
        val first = tracker.onFrame(
            RemoteIdTransport.BLUETOOTH_EXTENDED, "AA:BB:CC:00:00:01", -70,
            listOf(RemoteIdParser.parseSingle(V.basicIdBinary(4, 2, byteArrayOf(1, 2, 3)))!!), now = t0
        )
        assertEquals(RemoteIdIdType.SPECIFIC_SESSION, first!!.snapshot.idTypeEnum)

        val second = tracker.onFrame(
            RemoteIdTransport.BLUETOOTH_EXTENDED, "AA:BB:CC:00:00:01", -70, listOf(basicId),
            now = t0 + RemoteIdTracker.EMIT_INTERVAL_MS
        )
        assertEquals(V.SERIAL, second!!.snapshot.uasId)
        assertEquals(RemoteIdIdType.SERIAL_NUMBER, second.snapshot.idTypeEnum)

        // A frame under a new address carrying only the session ID still maps to this drone
        tracker.onFrame(
            RemoteIdTransport.WIFI_NAN, "NAN:00000007", null,
            listOf(RemoteIdParser.parseSingle(V.basicIdBinary(4, 2, byteArrayOf(1, 2, 3)))!!),
            now = t0 + RemoteIdTracker.EMIT_INTERVAL_MS + 50
        )
        assertEquals(1, tracker.droneCount)
    }

    @Test
    fun `distances are measured from the phone position`() {
        val update = tracker.onFrame(
            RemoteIdTransport.WIFI_BEACON, "60:60:1F:00:00:99", -60, listOf(basicId, location, system),
            now = t0, phoneLatitude = V.OPERATOR_LAT, phoneLongitude = V.OPERATOR_LON
        )
        // Phone stands where the operator is; drone is ~300 m away
        assertEquals(0.0, update!!.snapshot.distanceToOperatorM!!, 0.5)
        val expected = RemoteIdSnapshot.distanceMeters(V.OPERATOR_LAT, V.OPERATOR_LON, V.DRONE_LAT, V.DRONE_LON)
        assertEquals(expected, update.snapshot.distanceToDroneM!!, 0.5)
        assertTrue(expected > 250 && expected < 350)
    }

    @Test
    fun `no phone fix means no distance`() {
        val update = tracker.onFrame(RemoteIdTransport.WIFI_BEACON, "60:60:1F:00:00:99", -60, listOf(basicId, location), now = t0)
        assertNull(update!!.snapshot.distanceToDroneM)
    }

    @Test
    fun `last position is kept when a later location message has none`() {
        tracker.onFrame(RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:00:01", -70, listOf(basicId, location), now = t0)
        val noFix = RemoteIdParser.parseSingle(
            V.location(2, 1, 0, 0, 10, 4, 0, latitude = 0, longitude = 0, rawAltBaro = 0, rawAltGeo = 0, rawHeight = 0)
        )!!
        val update = tracker.onFrame(
            RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:00:01", -70, listOf(noFix),
            now = t0 + RemoteIdTracker.EMIT_INTERVAL_MS
        )
        assertEquals(V.DRONE_LAT, update!!.snapshot.droneLatitude!!, 1e-7)
        assertEquals(t0, update.snapshot.positionUpdatedAt)
        // Height falls back to the last message that carried one
        assertEquals(60.0, update.snapshot.heightM!!, 1e-9)
    }

    @Test
    fun `adopting a stored row changes the row identity`() {
        tracker.onFrame(RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:00:01", -70, listOf(basicId), now = t0)
        tracker.adoptCanonicalAddress(V.SERIAL, "DE:AD:BE:EF:00:01")
        val update = tracker.onFrame(
            RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:00:01", -70, listOf(location),
            now = t0 + RemoteIdTracker.EMIT_INTERVAL_MS
        )
        assertEquals("DE:AD:BE:EF:00:01", update!!.canonicalAddress)
    }

    @Test
    fun `stale drones are dropped and reported as new when they return`() {
        tracker.onFrame(RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:00:01", -70, listOf(basicId), now = t0)
        val back = tracker.onFrame(
            RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:00:01", -70, listOf(basicId),
            now = t0 + RemoteIdTracker.STALE_AFTER_MS + 1
        )
        assertTrue(back!!.isFirst)
        assertEquals(1, tracker.droneCount)
    }

    @Test
    fun `empty frames and authentication only frames`() {
        assertNull(tracker.onFrame(RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:00:01", -70, emptyList(), now = t0))
        assertNull(tracker.onFrame(RemoteIdTransport.BLUETOOTH_LEGACY, "", -70, listOf(basicId), now = t0))
        assertEquals(0, tracker.droneCount)
    }

    @Test
    fun `nan frames without signal strength keep the last measured rssi`() {
        tracker.onFrame(RemoteIdTransport.WIFI_BEACON, "60:60:1F:00:00:99", -57, listOf(basicId), now = t0)
        val update = tracker.onFrame(
            RemoteIdTransport.WIFI_NAN, "NAN:0000002A", null, listOf(basicId, location),
            now = t0 + RemoteIdTracker.EMIT_INTERVAL_MS
        )
        assertEquals(-57, update!!.rssi)
        val nanOnly = RemoteIdTracker().onFrame(RemoteIdTransport.WIFI_NAN, "NAN:0000002A", null, listOf(basicId), now = t0)
        assertNull(nanOnly!!.rssi)
    }
}
