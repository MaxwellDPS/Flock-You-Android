package com.flockyou.detection.tpms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TpmsBaselineLearnerTest {

    private val config = TpmsConfig()
    private val min = 60_000L
    private var now = 1_700_000_000_000L

    private val home = 52.0 to 13.0
    private val work = 52.2 to 13.3
    private val shop = 52.1 to 12.8

    /** Rest at [from], then drive off; [heard] sensors are received in the first minutes. */
    private fun TpmsBaselineLearner.trip(from: Pair<Double, Double>, heard: List<String>, lateHeard: List<String> = emptyList()) {
        now += 60 * min
        onLocation(now, from.first, from.second)            // parked here
        now += 30 * min
        onLocation(now, from.first, from.second)
        heard.forEach { onSighting(it, now) }                // wheels start turning
        now += 1 * min
        onLocation(now, from.first + 0.005, from.second)     // ~550 m away: trip started
        now += 2 * min
        heard.forEach { onSighting(it, now) }
        // Keep driving with a fix every minute, as the app provides while scanning
        for (i in 1..20) {
            now += 1 * min
            onLocation(now, from.first + 0.005 + i * 0.005, from.second)
        }
        lateHeard.forEach { onSighting(it, now) }            // well after the start window
    }

    private val own = listOf("AA000001", "AA000002", "AA000003", "AA000004")

    @Test
    fun `own sensors are learned after enough trip starts from different places`() {
        val l = TpmsBaselineLearner(config)
        l.trip(home, own)
        l.trip(work, own)
        assertTrue(l.proposals(emptySet(), emptySet(), 5).isEmpty())
        l.trip(home, own)
        assertEquals(own.toSet(), l.proposals(emptySet(), emptySet(), 5))
        assertTrue(l.trips >= 3)
    }

    @Test
    fun `sensor heard only when leaving one place is never learned`() {
        // A neighbour who leaves at the same time every morning
        val l = TpmsBaselineLearner(config)
        repeat(6) { l.trip(home, listOf("BB000001")) }
        assertTrue(l.isCandidate("BB000001"))
        assertTrue(l.proposals(emptySet(), emptySet(), 5).isEmpty())
    }

    @Test
    fun `sensor heard only mid-trip is neither candidate nor learned`() {
        val l = TpmsBaselineLearner(config)
        l.trip(home, own, lateHeard = listOf("CC000001"))
        l.trip(work, own, lateHeard = listOf("CC000001"))
        l.trip(shop, own, lateHeard = listOf("CC000001"))
        assertFalse(l.isCandidate("CC000001"))
        assertFalse("CC000001" in l.proposals(emptySet(), emptySet(), 5))
    }

    @Test
    fun `a trip counts once however many frames arrive`() {
        val l = TpmsBaselineLearner(config)
        l.trip(home, listOf("AA000001", "AA000001", "AA000001"))
        assertEquals(1, l.statsFor("AA000001")!!.tripStartHits)
    }

    @Test
    fun `known and rejected sensors are not proposed and slots are respected`() {
        val l = TpmsBaselineLearner(config)
        val all = own + listOf("AA000005", "AA000006")
        l.trip(home, all); l.trip(work, all); l.trip(shop, all)
        assertEquals(6, l.proposals(emptySet(), emptySet(), 10).size)
        assertEquals(2, l.proposals(emptySet(), emptySet(), 2).size)
        assertTrue(l.proposals(emptySet(), emptySet(), 0).isEmpty())
        val p = l.proposals(known = setOf("AA000001"), rejected = setOf("AA000002"), slots = 10)
        assertFalse("AA000001" in p)
        assertFalse("AA000002" in p)
        assertEquals(4, p.size)
    }

    @Test
    fun `sightings while parked do not count as a trip start`() {
        val l = TpmsBaselineLearner(config)
        l.onLocation(now, home.first, home.second)
        repeat(10) {
            now += 5 * min
            l.onLocation(now, home.first, home.second)
            l.onSighting("DD000001", now)
        }
        assertEquals(0, l.trips)
        assertFalse(l.isCandidate("DD000001"))
    }

    @Test
    fun `state survives export and import`() {
        val l = TpmsBaselineLearner(config)
        l.trip(home, own); l.trip(work, own); l.trip(home, own)
        val restored = TpmsBaselineLearner(config).also { it.importState(l.exportState()) }
        assertEquals(l.trips, restored.trips)
        assertEquals(own.toSet(), restored.proposals(emptySet(), emptySet(), 5))
    }

    @Test
    fun `forget removes a sensor`() {
        val l = TpmsBaselineLearner(config)
        l.trip(home, own)
        l.forget("AA000001")
        assertFalse(l.isCandidate("AA000001"))
        assertTrue(l.isCandidate("AA000002"))
    }
}
