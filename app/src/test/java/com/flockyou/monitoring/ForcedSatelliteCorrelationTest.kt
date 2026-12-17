package com.flockyou.monitoring

import com.flockyou.monitoring.ForcedSatelliteCorrelation.Event
import com.flockyou.monitoring.ForcedSatelliteCorrelation.Evidence
import com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The production forced-to-satellite correlation and the pure part of the satellite network
 * transport watcher.
 */
class ForcedSatelliteCorrelationTest {

    private val attach = 1_700_000_000_000L
    private val lookback = ForcedSatelliteCorrelation.LOOKBACK_MS
    private val grace = ForcedSatelliteCorrelation.JAMMING_GRACE_MS

    private fun cell(offsetMs: Long, lastOffsetMs: Long = offsetMs) =
        Event("Downgrade to 2G", attach + offsetMs, attach + lastOffsetMs)

    private fun jam(offsetMs: Long, lastOffsetMs: Long = offsetMs) =
        Event("GNSS Jamming", attach + offsetMs, attach + lastOffsetMs)

    // ---------- Which evidence counts ----------

    @Test
    fun `nothing from any source is no finding`() {
        assertNull(ForcedSatelliteCorrelation.assess(attach, Evidence()))
        assertNull(ForcedSatelliteCorrelation.assess(attach, Evidence(trustedCellsNearby = 0)))
        assertNull("no position: the place is unknown, not known-good", ForcedSatelliteCorrelation.assess(attach, Evidence(trustedCellsNearby = null)))
    }

    @Test
    fun `a cellular anomaly counts only shortly before the attach`() {
        fun counted(e: Event) = ForcedSatelliteCorrelation.assess(attach, Evidence(cellularAnomalies = listOf(e)))?.cellular != null
        assertTrue(counted(cell(-40_000)))
        assertTrue(counted(cell(-lookback)))
        assertTrue("at the attach itself", counted(cell(0)))
        assertFalse("too old", counted(cell(-lookback - 1)))
        assertFalse("after the attach it may be about the satellite cell", counted(cell(1_000)))
        // A stored row first seen long ago and merely refreshed just before the attach says
        // nothing new about this attach
        assertFalse(counted(cell(-3_600_000, lastOffsetMs = -10_000)))
        // First seen long ago, last seen only after the attach: not known to be shortly before
        assertFalse(counted(cell(-3_600_000, lastOffsetMs = 30_000)))
    }

    @Test
    fun `jamming counts before the attach and for a short while after`() {
        fun counted(e: Event) = ForcedSatelliteCorrelation.assess(attach, Evidence(jamming = listOf(e)))?.jamming != null
        assertTrue(counted(jam(-60_000)))
        assertTrue("reported a little late", counted(jam(grace)))
        assertFalse(counted(jam(grace + 1)))
        assertFalse(counted(jam(-lookback - 1)))
        assertTrue("an episode that started long before and is still going", counted(jam(-3_600_000, lastOffsetMs = 5_000)))
    }

    @Test
    fun `the event closest to the attach is the one reported`() {
        val f = ForcedSatelliteCorrelation.assess(
            attach,
            Evidence(
                cellularAnomalies = listOf(cell(-200_000), cell(-15_000), cell(-90_000)),
                jamming = listOf(jam(-250_000), jam(-5_000))
            )
        )!!
        assertEquals(attach - 15_000, f.cellular!!.firstSeenMs)
        assertEquals(attach - 5_000, f.jamming!!.lastSeenMs)
    }

    // ---------- Severity follows how many sources agree ----------

    @Test
    fun `one weak sign is LOW, jamming alone MEDIUM, two HIGH, three CRITICAL`() {
        fun severity(e: Evidence) = ForcedSatelliteCorrelation.assess(attach, e)!!.let { it.agreeing to it.severity }
        assertEquals(1 to AnomalySeverity.LOW, severity(Evidence(trustedCellsNearby = 4)))
        assertEquals(1 to AnomalySeverity.LOW, severity(Evidence(cellularAnomalies = listOf(cell(-1_000)))))
        assertEquals(1 to AnomalySeverity.MEDIUM, severity(Evidence(jamming = listOf(jam(-1_000)))))
        assertEquals(2 to AnomalySeverity.HIGH, severity(Evidence(cellularAnomalies = listOf(cell(-1_000)), trustedCellsNearby = 1)))
        assertEquals(2 to AnomalySeverity.HIGH, severity(Evidence(listOf(cell(-1_000)), listOf(jam(-1_000)))))
        assertEquals(3 to AnomalySeverity.CRITICAL, severity(Evidence(listOf(cell(-1_000)), listOf(jam(-1_000)), 1)))
    }

