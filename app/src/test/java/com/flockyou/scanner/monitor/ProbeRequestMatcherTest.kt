package com.flockyou.scanner.monitor

import com.flockyou.data.model.DeviceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeRequestMatcherTest {

    private fun station(mac: String, vararg probed: String, signal: Int? = -60) = MonitorStation(
        mac = mac, signalDbm = signal, bssid = null, probedSsids = probed.toSet(), frames = probed.size,
        randomized = Dot11Frame.isLocallyAdministered(mac), frequencyMhz = 2437
    )

    private fun ap(ssid: String) = MonitorAccessPoint("AA:BB:CC:00:00:01", ssid, 2437, -50, "[ESS]", ssid.isEmpty())

    @Test
    fun `a device asking for a forensics tool network is matched`() {
        val matcher = ProbeRequestMatcher()
        val match = matcher.onWindow(listOf(station("DA:A1:19:00:00:01", "Cellebrite_UFED", signal = -48)), emptyList(), 10_000).single()
        assertEquals("Cellebrite_UFED", match.ssid)
        assertEquals(DeviceType.CELLEBRITE_FORENSICS, match.pattern.deviceType)
        assertEquals(1, match.devices)
        assertEquals(-48, match.signalDbm)
    }

    @Test
    fun `ordinary probe requests produce nothing`() {
        val matcher = ProbeRequestMatcher()
        val stations = listOf(
            station("DA:A1:19:00:00:01", "MyHomeWifi", "Starbucks WiFi", "eduroam"),
            station("10:20:30:40:50:60", "Hotel Guest", "FRITZ!Box 7590"),
            station("DA:A1:19:00:00:02")
        )
        assertTrue(matcher.onWindow(stations, emptyList(), 10_000).isEmpty())
    }

    @Test
    fun `consumer camera and router signatures are not reported for clients`() {
        val matcher = ProbeRequestMatcher()
        // Matches the Ring signature, which says nothing about the phone asking for it
        assertTrue(matcher.onWindow(listOf(station("DA:A1:19:00:00:01", "Ring-Setup-1234", "ring_doorbell")), emptyList(), 10_000).isEmpty())
    }

    @Test
    fun `a name that an access point here is advertising is left to that access point`() {
        val matcher = ProbeRequestMatcher()
        val stations = listOf(station("DA:A1:19:00:00:01", "Cellebrite_UFED"))
        assertTrue(matcher.onWindow(stations, listOf(ap("Cellebrite_UFED")), 10_000).isEmpty())
    }

    @Test
    fun `several devices asking for one name are one match with a count and the strongest signal`() {
        val matcher = ProbeRequestMatcher()
        val stations = listOf(
            station("DA:A1:19:00:00:01", "Cellebrite_UFED", signal = -70),
            station("DA:A1:19:00:00:02", "Cellebrite_UFED", signal = -41),
            station("10:20:30:40:50:60", "Cellebrite_UFED", signal = null)
        )
        val match = matcher.onWindow(stations, emptyList(), 10_000).single()
        assertEquals(3, match.devices)
        assertEquals(-41, match.signalDbm)
    }

    @Test
    fun `the result names no device`() {
        val matcher = ProbeRequestMatcher()
        val mac = "10:20:30:40:50:60"
        val match = matcher.onWindow(listOf(station(mac, "Cellebrite_UFED")), emptyList(), 10_000).single()
        assertTrue(mac !in match.toString())
        assertTrue("10:20:30" !in match.toString())
    }

    @Test
    fun `a matched name is reported once a minute`() {
        val matcher = ProbeRequestMatcher()
        val stations = listOf(station("DA:A1:19:00:00:01", "Cellebrite_UFED"))
        assertEquals(1, matcher.onWindow(stations, emptyList(), 10_000).size)
        assertTrue(matcher.onWindow(stations, emptyList(), 20_000).isEmpty())
        assertTrue(matcher.onWindow(stations, emptyList(), 60_000).isEmpty())
        assertEquals(1, matcher.onWindow(stations, emptyList(), 70_000).size)
    }

    @Test
    fun `a flood of matching names is bounded per window`() {
        val matcher = ProbeRequestMatcher()
        val stations = (0 until 500).map { station("DA:A1:19:00:%02X:%02X".format(it shr 8, it and 0xFF), "cellebrite-$it") }
        assertEquals(ProbeRequestMatcher.MAX_MATCHES_PER_WINDOW, matcher.onWindow(stations, emptyList(), 10_000).size)
    }

    @Test
    fun `the device types that count are surveillance and forensics equipment only`() {
        val consumer = setOf(
            DeviceType.RING_DOORBELL, DeviceType.NEST_CAMERA, DeviceType.WYZE_CAMERA, DeviceType.ARLO_CAMERA,
            DeviceType.EUFY_CAMERA, DeviceType.BLINK_CAMERA, DeviceType.UNKNOWN_SURVEILLANCE, DeviceType.HIDDEN_CAMERA
        )
        assertTrue(ProbeRequestMatcher.DEVICE_TYPES.intersect(consumer).isEmpty())
    }
}
