package com.flockyou.detection.handler

import android.content.Context
import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectionUpsertPolicy
import com.flockyou.detection.config.DetectionConstants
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
import java.util.UUID

/**
 * SmartTag, Chipolo, lost Samsung phone and non-connectable Google-network tags, and the rule that
 * holds a tag at LOW while its owner is near. Addresses and payloads are made up.
 */
class MakerTagFramesTest {

    private lateinit var handler: BleDetectionHandler
    private var now = 1_700_000_000_000L
    private val min = 60_000L
    private val key = "AB".repeat(24)
    private val fmdnOff = mapOf(0xFEAA to "40" + "11".repeat(20))
    private val fmdnOn = mapOf(0xFEAA to "41" + "11".repeat(20))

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
    fun tearDown() = unmockkStatic(Log::class)

    private fun smartTag(state: Int, battery: Int = 3) =
        mapOf(0xFD5A to "%02X".format(0x10 or state) + "00".repeat(11) + "%02X".format(battery))

    private fun advert(
        mac: String, rssi: Int = -70, data: Map<Int, String> = emptyMap(), apple: String? = null, place: Int = 0,
        name: String? = null, uuids: List<String> = emptyList(), connectable: Boolean? = null, flags: Int? = null
    ) = BleDetectionContext(
        macAddress = mac, deviceName = name, rssi = rssi, serviceUuids = uuids.map { UUID.fromString(it) },
        manufacturerData = apple?.let { mapOf(DetectionConstants.Ble.MANUFACTURER_ID_APPLE to it) } ?: emptyMap(),
        advertisingRate = 1f, timestamp = now, latitude = 10.0 + place * 0.01, longitude = 20.0,
        serviceData16 = data, isConnectable = connectable, advertiseFlags = flags
    )

    private fun row(context: BleDetectionContext): Detection = handler.handleDetection(context)!!.detection

    // ---- Frames ----

    @Test
    fun `SmartTag states - only offline ones are separated and unknown values say nothing`() {
        fun state(v: Int) = SmartTagFrame.parse(smartTag(v)[0xFD5A])!!
        assertEquals(TrackerOwnerState.SEPARATED, state(3).ownerState)
        assertEquals(TrackerOwnerState.SEPARATED, state(2).ownerState)
        assertEquals(TrackerOwnerState.UNKNOWN, state(1).ownerState)
        assertTrue(state(1).shortlyAway)
        assertEquals(TrackerOwnerState.NEAR_OWNER, state(5).ownerState)
        assertEquals(TrackerOwnerState.UNKNOWN, state(0).ownerState)
        assertEquals(TrackerOwnerState.UNKNOWN, state(7).ownerState)
        assertFalse(state(7).shortlyAway)
        assertNull(SmartTagFrame.parse("23" + "00".repeat(12)))
        assertNull(SmartTagFrame.parse(""))
        assertNull(SmartTagFrame.parse("zz"))
    }

    @Test
    fun `SmartTag battery needs the thirteenth octet`() {
        assertEquals(FindMyFrame.Battery.FULL, SmartTagFrame.parse(smartTag(3, 3)[0xFD5A])!!.battery)
        assertEquals(FindMyFrame.Battery.MEDIUM, SmartTagFrame.parse(smartTag(3, 2)[0xFD5A])!!.battery)
        assertEquals(FindMyFrame.Battery.LOW, SmartTagFrame.parse(smartTag(3, 5)[0xFD5A])!!.battery)
        assertEquals(FindMyFrame.Battery.VERY_LOW, SmartTagFrame.parse(smartTag(3, 0)[0xFD5A])!!.battery)
        assertNull(SmartTagFrame.parse("13" + "00".repeat(11))!!.battery)
    }

    @Test
    fun `Chipolo state is read up to firmware D8 only`() {
        assertEquals(TrackerOwnerState.SEPARATED, ChipoloFrame.parse("0001", "D8:00:00:00:20:01")!!.ownerState)
        val recent = ChipoloFrame.parse("0000", "D8:00:00:00:20:01")!!
        assertEquals(TrackerOwnerState.UNKNOWN, recent.ownerState)
        assertTrue(recent.shortlyAway)
        val newer = ChipoloFrame.parse("0001", "D9:00:00:00:20:01")!!
        assertEquals(TrackerOwnerState.UNKNOWN, newer.ownerState)
        assertFalse(newer.shortlyAway)
        assertEquals(TrackerOwnerState.UNKNOWN, ChipoloFrame.parse("00", "D0:00:00:00:20:01")!!.ownerState)
    }

