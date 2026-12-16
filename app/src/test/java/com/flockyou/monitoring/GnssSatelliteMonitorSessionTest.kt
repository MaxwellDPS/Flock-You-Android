package com.flockyou.monitoring

import android.util.Log
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.gnss.GnssSignalLossClassifier
import com.flockyou.monitoring.GnssSatelliteMonitor.AnomalyConfidence
import com.flockyou.monitoring.GnssSatelliteMonitor.ConstellationType
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomalyType
import com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Session reset (finding 144) and tunnel-versus-jammer grading (finding 145) of
 * [GnssSatelliteMonitor], driven through its frame entry point.
 */
class GnssSatelliteMonitorSessionTest {

    private lateinit var monitor: GnssSatelliteMonitor

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        monitor = GnssSatelliteMonitor(mockk(relaxed = true))
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    /** Healthy open-sky frame: 12 satellites in the fix with varied C/N0 and elevation. */
    private fun outdoorFrame(frame: Int): List<SatelliteInfo> = List(12) { i ->
        SatelliteInfo(
            svid = i + 1,
            constellation = if (i % 2 == 0) ConstellationType.GPS else ConstellationType.GALILEO,
            cn0DbHz = 30f + i + (frame % 3),
            elevationDegrees = 15f + i * 6,
            azimuthDegrees = i * 30f,
            hasEphemeris = true,
            hasAlmanac = true,
            usedInFix = true
        )
    }

    private fun feedOutdoor(frames: Int = 30) {
        repeat(frames) { monitor.processSatelliteFrame(outdoorFrame(it), usedInFix = 12) }
    }

    /** Every signal gone (tunnel, garage, lift - or a jammer). */
    private fun feedTotalLoss(frames: Int) {
        repeat(frames) { monitor.processSatelliteFrame(emptyList(), usedInFix = 0) }
    }

    private fun jammingReports() = monitor.anomalies.value.filter { it.type == GnssAnomalyType.JAMMING_DETECTED }

    private fun setMonitoring(value: Boolean) {
        GnssSatelliteMonitor::class.java.getDeclaredField("isMonitoring").apply {
            isAccessible = true
            setBoolean(monitor, value)
        }
    }

    // ---------- 144: session state reset ----------

    @Test
    fun `stop clears session history so an indoor restart raises no jamming alert`() {
        feedOutdoor()
        setMonitoring(true)
        monitor.stopMonitoring()

        feedTotalLoss(10)

        assertTrue("no jamming from a previous session's history", jammingReports().isEmpty())
    }

    @Test
    fun `start clears session history too`() {
        feedOutdoor()
        // Registration fails in a unit test (no platform), but the reset runs first
        monitor.startMonitoring()

        feedTotalLoss(10)

        assertTrue(jammingReports().isEmpty())
    }

    // ---------- 145: tunnel versus jammer ----------

    @Test
    fun `sudden total loss without AGC evidence is MEDIUM and says it may be environmental`() {
        feedOutdoor()
        feedTotalLoss(10)

        val reports = jammingReports()
        assertEquals(1, reports.size)
        assertEquals(ThreatLevel.MEDIUM, reports[0].severity)
        assertTrue(reports[0].description.contains("environmental"))
    }

    @Test
    fun `loss with receiver gain rising (blocked sky) is not escalated`() {
        val now = System.currentTimeMillis()
        repeat(5) { monitor.recordAgcSample(10.0, now, receptionHealthy = true) }
        feedOutdoor()
        monitor.recordAgcSample(14.0, System.currentTimeMillis(), receptionHealthy = false)
        feedTotalLoss(10)

        val reports = jammingReports()
        assertEquals(1, reports.size)
        assertEquals(ThreatLevel.MEDIUM, reports[0].severity)
    }

    @Test
    fun `loss with receiver gain falling (in-band interference) is CRITICAL jamming`() {
        val now = System.currentTimeMillis()
        repeat(5) { monitor.recordAgcSample(10.0, now, receptionHealthy = true) }
        feedOutdoor()
        monitor.recordAgcSample(2.0, System.currentTimeMillis(), receptionHealthy = false)
        feedTotalLoss(10)

        val reports = jammingReports()
        assertTrue(reports.isNotEmpty())
        assertEquals(ThreatLevel.CRITICAL, reports[0].severity)
    }

    @Test
    fun `classifier grades loss by AGC evidence and persistence`() {
        val tunnel = GnssSignalLossClassifier.assess(agcDropDb = null, lossDurationMs = 20_000)
        assertEquals(AnomalyConfidence.MEDIUM, tunnel.confidence)
        assertTrue(tunnel.description.contains("environmental"))

        val sustained = GnssSignalLossClassifier.assess(
            agcDropDb = null, lossDurationMs = GnssSignalLossClassifier.STRUCTURE_ENTRY_WINDOW_MS
        )
        assertEquals(AnomalyConfidence.HIGH, sustained.confidence)
        assertTrue(sustained.sustained)

        val gainRose = GnssSignalLossClassifier.assess(agcDropDb = -4.0, lossDurationMs = 20_000)
        assertEquals(AnomalyConfidence.MEDIUM, gainRose.confidence)

        val jammed = GnssSignalLossClassifier.assess(agcDropDb = 8.0, lossDurationMs = 2_000)
        assertEquals(AnomalyConfidence.CRITICAL, jammed.confidence)
        assertTrue(jammed.agcEvidence)
    }

    @Test
    fun `stale or missing AGC samples give no drop`() {
        assertNull(GnssSignalLossClassifier.agcDropDb(null, 2.0, 0))
        assertNull(GnssSignalLossClassifier.agcDropDb(10.0, null, 0))
        assertNull(GnssSignalLossClassifier.agcDropDb(10.0, 2.0, GnssSignalLossClassifier.AGC_SAMPLE_MAX_AGE_MS + 1))
        assertEquals(8.0, GnssSignalLossClassifier.agcDropDb(10.0, 2.0, 1_000)!!, 1e-9)
        assertFalse(GnssSignalLossClassifier.assess(3.0, 0).agcEvidence)
    }

    // ---------- signal uniformity needs enough satellites ----------

    private fun uniformityReports() = monitor.anomalies.value.filter { it.type == GnssAnomalyType.SIGNAL_UNIFORMITY }

    private fun sameStrength(count: Int): List<SatelliteInfo> = List(count) { i ->
        SatelliteInfo(
            svid = i + 1,
            constellation = ConstellationType.GPS,
            cn0DbHz = 38f,
            elevationDegrees = 45f,
            azimuthDegrees = i * 40f,
            hasEphemeris = true,
            hasAlmanac = true,
            usedInFix = false
        )
    }

    /**
     * Seen on a Pixel 9 Pro XL right after the app restarted indoors: the receiver tracked a
     * single satellite for some seconds. The spread of one value is zero, which was read as
     * "all signals identical" and alerted as a spoofer.
     */
    @Test
    fun `one or a few tracked satellites during acquisition are not signal uniformity`() {
        for (count in 0..3) {
            repeat(30) { monitor.processSatelliteFrame(sameStrength(count), usedInFix = 0) }
        }
        assertTrue(uniformityReports().isEmpty())
    }

    @Test
    fun `identical strength on enough satellites for a position is still reported`() {
        repeat(30) { monitor.processSatelliteFrame(sameStrength(6), usedInFix = 0) }
        assertTrue(uniformityReports().isNotEmpty())
    }
}
