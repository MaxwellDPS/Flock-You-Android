package com.flockyou.detection.handler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** Frame decoders of BleTrackerFrames.kt. All payloads are made up. */
class BleTrackerFramesTest {

    private val key = "AB".repeat(24)

    // ---- Apple Find My ----

    @Test
    fun `a separated AirTag frame gives class battery and owner state`() {
        // status 0x10: battery bits 00 (full), class bits 01 (AirTag)
        val frame = FindMyFrame.parse("121910$key")!!
        assertEquals(TrackerOwnerState.SEPARATED, frame.ownerState)
        assertEquals(FindMyFrame.DeviceClass.AIRTAG, frame.deviceClass)
        assertEquals(FindMyFrame.Battery.FULL, frame.battery)
    }

    @Test
    fun `the class bits tell AirTag AirPods accessory and Apple device apart`() {
        assertEquals(FindMyFrame.DeviceClass.APPLE_DEVICE, FindMyFrame.parse("121900$key")!!.deviceClass)
        assertEquals(FindMyFrame.DeviceClass.AIRTAG, FindMyFrame.parse("121910$key")!!.deviceClass)
        assertEquals(FindMyFrame.DeviceClass.FIND_MY_ACCESSORY, FindMyFrame.parse("121920$key")!!.deviceClass)
        assertEquals(FindMyFrame.DeviceClass.AIRPODS, FindMyFrame.parse("121930$key")!!.deviceClass)
    }

    @Test
    fun `the battery bits are read for tags and not for an Apple device`() {
        assertEquals(FindMyFrame.Battery.MEDIUM, FindMyFrame.parse("121950$key")!!.battery)
        assertEquals(FindMyFrame.Battery.LOW, FindMyFrame.parse("121990$key")!!.battery)
        assertEquals(FindMyFrame.Battery.VERY_LOW, FindMyFrame.parse("1219D0$key")!!.battery)
        // class 0 (iPhone, Mac ...): the bits are not known to be a battery level
        assertNull(FindMyFrame.parse("1219C0$key")!!.battery)
    }

    @Test
    fun `the low status bits do not change the result`() {
        assertEquals(FindMyFrame.parse("121910$key"), FindMyFrame.parse("12191F$key"))
    }

    @Test
    fun `a near-owner frame is read as near owner`() {
        val frame = FindMyFrame.parse("12021000")!!
        assertEquals(TrackerOwnerState.NEAR_OWNER, frame.ownerState)
        assertEquals(FindMyFrame.DeviceClass.AIRTAG, frame.deviceClass)
    }

    @Test
    fun `a frame cut off after the length still counts without a class`() {
        val frame = FindMyFrame.parse("1219")!!
        assertEquals(TrackerOwnerState.SEPARATED, frame.ownerState)
        assertNull(frame.deviceClass)
        assertNull(frame.battery)
    }

    @Test
    fun `other Apple messages are not Find My frames`() {
        assertNull(FindMyFrame.parse("1005031C6A7B8C")) // Nearby Info
        assertNull(FindMyFrame.parse("0719010203"))     // Proximity Pairing (AirPods popup)
        assertNull(FindMyFrame.parse("1207AABBCC"))     // offline-finding type, unknown length
        assertNull(FindMyFrame.parse("12"))
        assertNull(FindMyFrame.parse(""))
        assertNull(FindMyFrame.parse("12ZZ"))
        assertNull(FindMyFrame.parse(null))
    }

    // ---- Unwanted-tracking standard ----

    @Test
    fun `the DULT frame gives the network and the near-owner bit`() {
        val separated = DultFrame.parse("0200AABBCCDDEEFF")!!
        assertEquals(DultFrame.NETWORK_GOOGLE, separated.networkId)
        assertEquals("Google Find My Device", separated.networkName)
        assertEquals(TrackerOwnerState.SEPARATED, separated.ownerState)

        val nearOwner = DultFrame.parse("0101")!!
        assertEquals("Apple Find My", nearOwner.networkName)
        assertEquals(TrackerOwnerState.NEAR_OWNER, nearOwner.ownerState)
    }

