package com.flockyou.scanner.monitor

import com.flockyou.scanner.monitor.MonitorTestFrames as F
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorFrameAggregatorTest {

    private val ap = "AA:BB:CC:00:00:01"
    private val sta = "10:20:30:40:50:60"
    private val privateSta = "DA:A1:19:00:00:01"

    @Test
    fun `access point keeps strongest signal and the channel it says it is on`() {
        val agg = MonitorFrameAggregator()
        // Heard on channel 7 (2442) but the beacon says channel 6
        agg.onRecord(F.record(F.beacon(ap, "Net", dsChannel = 6), F.radiotap(2442, -80)))
        agg.onRecord(F.record(F.beacon(ap, "Net", dsChannel = 6), F.radiotap(2437, -55)))
        val batch = agg.drain(10_000)
        val seen = batch.accessPoints.single()
        assertEquals(2437, seen.frequencyMhz)
        assertEquals(-55, seen.signalDbm)
        assertFalse(seen.hidden)
        assertEquals(2, batch.framesParsed)
        assertEquals(setOf(2442, 2437), batch.frequenciesMhz)
        assertTrue(agg.drain(20_000).accessPoints.isEmpty())
    }

    @Test
    fun `probe response names a hidden network`() {
        val agg = MonitorFrameAggregator()
        agg.onRecord(F.record(F.beacon(ap, "")))
        assertTrue(agg.drain(1).accessPoints.single().hidden)
        agg.onRecord(F.record(F.beacon(ap, "")))
        agg.onRecord(F.record(F.beacon(ap, "Secret", probeResponse = true)))
        val seen = agg.drain(2).accessPoints.single()
        assertEquals("Secret", seen.ssid)
        assertFalse(seen.hidden)
    }

    @Test
    fun `stations come from probe requests and uplink data, never from access points`() {
        val agg = MonitorFrameAggregator()
        agg.onRecord(F.record(F.beacon(ap, "Net")))
        agg.onRecord(F.record(F.probeRequest(sta, "UNIT_WIFI"), F.radiotap(2437, -70)))
        agg.onRecord(F.record(F.probeRequest(sta, ""), F.radiotap(2437, -75)))
        agg.onRecord(F.record(F.dataToAp(sta, ap), F.radiotap(2437, -62)))
        agg.onRecord(F.record(F.probeRequest(privateSta, "")))
        // An access point sending RTS is not a station
        agg.onRecord(F.record(F.rts(ap, sta)))
        val stations = agg.drain(1).stations.associateBy { it.mac }
        assertEquals(setOf(sta, privateSta), stations.keys)
        val s = stations.getValue(sta)
        assertEquals(setOf("UNIT_WIFI"), s.probedSsids)
        assertEquals(ap, s.bssid)
        assertEquals(-62, s.signalDbm)
        assertEquals(3, s.frames)
        assertFalse(s.randomized)
        assertTrue(stations.getValue(privateSta).randomized)
    }

    @Test
    fun `deauth frames are counted without retransmissions`() {
        val agg = MonitorFrameAggregator()
        repeat(3) { agg.onRecord(F.record(F.deauth(ap, sta, ap))) }
        repeat(5) { agg.onRecord(F.record(F.deauth(ap, sta, ap, retry = true))) }
        agg.onRecord(F.record(F.deauth(ap, "FF:FF:FF:FF:FF:FF", ap, reason = 3, disassoc = true)))
        val burst = agg.drain(1).deauthBursts.single()
        assertEquals(4, burst.frames)
        assertEquals(1, burst.broadcastFrames)
        assertEquals(setOf(sta), burst.targets)
        assertEquals(setOf(7, 3), burst.reasonCodes)
    }

    @Test
    fun `bad checksum and malformed frames are dropped, FCS is stripped`() {
        val agg = MonitorFrameAggregator()
        agg.onRecord(F.record(F.beacon(ap, "Bad"), F.radiotap(flags = 0x40)))
        agg.onRecord(PcapRecord(0, byteArrayOf(1, 2, 3), 3))
        // FCS present: the last four bytes are not an element
        agg.onRecord(F.record(F.beacon(ap, "Good") + byteArrayOf(0, 9, 9, 9), F.radiotap(flags = 0x10)))
        val batch = agg.drain(1)
        assertEquals(2, batch.framesDropped)
        assertEquals("Good", batch.accessPoints.single().ssid)
    }

    @Test
    fun `missing signal stays unknown`() {
        val agg = MonitorFrameAggregator()
        agg.onRecord(F.record(F.beacon(ap, "Net"), F.radiotap(signal = 0)))
        assertNull(agg.drain(1).accessPoints.single().signalDbm)
    }

    @Test
    fun `tables are bounded against address floods`() {
        val agg = MonitorFrameAggregator()
        repeat(MonitorFrameAggregator.MAX_STATIONS + 500) { i ->
            val mac = "10:20:30:%02X:%02X:%02X".format(i shr 16 and 0xFF, i shr 8 and 0xFF, i and 0xFF)
            agg.onRecord(F.record(F.probeRequest(mac, "")))
        }
        assertEquals(MonitorFrameAggregator.MAX_STATIONS, agg.drain(1).stations.size)
    }

    @Test
    fun `deauthentication under made-up addresses stays bounded`() {
        val agg = MonitorFrameAggregator()
        repeat(MonitorFrameAggregator.MAX_DEAUTH_NETWORKS + 100) { i ->
            val forged = String.format("10:20:30:40:%02X:%02X", i shr 8, i and 0xFF)
            agg.onRecord(F.record(F.deauth(forged, sta, forged)))
        }
        assertEquals(MonitorFrameAggregator.MAX_DEAUTH_NETWORKS, agg.drain(1).deauthBursts.size)
    }
}
