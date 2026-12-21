package com.flockyou.detection.handler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Proximity beacons are stored once they recur, one row per beacon and place
 * ([BeaconSightingGate]), and vehicle phone keys are labelled ([VehicleKeyBeacons]).
 * Addresses, names and positions are made up.
 */
class BeaconSightingGateTest {

    private val t0 = 1_700_000_000_000L
    private val min = 60_000L
    private val lat = 10.0
    private val lon = 20.0
    private val farLat = 10.5

    @Test
    fun `a beacon heard once briefly is not stored`() {
        // Field case: a car passing on the freeway, heard for half a minute
        val gate = BeaconSightingGate()
        for (s in 0..30 step 2) {
            assertNull(gate.rowAddressFor("ib|car", "C1:00:00:00:00:01", t0 + s * 1000L, lat, lon))
        }
    }

    @Test
    fun `a beacon present for two minutes is stored`() {
        // A beacon on the user or in their car is heard continuously
        val gate = BeaconSightingGate()
        // Heard every 30 s (under the 60 s silence that would make a second sighting)
        for (s in 0 until 120 step 30) {
            assertNull(gate.rowAddressFor("ib|tag", "C1:00:00:00:00:02", t0 + s * 1000L, lat, lon))
        }
        assertEquals("C1:00:00:00:00:02", gate.rowAddressFor("ib|tag", "C1:00:00:00:00:02", t0 + 2 * min, lat, lon))
    }

    @Test
    fun `a beacon heard again later is stored at its second sighting, at a new place with its own row`() {
        val gate = BeaconSightingGate()
        assertNull(gate.rowAddressFor("ib|van", "C1:00:00:00:00:03", t0, lat, lon))
        // Hours later, elsewhere, under a rotated address
        val row = gate.rowAddressFor("ib|van", "C1:00:00:00:00:04", t0 + 180 * min, farLat, lon)
        assertEquals("C1:00:00:00:00:04", row)
    }

    @Test
    fun `address rotations at one place share one row`() {
        val gate = BeaconSightingGate()
        gate.rowAddressFor("ib|shop", "C1:00:00:00:00:05", t0, lat, lon)
        val first = gate.rowAddressFor("ib|shop", "C1:00:00:00:00:05", t0 + 2 * min, lat, lon)
        val rotated = gate.rowAddressFor("ib|shop", "C1:00:00:00:00:06", t0 + 3 * min, lat + 0.0005, lon)
        assertEquals(first, rotated)
        // At a different place it is a new row, so a travelling beacon shows up at every place
        val moved = gate.rowAddressFor("ib|shop", "C1:00:00:00:00:07", t0 + 4 * min, farLat, lon)
        assertEquals("C1:00:00:00:00:07", moved)
    }

    @Test
    fun `rows are not joined without positions`() {
        val gate = BeaconSightingGate()
        gate.rowAddressFor("ib|x", "C1:00:00:00:00:08", t0, null, null)
        gate.rowAddressFor("ib|x", "C1:00:00:00:00:08", t0 + 2 * min, null, null)
        assertEquals("C1:00:00:00:00:09", gate.rowAddressFor("ib|x", "C1:00:00:00:00:09", t0 + 3 * min, null, null))
    }

    @Test
    fun `identity includes the name, so cars sharing a minor stay apart`() {
        val frame = BeaconFrame.IBeacon("74278BDA-B644-4520-8F0C-720EAF059935", 0, 1234)
        val a = BeaconSightingGate.identityOf(frame, "S0123456789abcdefC", "C1:00:00:00:00:0A")
        val b = BeaconSightingGate.identityOf(frame, "Sfedcba9876543210C", "C1:00:00:00:00:0B")
        assertNotEquals(a, b)
        // Same beacon, rotated address: same identity
        assertEquals(a, BeaconSightingGate.identityOf(frame, "S0123456789abcdefC", "C1:00:00:00:00:0C"))
    }

    @Test
    fun `old identities are pruned and the table is bounded`() {
        val gate = BeaconSightingGate(maxEntries = 3)
        for (i in 0 until 5) gate.rowAddressFor("ib|$i", "C1:00:00:00:00:1$i", t0 + i, lat, lon)
        assertEquals(3, gate.size)
        gate.prune(t0 + BeaconSightingGate.RETAIN_MS + 10)
        assertEquals(0, gate.size)
    }

    // ---- vehicle phone keys ----

    @Test
    fun `vehicle phone keys are recognised by name or proximity UUID`() {
        val generic = BeaconFrame.IBeacon("00112233-4455-6677-8899-AABBCCDDEEFF", 1, 2)
        val tesla = BeaconFrame.IBeacon(VehicleKeyBeacons.TESLA_PHONE_KEY_PROXIMITY_UUID, 0, 42)
        assertTrue(VehicleKeyBeacons.match("S0123456789abcdefC", generic)!!.maker.startsWith("Tesla"))
        assertTrue(VehicleKeyBeacons.match(null, tesla)!!.maker.startsWith("Tesla"))
        assertTrue(VehicleKeyBeacons.match("Rivian Phone Key", generic)!!.maker.startsWith("Rivian"))
    }

    @Test
    fun `ordinary beacons are not vehicles`() {
        val generic = BeaconFrame.IBeacon("00112233-4455-6677-8899-AABBCCDDEEFF", 1, 2)
        for (name in listOf(null, "iBeacon", "S0123456789ABCDEFC", "S0123456789abcdefD", "S0123456789abcdeC", "Rivian Sensor 2")) {
            assertNull("$name", VehicleKeyBeacons.match(name, generic))
        }
    }
}
