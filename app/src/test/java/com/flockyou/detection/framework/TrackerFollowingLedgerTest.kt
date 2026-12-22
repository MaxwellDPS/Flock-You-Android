package com.flockyou.detection.framework

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Device identity across address rotation and the per-device distinct-place count.
 * Addresses and coordinates are made up (shape of the v0.0.5 test drive evidence).
 */
class TrackerFollowingLedgerTest {

    private val type = "AIRTAG"
    private val family = "AIRTAG|76||1219"
    private val min = 60_000L

    // Places ~1.1 km apart along a made-up route
    private fun lat(place: Int) = 10.0 + place * 0.01
    private val lon = 20.0

    private fun TrackerFollowingLedger.at(mac: String, t: Long, place: Int?, rssi: Int = -60) =
        record(mac, type, family, rssi, place?.let { lat(it) }, place?.let { lon }, t)

    @Test
    fun `one tag rotating its address keeps one device and accumulates places`() {
        val ledger = TrackerFollowingLedger()
        ledger.at("C1:00:00:00:00:01", 0, place = 0)
        ledger.at("C1:00:00:00:00:01", 6 * min, place = 1)
        // Rotation: old address last heard at 6 min, new address 40 s later, same signal
        ledger.at("D2:00:00:00:00:02", 6 * min + 40_000, place = 1, rssi = -63)
        ledger.at("D2:00:00:00:00:02", 12 * min, place = 2)
        // The link was made at 12 min; it has held for five minutes at the next sighting
        ledger.at("D2:00:00:00:00:02", 17 * min + 30_000, place = 2)

        val summary = ledger.summary("D2:00:00:00:00:02")!!
        assertEquals(listOf("C1:00:00:00:00:01", "D2:00:00:00:00:02"), summary.addresses)
        assertEquals(3, summary.distinctPlaces)
        assertEquals(ledger.deviceKeyFor("C1:00:00:00:00:01"), summary.deviceKey)
    }

    @Test
    fun `a fresh link does not hand the old address's history to the new one`() {
        // Drive of 2026-12-17: the user's own Tile, heard all day, is missed for two minutes
        // and a stranger's Tile is heard in that gap
        val ledger = TrackerFollowingLedger()
        for (i in 0..120) ledger.at("D7:00:00:00:00:01", i * 5 * min, place = if (i < 100) 0 else 1)
        val gapStart = 120 * 5 * min
        ledger.at("37:00:00:00:00:02", gapStart + 40_000, place = 2)
        ledger.at("37:00:00:00:00:02", gapStart + 2 * min, place = 2)

        val linked = ledger.summary("37:00:00:00:00:02")!!
        assertEquals("linked", ledger.deviceKeyFor("D7:00:00:00:00:01"), linked.deviceKey)
        assertEquals("only its own place", 1, linked.distinctPlaces)
        assertTrue(linked.sightings.all { it.mac == "37:00:00:00:00:02" })
        assertEquals(gapStart + 40_000, linked.presenceStart)

        // The user's Tile is heard again: two devices, and nothing was inherited meanwhile
        ledger.at("D7:00:00:00:00:01", gapStart + 3 * min, place = 2)
        assertNotEquals(ledger.deviceKeyFor("D7:00:00:00:00:01"), ledger.deviceKeyFor("37:00:00:00:00:02"))
        assertEquals(1, ledger.summary("37:00:00:00:00:02")!!.distinctPlaces)
        assertEquals(0L, ledger.summary("D7:00:00:00:00:01")!!.presenceStart)
    }

    @Test
    fun `two tags heard at the same time are never one device`() {
        val ledger = TrackerFollowingLedger()
        // Interleaved: both addresses keep being heard
        for (i in 0 until 6) {
            ledger.at("C1:00:00:00:00:01", i * 2 * min, place = i)
            ledger.at("D2:00:00:00:00:02", i * 2 * min + 20_000, place = i)
        }
        assertNotEquals(ledger.deviceKeyFor("C1:00:00:00:00:01"), ledger.deviceKeyFor("D2:00:00:00:00:02"))
        assertEquals(listOf("C1:00:00:00:00:01"), ledger.summary("C1:00:00:00:00:01")!!.addresses)
        assertEquals(listOf("D2:00:00:00:00:02"), ledger.summary("D2:00:00:00:00:02")!!.addresses)
    }

    @Test
    fun `very different signal at the hand-over keeps addresses apart`() {
        val ledger = TrackerFollowingLedger()
        ledger.at("C1:00:00:00:00:01", 0, place = 0, rssi = -42)
        ledger.at("D2:00:00:00:00:02", 30_000, place = 0, rssi = -90)
        ledger.at("D2:00:00:00:00:02", 3 * min, place = 0, rssi = -90)
        assertNotEquals(ledger.deviceKeyFor("C1:00:00:00:00:01"), ledger.deviceKeyFor("D2:00:00:00:00:02"))
    }

