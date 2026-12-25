package com.flockyou.service

import android.content.Context
import android.telephony.TelephonyManager
import android.util.Log
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.CellularDao
import com.flockyou.data.repository.FlockYouDatabase
import com.flockyou.service.CellularMonitor.AnomalyType
import com.flockyou.service.CellularMonitor.CellSnapshot
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Serving-cell snapshots in, anomalies out: the production CellularMonitor in a replay
 * session (no telephony listener, nothing written to the database). All identifiers are
 * made up.
 */
class CellularMonitorPipelineTest {

    private val gsm = TelephonyManager.NETWORK_TYPE_GSM
    private val lte = TelephonyManager.NETWORK_TYPE_LTE
    private val nr = TelephonyManager.NETWORK_TYPE_NR
    private val unknown = TelephonyManager.NETWORK_TYPE_UNKNOWN

    private var clock = 3_600_000L
    private lateinit var monitor: CellularMonitor

    private fun cell(
        cellId: Long,
        networkType: Int = lte,
        mcc: String = "734",
        mnc: String = "56",
        tac: Int? = 4100,
        lac: Int? = null,
        signal: Int = -95
    ) = CellSnapshot(
        timestamp = clock, cellId = cellId, lac = lac, tac = tac, mcc = mcc, mnc = mnc,
        signalStrength = signal, networkType = networkType, latitude = null, longitude = null
    )

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.v(any(), any()) } returns 0
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        val database = mockk<FlockYouDatabase>(relaxed = true)
        every { database.cellularDao() } returns mockk<CellularDao>(relaxed = true)
        mockkObject(FlockYouDatabase.Companion)
        every { FlockYouDatabase.getDatabase(any()) } returns database
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns context
        every { context.getSystemService(Context.TELEPHONY_SERVICE) } returns mockk<TelephonyManager>(relaxed = true)
        monitor = CellularMonitor(context, null)
        monitor.beginReplaySession { clock }
    }

    @After
    fun tearDown() {
        monitor.cancelPersistence()
        unmockkObject(FlockYouDatabase.Companion)
        unmockkStatic(Log::class)
    }

    /** The phone reports [snapshot] ten seconds after the previous sample. */
    private fun step(snapshot: () -> CellSnapshot) {
        clock += 10_000L
        monitor.processSnapshot(snapshot())
    }

    private fun anomaliesOf(type: AnomalyType) = monitor.anomalies.value.filter { it.type == type }

    @Test
    fun `test network ID on a quiet LTE cell is reported CRITICAL`() {
        step { cell(7_001_001L) }
        step { cell(9_900_001L, mcc = "001", mnc = "01", tac = 4200) }

        val anomaly = anomaliesOf(AnomalyType.SUSPICIOUS_NETWORK).singleOrNull()
        assertNotNull("reported", anomaly)
        assertEquals(ThreatLevel.CRITICAL, anomaly!!.severity)
        assertEquals(4200, anomaly.tac)
    }

    @Test
    fun `downgrade to 2G after bouncing between 4G and 5G is reported, at least MEDIUM`() {
        step { cell(7_001_001L, lte) }
        step { cell(7_001_001L, nr) }
        step { cell(7_001_001L, lte) }
        step { cell(7_002_001L, gsm, tac = null, lac = 4100) }

        val anomaly = anomaliesOf(AnomalyType.ENCRYPTION_DOWNGRADE).singleOrNull()
        assertNotNull("reported", anomaly)
        assertTrue(
            "severity ${anomaly!!.severity}",
            anomaly.severity.severity >= ThreatLevel.MEDIUM.severity
        )
        assertTrue(anomaly.description, anomaly.description.contains("cipher unknown"))
        assertEquals(4100, anomaly.lac)
    }

    @Test
    fun `first-time 2G fallback with nothing else is not CRITICAL`() {
        step { cell(7_001_001L, lte) }
        step { cell(7_002_001L, gsm, tac = null, lac = 4100) }

        val anomaly = anomaliesOf(AnomalyType.ENCRYPTION_DOWNGRADE).singleOrNull()
        assertNotNull("reported", anomaly)
        val severity = anomaly!!.severity.severity
        assertTrue("severity ${anomaly.severity}", severity >= ThreatLevel.MEDIUM.severity)
        assertTrue("severity ${anomaly.severity}", severity < ThreatLevel.CRITICAL.severity)
    }

    @Test
    fun `LTE reference power against GSM carrier power is not a signal spike`() {
        step { cell(7_001_001L, lte, signal = -112) }
        step { cell(7_002_001L, gsm, tac = null, lac = 4100, signal = -62) }

        val analysis = anomaliesOf(AnomalyType.ENCRYPTION_DOWNGRADE).single().analysis!!
        assertFalse(analysis.signalSpikeDetected)
        assertFalse(analysis.downgradeWithSignalSpike)
        assertEquals(0, analysis.signalDeltaDbm)
    }

    @Test
    fun `cell with an unknown radio type is not a downgrade`() {
        step { cell(7_001_001L, lte) }
        step { cell(7_001_001L, unknown) }
        step { cell(7_001_001L, lte) }

        assertTrue(anomaliesOf(AnomalyType.ENCRYPTION_DOWNGRADE).isEmpty())
    }

    @Test
    fun `ordinary handoffs on one network report nothing`() {
        step { cell(7_001_001L) }
        clock += 120_000L
        step { cell(7_001_002L) }
        clock += 120_000L
        step { cell(7_001_003L, nr) }
        clock += 120_000L
        step { cell(7_001_001L) }

        assertTrue(monitor.anomalies.value.toString(), monitor.anomalies.value.isEmpty())
    }

    @Test
    fun `test network polled every 3 s for ten minutes is one detection and one alert`() {
        step { cell(7_001_001L) }
        repeat(200) {
            clock += 3_000L
            monitor.processSnapshot(cell(9_900_001L, mcc = "001", mnc = "01", tac = 4200))
        }
        val raised = anomaliesOf(AnomalyType.SUSPICIOUS_NETWORK)
        // What SubsystemManager does with them: one row per store key, an alert for a new row
        val rows = HashSet<String>()
        var alerts = 0
        raised.forEach { anomaly ->
            val isNew = rows.add(com.flockyou.detection.handler.cellularStoreKey(anomaly))
            if (com.flockyou.detection.handler.cellularDetectionAlerts(isNew, anomaly.severity)) alerts++
        }
        assertEquals(1, raised.count { it.resightingOf == null })
        assertEquals(1, rows.size)
        assertEquals(1, alerts)
        assertTrue("re-sightings refresh the row", raised.size > 1)
    }

    @Test
    fun `test network left and returned to later is reported again`() {
        step { cell(7_001_001L) }
        step { cell(9_900_001L, mcc = "001", mnc = "01", tac = 4200) }
        clock += 10_000L
        monitor.processSnapshot(cell(7_001_001L))
        clock += 300_000L
        monitor.processSnapshot(cell(7_001_001L))
        step { cell(9_900_001L, mcc = "001", mnc = "01", tac = 4200) }
        assertEquals(2, anomaliesOf(AnomalyType.SUSPICIOUS_NETWORK).count { it.resightingOf == null })
    }

    @Test
    fun `shared international network code is evidence, not a CRITICAL test network`() {
        step { cell(7_001_001L) }
        step { cell(9_900_001L, mcc = "901", mnc = "01", tac = 4200) }
        assertTrue(anomaliesOf(AnomalyType.SUSPICIOUS_NETWORK).isEmpty())
        assertTrue(monitor.anomalies.value.none { it.severity == ThreatLevel.CRITICAL })
        assertTrue(
            monitor.anomalies.value.toString(),
            monitor.anomalies.value.flatMap { it.contributingFactors }.any { it.contains("shared international code range 901") }
        )
    }

    @Test
    fun `downgrade behind a snapshot with no radio type is still a downgrade`() {
        step { cell(7_001_001L, lte) }
        step { cell(7_001_001L, unknown) }
        step { cell(7_002_001L, gsm, tac = null, lac = 4100) }
        assertEquals(1, anomaliesOf(AnomalyType.ENCRYPTION_DOWNGRADE).size)
    }

    @Test
    fun `GSM fallback at saturated RSSI is not rated as an unusually strong cell`() {
        step { cell(7_001_001L, lte) }
        step { cell(7_002_001L, gsm, tac = null, lac = 4100, signal = -51) }
        val anomaly = anomaliesOf(AnomalyType.ENCRYPTION_DOWNGRADE).single()
        assertFalse(anomaly.analysis!!.downgradeWithSignalSpike)
        assertTrue("severity ${anomaly.severity}", anomaly.severity.severity >= ThreatLevel.MEDIUM.severity)
        assertTrue("severity ${anomaly.severity}", anomaly.severity.severity < ThreatLevel.CRITICAL.severity)
    }

    @Test
    fun `disabled patterns add nothing to a report`() {
        monitor.setEnabledCellularPatterns(com.flockyou.data.ProtectionPreset.ESSENTIAL.getEnabledCellularPatterns())
        repeat(3) { step { cell(7_001_001L) } }
        clock += 3_000L
        monitor.processSnapshot(cell(8_800_123L, tac = 3, signal = -50))
        val factors = monitor.anomalies.value.flatMap { it.contributingFactors }
        assertTrue(factors.toString(), factors.none { it.startsWith("Signal spiked") || it.startsWith("Very strong signal") })
    }

    // ==================== the same 2G cell again ====================

    private fun newDowngradeRows() = anomaliesOf(AnomalyType.ENCRYPTION_DOWNGRADE).count { it.resightingOf == null }

    private fun fallBackTo(cellId: Long, lac: Int? = 4100, fromMnc: String = "56") {
        step { cell(7_001_001L, lte, mnc = fromMnc) }
        step { cell(cellId, gsm, tac = null, lac = lac) }
    }

    @Test
    fun `falling back to the same 2G cell again alerts once`() {
        repeat(5) { fallBackTo(7_002_001L) }
        val raised = anomaliesOf(AnomalyType.ENCRYPTION_DOWNGRADE)
        // The first one after a start lacks the generation history and is MEDIUM (no alert). The
        // next is rated higher, so it is a report of its own; the rest update that row.
        assertEquals(
            listOf(ThreatLevel.MEDIUM) + List(4) { ThreatLevel.HIGH }, raised.map { it.severity }
        )
        assertEquals(listOf(null, null) + List(3) { raised[1].id }, raised.map { it.resightingOf })
        // What SubsystemManager does with them: an alert for a new HIGH row
        val rows = HashSet<String>()
        assertEquals(1, raised.count {
            com.flockyou.detection.handler.cellularDetectionAlerts(
                rows.add(com.flockyou.detection.handler.cellularStoreKey(it)), it.severity
            )
        })
    }

    @Test
    fun `another 2G cell, a new sign or a day later is a new row`() {
        fallBackTo(7_002_001L)
        fallBackTo(7_002_002L)
        assertEquals("another cell ID", 2, newDowngradeRows())
        fallBackTo(7_002_001L, lac = 4101)
        assertEquals("another area", 3, newDowngradeRows())
        fallBackTo(7_002_001L, fromMnc = "57")
        assertEquals("the network changed as well", 4, newDowngradeRows())
        fallBackTo(7_002_001L)
        assertEquals(4, newDowngradeRows())
        clock += DowngradeReports.REALERT_MS
        fallBackTo(7_002_001L)
        assertEquals("a day later", 5, newDowngradeRows())
    }

    @Test
    fun `2G cells without a full identity are never merged`() {
        repeat(3) { fallBackTo(7_002_001L, lac = null) }
        assertEquals(3, newDowngradeRows())
        repeat(3) { fallBackTo(7_002_001L, lac = 0xFFFF) }
        assertEquals(6, newDowngradeRows())
    }

    @Test
    fun `purge forgets the positions and cell history but still sees the next downgrade`() {
        step { cell(7_001_001L).copy(latitude = 50.0, longitude = 13.0) }
        step { cell(7_001_002L).copy(latitude = 50.0, longitude = 13.0) }
        monitor.forgetLocationTraces()
        assertTrue(monitor.primarySim.cellHistory.isEmpty())
        assertEquals(null, monitor.primarySim.lastKnownCell?.latitude)
        step { cell(7_002_001L, gsm, tac = null, lac = 4100) }
        assertEquals(1, anomaliesOf(AnomalyType.ENCRYPTION_DOWNGRADE).size)
    }
}
