package com.flockyou.detection.framework

import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Apple/Samsung vendor-id false positives, iBeacon signature, Find My payload hashing and
 * sub-GHz band-wide ordering.
 */
class TrackerSignatureFixesTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    // Apple continuity "Nearby Info" (type 0x10): every iPhone advertises this
    private val iphoneNearbyInfo = bytes(0x10, 0x05, 0x01, 0x1C, 0x22, 0x33, 0x44)
    private val iBeacon = bytes(0x02, 0x15) + ByteArray(21)
    private fun findMy(keyByte: Int) = bytes(0x12, 0x19, 0x10, keyByte, 0x55, 0x66, 0x77, 0x88)

    @Test
    fun `apple and samsung company ids alone are not trackers`() {
        assertFalse(TrackerDatabase.isTrackerAdvertisement(ManufacturerIds.APPLE, iphoneNearbyInfo, emptyList()))
        assertFalse(TrackerDatabase.isTrackerAdvertisement(ManufacturerIds.SAMSUNG, bytes(0x42, 0x09), emptyList()))
    }

    @Test
    fun `find my payload and smarttag service are trackers`() {
        assertTrue(TrackerDatabase.isTrackerAdvertisement(ManufacturerIds.APPLE, findMy(0x01), emptyList()))
        // With a leading 0x4C 0x00 company id too
        assertTrue(TrackerDatabase.isTrackerAdvertisement(ManufacturerIds.APPLE, bytes(0x4C, 0x00) + findMy(0x01), emptyList()))
        assertTrue(TrackerDatabase.isTrackerAdvertisement(ManufacturerIds.SAMSUNG, null, listOf("0000FD5A-0000-1000-8000-00805F9B34FB")))
        // Dedicated tracker vendors still qualify by company id
        assertTrue(TrackerDatabase.isTrackerAdvertisement(ManufacturerIds.TILE, null, emptyList()))
    }

    @Test
    fun `ibeacon payload requires 0x02 0x15`() {
        assertTrue(TrackerDatabase.isIBeaconPayload(ManufacturerIds.APPLE, iBeacon))
        assertFalse(TrackerDatabase.isIBeaconPayload(ManufacturerIds.APPLE, iphoneNearbyInfo))
        assertFalse(TrackerDatabase.isIBeaconPayload(ManufacturerIds.APPLE, null))
    }

    @Test
    fun `ordinary iPhone does not match the retail iBeacon signature`() {
        val tracker = BleAddressTracker()
        val analysis = tracker.processAdvertisement(
            macAddress = "11:22:33:44:55:66",
            deviceName = null,
            manufacturerId = ManufacturerIds.APPLE,
            manufacturerData = iphoneNearbyInfo,
            serviceUuids = emptyList(),
            rssi = -60,
            latitude = null,
            longitude = null,
            isRandomAddress = true
        )
        assertTrue(analysis.matchedSignatures.none { it.id == "retail_ibeacon" })
    }

    @Test
    fun `real iBeacon still matches the retail iBeacon signature`() {
        val tracker = BleAddressTracker()
        val analysis = tracker.processAdvertisement(
            macAddress = "22:33:44:55:66:77",
            deviceName = null,
            manufacturerId = ManufacturerIds.APPLE,
            manufacturerData = iBeacon,
            serviceUuids = emptyList(),
            rssi = -60,
            latitude = null,
            longitude = null,
            isRandomAddress = false
        )
        assertTrue(analysis.matchedSignatures.any { it.id == "retail_ibeacon" })
    }

    @Test
    fun `find my payload hash ignores the rotating key byte`() {
        val tracker = BleAddressTracker()
        fun hash(mac: String, key: Int) = tracker.processAdvertisement(
            macAddress = mac, deviceName = null, manufacturerId = ManufacturerIds.APPLE,
            manufacturerData = findMy(key), serviceUuids = emptyList(), rssi = -60,
            latitude = null, longitude = null, isRandomAddress = true
        ).payloadHash
        // Two rotations of the same AirTag link to the same tracked device
        assertEquals(hash("C1:00:00:00:00:01", 0x01), hash("C2:00:00:00:00:02", 0x7F))
        // A non-Find My payload still hashes its first bytes
        val other = tracker.processAdvertisement(
            macAddress = "C3:00:00:00:00:03", deviceName = null, manufacturerId = ManufacturerIds.APPLE,
            manufacturerData = iphoneNearbyInfo, serviceUuids = emptyList(), rssi = -60,
            latitude = null, longitude = null, isRandomAddress = true
        ).payloadHash
        assertNotEquals(hash("C1:00:00:00:00:01", 0x01), other)
    }

    @Test
    fun `433 MHz band-wide entries rank last and are low severity`() {
        val matches = TrackerDatabase.findRfByFrequency(433_920_000L)
        assertTrue(matches.isNotEmpty())
        val firstBandWide = matches.indexOfFirst { it.bandWide }
        assertTrue(matches.drop(firstBandWide).all { it.bandWide })
        assertTrue(matches.filter { it.bandWide }.all { it.threatLevel == ThreatLevel.LOW })
        assertTrue(TrackerDatabase.RF_TRACKER_SIGNATURES.none { it.id == "tile_rf" })
    }

    @Test
    fun `key fob entry needs the KeeLoq protocol when the protocol is known`() {
        // Decoded as some other protocol (e.g. Princeton): only band-wide entries remain
        // Firmware numbering (SubGhzProtocolId): KeeLoq = 1, Princeton = 2
        val princeton = TrackerDatabase.findRfByFrequency(433_920_000L, protocolId = 2)
        assertTrue(princeton.all { it.bandWide })
        val keeloq = TrackerDatabase.findRfByFrequency(433_920_000L, protocolId = 1)
        assertEquals("vehicle_keyfob", keeloq.first().id)
    }

    @Test
    fun `no LoRa entry, the CC1101 cannot receive LoRa`() {
        assertTrue(TrackerDatabase.RF_TRACKER_SIGNATURES.none { it.modulationType == RfModulation.LORA })
        // 868.35 MHz (a firmware hop frequency) matches band-wide entries only
        assertTrue(TrackerDatabase.findRfByFrequency(868_350_000L).all { it.bandWide })
    }

    @Test
    fun `company IDs of other makers are not trackers`() {
        // Bluetooth SIG: Logitech, Xiaomi, Adafruit, Verifone, Bitstrata, Fender, TecBakery, Equinux
        for (id in listOf(0x01DA, 0x038F, 0x0822, 0x0200, 0x0350, 0x0410, 0x0420, 0x0086)) {
            assertFalse("%04X".format(id), TrackerDatabase.isTrackerAdvertisement(id, null, emptyList()))
        }
        // Chipolo's own ID is
        assertTrue(TrackerDatabase.isTrackerAdvertisement(0x08C3, null, emptyList()))
        // 0xFE52 belongs to SetPoint Medical, not to Amazon Sidewalk
        assertTrue(TrackerDatabase.findByServiceUuid("FE52").isEmpty())
    }
}
