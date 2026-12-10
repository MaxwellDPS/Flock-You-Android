package com.flockyou.scanner.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KarmaResponderDetectorTest {

    private val ap = "AA:BB:CC:00:00:01"

    private fun claims(bssid: String, responses: Set<String>, beacons: Set<String> = emptySet()) =
        MonitorApClaims(bssid, responses, beacons, openSeen = true, protectedSeen = false, channelsBySsid = emptyMap(), signalDbm = -50)

    @Test
    fun `one address answering for three names is reported`() {
        val detector = KarmaResponderDetector()
        val found = detector.onWindow(listOf(claims(ap, setOf("Home", "Cafe", "Airport"))), 10_000).single()
        assertEquals(ap, found.bssid)
        assertEquals(listOf("Home", "Cafe", "Airport"), found.ssids)
        assertFalse(found.high)
        assertEquals(-50, found.signalDbm)
    }

    @Test
    fun `names add up across windows inside a minute`() {
        val detector = KarmaResponderDetector()
        assertTrue(detector.onWindow(listOf(claims(ap, setOf("Home"))), 10_000).isEmpty())
        assertTrue(detector.onWindow(listOf(claims(ap, setOf("Cafe"))), 20_000).isEmpty())
        assertEquals(3, detector.onWindow(listOf(claims(ap, setOf("Airport"))), 30_000).single().ssids.size)
    }

    @Test
    fun `eight names is high confidence`() {
        val detector = KarmaResponderDetector()
        val names = (1..8).mapTo(LinkedHashSet()) { "Net$it" }
        assertTrue(detector.onWindow(listOf(claims(ap, names)), 10_000).single().high)
    }

    @Test
    fun `an ordinary access point and a renamed one are not reported`() {
        val detector = KarmaResponderDetector()
        assertTrue(detector.onWindow(listOf(claims(ap, setOf("Home"))), 10_000).isEmpty())
        // Renamed: two names in all
        assertTrue(detector.onWindow(listOf(claims(ap, setOf("Home 2"))), 20_000).isEmpty())
        assertTrue(detector.onWindow(listOf(claims(ap, setOf("Home 2"))), 30_000).isEmpty())
    }

    @Test
    fun `names in beacons are not counted`() {
        val detector = KarmaResponderDetector()
        val seen = claims(ap, responses = setOf("Home"), beacons = setOf("A", "B", "C", "D"))
        assertTrue(detector.onWindow(listOf(seen), 10_000).isEmpty())
    }

    @Test
    fun `many access points each answering for their own network are not reported`() {
        val detector = KarmaResponderDetector()
        val many = (0 until 50).map { claims("AA:BB:CC:00:01:%02X".format(it), setOf("Net$it")) }
        assertTrue(detector.onWindow(many, 10_000).isEmpty())
    }

    @Test
    fun `names older than the window no longer count`() {
        val detector = KarmaResponderDetector()
        detector.onWindow(listOf(claims(ap, setOf("Home", "Cafe"))), 10_000)
        // 61 s later only the new name is inside the window
        assertTrue(detector.onWindow(listOf(claims(ap, setOf("Airport"))), 71_000).isEmpty())
    }

    @Test
    fun `a responder keeps being reported while it goes on and stops when it stops`() {
        val detector = KarmaResponderDetector()
        val seen = listOf(claims(ap, setOf("Home", "Cafe", "Airport")))
        assertEquals(1, detector.onWindow(seen, 10_000).size)
        assertEquals(1, detector.onWindow(seen, 20_000).size)
        assertTrue(detector.onWindow(emptyList(), 200_000).isEmpty())
    }

    @Test
    fun `forged addresses and names do not grow the tables`() {
        val detector = KarmaResponderDetector()
        val flood = (0 until 5000).map {
            claims("02:%02X:%02X:00:00:01".format(it shr 8 and 0xFF, it and 0xFF), (0 until 16).mapTo(HashSet()) { n -> "F$it-$n" })
        }
        val found = detector.onWindow(flood, 10_000)
        assertTrue(found.size <= KarmaResponderDetector.MAX_TRACKED_APS)
        repeat(20) { round ->
            detector.onWindow(listOf(claims(ap, (0 until 16).mapTo(HashSet()) { "R$round-$it" })), 10_000)
        }
        val one = detector.onWindow(emptyList(), 10_000).first { it.bssid == ap }
        assertEquals(KarmaResponderDetector.MAX_SSIDS_PER_AP, one.ssids.size)
    }
}