    @Test
    fun `a long silence is not a hand-over`() {
        val ledger = TrackerFollowingLedger()
        ledger.at("C1:00:00:00:00:01", 0, place = 0)
        ledger.at("D2:00:00:00:00:02", 10 * min, place = 1)
        ledger.at("D2:00:00:00:00:02", 12 * min, place = 1)
        assertNotEquals(ledger.deviceKeyFor("C1:00:00:00:00:01"), ledger.deviceKeyFor("D2:00:00:00:00:02"))
    }

    @Test
    fun `two devices that could both be the predecessor make the hand-over ambiguous`() {
        val ledger = TrackerFollowingLedger()
        ledger.at("C1:00:00:00:00:01", 0, place = 0)
        ledger.at("C3:00:00:00:00:03", 5_000, place = 0)
        ledger.at("D2:00:00:00:00:02", 40_000, place = 0)
        ledger.at("D2:00:00:00:00:02", 3 * min, place = 0)
        val key = ledger.deviceKeyFor("D2:00:00:00:00:02")
        assertNotEquals(ledger.deviceKeyFor("C1:00:00:00:00:01"), key)
        assertNotEquals(ledger.deviceKeyFor("C3:00:00:00:00:03"), key)
    }

    @Test
    fun `a second new address in the same hand-over window undoes the link`() {
        val ledger = TrackerFollowingLedger()
        ledger.at("C1:00:00:00:00:01", 0, place = 0)
        ledger.at("D2:00:00:00:00:02", 20_000, place = 0)
        ledger.at("D2:00:00:00:00:02", 95_000, place = 0)
        assertEquals(ledger.deviceKeyFor("C1:00:00:00:00:01"), ledger.deviceKeyFor("D2:00:00:00:00:02"))
        // Another fitting address appears: which one is the successor is not known
        ledger.at("E4:00:00:00:00:04", 110_000, place = 0)
        assertNotEquals(ledger.deviceKeyFor("C1:00:00:00:00:01"), ledger.deviceKeyFor("D2:00:00:00:00:02"))
        assertNotEquals(ledger.deviceKeyFor("C1:00:00:00:00:01"), ledger.deviceKeyFor("E4:00:00:00:00:04"))
    }

    @Test
    fun `a rival new address before the link is confirmed prevents it`() {
        val ledger = TrackerFollowingLedger()
        ledger.at("C1:00:00:00:00:01", 0, place = 0)
        ledger.at("D2:00:00:00:00:02", 30_000, place = 0)
        ledger.at("E4:00:00:00:00:04", 100_000, place = 0)
        ledger.at("D2:00:00:00:00:02", 150_000, place = 0)
        ledger.at("E4:00:00:00:00:04", 160_000, place = 0)
        val c1 = ledger.deviceKeyFor("C1:00:00:00:00:01")
        assertNotEquals(c1, ledger.deviceKeyFor("D2:00:00:00:00:02"))
        assertNotEquals(c1, ledger.deviceKeyFor("E4:00:00:00:00:04"))
    }

    @Test
    fun `the first sighting of a new address is never linked (overlap not yet ruled out)`() {
        val ledger = TrackerFollowingLedger()
        ledger.at("C1:00:00:00:00:01", 0, place = 0)
        ledger.at("D2:00:00:00:00:02", 20_000, place = 0)
        assertNotEquals(ledger.deviceKeyFor("C1:00:00:00:00:01"), ledger.deviceKeyFor("D2:00:00:00:00:02"))
    }

    @Test
    fun `old address heard again after a link splits the devices and their places`() {
        val ledger = TrackerFollowingLedger()
        ledger.at("C1:00:00:00:00:01", 0, place = 0)
        ledger.at("D2:00:00:00:00:02", 30_000, place = 1)
        ledger.at("D2:00:00:00:00:02", 7 * min, place = 2)
        // C1 is still around: D2 was somebody else all along
        ledger.at("C1:00:00:00:00:01", 8 * min, place = 0)

        val c1 = ledger.summary("C1:00:00:00:00:01")!!
        val d2 = ledger.summary("D2:00:00:00:00:02")!!
        assertNotEquals(c1.deviceKey, d2.deviceKey)
        assertEquals(listOf("C1:00:00:00:00:01"), c1.addresses)
        assertTrue(c1.sightings.all { it.mac == "C1:00:00:00:00:01" })
        assertEquals(1, c1.distinctPlaces)
    }

    @Test
    fun `passing tags at many places never add up to one following device`() {
        // Test-drive shape: several AirTags in traffic, each heard once, RSSI flipping
        val ledger = TrackerFollowingLedger()
        val macs = listOf("C9:0C:00:00:00:01", "CA:71:00:00:00:02", "C1:93:00:00:00:03",
            "EF:8B:00:00:00:04", "EB:15:00:00:00:05", "C3:90:00:00:00:06")
        macs.forEachIndexed { i, mac ->
            ledger.at(mac, i * 6 * min, place = i, rssi = if (i % 2 == 0) -42 else -90)
        }
        macs.forEach { assertEquals(it, 1, ledger.summary(it)!!.distinctPlaces) }
    }

