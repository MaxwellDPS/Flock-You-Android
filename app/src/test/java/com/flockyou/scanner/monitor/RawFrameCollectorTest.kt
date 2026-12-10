package com.flockyou.scanner.monitor

import com.flockyou.scanner.monitor.MonitorTestFrames as F
import com.flockyou.scanner.monitor.RawFrameTestFrames as R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RawFrameCollectorTest {

    private val ap = "AA:BB:CC:00:00:01"
    private val sta = "10:20:30:40:50:60"

    private fun MonitorFrameAggregator.feed(frame: ByteArray, frequency: Int = 2437, signal: Int = -60) =
        onRecord(F.record(frame, F.radiotap(frequency, signal)))

    // ==================== Hidden network names ====================

    @Test
    fun `name of a hidden network is kept for later windows`() {
        val agg = MonitorFrameAggregator()
        agg.feed(F.beacon(ap, ""))
        agg.feed(F.beacon(ap, "Secret", probeResponse = true))
        val first = agg.drain(1).accessPoints.single()
        assertEquals("Secret", first.ssid)
        assertTrue(first.nameRevealed)
        assertFalse(first.hidden)

        // Later only the hidden beacon is heard: the access point keeps its name
        agg.feed(F.beacon(ap, ""))
        val later = agg.drain(2).accessPoints.single()
        assertEquals("Secret", later.ssid)
        assertTrue(later.nameRevealed)
        assertFalse(later.hidden)
    }

    @Test
    fun `association request names a hidden network`() {
        val agg = MonitorFrameAggregator()
        agg.feed(F.beacon(ap, ""))
        agg.feed(R.associationRequest(sta, ap, "Secret"))
        assertEquals("Secret", agg.drain(1).accessPoints.single().ssid)
    }

    @Test
    fun `hidden network without a name stays hidden`() {
        val agg = MonitorFrameAggregator()
        agg.feed(F.beacon(ap, ""))
        val seen = agg.drain(1).accessPoints.single()
        assertEquals("", seen.ssid)
        assertTrue(seen.hidden)
        assertFalse(seen.nameRevealed)
    }

    @Test
    fun `an ordinary network is not marked as revealed and its name is not remembered`() {
        val collector = RawFrameCollector()
        collector.onFrame(Dot11Frame.parse(F.beacon(ap, "Open Net"), 0, F.beacon(ap, "Open Net").size)!!, 2437, -60)
        val probe = F.beacon(ap, "Open Net", probeResponse = true)
        collector.onFrame(Dot11Frame.parse(probe, 0, probe.size)!!, 2437, -60)
        val assoc = R.associationRequest(sta, ap, "Open Net")
        collector.onFrame(Dot11Frame.parse(assoc, 0, assoc.size)!!, 2437, -60)
        assertNull(collector.revealedName(ap))

        val agg = MonitorFrameAggregator()
        agg.feed(F.beacon(ap, "Open Net"))
        assertFalse(agg.drain(1).accessPoints.single().nameRevealed)
    }

    @Test
    fun `hidden name memory is bounded`() {
        val collector = RawFrameCollector()
        repeat(RawFrameCollector.MAX_HIDDEN_NETWORKS + 500) { i ->
            val bssid = "02:00:00:%02X:%02X:%02X".format(i shr 16 and 0xFF, i shr 8 and 0xFF, i and 0xFF)
            val beacon = F.beacon(bssid, "")
            collector.onFrame(Dot11Frame.parse(beacon, 0, beacon.size)!!, 2437, -60)
            val response = F.beacon(bssid, "N$i", probeResponse = true)
            collector.onFrame(Dot11Frame.parse(response, 0, response.size)!!, 2437, -60)
            collector.drain()
        }
        // The oldest was pushed out, the newest is known
        assertNull(collector.revealedName("02:00:00:00:00:00"))
        val last = RawFrameCollector.MAX_HIDDEN_NETWORKS + 499
        assertEquals("N$last", collector.revealedName("02:00:00:%02X:%02X:%02X".format(0, last shr 8 and 0xFF, last and 0xFF)))
    }

    // ==================== Access point claims ====================

    @Test
    fun `claims separate beacon names from probe response names and keep the channel`() {
        val agg = MonitorFrameAggregator()
        agg.feed(F.beacon(ap, "Home", dsChannel = 6, extra = F.rsn(2)))
        agg.feed(F.beacon(ap, "Home", dsChannel = 6, extra = F.rsn(2), probeResponse = true))
        agg.feed(F.beacon(ap, "Cafe", dsChannel = 6, capability = 0x0001, probeResponse = true))
        val claims = agg.drain(1).rawFrames.apClaims.single()
        assertEquals(setOf("Home"), claims.beaconSsids)
        assertEquals(setOf("Home", "Cafe"), claims.probeResponseSsids)
        assertTrue(claims.openSeen)
        assertTrue(claims.protectedSeen)
        assertEquals(setOf(6), claims.channelsBySsid["Home"])
        assertTrue(agg.drain(2).rawFrames.apClaims.isEmpty())
    }

    @Test
    fun `a 5 GHz reception does not claim a 2_4 GHz channel`() {
        val agg = MonitorFrameAggregator()
        agg.feed(F.beacon(ap, "Home", dsChannel = 36), frequency = 5180)
        assertTrue(agg.drain(1).rawFrames.apClaims.single().channelsBySsid.isEmpty())
    }

    @Test
    fun `names per access point and access points per window are bounded`() {
        val agg = MonitorFrameAggregator()
        repeat(200) { agg.feed(F.beacon(ap, "Name$it", probeResponse = true)) }
        repeat(RawFrameCollector.MAX_ACCESS_POINTS + 300) { i ->
            agg.feed(F.beacon("02:11:00:00:%02X:%02X".format(i shr 8 and 0xFF, i and 0xFF), "X"))
        }
        val window = agg.drain(1).rawFrames
        assertEquals(RawFrameCollector.MAX_ACCESS_POINTS, window.apClaims.size)
        assertEquals(RawFrameCollector.MAX_SSIDS_PER_AP, window.apClaims.first { it.bssid == ap }.probeResponseSsids.size)
    }

    // ==================== RTS / CTS ====================

    @Test
    fun `only long reservations are counted as long, per channel`() {
        val agg = MonitorFrameAggregator()
        repeat(5) { agg.feed(R.cts(ap, 32767), frequency = 2412, signal = -40) }
        repeat(3) { agg.feed(R.rts(sta, ap, 30000), frequency = 2412) }
        repeat(50) { agg.feed(R.rts(sta, ap, 2000), frequency = 2412) }
        repeat(7) { agg.feed(R.cts(ap, 300), frequency = 5180) }
        val byFrequency = agg.drain(1).rawFrames.reservations.associateBy { it.frequencyMhz }
        val busy = byFrequency.getValue(2412)
        assertEquals(53, busy.rtsFrames)
        assertEquals(5, busy.ctsFrames)
        assertEquals(8, busy.longFrames)
        assertEquals(5 * 32767L + 3 * 30000L, busy.longReservedMicros)
        assertEquals(-40, busy.signalDbm)
        assertEquals(0, byFrequency.getValue(5180).longFrames)
    }

    @Test
    fun `nothing about stations is collected`() {
        val agg = MonitorFrameAggregator()
        agg.feed(F.probeRequest(sta, "MyHomeWifi"))
        agg.feed(F.dataToAp(sta, ap))
        assertEquals(RawFrameWindow.EMPTY, agg.drain(1).rawFrames)
    }
}