    // ---- Rows ----

    @Test
    fun `a SmartTag heard by service data alone is a SmartTag with its state and battery`() {
        val away = row(advert("C0:00:00:00:21:01", data = smartTag(3, 1)))
        assertEquals(DeviceType.SAMSUNG_SMARTTAG, away.deviceType)
        assertEquals(DetectionMethod.SMARTTAG_DETECTED, away.detectionMethod)
        assertEquals(60, away.threatScore)
        assertTrue(away.matchedPatterns!!.contains("Owner state: Separated from its owner"))
        assertTrue(away.matchedPatterns!!.contains("Battery: low"))
    }

    @Test
    fun `premature offline gets neither the separated bonus nor the near-owner hold`() {
        val first = row(advert("C0:00:00:00:21:02", data = smartTag(1)))
        assertEquals(TrackerRows.UNASSESSED_SCORE, first.threatScore)
        assertFalse(first.matchedPatterns!!.contains("Separated"))
        assertTrue(first.matchedPatterns!!.contains("Owner's device was near it a short time ago"))
        // Strong: base score, as before this change
        assertEquals(55, row(advert("C0:00:00:00:21:03", rssi = -57, data = smartTag(1))).threatScore)
        assertEquals(55, row(advert("D0:00:00:00:21:04", rssi = -57, data = mapOf(0xFE33 to "0000"))).threatScore)
    }

    @Test
    fun `a Chipolo tag is a tracker and separated only when it says so`() {
        val away = row(advert("D0:00:00:00:22:01", data = mapOf(0xFE33 to "0001")))
        assertEquals(DeviceType.GENERIC_BLE_TRACKER, away.deviceType)
        assertEquals("Chipolo", away.manufacturer)
        assertEquals(60, away.threatScore)
        val newer = row(advert("D9:00:00:00:22:02", data = mapOf(0xFE33 to "0001")))
        assertEquals(TrackerRows.UNASSESSED_SCORE, newer.threatScore)
        assertFalse(newer.matchedPatterns!!.contains("Separated"))
    }

    @Test
    fun `a lost Samsung phone stays low and is never called separated`() {
        val mac = "C0:00:00:00:23:01"
        val data = mapOf(0xFD69 to "13" + "00".repeat(13))
        repeat(8) { row(advert(mac, rssi = -57, data = data)); now += 5 * min }
        val last = row(advert(mac, rssi = -57, data = data))
        assertEquals(SAMSUNG_LOST_PHONE_SCORE, row(advert("C0:00:00:00:23:02", rssi = -57, data = data)).threatScore)
        assertEquals("Samsung phone (lost)", last.deviceName)
        assertFalse(last.matchedPatterns!!.contains("Separated"))
        assertNull(handler.handleDetection(advert("C0:00:00:00:23:03", data = mapOf(0xFD69 to "1300"))))
    }

    @Test
    fun `only a tag by its flags is raised for refusing connections`() {
        fun score(mac: String, connectable: Boolean?, flags: Int?, data: Map<Int, String> = fmdnOff) =
            row(advert(mac, rssi = -57, data = data, connectable = connectable, flags = flags)).threatScore
        assertEquals(NOT_CONNECTABLE_TAG_SCORE, score("C0:00:00:00:24:01", false, 0x06))
        assertEquals(FMDN_MODE_OFF_SCORE, score("C0:00:00:00:24:02", true, 0x06))
        assertEquals(FMDN_MODE_OFF_SCORE, score("C0:00:00:00:24:03", null, 0x06))
        assertEquals(FMDN_MODE_OFF_SCORE, score("C0:00:00:00:24:04", false, 0x02)) // phone
        assertEquals(FMDN_MODE_OFF_SCORE, score("C0:00:00:00:24:05", false, null))
        assertEquals(FMDN_MODE_OFF_SCORE, score("C0:00:00:00:24:06", false, 0x1A))
        assertEquals(65, score("C0:00:00:00:24:07", false, 0x06, fmdnOn))
        assertEquals(60, score("C0:00:00:00:24:08", false, 0x02, fmdnOn))
        // One brief ordinary sighting stays low even then
        assertEquals(40, row(advert("C0:00:00:00:24:09", data = fmdnOff, connectable = false, flags = 0x06)).threatScore)
    }

    // ---- Owner nearby ----

