package com.flockyou.locate

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.framework.ManufacturerIds
import com.flockyou.service.SeenDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackerLocateTest {

    private fun detection(
        deviceType: DeviceType = DeviceType.AIRTAG,
        method: DetectionMethod = DetectionMethod.AIRTAG_DETECTED,
        protocol: DetectionProtocol = DetectionProtocol.BLUETOOTH_LE,
        mac: String? = "d4:11:22:33:44:55",
        name: String? = null
    ) = Detection(
        protocol = protocol,
        detectionMethod = method,
        deviceType = deviceType,
        deviceName = name,
        macAddress = mac,
        rssi = -60,
        signalStrength = SignalStrength.GOOD,
        threatLevel = ThreatLevel.HIGH
    )

    @Test
    fun `tracker detections are locatable`() {
        val target = TrackerLocate.targetFor(detection(name = "Keys"))!!
        assertEquals("D4:11:22:33:44:55", target.address)
        assertEquals("Keys", target.name)
        assertEquals(DeviceType.AIRTAG, target.deviceType)

        assertNotNull(TrackerLocate.targetFor(detection(DeviceType.TILE_TRACKER, DetectionMethod.TILE_DETECTED)))
        assertNotNull(TrackerLocate.targetFor(detection(DeviceType.SAMSUNG_SMARTTAG, DetectionMethod.SMARTTAG_DETECTED)))
        assertNotNull(TrackerLocate.targetFor(detection(DeviceType.GENERIC_BLE_TRACKER, DetectionMethod.BLE_SERVICE_UUID)))
    }

    @Test
    fun `a following detection is locatable whatever its device type`() {
        assertNotNull(
            TrackerLocate.targetFor(detection(DeviceType.BLUETOOTH_BEACON, DetectionMethod.TRACKER_FOLLOWING))
        )
    }

    @Test
    fun `non tracker and non BLE detections are not locatable`() {
        assertNull(TrackerLocate.targetFor(detection(DeviceType.FLOCK_SAFETY_CAMERA, DetectionMethod.BLE_DEVICE_NAME)))
        assertNull(TrackerLocate.targetFor(detection(protocol = DetectionProtocol.WIFI)))
    }

    @Test
    fun `a detection without a usable address is not locatable`() {
        assertNull(TrackerLocate.targetFor(detection(mac = null)))
        assertNull(TrackerLocate.targetFor(detection(mac = "")))
        assertNull(TrackerLocate.targetFor(detection(mac = "not-a-mac")))
        assertNull(TrackerLocate.targetFor(detection(mac = "D4:11:22:33:44")))
    }

    @Test
    fun `nearby find my device is locatable and an iphone is not`() {
        val airTag = SeenDevice(
            id = "D4:11:22:33:44:55",
            name = null,
            type = "BLE",
            rssi = -55,
            manufacturerData = mapOf(ManufacturerIds.APPLE to "1219100155667788")
        )
        val target = TrackerLocate.targetFor(airTag)!!
        assertEquals("D4:11:22:33:44:55", target.address)
        assertEquals("Apple Find My tracker", target.name)

        val iphone = airTag.copy(manufacturerData = mapOf(ManufacturerIds.APPLE to "1005011C223344"))
        assertNull(TrackerLocate.targetFor(iphone))
    }

    @Test
    fun `nearby smarttag is locatable by its service`() {
        val smartTag = SeenDevice(
            id = "C9:00:00:00:00:02",
            name = "Smart Tag",
            type = "BLE",
            rssi = -70,
            serviceUuids = listOf("0000fd5a-0000-1000-8000-00805f9b34fb")
        )
        assertEquals("Smart Tag", TrackerLocate.targetFor(smartTag)!!.name)
    }

    @Test
    fun `wifi networks and bad manufacturer data are not locatable`() {
        assertNull(TrackerLocate.targetFor(SeenDevice(id = "D4:11:22:33:44:55", name = "AirTag", type = "WiFi", rssi = -50)))
        val garbled = SeenDevice(
            id = "D4:11:22:33:44:55",
            name = null,
            type = "BLE",
            rssi = -50,
            manufacturerData = mapOf(ManufacturerIds.APPLE to "zz")
        )
        assertNull(TrackerLocate.targetFor(garbled))
    }

    @Test
    fun `route carries the target and is percent encoded`() {
        val route = TrackerLocate.route(LocateTarget("D4:11:22:33:44:55", "Bob's keys & wallet+1", DeviceType.AIRTAG))
        assertTrue(route.startsWith("tracker_locate?"))
        assertTrue(route.contains("mac=D4%3A11%3A22%3A33%3A44%3A55"))
        assertTrue(route.contains("type=AIRTAG"))
        // Nothing that would be read as a query separator, and no '+' standing for a space
        val nameValue = route.substringAfter("name=").substringBefore("&type=")
        assertFalse(nameValue.contains("&") || nameValue.contains(" ") || nameValue.contains("+"))
        assertTrue(nameValue.contains("%20"))
        assertTrue(nameValue.contains("%2B"))
    }

    @Test
    fun `route for a device without name or type`() {
        assertEquals(
            "tracker_locate?mac=D4%3A11%3A22%3A33%3A44%3A55&name=&type=",
            TrackerLocate.route(LocateTarget("D4:11:22:33:44:55", null, null))
        )
    }

    @Test
    fun `target is rebuilt from navigation arguments`() {
        val target = TrackerLocate.targetFromArgs("d4:11:22:33:44:55", "Bob's keys", "AIRTAG")!!
        assertEquals(LocateTarget("D4:11:22:33:44:55", "Bob's keys", DeviceType.AIRTAG), target)

        val bare = TrackerLocate.targetFromArgs("D4:11:22:33:44:55", "", "")!!
        assertNull(bare.name)
        assertNull(bare.deviceType)

        // Unknown type name (e.g. removed enum value) degrades to "no type"
        assertNull(TrackerLocate.targetFromArgs("D4:11:22:33:44:55", null, "NOT_A_TYPE")!!.deviceType)
    }

    @Test
    fun `missing or malformed address gives no target`() {
        assertNull(TrackerLocate.targetFromArgs(null, "x", "AIRTAG"))
        assertNull(TrackerLocate.targetFromArgs("", "x", "AIRTAG"))
        assertNull(TrackerLocate.targetFromArgs("D4:11:22:33:44:5G", "x", "AIRTAG"))
    }

    @Test
    fun `guidance covers the common hiding places and reuses device advice`() {
        val places = LocateGuidance.HIDING_PLACES.joinToString(" ").lowercase()
        listOf("bag", "wheel well", "bumper", "obd").forEach { assertTrue(it, places.contains(it)) }
        assertTrue(LocateGuidance.WHEN_FOUND.isNotEmpty())
        // AirTag has recommendations in the pattern database; they are passed through unchanged
        assertTrue(LocateGuidance.deviceRecommendations(DeviceType.AIRTAG).isNotEmpty())
        assertTrue(LocateGuidance.deviceRecommendations(null).isEmpty())
    }

    @Test
    fun `play sound is not offered for Tile, which only rings for its owner`() {
        assertFalse(LocateGuidance.canTryPlaySound(DeviceType.TILE_TRACKER))
        assertTrue(LocateGuidance.playSoundNote(DeviceType.TILE_TRACKER).contains("only ring for their owner"))
        assertTrue(LocateGuidance.canTryPlaySound(DeviceType.AIRTAG))
        assertTrue(LocateGuidance.canTryPlaySound(null))
    }
}
