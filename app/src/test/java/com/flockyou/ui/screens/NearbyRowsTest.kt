package com.flockyou.ui.screens

import com.flockyou.data.model.DeviceType
import com.flockyou.data.repository.OwnDeviceMatcher
import com.flockyou.locate.LocateTarget
import com.flockyou.service.SeenDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NearbyRowsTest {

    /** Lookup without DetectionPatterns / TrackerLocate: trackers and types by fixed ids. */
    private class FakeLookup(
        val trackerIds: Set<String> = emptySet(),
        val types: Map<String, DeviceType> = emptyMap(),
        val vendors: Map<String, String> = emptyMap()
    ) : NearbyDeviceLookup {
        override fun locateTarget(device: SeenDevice): LocateTarget? =
            if (device.id in trackerIds) LocateTarget(device.id, device.name, null) else null

        override fun patternDeviceType(device: SeenDevice, isBle: Boolean, isRandom: Boolean): DeviceType? =
            types[device.id]

        override fun prefixManufacturer(id: String): String? = vendors[id]
    }

    private fun ble(id: String, rssi: Int = -60, firstSeen: Long = 0L, name: String? = null, manufacturer: String? = null) =
        SeenDevice(id = id, name = name, type = "BLE", rssi = rssi, firstSeen = firstSeen, lastSeen = firstSeen, manufacturer = manufacturer)

    private fun wifi(id: String, name: String? = null, firstSeen: Long = 0L) =
        SeenDevice(id = id, name = name, type = "WIFI", rssi = -70, firstSeen = firstSeen, lastSeen = firstSeen)

    private fun rows(
        ble: List<SeenDevice> = emptyList(),
        wifi: List<SeenDevice> = emptyList(),
        ownKeys: Set<String> = emptySet(),
        lookup: NearbyDeviceLookup = FakeLookup()
    ) = NearbyUiState(seenBleDevices = ble, seenWifiNetworks = wifi).toNearbyRows(ownKeys, lookup)

    // ---- order and keys ----

    @Test
    fun `order is first-seen and does not change with RSSI`() {
        val a = ble("00:11:22:33:44:01", rssi = -90, firstSeen = 1_000)
        val b = ble("00:11:22:33:44:02", rssi = -40, firstSeen = 2_000)
        val c = ble("00:11:22:33:44:03", rssi = -70, firstSeen = 3_000)
        val first = rows(ble = listOf(a, b, c)).bleRows.map { it.device.id }

        val louder = listOf(a.copy(rssi = -30), b.copy(rssi = -95), c.copy(rssi = -50))
        val second = rows(ble = louder.reversed()).bleRows.map { it.device.id }

        assertEquals(listOf(c.id, b.id, a.id), first)
        assertEquals(first, second)
    }

    @Test
    fun `duplicate ids get unique keys and nothing is dropped`() {
        val dup1 = ble("AA:BB:CC:DD:EE:FF", firstSeen = 5)
        val dup2 = ble("AA:BB:CC:DD:EE:FF", firstSeen = 5, rssi = -80)
        val other = ble("AA:BB:CC:DD:EE:00", firstSeen = 1)
        val result = rows(ble = listOf(dup1, dup2, other)).bleRows

        assertEquals(3, result.size)
        assertEquals(3, result.map { it.key }.toSet().size)
        assertTrue(result.any { it.key == "AA:BB:CC:DD:EE:FF#1" })
    }

    // ---- tags ----

    @Test
    fun `tracker tag from the locate target or a tracker pattern`() {
        val tile = ble("C2:11:22:33:44:5B", name = "Tile")
        val tag = ble("02:11:22:33:44:5C", name = "Tag")
        val lookup = FakeLookup(trackerIds = setOf(tile.id), types = mapOf(tag.id to DeviceType.AIRTAG))
        val result = rows(ble = listOf(tile, tag), lookup = lookup).bleRows.associateBy { it.device.id }

        assertEquals(NearbyTag.TRACKER, result.getValue(tile.id).tag)
        assertEquals(tile.id, result.getValue(tile.id).locateTarget?.address)
        assertEquals(NearbyTag.TRACKER, result.getValue(tag.id).tag)
        assertNull(result.getValue(tag.id).locateTarget)
    }

    @Test
    fun `own tag from MAC, BSSID or SSID keys and wins over tracker`() {
        val buds = ble("f4:f5:e8:00:00:12", name = "Pixel Buds Pro")
        val myTile = ble("C2:11:22:33:44:5B", name = "Tile")
        val home = wifi("10:20:30:40:50:60", name = "HomeNet")
        val byBssid = wifi("10:20:30:40:50:61", name = "Other")
        val ownKeys = setOf(
            OwnDeviceMatcher.key(OwnDeviceMatcher.TYPE_MAC, "F4:F5:E8:00:00:12"),
            OwnDeviceMatcher.key(OwnDeviceMatcher.TYPE_MAC, "C2:11:22:33:44:5B"),
            OwnDeviceMatcher.key(OwnDeviceMatcher.TYPE_SSID, "HomeNet"),
            OwnDeviceMatcher.key(OwnDeviceMatcher.TYPE_BSSID, "10:20:30:40:50:61")
        )
        val result = rows(
            ble = listOf(buds, myTile),
            wifi = listOf(home, byBssid),
            ownKeys = ownKeys,
            lookup = FakeLookup(trackerIds = setOf(myTile.id))
        )

        assertTrue(result.bleRows.all { it.tag == NearbyTag.OWN })
        assertTrue(result.wifiRows.all { it.tag == NearbyTag.OWN })
    }

    @Test
    fun `camera tag and no tag`() {
        val ring = wifi("34:3E:A4:00:00:7F", name = "Ring Setup")
        val plain = wifi("00:42:79:00:00:A0", name = "Cafe")
        val result = rows(
            wifi = listOf(ring, plain),
            lookup = FakeLookup(types = mapOf(ring.id to DeviceType.RING_DOORBELL))
        ).wifiRows.associateBy { it.device.id }

        assertEquals(NearbyTag.CAMERA, result.getValue(ring.id).tag)
        assertNull(result.getValue(plain.id).tag)
    }

    @Test
    fun `classification priority`() {
        assertEquals(NearbyTag.OWN, classifyNearbyTag(isOwn = true, isTracker = true, patternType = DeviceType.AIRTAG))
        assertEquals(NearbyTag.TRACKER, classifyNearbyTag(false, true, DeviceType.RING_DOORBELL))
        assertEquals(NearbyTag.CAMERA, classifyNearbyTag(false, false, DeviceType.CCTV_CAMERA))
        assertNull(classifyNearbyTag(false, false, DeviceType.BODY_CAMERA))
        assertNull(classifyNearbyTag(false, false, null))
    }

    // ---- id line ----

    @Test
    fun `id line for random and public addresses`() {
        val random = ble("6E:21:00:00:00:9A")
        val public = ble("34:3E:A4:00:00:7F")
        val publicKnown = ble("00:42:79:00:00:A0", manufacturer = "Harman")
        val publicNoVendor = ble("00:11:22:00:00:01")
        val result = rows(
            ble = listOf(random, public, publicKnown, publicNoVendor),
            lookup = FakeLookup(vendors = mapOf(public.id to "Amazon", random.id to "ShouldNotShow"))
        ).bleRows.associateBy { it.device.id }

        assertEquals("random · 6E:21:…:9A", result.getValue(random.id).idLine)
        assertEquals("random · 6E:21:00:00:00:9A", result.getValue(random.id).idLineFull)
        assertEquals("Amazon · 34:3E:A4:…:7F", result.getValue(public.id).idLine)
        assertEquals("Harman · 00:42:79:…:A0", result.getValue(publicKnown.id).idLine)
        assertEquals("00:11:22:…:01", result.getValue(publicNoVendor.id).idLine)
    }

    @Test
    fun `address type overrides the locally administered bit`() {
        val randomStatic = ble("C0:11:22:33:44:55").copy(addressType = "random static")
        val declaredPublic = ble("02:11:22:33:44:55").copy(addressType = "public")
        assertTrue(isRandomAddress(randomStatic))
        assertEquals(false, isRandomAddress(declaredPublic))
        assertEquals("not-a-mac", shortenAddress("not-a-mac", random = false))
    }

    @Test
    fun `signal bars follow the design thresholds`() {
        assertEquals(4, signalBarsFor(-50))
        assertEquals(3, signalBarsFor(-58))
        assertEquals(2, signalBarsFor(-72))
        assertEquals(1, signalBarsFor(-90))
    }

    // ---- hold list ----

    @Test
    fun `hold list keeps the snapshot and counts new rows`() {
        val a = ble("00:11:22:33:44:01", firstSeen = 1)
        val w = wifi("00:11:22:33:44:F1", firstSeen = 1)
        val snapshot = rows(ble = listOf(a), wifi = listOf(w))
        val live = rows(
            ble = listOf(a.copy(rssi = -40), ble("00:11:22:33:44:02", firstSeen = 2)),
            wifi = listOf(w, wifi("00:11:22:33:44:F2", firstSeen = 3), wifi("00:11:22:33:44:F3", firstSeen = 4))
        )

        assertSame(snapshot, heldOrLive(held = true, snapshot = snapshot, live = live))
        assertSame(live, heldOrLive(held = true, snapshot = null, live = live))
        assertSame(live, heldOrLive(held = false, snapshot = snapshot, live = live))
        assertEquals(3, countNewRows(snapshot, live))
        assertEquals(0, countNewRows(live, live))
    }

    @Test
    fun `device count sums Bluetooth and Wi-Fi rows`() {
        val r = rows(ble = listOf(ble("00:11:22:33:44:01")), wifi = listOf(wifi("00:11:22:33:44:F1")))
        assertEquals(2, r.deviceCount)
    }
}