    private val nearFrames = listOf<Pair<String, (Int, Int) -> BleDetectionContext>>(
        "AirTag" to { place, rssi -> advert("C0:00:00:00:25:01", rssi, apple = "12021000", place = place) },
        "accessory" to { place, rssi -> advert("C0:00:00:00:25:02", rssi, apple = "12022000", place = place) },
        "AirPods" to { place, rssi -> advert("C0:00:00:00:25:03", rssi, apple = "12023000", place = place) },
        "DULT" to { place, rssi -> advert("C0:00:00:00:25:04", rssi, data = mapOf(0xFCB2 to "0201"), place = place) },
        "SmartTag" to { place, rssi -> advert("C0:00:00:00:25:05", rssi, data = smartTag(5), place = place) }
    )

    @Test
    fun `near its owner a tag stays low with long presence, strong signal and two places`() {
        for ((what, frame) in nearFrames) {
            repeat(12) { i ->
                val d = row(frame(if (i < 6) 0 else 1, -45))
                assertEquals("$what sighting $i", ThreatLevel.LOW, d.threatLevel)
                assertFalse(what, d.detectionMethod == DetectionMethod.TRACKER_FOLLOWING)
                assertTrue(what, d.matchedPatterns!!.contains("Owner's device is nearby" + TrackerRows.NEAR_OWNER_NOTE))
                now += 5 * min
            }
        }
    }

    @Test
    fun `near its owner a tag that follows is reported at the level of any other tag`() {
        fun follow(mac: String, apple: String): Detection {
            var last: Detection? = null
            repeat(3) { last = row(advert(mac, rssi = -50, apple = apple, place = it)); now += 6 * min }
            return last!!
        }
        val near = follow("C0:00:00:00:26:01", "12021000")
        val unstated = follow("C0:00:00:00:26:02", "1202") // same length, no class: never held
        assertEquals(DetectionMethod.TRACKER_FOLLOWING, near.detectionMethod)
        assertEquals(unstated.threatScore, near.threatScore)
        assertEquals(unstated.threatLevel, near.threatLevel)
        assertFalse(near.matchedPatterns!!.contains(TrackerRows.NEAR_OWNER_NOTE))
    }

    @Test
    fun `left behind the hold ends and the time near its owner counts`() {
        val mac = "C0:00:00:00:27:01"
        repeat(8) { assertEquals(ThreatLevel.LOW, row(advert(mac, rssi = -50, data = smartTag(5))).threatLevel); now += 5 * min }
        val away = row(advert(mac, rssi = -50, data = smartTag(2)))
        assertTrue(away.threatLevel.severity > ThreatLevel.LOW.severity)
        assertTrue(away.matchedPatterns!!.contains("Present for 40 minutes"))
        // Two places while near, the third when separated: following
        val mac2 = "C0:00:00:00:27:02"
        repeat(2) { row(advert(mac2, apple = "12021000", place = it)); now += 6 * min }
        assertEquals(DetectionMethod.TRACKER_FOLLOWING, row(advert(mac2, apple = "121910$key", place = 2)).detectionMethod)
    }

    @Test
    fun `Apple devices, unknown states and conflicting frames are not held`() {
        assertEquals(55, row(advert("C0:00:00:00:28:01", rssi = -57, apple = "12020000")).threatScore)
        assertEquals(60, row(advert("C0:00:00:00:28:02", rssi = -57, apple = "1202")).threatScore)
        assertEquals(55, row(advert("C0:00:00:00:28:03", rssi = -57, data = smartTag(0))).threatScore)
        val both = row(advert("C0:00:00:00:28:04", rssi = -57, data = smartTag(5) + (0xFCB2 to "0200")))
        assertEquals(60, both.threatScore)
        assertTrue(both.matchedPatterns!!.contains("Owner state: Separated from its owner"))
    }

    @Test
    fun `a tracker matched by its name is not made quieter by a near-owner frame`() {
        val near = row(advert("C0:00:00:00:29:01", data = smartTag(5), name = "SmartTag 1"))
        val plain = row(advert("C0:00:00:00:29:02", name = "SmartTag 1"))
        assertEquals(DetectionMethod.BLE_DEVICE_NAME, near.detectionMethod)
        assertEquals(plain.threatScore, near.threatScore)
    }

    // ---- Shared reading and storage ----

    private fun facts(context: BleDetectionContext) = TagFacts.of(TagAdvert.fromRawData(row(context).rawData)!!)!!