    @Test
    fun `reserved bits next to the near-owner bit are ignored and an unknown network has no name`() {
        val frame = DultFrame.parse("7FFE")!!
        assertEquals(0x7F, frame.networkId)
        assertNull(frame.networkName)
        assertEquals(TrackerOwnerState.SEPARATED, frame.ownerState)
        assertEquals(TrackerOwnerState.NEAR_OWNER, DultFrame.parse("02FF")!!.ownerState)
    }

    @Test
    fun `a DULT frame needs both fixed octets`() {
        assertNull(DultFrame.parse("02"))
        assertNull(DultFrame.parse(""))
        assertNull(DultFrame.parse(null))
    }

    // ---- Find My Device network ----

    @Test
    fun `the Find My Device frame type carries the protection mode`() {
        val normal = FmdnFrame.parse("40" + "11".repeat(20))!!
        assertEquals(false, normal.unwantedTrackingProtection)
        assertEquals(160, normal.keyBits)
        assertEquals(TrackerOwnerState.UNKNOWN, normal.ownerState)

        val protection = FmdnFrame.parse("41" + "11".repeat(20) + "5A")!!
        assertTrue(protection.unwantedTrackingProtection)
        assertEquals(TrackerOwnerState.SEPARATED, protection.ownerState)

        assertEquals(256, FmdnFrame.parse("40" + "11".repeat(32))!!.keyBits)
        assertEquals(256, FmdnFrame.parse("41" + "11".repeat(33))!!.keyBits)
    }

    @Test
    fun `Eddystone frames and odd lengths under the same UUID are not Find My Device frames`() {
        assertNull(FmdnFrame.parse("00" + "11".repeat(17)))  // Eddystone-UID
        assertNull(FmdnFrame.parse("30" + "11".repeat(9)))   // Eddystone-EID
        assertNull(FmdnFrame.parse("40" + "11".repeat(10)))  // right type, no identifier of a known size
        assertNull(FmdnFrame.parse("42" + "11".repeat(20)))
        assertNull(FmdnFrame.parse(null))
    }

    // ---- Beacons ----

    @Test
    fun `an iBeacon frame gives its identifiers`() {
        val beacon = BeaconFrame.parseIBeacon("0215" + "00112233445566778899AABBCCDDEEFF" + "0001" + "01F4" + "C5")!!
        assertEquals("00112233-4455-6677-8899-AABBCCDDEEFF", beacon.proximityUuid)
        assertEquals(1, beacon.major)
        assertEquals(500, beacon.minor)
        assertEquals("iBeacon", beacon.label)
    }

    @Test
    fun `a Find My frame or a short frame is not an iBeacon`() {
        assertNull(BeaconFrame.parseIBeacon("121910$key"))
        assertNull(BeaconFrame.parseIBeacon("0215001122"))
        assertNull(BeaconFrame.parseIBeacon(null))
    }

    @Test
    fun `Eddystone frame types`() {
        assertEquals(BeaconFrame.Eddystone.Kind.UID, BeaconFrame.parseEddystone("00EE" + "11".repeat(16))!!.kind)
        assertEquals(BeaconFrame.Eddystone.Kind.URL, BeaconFrame.parseEddystone("10EE03676F6F")!!.kind)
        assertEquals(BeaconFrame.Eddystone.Kind.EID, BeaconFrame.parseEddystone("30EE" + "11".repeat(8))!!.kind)
        assertNull(BeaconFrame.parseEddystone("20000C80"))               // telemetry only
        assertNull(BeaconFrame.parseEddystone("40" + "11".repeat(20)))   // Find My Device network
        assertNull(BeaconFrame.parseEddystone(""))
    }

    // ---- 16-bit UUIDs ----

    @Test
    fun `only Bluetooth base UUIDs have a 16-bit form`() {
        assertEquals(0xFCB2, shortUuid16OrNull(UUID.fromString("0000FCB2-0000-1000-8000-00805F9B34FB")))
        assertEquals(0xFEAA, shortUuid16OrNull(UUID.fromString("0000feaa-0000-1000-8000-00805f9b34fb")))
        assertNull(shortUuid16OrNull(UUID.fromString("7DFC9000-7D1C-4951-86AA-8D9728F8D66C")))
        assertNull(shortUuid16OrNull(UUID.fromString("0001FCB2-0000-1000-8000-00805F9B34FB"))) // 32-bit
    }
}
