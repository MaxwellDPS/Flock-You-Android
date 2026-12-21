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

/**
 * "This is mine" for trackers and following detections (test drive v0.0.5, item 7): the
 * user's static-address Tile and own hotspot raised following alerts and could not be marked.
 * Addresses and names are made up.
 */
class OwnDeviceTrackingTest {

    private fun tracker(
        mac: String? = "D7:00:00:00:00:0A",
        method: DetectionMethod = DetectionMethod.TRACKER_FOLLOWING,
        type: DeviceType = DeviceType.TILE_TRACKER,
        name: String? = "Tile"
    ) = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = method,
        deviceType = type,
        deviceName = name,
        macAddress = mac,
        rssi = -70,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = ThreatLevel.HIGH,
        threatScore = 75,
        manufacturer = "Tile",
        serviceUuids = "0000feed-0000-1000-8000-00805f9b34fb"
    )

    private fun hotspot(method: DetectionMethod = DetectionMethod.WIFI_FOLLOWING, bssid: String? = "02:00:00:00:00:01") =
        Detection(
            protocol = DetectionProtocol.WIFI,
            detectionMethod = method,
            deviceType = DeviceType.TRACKING_DEVICE,
            macAddress = bssid,
            ssid = "myhotspot",
            rssi = -30,
            signalStrength = SignalStrength.EXCELLENT,
            threatLevel = ThreatLevel.MEDIUM
        )

    private fun keysOf(d: Detection) = OwnDeviceMatcher.keySet(OwnDeviceMatcher.entriesFor(d))

    @Test
    fun `a following tracker row can be marked and its alerts are suppressed`() {
        val row = tracker()
        assertTrue(OwnDeviceMatcher.canMark(row))
        val own = keysOf(row)
        assertTrue(OwnDeviceMatcher.suppressesTrackingAlert(row, own))
        // The row shows "yours" (UI uses shouldLowerAlert)
        assertTrue(OwnDeviceMatcher.shouldLowerAlert(row, own))
        // Later plain sightings of the same tracker too
        assertTrue(OwnDeviceMatcher.suppressesTrackingAlert(tracker(method = DetectionMethod.TILE_DETECTED), own))
    }

    @Test
    fun `a stranger's tracker copying the name never inherits mine`() {
        val own = keysOf(tracker())
        val stranger = tracker(mac = "E1:00:00:00:00:0B", name = "Tile")
        assertFalse(OwnDeviceMatcher.suppressesTrackingAlert(stranger, own))
        assertFalse(OwnDeviceMatcher.shouldLowerAlert(stranger, own))
        // Tracker types get no name-based key at all, even with a randomised address
        assertNull(OwnDeviceMatcher.bleStableId(tracker(mac = "D7:00:00:00:00:0A", name = "Max's keys")))
        assertEquals(listOf(OwnDeviceMatcher.TYPE_MAC), OwnDeviceMatcher.entriesFor(tracker()).map { it.matchType })
    }

    @Test
    fun `a rotated AirTag is no longer mine (rotation is not carried over)`() {
        val mine = tracker(mac = "C3:00:00:00:00:01", type = DeviceType.AIRTAG, name = null)
        val own = keysOf(mine)
        assertTrue(OwnDeviceMatcher.suppressesTrackingAlert(mine, own))
        assertFalse(OwnDeviceMatcher.suppressesTrackingAlert(mine.copy(macAddress = "D9:00:00:00:00:02"), own))
    }

    @Test
    fun `own WiFi hotspot following is suppressed by BSSID, and by name only on a randomised BSSID`() {
        val own = keysOf(hotspot())
        assertTrue(OwnDeviceMatcher.canMark(hotspot()))
        assertTrue(OwnDeviceMatcher.suppressesTrackingAlert(hotspot(), own))
        assertTrue(OwnDeviceMatcher.key(OwnDeviceMatcher.TYPE_HOTSPOT_SSID, "myhotspot") in own)
        // "My hotspot": the phone hotspot comes back on another randomised BSSID
        assertTrue(OwnDeviceMatcher.suppressesTrackingAlert(hotspot(bssid = "06:00:00:00:00:99"), own))
        // The same name on a vendor (globally administered) BSSID is not covered
        assertFalse(OwnDeviceMatcher.suppressesTrackingAlert(hotspot(bssid = "00:1B:00:00:00:99"), own))
        // An SSID-only key never suppresses a tracking alert
        val ssidOnly = keysOf(hotspot(bssid = null))
        assertFalse(OwnDeviceMatcher.suppressesTrackingAlert(hotspot(bssid = null), ssidOnly))
    }

    @Test
    fun `my hotspot never covers an attack or a camera using the same name`() {
        val own = keysOf(hotspot())
        val clone = "0A:00:00:00:00:77"
        for (method in listOf(
            DetectionMethod.WIFI_EVIL_TWIN, DetectionMethod.WIFI_DEAUTH_ATTACK,
            DetectionMethod.WIFI_ROGUE_AP, DetectionMethod.WIFI_KARMA_ATTACK,
            DetectionMethod.WIFI_HIDDEN_CAMERA, DetectionMethod.WIFI_SURVEILLANCE_VAN
        )) {
            assertFalse(method.name, OwnDeviceMatcher.suppressesTrackingAlert(hotspot(method = method, bssid = clone), own))
            assertFalse(method.name, OwnDeviceMatcher.shouldLowerAlert(hotspot(method = method, bssid = clone), own))
        }
        // A following report typed as a camera or surveillance van is not "my hotspot" either
        for (type in listOf(DeviceType.HIDDEN_CAMERA, DeviceType.SURVEILLANCE_VAN, DeviceType.ROGUE_AP)) {
            val row = hotspot(bssid = clone).copy(deviceType = type)
            assertNull(type.name, OwnDeviceMatcher.hotspotKeyOf(row))
            assertFalse(type.name, OwnDeviceMatcher.suppressesTrackingAlert(row, own))
        }
        // Marking a vendor-BSSID network stores no name key
        assertNull(OwnDeviceMatcher.hotspotKeyOf(hotspot(bssid = "00:1B:00:00:00:01")))
        assertFalse(OwnDeviceMatcher.key(OwnDeviceMatcher.TYPE_HOTSPOT_SSID, "myhotspot") in keysOf(hotspot(bssid = "00:1B:00:00:00:01")))
    }

    @Test
    fun `attack detections stay unmarkable and always alert`() {
        val own = keysOf(hotspot())
        for (method in listOf(
            DetectionMethod.WIFI_EVIL_TWIN,
            DetectionMethod.WIFI_DEAUTH_ATTACK,
            DetectionMethod.WIFI_KARMA_ATTACK,
            DetectionMethod.WIFI_NETWORK_MITM
        )) {
            assertFalse(method.name, OwnDeviceMatcher.canMark(hotspot(method = method)))
            assertFalse(method.name, OwnDeviceMatcher.suppressesTrackingAlert(hotspot(method = method), own))
        }
        val spam = tracker(method = DetectionMethod.FLIPPER_BLE_SPAM, type = DeviceType.FLIPPER_ZERO_SPAM)
        assertFalse(OwnDeviceMatcher.canMark(spam))
        assertFalse(OwnDeviceMatcher.suppressesTrackingAlert(spam, keysOf(tracker())))
    }

    @Test
    fun `without a mark nothing is suppressed`() {
        assertFalse(OwnDeviceMatcher.suppressesTrackingAlert(tracker(), emptySet()))
        assertFalse(OwnDeviceMatcher.suppressesTrackingAlert(tracker(), keysOf(tracker(mac = "A4:00:00:00:00:01"))))
    }
}
