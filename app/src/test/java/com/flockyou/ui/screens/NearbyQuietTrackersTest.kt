package com.flockyou.ui.screens

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.SeenDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Quiet trackers on Nearby (and the map split), plus the Zigbee / Thread key parser.
 * All addresses and keys here are invented.
 */
class NearbyQuietTrackersTest {

    private val airTags = setOf(DeviceType.AIRTAG)

    private fun row(
        key: String,
        mac: String = key,
        trackerType: DeviceType? = DeviceType.AIRTAG,
        tag: NearbyTag? = NearbyTag.TRACKER
    ) = NearbyDeviceRowModel(
        key = key,
        device = SeenDevice(id = mac, name = null, type = "BLE", rssi = -70, firstSeen = 0L, lastSeen = 0L),
        isBle = true,
        tag = tag,
        isRandomAddress = true,
        idLine = mac,
        idLineFull = mac,
        signalBars = 2,
        locateTarget = null,
        trackerType = trackerType
    )

    private fun detection(
        id: String,
        mac: String,
        method: DetectionMethod = DetectionMethod.AIRTAG_DETECTED,
        level: ThreatLevel = ThreatLevel.MEDIUM,
        type: DeviceType = DeviceType.AIRTAG
    ) = Detection(
        id = id,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = method,
        deviceType = type,
        macAddress = mac,
        rssi = -70,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = level,
        threatScore = 40
    )

    private fun inputs(detections: List<Detection> = emptyList(), show: Boolean = false, types: Set<DeviceType> = airTags) =
        nearbyQuietInputs(detections, types, emptySet(), show)

    private val quiet = row("02:00:00:00:00:01")
    private val following = row("02:00:00:00:00:02")
    private val high = row("02:00:00:00:00:03")
    private val camera = row("02:00:00:00:00:04", trackerType = null, tag = NearbyTag.CAMERA)
    private val tile = row("02:00:00:00:00:05", trackerType = DeviceType.TILE_TRACKER)

    private val detections = listOf(
        detection("d1", "02:00:00:00:00:01"),
        detection("d2", "02:00:00:00:00:02", method = DetectionMethod.TRACKER_FOLLOWING),
        detection("d3", "02:00:00:00:00:03", level = ThreatLevel.HIGH)
    )

    private val all = listOf(quiet, following, high, camera, tile)

    // ---- Nearby ----

    @Test
    fun `quieted AirTag is hidden`() {
        val result = nearbyQuietResult(all, inputs(detections))
        assertFalse(result.rows.any { it.key == quiet.key })
    }

    @Test
    fun `AirTag without any detection is an ordinary passer-by and hidden`() {
        val result = nearbyQuietResult(listOf(quiet), inputs())
        assertTrue(result.rows.isEmpty())
        assertEquals(1, result.hiddenCount)
    }

    @Test
    fun `following AirTag stays visible`() {
        val result = nearbyQuietResult(all, inputs(detections))
        assertTrue(result.rows.any { it.key == following.key })
    }

    @Test
    fun `HIGH severity AirTag stays visible`() {
        val result = nearbyQuietResult(all, inputs(detections))
        assertTrue(result.rows.any { it.key == high.key })
    }

    @Test
    fun `a brand whose switch is off and non-trackers stay visible`() {
        val result = nearbyQuietResult(all, inputs(detections))
        assertTrue(result.rows.any { it.key == camera.key })
        assertTrue(result.rows.any { it.key == tile.key })
    }

    @Test
    fun `hiddenCount counts only quieted rows`() {
        val result = nearbyQuietResult(all, inputs(detections))
        assertEquals(1, result.hiddenCount)
        assertEquals(all.size - 1, result.rows.size)
        // Same count with the Tile switch on as well: +1
        val both = nearbyQuietResult(all, inputs(detections, types = setOf(DeviceType.AIRTAG, DeviceType.TILE_TRACKER)))
        assertEquals(2, both.hiddenCount)
    }

    @Test
    fun `showHidden shows all rows in order and marks the quieted ones`() {
        val result = nearbyQuietResult(all, inputs(detections, show = true))
        assertEquals(all.map { it.key }, result.rows.map { it.key })
        assertEquals(setOf(quiet.key), result.quietedKeys)
        assertEquals(1, result.hiddenCount)
    }

    @Test
    fun `no switch on hides nothing`() {
        val result = nearbyQuietResult(all, inputs(detections, types = emptySet()))
        assertEquals(all, result.rows)
        assertEquals(0, result.hiddenCount)
    }

    @Test
    fun `address match ignores case and separators`() {
        val lower = row("k1", mac = "02-00-00-00-00-0a")
        val loud = listOf(detection("d", "02:00:00:00:00:0A", level = ThreatLevel.CRITICAL))
        assertEquals(1, nearbyQuietResult(listOf(lower), inputs(loud)).rows.size)
    }

