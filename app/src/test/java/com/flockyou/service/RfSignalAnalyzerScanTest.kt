package com.flockyou.service

import android.content.Context
import android.net.wifi.ScanResult
import android.util.Log
import com.flockyou.data.RfThresholds
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.RfSignalAnalyzer.RfAnomalyType
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The WiFi-inferred jammer check of [RfSignalAnalyzer], driven through [RfSignalAnalyzer.analyzeWifiScan]
 * with mocked scan results: baseline, the 3- and 5-reading reports, re-baseline after 20 low
 * readings, the per-type cooldown, the empty-scan guard, the slider, and one row per episode.
 */
class RfSignalAnalyzerScanTest {

    private lateinit var analyzer: RfSignalAnalyzer

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.v(any(), any()) } returns 0
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns context
        analyzer = RfSignalAnalyzer(context)
        analyzer.scanDataAvailable = { true }
        analyzer.startMonitoring()
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun network(i: Int, level: Int): ScanResult {
        val r = mockk<ScanResult>(relaxed = true)
        // Each network its own access point: addresses differing in the last octet only are one device
        r.BSSID = "02:00:00:%02x:%02x:01".format(i / 256, i % 256)
        r.SSID = "Home$i"
        r.level = level
        r.capabilities = "[WPA2-PSK-CCMP][ESS]"
        r.frequency = 2437
        return r
    }

    private fun networks(count: Int, level: Int) = (0 until count).map { network(it, level) }

    private val normal = networks(20, -50)

    private fun jammerReports() = analyzer.anomalies.value.filter { it.type == RfAnomalyType.POSSIBLE_JAMMER }

    private fun baseline(scan: List<ScanResult> = normal) =
        repeat(RfSignalAnalyzer.MIN_BASELINE_SAMPLES) { analyzer.analyzeWifiScan(scan) }

    @Test
    fun `nothing is reported before a baseline exists`() {
        // Real empty scans from the start: no baseline to compare with yet
        repeat(RfSignalAnalyzer.MIN_BASELINE_SAMPLES - 1) { analyzer.analyzeWifiScan(emptyList()) }
        assertTrue(jammerReports().isEmpty())
    }

    @Test
    fun `suspected after 3 readings and confirmed after 5, under one row`() {
        baseline()
        repeat(2) { analyzer.analyzeWifiScan(emptyList()) }
        assertTrue(jammerReports().isEmpty())

        analyzer.analyzeWifiScan(emptyList())
        val suspected = jammerReports().single()
        assertEquals(ThreatLevel.MEDIUM, suspected.severity)

        analyzer.analyzeWifiScan(emptyList())
        assertEquals(1, jammerReports().size)

        analyzer.analyzeWifiScan(emptyList())
        val (first, confirmed) = jammerReports()
        assertEquals(ThreatLevel.HIGH, confirmed.severity)

        // One episode, one stored row: both reports carry the same row address ...
        assertNotNull(first.rowKey)
        assertTrue(first.rowKey!!.startsWith(RfSignalAnalyzer.JAMMER_EPISODE_ROW_PREFIX))
        assertEquals(first.rowKey, confirmed.rowKey)
        val storedFirst = rfAnomalyRow(first, analyzer.anomalyToDetection(first))
        val incoming = rfAnomalyRow(confirmed, analyzer.anomalyToDetection(confirmed))
        assertEquals(storedFirst.macAddress, incoming.macAddress)
        assertEquals(DetectionProtocol.RF, incoming.protocol)
        // ... and the confirmation raises that row in place and alerts
        val raised = raisedRfAnomalyRow(storedFirst, incoming)
        assertEquals(storedFirst.id, raised.id)
        assertEquals(ThreatLevel.HIGH, raised.threatLevel)
        assertTrue(rfAnomalyRaiseAlerts(raised))
    }

    @Test
    fun `twenty low readings become the new baseline`() {
        baseline()
        repeat(40) { analyzer.analyzeWifiScan(emptyList()) }
        // Suspected and confirmed once; after the re-baseline at 20 the empty air is normal
        assertEquals(listOf(ThreatLevel.MEDIUM, ThreatLevel.HIGH), jammerReports().map { it.severity })
    }

    @Test
    fun `networks back for one scan do not make a second row of the same jamming`() {
        baseline()
        repeat(5) { analyzer.analyzeWifiScan(emptyList()) }
        assertEquals(2, jammerReports().size)

        analyzer.analyzeWifiScan(normal) // back to normal: the episode ends
        repeat(3) { analyzer.analyzeWifiScan(emptyList()) }
        // Suspected again within the 3-minute cooldown of the type: not reported
        assertEquals(2, jammerReports().size)
        repeat(2) { analyzer.analyzeWifiScan(emptyList()) }
        // The confirmation bypasses the cooldown
        val reports = jammerReports()
        assertEquals(3, reports.size)
        assertEquals(ThreatLevel.HIGH, reports.last().severity)
        // Same condition, same row, no higher level: nothing for a second alert
        assertEquals(reports.first().rowKey, reports.last().rowKey)
    }

    @Test
    fun `an empty scan with WiFi scanning or location off is not evidence`() {
        baseline()
        analyzer.scanDataAvailable = { false }
        repeat(10) { analyzer.analyzeWifiScan(emptyList()) }
        assertTrue(jammerReports().isEmpty())
        // Nor did it enter the history: the baseline still sees twenty networks
        analyzer.scanDataAvailable = { true }
        repeat(5) { analyzer.analyzeWifiScan(emptyList()) }
        assertEquals(2, jammerReports().size)
    }

    @Test
    fun `the slider moves the average-signal check`() {
        // Weak networks (below the strong level) so only the average-signal check can fire:
        // twenty at -75 dBm, then three left at -95 dBm (20 dB lower)
        val weak = networks(20, -75)
        val faded = networks(3, -95)

        baseline(weak)
        repeat(6) { analyzer.analyzeWifiScan(faded) }
        // Default slider 30 = 25 dB drop: 20 dB is not enough
        assertTrue(jammerReports().isEmpty())

        val sensitive = RfSignalAnalyzer(mockk<Context>(relaxed = true).also { every { it.applicationContext } returns it })
        sensitive.scanDataAvailable = { true }
        sensitive.startMonitoring()
        sensitive.applyThresholds(RfThresholds(jammerDetectionThreshold = 20)) // 15 dB drop
        repeat(RfSignalAnalyzer.MIN_BASELINE_SAMPLES) { sensitive.analyzeWifiScan(weak) }
        repeat(3) { sensitive.analyzeWifiScan(faded) }
        assertEquals(1, sensitive.anomalies.value.count { it.type == RfAnomalyType.POSSIBLE_JAMMER })
    }
}