    @Test
    fun `presence clock restarts after a long gap`() {
        val ledger = TrackerFollowingLedger()
        ledger.at("C1:00:00:00:00:01", 0, place = 0)
        ledger.at("C1:00:00:00:00:01", 60 * min, place = 0)
        ledger.at("C1:00:00:00:00:01", 61 * min, place = 0)
        assertEquals(60 * min, ledger.summary("C1:00:00:00:00:01")!!.presenceStart)
    }

    @Test
    fun `distinct places need distance and five minutes since the last place`() {
        // A drive: a sighting every 30 s, each ~300 m further, for 4 minutes -> one place
        val drive = (0 until 8).map { DistinctPlaces.Point(it * 30_000L, 10.0 + it * 0.003, 20.0) }
        assertEquals(1, DistinctPlaces.count(drive))
        // Three stops 10 minutes apart -> three places
        val stops = (0 until 3).map { DistinctPlaces.Point(it * 10 * min, 10.0 + it * 0.01, 20.0) }
        assertEquals(3, DistinctPlaces.count(stops))
        // Back at the first place later: not a new place
        val back = stops + DistinctPlaces.Point(40 * min, 10.0, 20.0)
        assertEquals(3, DistinctPlaces.count(back))
    }

    // ---------------- hand-over in traffic (drive of 2026-12-21) ----------------

    /** A device in the car: heard every 30 s from [from] to [to], one place per 6 minutes. */
    private fun TrackerFollowingLedger.ride(mac: String, from: Long, to: Long, firstRssi: Int = -66) {
        var t = from
        while (t <= to) {
            at(mac, t, place = (t / (6 * min)).toInt(), rssi = if (t == from) firstRssi else -66)
            t += 30_000
        }
    }

    @Test
    fun `a device riding along keeps its history past strangers and one odd reading`() {
        val ledger = TrackerFollowingLedger()
        ledger.ride("C1:00:00:00:00:01", 0, 16 * min)
        // Strangers in traffic: one goes silent just before, one appears just after the rotation
        ledger.at("A1:00:00:00:00:0A", 16 * min - 20_000, place = 2, rssi = -70)
        ledger.at("A2:00:00:00:00:0B", 16 * min + 50_000, place = 2, rssi = -70)
        // First reading of the new address is 16 dB off, as in a moving car
        ledger.ride("D2:00:00:00:00:02", 16 * min + 10_000, 32 * min, firstRssi = -82)

        val summary = ledger.summary("D2:00:00:00:00:02")!!
        assertEquals(listOf("C1:00:00:00:00:01", "D2:00:00:00:00:02"), summary.addresses)
        assertTrue("places carried over: ${summary.distinctPlaces}", summary.distinctPlaces >= 5)
        assertEquals(0L, summary.presenceStart)
    }

    @Test
    fun `two devices that both ride along and rotate together stay apart`() {
        val ledger = TrackerFollowingLedger()
        ledger.ride("C1:00:00:00:00:01", 0, 16 * min)
        ledger.ride("C3:00:00:00:00:03", 0, 16 * min)
        ledger.ride("D2:00:00:00:00:02", 16 * min + 10_000, 32 * min)
        ledger.ride("D4:00:00:00:00:04", 16 * min + 15_000, 32 * min)
        for (mac in listOf("D2:00:00:00:00:02", "D4:00:00:00:00:04")) {
            assertEquals(listOf(mac), ledger.summary(mac)!!.addresses)
        }
    }

    @Test
    fun `a device that never travelled is not the predecessor of one that does`() {
        val ledger = TrackerFollowingLedger()
        ledger.at("C1:00:00:00:00:01", 0, place = 0, rssi = -66)
        ledger.at("C3:00:00:00:00:03", 1_000, place = 0, rssi = -66)
        ledger.ride("D2:00:00:00:00:02", 10_000, 16 * min)
        assertEquals(listOf("D2:00:00:00:00:02"), ledger.summary("D2:00:00:00:00:02")!!.addresses)
    }

    @Test
    fun `a travelling link is undone when the old address is heard again`() {
        val ledger = TrackerFollowingLedger()
        ledger.ride("C1:00:00:00:00:01", 0, 16 * min)
        ledger.at("A2:00:00:00:00:0B", 16 * min + 50_000, place = 2, rssi = -70)
        ledger.ride("D2:00:00:00:00:02", 16 * min + 10_000, 32 * min)
        assertEquals(ledger.deviceKeyFor("C1:00:00:00:00:01"), ledger.deviceKeyFor("D2:00:00:00:00:02"))
        ledger.at("C1:00:00:00:00:01", 33 * min, place = 5, rssi = -66)
        assertNotEquals(ledger.deviceKeyFor("C1:00:00:00:00:01"), ledger.deviceKeyFor("D2:00:00:00:00:02"))
    }
}