    @Test
    fun `the anomaly states each sign and claims nothing about the satellite link`() {
        val state = SatelliteConnectionState(
            isConnected = true, connectionType = SatelliteConnectionType.T_MOBILE_STARLINK,
            networkName = "T-Mobile SpaceX", platformConfirmed = true
        )
        val finding = ForcedSatelliteCorrelation.assess(
            attach, Evidence(listOf(cell(-40_000)), listOf(jam(20_000)), 2)
        )!!
        val a = ForcedSatelliteCorrelation.anomaly(state, finding, attach, attach + 25_000)
        assertEquals(SatelliteAnomalyType.FORCED_TO_SATELLITE, a.type)
        assertEquals(AnomalySeverity.CRITICAL, a.severity)
        assertEquals(attach + 25_000, a.timestamp)
        assertTrue(a.description, "3 of 4" in a.description)
        assertTrue(a.description, "40 s before (Downgrade to 2G)" in a.description)
        assertTrue(a.description, "20 s after the switch (GNSS Jamming)" in a.description)
        assertTrue(a.description, "2 mobile cells" in a.description)
        assertEquals(3, a.technicalDetails[SatelliteAnomalyKeys.FORCED_SIGNS])
        assertEquals("Downgrade to 2G", a.technicalDetails[SatelliteAnomalyKeys.FORCED_CELLULAR])
        assertEquals("GNSS Jamming", a.technicalDetails[SatelliteAnomalyKeys.FORCED_JAMMING])
        assertEquals(2, a.technicalDetails[SatelliteAnomalyKeys.FORCED_TRUSTED_CELLS])

        val one = ForcedSatelliteCorrelation.assess(attach, Evidence(trustedCellsNearby = 1))!!
        val single = ForcedSatelliteCorrelation.anomaly(state, one, attach, attach)
        assertTrue(single.description, "1 of 4" in single.description)
        assertTrue(single.description, "1 mobile cell this phone" in single.description)
        assertFalse(SatelliteAnomalyKeys.FORCED_JAMMING in single.technicalDetails)

        val text = (a.description + " " + a.recommendations.joinToString(" ")).lowercase()
        for (unmeasured in listOf("rtt", "orbit", "doppler", "latency", "cipher", "imsi")) {
            assertFalse(unmeasured, unmeasured in text)
        }
    }

    // ---------- Satellite network transport ----------

    @Test
    fun `the transport constant is read only on Android 15 and later, and never guessed`() {
        var reads = 0
        assertNull(SatelliteTransportWatcher.satelliteTransportType(34) { reads++; 10 })
        assertEquals("not even looked up below API 35", 0, reads)
        assertEquals(10, SatelliteTransportWatcher.satelliteTransportType(35) { 10 })
        assertEquals(7, SatelliteTransportWatcher.satelliteTransportType(36) { 7 })
        assertNull(SatelliteTransportWatcher.satelliteTransportType(35) { throw NoSuchFieldException("TRANSPORT_SATELLITE") })
        assertNull(SatelliteTransportWatcher.satelliteTransportType(35) { -1 })
    }

    @Test
    fun `the transport set reports only when the answer changes`() {
        val changes = mutableListOf<Boolean>()
        val set = SatelliteTransportSet<String>(changes::add)
        assertFalse(set.active)

        set.update("cell", hasSatelliteTransport = false)
        assertTrue(changes.isEmpty())
        set.update("sat1", hasSatelliteTransport = true)
        set.update("sat1", hasSatelliteTransport = true)
        set.update("sat2", hasSatelliteTransport = true)
        assertEquals(listOf(true), changes)
        assertTrue(set.active)

        set.lost("sat1")
        assertEquals("one satellite network is still there", listOf(true), changes)
        // The network stays but stops being a satellite one
        set.update("sat2", hasSatelliteTransport = false)
        assertEquals(listOf(true, false), changes)
        assertFalse(set.active)
        set.lost("sat2")
        assertEquals(listOf(true, false), changes)

        set.update("sat3", hasSatelliteTransport = true)
        assertEquals(listOf(true, false, true), changes)
        // Stopping the watcher: cleared without a report, the monitor resets itself
        set.clear()
        assertFalse(set.active)
        assertEquals(listOf(true, false, true), changes)
    }
}
