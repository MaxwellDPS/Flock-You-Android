package com.flockyou.data.repository

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnDeviceMatcherTest {

    private fun ble(
        mac: String? = "A4:C1:38:11:22:33",
        name: String? = null,
        uuids: String? = null,
        method: DetectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        type: DeviceType = DeviceType.TILE_TRACKER,
        manufacturer: String? = "Tile"
    ) = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = method,
        deviceType = type,
        deviceName = name,
        macAddress = mac,
        rssi = -60,
        signalStrength = SignalStrength.GOOD,
        threatLevel = ThreatLevel.HIGH,
        manufacturer = manufacturer,
        serviceUuids = uuids
    )

    private fun wifi(
        bssid: String? = "00:11:22:33:44:55",
        ssid: String? = "HomeNet",
        method: DetectionMethod = DetectionMethod.SSID_PATTERN,
        type: DeviceType = DeviceType.RING_DOORBELL
    ) = Detection(
        protocol = DetectionProtocol.WIFI,
        detectionMethod = method,
        deviceType = type,
        macAddress = bssid,
        ssid = ssid,
        rssi = -50,
        signalStrength = SignalStrength.GOOD,
        threatLevel = ThreatLevel.MEDIUM
    )

    private fun keysOf(d: Detection) = OwnDeviceMatcher.keySet(OwnDeviceMatcher.entriesFor(d))

    @Test
    fun `randomized mac detection`() {
        assertTrue(OwnDeviceMatcher.isRandomizedMac("4A:00:00:00:00:01"))
        assertTrue(OwnDeviceMatcher.isRandomizedMac("fe:00:00:00:00:01"))
        assertFalse(OwnDeviceMatcher.isRandomizedMac("A4:C1:38:11:22:33"))
        assertFalse(OwnDeviceMatcher.isRandomizedMac(null))
    }

    @Test
    fun `public mac matches by mac regardless of case`() {
        val own = keysOf(ble())
        assertTrue(OwnDeviceMatcher.shouldLowerAlert(ble(mac = "a4:c1:38:11:22:33"), own))
        assertFalse(OwnDeviceMatcher.shouldLowerAlert(ble(mac = "A4:C1:38:11:22:34"), own))
    }

    @Test
    fun `public mac does not create a name based key`() {
        val entries = OwnDeviceMatcher.entriesFor(ble(name = "My Tile"))
        assertEquals(listOf(OwnDeviceMatcher.TYPE_MAC), entries.map { it.matchType })
    }

    @Test
    fun `randomized mac with name still matches after address rotation`() {
        // Not a tracker type: trackers never get a name-based key (OwnDeviceTrackingTest)
        val marked = ble(mac = "4A:00:00:00:00:01", name = "Max's Glasses", uuids = "feed, FEEC",
            type = DeviceType.SMART_GLASSES, manufacturer = "Acme")
        val own = keysOf(marked)
        val rotated = ble(mac = "7E:12:34:56:78:9A", name = "max's glasses", uuids = "FEEC,FEED",
            type = DeviceType.SMART_GLASSES, manufacturer = "Acme")
        assertTrue(OwnDeviceMatcher.shouldLowerAlert(rotated, own))
        // a different name, or a different device type, is somebody else's device
        assertFalse(OwnDeviceMatcher.shouldLowerAlert(rotated.copy(deviceName = "Other"), own))
        assertFalse(OwnDeviceMatcher.shouldLowerAlert(rotated.copy(deviceType = DeviceType.AIRTAG), own))
    }

    @Test
    fun `randomized mac without name only matches the exact address`() {
        val marked = ble(mac = "4A:00:00:00:00:01", name = null, uuids = "FEED")
        assertNull(OwnDeviceMatcher.bleStableId(marked))
        val own = keysOf(marked)
        assertTrue(OwnDeviceMatcher.shouldLowerAlert(marked, own))
        // an unnamed tracker of the same model with another address must NOT be treated as ours
        assertFalse(OwnDeviceMatcher.shouldLowerAlert(ble(mac = "7E:12:34:56:78:9A", uuids = "FEED"), own))
    }

    @Test
    fun `behavioural detections are never lowered or markable`() {
        // Following of one addressed device is the exception (OwnDeviceTrackingTest); a
        // following detection on an address the user did not mark is never lowered.
        val following = ble(method = DetectionMethod.TRACKER_FOLLOWING)
        assertTrue(OwnDeviceMatcher.isBehavioural(following))
        assertFalse(OwnDeviceMatcher.shouldLowerAlert(following, keysOf(ble(mac = "A4:C1:38:99:99:99"))))

        val spam = ble(method = DetectionMethod.FLIPPER_BLE_SPAM, type = DeviceType.FLIPPER_ZERO_SPAM)
        assertFalse(OwnDeviceMatcher.shouldLowerAlert(spam, keysOf(ble())))

        val wifiOwn = keysOf(wifi())
        for (method in listOf(
            DetectionMethod.WIFI_EVIL_TWIN,
            DetectionMethod.WIFI_DEAUTH_ATTACK,
            DetectionMethod.WIFI_KARMA_ATTACK
        )) {
            assertFalse(method.name, OwnDeviceMatcher.shouldLowerAlert(wifi(method = method), wifiOwn))
        }
        assertFalse(OwnDeviceMatcher.shouldLowerAlert(wifi(type = DeviceType.ROGUE_AP), wifiOwn))
    }

    @Test
    fun `wifi matches bssid and same ssid on another bssid is not ours`() {
        val own = keysOf(wifi())
        assertTrue(OwnDeviceMatcher.shouldLowerAlert(wifi(), own))
        // evil-twin shape: our SSID, different BSSID
        assertFalse(OwnDeviceMatcher.shouldLowerAlert(wifi(bssid = "66:77:88:99:AA:BB"), own))
    }

    @Test
    fun `wifi without bssid falls back to exact ssid`() {
        val own = keysOf(wifi(bssid = null))
        assertTrue(OwnDeviceMatcher.shouldLowerAlert(wifi(bssid = null), own))
        assertFalse(OwnDeviceMatcher.shouldLowerAlert(wifi(bssid = null, ssid = "homenet"), own))
    }

    @Test
    fun `protocols without device identity cannot be marked`() {
        val cell = Detection(
            protocol = DetectionProtocol.CELLULAR,
            detectionMethod = DetectionMethod.CELL_ENCRYPTION_DOWNGRADE,
            deviceType = DeviceType.STINGRAY_IMSI,
            macAddress = "00:11:22:33:44:55",
            rssi = -70,
            signalStrength = SignalStrength.GOOD,
            threatLevel = ThreatLevel.CRITICAL
        )
        assertFalse(OwnDeviceMatcher.canMark(cell))
        assertTrue(OwnDeviceMatcher.entriesFor(cell).isEmpty())
        assertFalse(OwnDeviceMatcher.shouldLowerAlert(cell, setOf(OwnDeviceMatcher.key("MAC", "00:11:22:33:44:55"))))
    }

    @Test
    fun `entries from one mark share a group`() {
        val entries = OwnDeviceMatcher.entriesFor(
            ble(mac = "4A:00:00:00:00:01", name = "Keys", type = DeviceType.SMART_GLASSES)
        )
        assertEquals(2, entries.size)
        assertEquals(1, entries.map { it.groupId }.distinct().size)
        assertEquals("Keys", entries.first().label)
    }
}