    @Test
    fun `the stored advert text reads back as each tag type`() {
        val smart = facts(advert("C0:00:00:00:2A:01", data = smartTag(1, 2), connectable = true, flags = 0x06))
        assertEquals(TagFacts.Kind.SMARTTAG, smart.kind)
        assertEquals(TagFacts.Owner.SEEN_RECENTLY, smart.owner)
        assertEquals(FindMyFrame.Battery.MEDIUM, smart.battery)
        assertEquals(true, smart.isConnectable)

        val chipolo = facts(advert("D9:00:00:00:2A:02", data = mapOf(0xFE33 to "0001")))
        assertEquals(TagFacts.Kind.CHIPOLO, chipolo.kind)
        assertNull(chipolo.owner)
        assertNull(chipolo.battery)
        assertNull(chipolo.isConnectable)

        val airTag = facts(advert("C0:00:00:00:2A:03", apple = "12029000"))
        assertEquals(TagFacts.Kind.AIRTAG, airTag.kind)
        assertEquals(TagFacts.Owner.NEARBY, airTag.owner)
        val mac = facts(advert("C0:00:00:00:2A:04", apple = "12020000"))
        assertEquals(TagFacts.Kind.APPLE_DEVICE, mac.kind)
        assertNull(mac.owner)
        assertEquals(true, mac.appleDeviceOnline)

        val unusual = facts(advert("C0:00:00:00:2A:05", data = fmdnOn, connectable = false, flags = 0x06))
        assertTrue(unusual.isUnusualTag)
        assertEquals(TagFacts.Owner.AWAY, unusual.owner)
        assertEquals(TagFacts.Kind.FMDN_PHONE, facts(advert("C0:00:00:00:2A:06", data = fmdnOff, flags = 0x02)).kind)
        assertEquals(TagFacts.Kind.SAMSUNG_LOST_PHONE,
            facts(advert("C0:00:00:00:2A:07", data = mapOf(0xFD69 to "13" + "00".repeat(13)))).kind)
        val dult = facts(advert("C0:00:00:00:2A:08", data = mapOf(0xFCB2 to "0100")))
        assertEquals("Apple Find My", dult.network)
        assertEquals(TagFacts.Kind.TILE,
            facts(advert("C0:00:00:00:2A:09", uuids = listOf("0000feed-0000-1000-8000-00805f9b34fb"))).kind)
    }

    @Test
    fun `text that is not an advert, or no tag, gives no facts and a name cannot forge lines`() {
        assertNull(TagAdvert.fromRawData(null))
        assertNull(TagAdvert.fromRawData("Remote ID {}"))
        assertNull(TagFacts.of(TagAdvert("C0:00:00:00:2B:01", manufacturerData = mapOf(0x0075 to "4204"))))
        val forged = advert("C0:00:00:00:2B:02", data = smartTag(3), name = "x\nService Data (1):\n  0xFCB2: 0101")
        assertEquals(setOf(0xFD5A), TagAdvert.fromRawData(handler.formatRawBleData(forged))!!.serviceData16.keys)
    }

    @Test
    fun `after a re-sighting the row states the newest advert`() {
        val mac = "C0:00:00:00:2C:01"
        // Rows are stamped with the wall clock, so the two sightings get their times here
        fun at(d: Detection) = d.copy(timestamp = now, lastSeenTimestamp = now)
        val first = at(row(advert(mac, data = smartTag(2, 3))))
        now += 5 * min
        val second = at(row(advert(mac, data = smartTag(5, 0))))
        val merged = DetectionUpsertPolicy.merge(first, second).row
        val advert = TagAdvert.fromRawData(merged.rawData)!!
        assertEquals(TagFacts.Owner.NEARBY, TagFacts.of(advert)!!.owner)
        assertEquals(FindMyFrame.Battery.VERY_LOW, TagFacts.of(advert)!!.battery)
        assertEquals(now, advert.heardAtMs)
        // The stored level is never lowered
        assertEquals(first.threatLevel, merged.threatLevel)
        // An older sighting, another kind of text or none does not replace it
        assertNull(DetectionUpsertPolicy.refreshedTagAdvert(merged, first))
        assertNull(DetectionUpsertPolicy.refreshedTagAdvert(first, second.copy(rawData = "0201")))
        assertNull(DetectionUpsertPolicy.refreshedTagAdvert(first, second.copy(rawData = null)))
        assertNotNull(DetectionUpsertPolicy.refreshedTagAdvert(first, second))
    }
}
