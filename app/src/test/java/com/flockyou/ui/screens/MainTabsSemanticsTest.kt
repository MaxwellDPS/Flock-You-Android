package com.flockyou.ui.screens

import com.flockyou.service.ScanStatus
import com.flockyou.service.SeenDevice
import com.flockyou.ui.navigation.MainTab
import com.flockyou.ui.navigation.mainTabContentDescription
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spoken-text builders of the main tabs (bottom bar, Home hero, Detections headers, Nearby rows). */
class MainTabsSemanticsTest {

    // ---- Bottom bar ----

    @Test
    fun `detections tab speaks the review badge`() {
        assertEquals("Detections, 2 need review", mainTabContentDescription(MainTab.DETECTIONS, 2))
        assertEquals("Detections, 1 needs review", mainTabContentDescription(MainTab.DETECTIONS, 1))
        assertEquals("Detections, 99+ need review", mainTabContentDescription(MainTab.DETECTIONS, 250))
    }

    @Test
    fun `tab without badge speaks its label only`() {
        assertEquals("Detections", mainTabContentDescription(MainTab.DETECTIONS, 0))
        assertEquals("Home", mainTabContentDescription(MainTab.HOME, 5))
        assertEquals("Nearby", mainTabContentDescription(MainTab.NEARBY, 0))
    }

    // ---- Home hero ----

    @Test
    fun `hero scan toggle state`() {
        assertEquals("Scanning", heroScanStateText(ScanStatus.Active, isScanning = true))
        assertEquals("Stopped", heroScanStateText(ScanStatus.Idle, isScanning = false))
        assertEquals("Starting", heroScanStateText(ScanStatus.Starting, isScanning = false))
        assertEquals("Stopping", heroScanStateText(ScanStatus.Stopping, isScanning = true))
        assertEquals("Stopped", heroScanStateText(ScanStatus.Error("boom"), isScanning = false))
    }

    @Test
    fun `hero scan toggle action`() {
        assertEquals("pause scanning", heroScanActionLabel(isScanning = true))
        assertEquals("start scanning", heroScanActionLabel(isScanning = false))
    }

    @Test
    fun `needs attention tab is labelled with the total`() {
        assertEquals("Needs attention (7)", needsAttentionTabLabel(7))
        assertEquals("Needs attention", needsAttentionTabLabel(0))
    }

    // ---- Detections ----

    @Test
    fun `group header speaks count and the colour dot`() {
        assertEquals("Today, 5 detections", timeGroupHeaderDescription("TODAY", 5, 40))
        assertEquals("Yesterday, 1 detection, includes high", timeGroupHeaderDescription("YESTERDAY", 1, 70))
        assertEquals("Today, 3 detections, includes critical", timeGroupHeaderDescription("TODAY", 3, 95))
    }

    // ---- Nearby ----

    private fun row(name: String?, tag: NearbyTag?, isBle: Boolean = true, rssi: Int = -58) = NearbyDeviceRowModel(
        key = "AA:BB:CC:DD:EE:FF",
        device = SeenDevice(id = "AA:BB:CC:DD:EE:FF", name = name, type = if (isBle) "BLE" else "WIFI", rssi = rssi),
        isBle = isBle,
        tag = tag,
        isRandomAddress = false,
        idLine = "Acme · AA:BB:…:FF",
        idLineFull = "Acme · AA:BB:CC:DD:EE:FF",
        signalBars = 3,
        locateTarget = null
    )

    @Test
    fun `nearby row in simple mode speaks name tag and signal`() {
        assertEquals(
            "Bluetooth, Tile, Tracker, Signal -58 dBm, Good",
            nearbyRowContentDescription(row("Tile", NearbyTag.TRACKER), advanced = false)
        )
        assertEquals(
            "Wi-Fi, No name, Signal -75 dBm, Weak",
            nearbyRowContentDescription(row(null, null, isBle = false, rssi = -75), advanced = false)
        )
    }

    @Test
    fun `nearby row in advanced mode adds the full identifier`() {
        val simple = nearbyRowContentDescription(row("Cam", NearbyTag.CAMERA), advanced = false)
        val advanced = nearbyRowContentDescription(row("Cam", NearbyTag.CAMERA), advanced = true)
        assertFalse(simple.contains("AA:BB:CC:DD:EE:FF"))
        assertEquals("Bluetooth, Cam, Camera, Acme · AA:BB:CC:DD:EE:FF, Signal -58 dBm, Good", advanced)
    }

    @Test
    fun `nearby own device tag is spoken`() {
        assertTrue(nearbyRowContentDescription(row("Phone", NearbyTag.OWN), advanced = false).contains(", Yours,"))
    }

    @Test
    fun `hold list state speaks the new rows`() {
        assertEquals("Off, list is live", holdListStateText(held = false, newCount = 4))
        assertEquals("On, list is held", holdListStateText(held = true, newCount = 0))
        assertEquals("On, list is held, 1 new row", holdListStateText(held = true, newCount = 1))
        assertEquals("On, list is held, 3 new rows", holdListStateText(held = true, newCount = 3))
        assertEquals("Resume live list, 3 new rows", nearbyNewRowsDescription(3))
    }

    @Test
    fun `zigbee row puts the ellipsis into words`() {
        assertEquals(
            "Zigbee / Thread device, PAN 1A2B, address ending 6677",
            zigbeeRowDescription(parseZigbeeDeviceKey("1A2B/0011223344556677"))
        )
        assertEquals(
            "Zigbee / Thread device, PAN BEEF, address A1B2",
            zigbeeRowDescription(parseZigbeeDeviceKey("BEEF/A1B2"))
        )
        assertEquals("Zigbee / Thread device, key garbage", zigbeeRowDescription(parseZigbeeDeviceKey("garbage")))
    }
}
