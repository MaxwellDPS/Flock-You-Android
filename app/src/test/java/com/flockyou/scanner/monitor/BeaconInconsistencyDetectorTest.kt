package com.flockyou.scanner.monitor

import com.flockyou.scanner.monitor.BeaconInconsistency.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BeaconInconsistencyDetectorTest {

    private val ap = "AA:BB:CC:00:00:01"

    private fun claims(
        bssid: String = ap,
        beacons: Set<String> = emptySet(),
        responses: Set<String> = emptySet(),
        open: Boolean = false,
        protectedSeen: Boolean = true,
        channels: Map<String, Set<Int>> = emptyMap()
    ) = MonitorApClaims(bssid, responses, beacons, open, protectedSeen, channels, -55)

    // ==================== Network name ====================

    @Test
    fun `two names heard alternately are a conflict`() {
        val detector = BeaconInconsistencyDetector()
        assertTrue(detector.onWindow(listOf(claims(beacons = setOf("Home", "Free WiFi"))), 10_000).isEmpty())
        val found = detector.onWindow(listOf(claims(beacons = setOf("Home", "Free WiFi"))), 20_000).single()
        assertEquals(Kind.SSID, found.kind)
        assertEquals(setOf("Home", "Free WiFi"), setOf(found.ssid, found.otherSsid))
        assertEquals(ap, found.bssid)
    }

    @Test
    fun `a rename is not a conflict even when both names fall in one window`() {
        val detector = BeaconInconsistencyDetector()
        assertTrue(detector.onWindow(listOf(claims(beacons = setOf("Old"))), 10_000).isEmpty())
        // The window in which it was renamed holds both
        assertTrue(detector.onWindow(listOf(claims(beacons = setOf("Old", "New"))), 20_000).isEmpty())
        assertTrue(detector.onWindow(listOf(claims(beacons = setOf("New"))), 30_000).isEmpty())
        assertTrue(detector.onWindow(listOf(claims(beacons = setOf("New"))), 40_000).isEmpty())
    }

    @Test
    fun `hidden beacons next to probe responses with the name are normal`() {
        val detector = BeaconInconsistencyDetector()
        // The collector leaves empty names out, so only the real name arrives
        repeat(5) {
            assertTrue(detector.onWindow(listOf(claims(responses = setOf("Secret"))), 10_000L * (it + 1)).isEmpty())
        }
    }

    @Test
    fun `a multi SSID access point uses one address per network`() {
        val detector = BeaconInconsistencyDetector()
        repeat(4) { round ->
            val seen = listOf(
                claims("AA:BB:CC:00:00:01", beacons = setOf("Corp")),
                claims("AA:BB:CC:00:00:02", beacons = setOf("Guest"), open = true, protectedSeen = false),
                claims("AA:BB:CC:00:00:03", beacons = setOf("IoT"))
            )
            assertTrue(detector.onWindow(seen, 10_000L * (round + 1)).isEmpty())
        }
    }

    @Test
    fun `a karma responder is not also reported as a name conflict`() {
        val detector = BeaconInconsistencyDetector()
        val seen = listOf(claims(responses = setOf("A", "B", "C")))
        detector.onWindow(seen, 10_000, skipSsidConflict = setOf(ap))
        assertTrue(detector.onWindow(seen, 20_000, skipSsidConflict = setOf(ap)).isEmpty())
    }

    // ==================== Security ====================

    @Test
    fun `open and encrypted heard alternately are a conflict`() {
        val detector = BeaconInconsistencyDetector()
        val both = listOf(claims(beacons = setOf("Home"), open = true, protectedSeen = true))
        assertTrue(detector.onWindow(both, 10_000).isEmpty())
        val found = detector.onWindow(both, 20_000).single()
        assertEquals(Kind.SECURITY, found.kind)
        assertEquals("Home", found.ssid)
    }

    @Test
    fun `security changed once is not a conflict`() {
        val detector = BeaconInconsistencyDetector()
        assertTrue(detector.onWindow(listOf(claims(beacons = setOf("Home"), open = true, protectedSeen = false)), 10_000).isEmpty())
        assertTrue(detector.onWindow(listOf(claims(beacons = setOf("Home"), open = true, protectedSeen = true)), 20_000).isEmpty())
        assertTrue(detector.onWindow(listOf(claims(beacons = setOf("Home"))), 30_000).isEmpty())
        assertTrue(detector.onWindow(listOf(claims(beacons = setOf("Home"))), 40_000).isEmpty())
    }

    // ==================== Channel ====================

    @Test
    fun `same name on two channels at once is a conflict`() {
        val detector = BeaconInconsistencyDetector()
        val seen = listOf(claims(beacons = setOf("Home"), channels = mapOf("Home" to setOf(1, 11))))
        assertTrue(detector.onWindow(seen, 10_000).isEmpty())
        val found = detector.onWindow(seen, 20_000).single()
        assertEquals(Kind.CHANNEL, found.kind)
        assertEquals(listOf(1, 11), found.channels)
        assertEquals("Home", found.ssid)
    }

    @Test
    fun `a channel switch is not a conflict`() {
        val detector = BeaconInconsistencyDetector()
        fun on(vararg channel: Int) = listOf(claims(beacons = setOf("Home"), channels = mapOf("Home" to channel.toSet())))
        assertTrue(detector.onWindow(on(1), 10_000).isEmpty())
        assertTrue(detector.onWindow(on(1, 6), 20_000).isEmpty())
        assertTrue(detector.onWindow(on(6), 30_000).isEmpty())
        assertTrue(detector.onWindow(on(6), 40_000).isEmpty())
    }

    @Test
    fun `values not heard again within the window are forgotten`() {
        val detector = BeaconInconsistencyDetector()
        detector.onWindow(listOf(claims(beacons = setOf("Home", "Free WiFi"))), 10_000)
        // More than two minutes later: the earlier sighting no longer pairs up with this one
        assertTrue(detector.onWindow(listOf(claims(beacons = setOf("Home", "Free WiFi"))), 140_000).isEmpty())
    }

    @Test
    fun `forged addresses and values do not grow the tables`() {
        val detector = BeaconInconsistencyDetector()
        repeat(3) { round ->
            val flood = (0 until 3000).map {
                claims(
                    "02:%02X:%02X:00:00:01".format(it shr 8 and 0xFF, it and 0xFF),
                    beacons = (0 until 16).mapTo(HashSet()) { n -> "F$it-$n-$round" }
                )
            }
            val found = detector.onWindow(flood, 10_000L * (round + 1))
            assertTrue(found.size <= BeaconInconsistencyDetector.MAX_TRACKED_APS * 3)
        }
    }
}
