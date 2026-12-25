package com.flockyou.scanner.monitor

import com.flockyou.data.model.DetectionPattern
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.PatternType
import com.flockyou.detection.config.DetectionConstants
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
        assertEquals(DeviceType.CELLEBRITE_FORENSICS, match.deviceType)
        assertEquals(listOf("Cellebrite_UFED"), match.ssids)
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
    fun `several devices and names of one kind are one match with a count and the strongest signal`() {
        val matcher = ProbeRequestMatcher()
        val stations = listOf(
            station("DA:A1:19:00:00:01", "Cellebrite_UFED", signal = -70),
            station("DA:A1:19:00:00:02", "cellebrite-lab", "Cellebrite_UFED", signal = -41),
            station("10:20:30:40:50:60", "Cellebrite_UFED", signal = null)
        )
        val match = matcher.onWindow(stations, emptyList(), 10_000).single()
        assertEquals(3, match.devices)
        assertEquals(-41, match.signalDbm)
        assertEquals(setOf("Cellebrite_UFED", "cellebrite-lab"), match.ssids.toSet())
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
    fun `a kind already reported is reported again once a minute, whatever the name`() {
        val matcher = ProbeRequestMatcher()
        assertEquals(1, matcher.onWindow(listOf(station("DA:A1:19:00:00:01", "Cellebrite_UFED")), emptyList(), 10_000).size)
        assertTrue(matcher.onWindow(listOf(station("DA:A1:19:00:00:01", "cellebrite-2")), emptyList(), 20_000).isEmpty())
        assertTrue(matcher.onWindow(listOf(station("DA:A1:19:00:00:01", "cellebrite-3")), emptyList(), 60_000).isEmpty())
        assertEquals(listOf("cellebrite-4"), matcher.onWindow(listOf(station("DA:A1:19:00:00:01", "cellebrite-4")), emptyList(), 70_000).single().ssids)
    }

    /** A matcher whose signatures cover every reportable kind: name "T<n>-..." is kind number n. */
    private fun everyKindMatcher(): ProbeRequestMatcher {
        val kinds = ProbeRequestMatcher.DEVICE_TYPES.toList()
        return ProbeRequestMatcher(match = { ssid ->
            ssid.removePrefix("T").substringBefore('-').toIntOrNull()?.let { n ->
                DetectionPattern(PatternType.SSID_REGEX, "^T$n-.*", kinds[n % kinds.size], null, 90, "test signature $n")
            }
        })
    }

    @Test
    fun `a thousand forged names of one signature are one finding with the two newest names`() {
        val matcher = ProbeRequestMatcher()
        // One transmitter cycling names and addresses
        val stations = (0 until 1000).map { station("DA:A1:19:00:%02X:%02X".format(it shr 8, it and 0xFF), "flock-%04d".format(it)) }
        val found = matcher.onWindow(stations, emptyList(), 10_000)
        // Bound: one finding per kind of equipment, here one kind
        assertEquals(1, found.size)
        assertEquals(DeviceType.FLOCK_SAFETY_CAMERA, found.single().deviceType)
        assertEquals(ProbeRequestMatcher.MAX_NAMES, found.single().ssids.size)
    }

    @Test
    fun `forged names across every signature are paced to four new findings per ten minutes`() {
        val matcher = everyKindMatcher()
        val kinds = ProbeRequestMatcher.DEVICE_TYPES.size
        fun flood(round: Int) = (0 until 1000).map {
            station("DA:A1:19:%02X:%02X:%02X".format(round, it shr 8, it and 0xFF), "T${it % kinds}-$round-$it")
        }
        // Bound 1: one window, 1,000 distinct matching names over 15 kinds -> 4 findings
        val first = matcher.onWindow(flood(0), emptyList(), 0)
        assertEquals(DetectionConstants.Wifi.PROBE_MATCH_NEW_ROWS_MAX, first.size)
        assertEquals(4, first.mapTo(HashSet()) { it.deviceType }.size)

        // Bound 2: ten minutes of it, a window every 10 s -> still only those 4 kinds (4 rows),
        // each refreshed at most once a minute: 4 first reports + 4 * 9 refreshes
        var reports = first.size
        val seenKinds = first.mapTo(HashSet()) { it.deviceType }
        for (round in 1 until 60) {
            val found = matcher.onWindow(flood(round), emptyList(), round * 10_000L)
            reports += found.size
            found.mapTo(seenKinds) { it.deviceType }
        }
        assertEquals(4, seenKinds.size)
        assertEquals(4 + 4 * 9, reports)

        // Bound 3: however long it goes on there are never more kinds than DEVICE_TYPES
        for (round in 60 until 2000) matcher.onWindow(flood(round % 250), emptyList(), round * 10_000L).mapTo(seenKinds) { it.deviceType }
        assertEquals(kinds, seenKinds.size)
        assertEquals(15, kinds)
    }

    @Test
    fun `names are cleaned and cut`() {
        assertEquals("flock-1", ProbeRequestMatcher.cleanName("flock\u0000-\u202E1\n"))
        assertEquals(ProbeRequestMatcher.MAX_NAME_CHARS, ProbeRequestMatcher.cleanName("x".repeat(200)).length)
        val matcher = ProbeRequestMatcher()
        val match = matcher.onWindow(listOf(station("DA:A1:19:00:00:01", "flock-\u0007\u202Eabc")), emptyList(), 10_000).single()
        assertEquals(listOf("flock-abc"), match.ssids)
    }

    @Test
    fun `the device types that count are surveillance and forensics equipment only`() {
        val consumer = setOf(
            DeviceType.RING_DOORBELL, DeviceType.NEST_CAMERA, DeviceType.WYZE_CAMERA, DeviceType.ARLO_CAMERA,
            DeviceType.EUFY_CAMERA, DeviceType.BLINK_CAMERA, DeviceType.UNKNOWN_SURVEILLANCE, DeviceType.HIDDEN_CAMERA
        )
        assertTrue(ProbeRequestMatcher.DEVICE_TYPES.intersect(consumer).isEmpty())
    }

    @Test
    fun `clock set back does not hold a kind back`() {
        val matcher = ProbeRequestMatcher()
        val stations = listOf(station("DA:A1:19:00:00:01", "Cellebrite_UFED"))
        assertEquals(1, matcher.onWindow(stations, emptyList(), 10_000_000).size)
        assertEquals(1, matcher.onWindow(stations, emptyList(), 10_000).size)
    }
}
