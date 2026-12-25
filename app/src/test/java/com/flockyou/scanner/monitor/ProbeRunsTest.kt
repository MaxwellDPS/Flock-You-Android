package com.flockyou.scanner.monitor

import com.flockyou.data.model.scoreToThreatLevel
import com.flockyou.scanner.monitor.FlockStationDetector.Strength
import com.flockyou.service.WifiRawFrameReports
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Batches arrive every 10 s. Addresses are made up under a listed community prefix. */
class ProbeRunsTest {

    private val camera = "70:C9:4E:AA:BB:CC"

    private fun station(mac: String = camera, probes: Boolean = true, randomized: Boolean = false) = MonitorStation(
        mac = mac, signalDbm = -70, bssid = null, probedSsids = emptySet(), frames = 3,
        randomized = randomized, frequencyMhz = 2437, wildcardProbe = probes
    )

    /** Feeds one batch per slot in [heard]; returns whether the last one found a steady run. */
    private fun steadyAfter(heard: List<Int>, station: MonitorStation = station()): Boolean {
        val runs = ProbeRuns()
        return heard.map { runs.onWindow(listOf(station), it * 10_000L).isNotEmpty() }.last()
    }

    @Test
    fun `probes in every batch for two minutes are a steady run, a shorter time is not`() {
        assertFalse(steadyAfter((0..11).toList()))
        assertTrue(steadyAfter((0..12).toList()))
    }

    @Test
    fun `batches missed while hopping do not end the run`() = assertTrue(steadyAfter((0..14 step 2).toList()))

    @Test
    fun `a phone probing in bursts is not steady`() {
        assertFalse(steadyAfter((0..60 step 4).toList())) // every 40 s
        assertFalse(steadyAfter((0..60 step 6).toList())) // every 60 s: each burst starts again
    }

    @Test
    fun `random addresses and stations that send no probes are left out`() {
        assertFalse(steadyAfter((0..20).toList(), station(randomized = true)))
        assertFalse(steadyAfter((0..20).toList(), station(probes = false)))
    }

    @Test
    fun `two receivers do not make a run out of half the batches of one`() {
        val runs = ProbeRuns()
        var steady = false
        for (slot in 0..60 step 4) for (offset in listOf(0L, 3_000L)) {
            steady = steady || runs.onWindow(listOf(station()), slot * 10_000L + offset).isNotEmpty()
        }
        assertFalse(steady)
    }

    @Test
    fun `non-stop probing raises a match once within the repeat period`() {
        val detector = FlockStationDetector(repeatMs = 1_000_000L)
        val reports = (0..20).flatMap { detector.onWindow(listOf(station()), it * 10_000L) }
        assertEquals(listOf(false, true), reports.map { it.probesNonStop })
    }

    @Test
    fun `non-stop probing without a known prefix is nothing`() {
        val detector = FlockStationDetector()
        assertTrue((0..30).all { detector.onWindow(listOf(station("C8:3A:10:F7:22:01")), it * 10_000L).isEmpty() })
    }

    @Test
    fun `the raised score stays within its level and the registered prefix is unchanged`() {
        fun score(strength: Strength, nonStop: Boolean) = WifiRawFrameReports.flockStationDetection(
            FlockStationMatch(strength, 1, -70, 2437, nonStop), null, null, 1L
        ).threatScore
        assertEquals(45, score(Strength.COMMUNITY_OUI, true))
        assertEquals(65, score(Strength.FIRMWARE_DEFAULT_MAC, true))
        assertEquals(69, score(Strength.CAMERA_PROBE, true))
        assertEquals(85, score(Strength.REGISTERED_OUI, true))
        for (s in Strength.values()) assertEquals(scoreToThreatLevel(score(s, false)), scoreToThreatLevel(score(s, true)))
    }

    @Test
    fun `the aggregator marks requests without a name only`() {
        fun probe(ssid: String): MonitorStation {
            val frame = MonitorTestFrames.probeRequest(camera, ssid)
            val aggregator = MonitorFrameAggregator()
            aggregator.onRawFrame(frame, 0, frame.size, 2437, -70)
            return aggregator.drain(1L).stations.single()
        }
        assertTrue(probe("").wildcardProbe)
        assertFalse(probe("Home").wildcardProbe)
    }
}
