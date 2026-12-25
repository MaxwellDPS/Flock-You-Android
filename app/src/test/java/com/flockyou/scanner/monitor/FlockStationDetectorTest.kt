package com.flockyou.scanner.monitor

import com.flockyou.scanner.monitor.FlockStationDetector.Strength
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Flock cameras as WiFi stations. Addresses are made up under the listed prefixes. */
class FlockStationDetectorTest {

    private fun station(mac: String, signal: Int? = -70) = MonitorStation(
        mac = mac, signalDbm = signal, bssid = null, probedSsids = emptySet(), frames = 3,
        randomized = false, frequencyMhz = 2437
    )

    @Test
    fun `prefixes are classified by provenance`() {
        assertEquals(Strength.REGISTERED_OUI, FlockStationDetector.strengthOf("b4:1e:52:00:11:22"))
        assertEquals(Strength.FIRMWARE_DEFAULT_MAC, FlockStationDetector.strengthOf("00:03:7F:50:00:01"))
        assertEquals(Strength.COMMUNITY_OUI, FlockStationDetector.strengthOf("70-C9-4E-AA-BB-CC"))
        assertEquals(Strength.COMMUNITY_OUI, FlockStationDetector.strengthOf("82:6B:F2:01:02:03"))
        assertNull(FlockStationDetector.strengthOf("C8:3A:10:F7:22:01"))
        assertEquals(29, FlockStationDetector.COMMUNITY.size)
        // Removed: a Samsung TV and two ESP32 gadgets were counted as cameras
        for (mac in listOf("48:27:EA:01:02:03", "A4:CF:12:01:02:03", "3C:71:BF:01:02:03")) {
            assertNull(mac, FlockStationDetector.strengthOf(mac))
        }
    }

    @Test
    fun `stations are counted per strength with the strongest signal and no address`() {
        val detector = FlockStationDetector(repeatMs = 60_000L)
        val out = detector.onWindow(
            listOf(
                station("B4:1E:52:00:11:22", -80), station("B4:1E:52:00:11:23", -60),
                station("70:C9:4E:AA:BB:CC", -50), station("C8:3A:10:F7:22:01", -40)
            ),
            nowMs = 1_000L
        )
        assertEquals(listOf(Strength.REGISTERED_OUI, Strength.COMMUNITY_OUI), out.map { it.strength })
        assertEquals(2, out[0].devices)
        assertEquals(-60, out[0].signalDbm)
        assertEquals(1, out[1].devices)
    }

    @Test
    fun `a strength is reported once per repeat period`() {
        val detector = FlockStationDetector(repeatMs = 60_000L)
        val cam = listOf(station("B4:1E:52:00:11:22"))
        assertEquals(1, detector.onWindow(cam, 1_000L).size)
        assertTrue(detector.onWindow(cam, 30_000L).isEmpty())
        assertEquals(1, detector.onWindow(cam, 61_500L).size)
    }

    @Test
    fun `no stations or no matching stations give nothing`() {
        val detector = FlockStationDetector()
        assertTrue(detector.onWindow(emptyList(), 1L).isEmpty())
        assertTrue(detector.onWindow(listOf(station("C8:3A:10:F7:22:01")), 1L).isEmpty())
    }
}
