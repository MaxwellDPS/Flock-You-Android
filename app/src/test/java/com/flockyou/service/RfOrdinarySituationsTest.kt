package com.flockyou.service

import android.content.Context
import android.net.wifi.ScanResult
import android.util.Log
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.RfSignalAnalyzer.RfAnomalyType
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Ordinary situations that set off the WiFi-derived RF findings of [RfSignalAnalyzer], and the
 * real jammer that must still be reported at its level.
 */
class RfOrdinarySituationsTest {

    private lateinit var analyzer: RfSignalAnalyzer
    private var now = 1_700_000_000_000L
    private var elapsed = 5_000_000L
    private var motionAt: Long? = 0L
    private val plan = MonitorPlan(fixedMhz = 0, dwellMs = 500)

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
        analyzer.clock = { now }
        analyzer.elapsedClock = { elapsed }
        analyzer.lastMotionAt = { motionAt }
        analyzer.startMonitoring()
    }

    @After
    fun tearDown() = unmockkStatic(Log::class)

    private fun ap(bssid: String, level: Int, name: String = "Net $bssid"): ScanResult {
        val r = mockk<ScanResult>(relaxed = true)
        r.BSSID = bssid
        r.SSID = name
        r.level = level
        r.capabilities = "[WPA2-PSK-CCMP][ESS]"
        r.frequency = 2437
        return r
    }

    private fun aps(count: Int, level: Int, from: Int = 0, name: String? = null) =
        (from until from + count).map { i ->
            val bssid = "00:11:22:%02X:%02X:01".format(i / 256, i % 256)
            ap(bssid, level, name ?: "Net $bssid")
        }

    private fun pass(ms: Long) { now += ms; elapsed += ms }

    private fun scan(results: List<ScanResult>, times: Int = 1, everyMs: Long = 30_000L) =
        repeat(times) { pass(everyMs); analyzer.analyzeWifiScan(results) }

    private fun batch(results: List<ScanResult>, times: Int = 1) =
        repeat(times) { pass(10_000L); analyzer.analyzeMonitorBatch(results, plan) }

    private fun reports(type: RfAnomalyType = RfAnomalyType.POSSIBLE_JAMMER) =
        analyzer.anomalies.value.filter { it.type == type }

    private val town = aps(30, -55)

    // ==================== The real jammer ====================

    @Test
    fun `every network lost around a resting phone is HIGH, one row`() {
        scan(town, 12)
        scan(emptyList(), 5)
        assertEquals(listOf(ThreatLevel.MEDIUM, ThreatLevel.HIGH), reports().map { it.severity })
        assertEquals(1, reports().map { it.rowKey }.toSet().size)
    }

    @Test
    fun `strong networks of several access points lost at once is HIGH`() {
        scan(town, 12)
        scan(town.take(4), 5)
        assertEquals(ThreatLevel.HIGH, reports().last().severity)
    }

    @Test
    fun `walking about at home with current positions does not lower it`() {
        val home = { analyzer.updateLocation(40.0, -75.0, elapsed) }
        repeat(12) { pass(30_000L); home(); analyzer.analyzeWifiScan(town) }
        repeat(5) { pass(30_000L); home(); motionAt = now; analyzer.analyzeWifiScan(emptyList()) }
        assertEquals(ThreatLevel.HIGH, reports().last().severity)
    }

    @Test
    fun `every network lost during monitor-mode capture is HIGH`() {
        // WiFi is off while capture runs: the phone's own scans would return nothing
        analyzer.scanDataAvailable = { false }
        batch(town, 25)
        batch(emptyList(), 12)
        assertEquals(listOf(ThreatLevel.MEDIUM, ThreatLevel.HIGH), reports().map { it.severity })
    }

    @Test
    fun `a flickering jammer stays one row, and a new one starts after a quiet time`() {
        scan(town, 12)
        repeat(4) { scan(emptyList(), 5); scan(town) }
        assertEquals(1, reports().map { it.rowKey }.toSet().size)
        scan(town, 40)
        scan(emptyList(), 5)
        assertEquals(2, reports().map { it.rowKey }.toSet().size)
    }

    // ==================== Ordinary situations ====================

    @Test
    fun `switching to monitor mode and back is not jamming`() {
        scan(town, 12)
        batch(town.take(6), 30) // capture hears fewer channels
        scan(town, 12)
        batch(town.take(6), 30)
        assertTrue(reports().isEmpty())
    }

    @Test
    fun `batches that each hold a part of the channels are not jamming`() {
        val parts = town.chunked(8) // 8 + 8 + 8 + 6, each part heard once in 40 s
        repeat(20) { round -> batch(parts[round % 4]) }
        repeat(30) { batch(parts[0]); batch(parts[1]); batch(parts[2]); batch(parts[3]) }
        assertTrue(analyzer.anomalies.value.isEmpty())
        assertEquals(30, analyzer.rfStatus.value!!.totalNetworks)
    }

    @Test
    fun `capture set to one channel is not jamming`() {
        batch(town, 25)
        repeat(20) { pass(10_000L); analyzer.analyzeMonitorBatch(town.take(3), MonitorPlan(2437, 500)) }
        assertTrue(reports().isEmpty())
    }

    @Test
    fun `the first scans after a long pause are not compared with the place before it`() {
        scan(town, 12)
        pass(60 * 60_000L)
        scan(aps(3, -80, from = 500), 10)
        assertTrue(reports().isEmpty())
    }

    @Test
    fun `WiFi switched off for an hour is a pause`() {
        scan(town, 12)
        analyzer.scanDataAvailable = { false }
        scan(emptyList(), 120)
        analyzer.scanDataAvailable = { true }
        scan(aps(3, -80, from = 500), 10)
        assertTrue(reports().isEmpty())
    }

    @Test
    fun `the only router restarting is not jamming`() {
        val router = (1..8).map { ap("00:11:22:33:44:0$it", -50) }
        scan(router, 12)
        scan(emptyList(), 8)
        assertTrue(reports().isEmpty())
    }

    @Test
    fun `walking into a lift or cellar raises no alert`() {
        analyzer.updateLocation(40.0, -75.0, elapsed)
        scan(town, 12)
        motionAt = now
        scan(emptyList(), 5) // no new position arrives underground
        assertEquals(listOf(ThreatLevel.LOW, ThreatLevel.MEDIUM), reports().map { it.severity })
    }

    @Test
    fun `arriving home is not a change of the radio environment`() {
        scan(aps(8, -85), 12)
        scan(aps(8, -50), 8)
        assertTrue(reports(RfAnomalyType.SIGNAL_INTERFERENCE).isEmpty())
    }

    @Test
    fun `networks fading while the phone is carried away is distance, on a resting phone it is reported once`() {
        motionAt = now
        scan(aps(8, -50), 12)
        motionAt = now
        scan(aps(8, -80), 8)
        assertTrue(reports(RfAnomalyType.SIGNAL_INTERFERENCE).isEmpty())

        motionAt = 0L
        scan(aps(8, -50), 14)
        scan(aps(8, -80), 10)
        val found = reports(RfAnomalyType.SIGNAL_INTERFERENCE)
        assertTrue(found.isNotEmpty())
        assertEquals(1, found.map { it.rowKey }.toSet().size)
        assertTrue(found.all { it.severity == ThreatLevel.LOW })
    }

    @Test
    fun `a building with many cameras is one row`() {
        val cameras = (0 until 16).map { ap("44:19:B6:00:%02X:01".format(it), -60) }
        scan(cameras, 40)
        val found = reports(RfAnomalyType.SURVEILLANCE_AREA)
        assertTrue(found.size > 1)
        assertEquals(1, found.map { it.rowKey }.toSet().size)
        assertTrue(found.first().rowKey!!.isNotEmpty())
    }

    @Test
    fun `managed WiFi of an office is a silent record, camera makers' hidden networks are MEDIUM`() {
        analyzer.hiddenNetworkCheckEnabled = true
        val office = aps(20, -75) + aps(30, -50, from = 100, name = "")
        scan(office, 2)
        assertTrue("passing by is no finding", reports(RfAnomalyType.UNUSUAL_ACTIVITY).isEmpty())
        scan(office, 20)
        val found = reports(RfAnomalyType.UNUSUAL_ACTIVITY)
        assertEquals(setOf(ThreatLevel.LOW), found.map { it.severity }.toSet())
        assertEquals(1, found.map { it.rowKey }.toSet().size)

        val withCameras = office + (0 until 6).map { ap("44:19:B6:00:%02X:01".format(it), -50, name = "") }
        pass(20 * 60_000L)
        scan(withCameras, 10)
        assertEquals(ThreatLevel.MEDIUM, reports(RfAnomalyType.UNUSUAL_ACTIVITY).last().severity)
    }

    @Test
    fun `a clock set back does not silence later reports`() {
        scan(town, 12)
        scan(emptyList(), 3)
        assertEquals(1, reports().size)
        now -= 24 * 60 * 60_000L
        scan(town, 12)
        scan(emptyList(), 3)
        assertEquals(2, reports().size)
    }

    // ==================== The rules by themselves ====================

    @Test
    fun `monitor window covers the whole channel plan`() {
        assertTrue(plan.windowMs >= com.flockyou.scanner.monitor.MonitorHopPlan.schedule().size * 500L)
        val window = MonitorScanWindow<Int>()
        assertNull(window.merge(mapOf("a" to 1), 0L, 30_000L))
        assertEquals(listOf(2, 3), window.merge(mapOf("b" to 2, "c" to 3), 31_000L, 30_000L))
    }

    @Test
    fun `row of a jamming condition ends with a long gap or another place`() {
        val row = JammerEpisodeRow()
        val first = row.rowKey(0L, 40.0, -75.0)
        assertEquals(first, row.rowKey(500_000L, 40.0, -75.0))
        assertNotEquals(first, row.rowKey(600_000L, 40.01, -75.0))
        val later = row.rowKey(700_000L, null, null)
        assertNotEquals(later, row.rowKey(700_000L + JammerEpisodeRow.EPISODE_GAP_MS + 1, null, null))
    }
}