    // ---- tracker type of a seen device ----

    @Test
    fun `Find My payload is an AirTag and trackers without a switch are never quietable`() {
        val findMy = SeenDevice(id = "a", name = null, type = "BLE", rssi = -60, manufacturerData = mapOf(0x004C to "1219000000"))
        assertEquals(DeviceType.AIRTAG, nearbyTrackerType(findMy, null))
        val smartTag = SeenDevice(id = "b", name = null, type = "BLE", rssi = -60, serviceUuids = listOf("0000FD5A-0000-1000-8000-00805F9B34FB"))
        assertEquals(DeviceType.SAMSUNG_SMARTTAG, nearbyTrackerType(smartTag, null))
        val tileDevice = SeenDevice(id = "c", name = null, type = "BLE", rssi = -60, serviceUuids = listOf("0000FEED-0000-1000-8000-00805F9B34FB"))
        assertEquals(DeviceType.TILE_TRACKER, nearbyTrackerType(tileDevice, null))
        val generic = SeenDevice(id = "d", name = null, type = "BLE", rssi = -60)
        assertEquals(DeviceType.GENERIC_BLE_TRACKER, nearbyTrackerType(generic, DeviceType.GENERIC_BLE_TRACKER))
        // GENERIC_BLE_TRACKER has the "Other trackers" switch; TRACKING_DEVICE has none
        val unknownRow = row("g", trackerType = DeviceType.TRACKING_DEVICE)
        val result = nearbyQuietResult(listOf(unknownRow), inputs(types = setOf(DeviceType.TRACKING_DEVICE)))
        assertEquals(1, result.rows.size)
    }

    // ---- map ----

    @Test
    fun `map split hides quieted detections unless shown`() {
        val list = listOf(
            detection("d1", "02:00:00:00:00:01"),
            detection("d2", "02:00:00:00:00:02", method = DetectionMethod.TRACKER_FOLLOWING)
        )
        val hidden = mapQuietSplit(list, airTags, emptySet(), showHidden = false)
        assertEquals(listOf("d2"), hidden.visible.map { it.id })
        assertEquals(1, hidden.state.hiddenCount)
        assertTrue(hidden.state.quietedShownIds.isEmpty())

        val shown = mapQuietSplit(list, airTags, emptySet(), showHidden = true)
        assertEquals(listOf("d1", "d2"), shown.visible.map { it.id })
        assertEquals(setOf("d1"), shown.state.quietedShownIds)

        val correlated = mapQuietSplit(list, airTags, setOf("d1"), showHidden = false)
        assertEquals(2, correlated.visible.size)
        assertEquals(0, correlated.state.hiddenCount)
    }

    // ---- Zigbee / Thread keys ----

    @Test
    fun `extended key parses PAN and full address`() {
        val k = parseZigbeeDeviceKey("1A2B/0011223344556677")
        assertEquals("1A2B", k.panId)
        assertEquals("0011223344556677", k.address)
        assertTrue(k.isExtended)
        assertFalse(k.isShort)
        assertEquals("extended (64-bit)", k.addressLengthLabel)
        assertEquals("6677", k.shortAddress)
        assertEquals("PAN 1A2B · …6677", zigbeeSimpleLine(k))
    }

    @Test
    fun `short key parses and keeps the raw text`() {
        val k = parseZigbeeDeviceKey("beef/0f3c")
        assertEquals("BEEF", k.panId)
        assertEquals("0F3C", k.address)
        assertTrue(k.isShort)
        assertEquals("short (16-bit)", k.addressLengthLabel)
        assertEquals("beef/0f3c", k.raw)
        assertEquals("PAN BEEF · 0F3C", zigbeeSimpleLine(k))
    }

    @Test
    fun `malformed keys are kept with no fields`() {
        for (raw in listOf("", "nohex", "1A2B", "XYZ/0011", "1A2B/123", "1A2B/00/11")) {
            val k = parseZigbeeDeviceKey(raw)
            assertEquals(raw, k.raw)
            assertNull(k.panId)
            assertNull(k.address)
            assertEquals("unknown", k.addressLengthLabel)
            assertEquals(raw, zigbeeSimpleLine(k))
        }
    }

    @Test
    fun `duplicate keys are listed once and order is kept`() {
        val parsed = parseZigbeeDeviceKeys(listOf("0001/AAAA", "0002/BBBB", "0001/AAAA"))
        assertEquals(listOf("0001/AAAA", "0002/BBBB"), parsed.map { it.raw })
    }

    @Test
    fun `count line notes the list limit`() {
        assertEquals("Heard 12 · listed 12", zigbeeCountLine(12, 12))
        assertEquals("Heard 300 · listed 256 (list limited to 256)", zigbeeCountLine(300, 256))
    }
}
