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
}
