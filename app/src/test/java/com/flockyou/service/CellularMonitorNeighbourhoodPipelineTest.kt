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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Whole-monitor tests (production CellularMonitor in a replay session) of the cases that keep
 * the phone on 4G, and of the place-based rules reaching a report. All identifiers and
 * coordinates are made up.
 */
class CellularMonitorNeighbourhoodPipelineTest {

    private val gsm = TelephonyManager.NETWORK_TYPE_GSM
    private val lte = TelephonyManager.NETWORK_TYPE_LTE

    private var clock = 3_600_000L
    private lateinit var monitor: CellularMonitor

    private val lat = 50.0005
    private val lon = 13.0005

    private fun sight(generation: Int, pci: Int, arfcn: Int) = CellSight(generation, pci, arfcn, plmn = "73456")

    private fun cell(
        cellId: Long,
        networkType: Int = lte,
        tac: Int? = 4100,
        lac: Int? = null,
        signal: Int = -95,
        pci: Int? = null,
        arfcn: Int? = null,
        neighbours: List<CellSight>? = null,
        located: Boolean = false
    ) = CellSnapshot(
        timestamp = clock, cellId = cellId, lac = lac, tac = tac, mcc = "734", mnc = "56",
        signalStrength = signal, networkType = networkType,
        latitude = if (located) lat else null, longitude = if (located) lon else null,
        cellInfoAgeMs = 0L, pci = pci, arfcn = arfcn, neighbours = neighbours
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

    private fun step(stepMs: Long = 10_000L, snapshot: () -> CellSnapshot) {
        clock += stepMs
        monitor.processSnapshot(snapshot())
    }

    /** A step with a fresh location fix at the test place. */
    private fun locatedStep(stepMs: Long = 30_000L, snapshot: () -> CellSnapshot) {
        clock += stepMs
        monitor.updateLocation(lat, lon, fixElapsedRealtimeMs = clock)
        monitor.processSnapshot(snapshot())
    }

    private fun factors() = monitor.anomalies.value.flatMap { it.contributingFactors }

    // ==================== 4G only: three agreeing indicators ====================

    @Test
    fun `three agreeing indicators on 4G alone are reported at least MEDIUM`() {
        repeat(3) { step { cell(7_001_001L) } }
        // Three seconds later: +45 dB on a new cell that is very strong and announces a
        // tracking area typical of test equipment. No 2G, no test network ID.
        step(stepMs = 3_000L) { cell(8_800_123L, tac = 3, signal = -50) }

        assertTrue(monitor.anomalies.value.none { it.type == AnomalyType.ENCRYPTION_DOWNGRADE })
        assertTrue(monitor.anomalies.value.none { it.type == AnomalyType.SUSPICIOUS_NETWORK })
        val anomaly = monitor.anomalies.value.maxByOrNull { it.severity.severity }
        assertNotNull("reported", anomaly)
        assertTrue(
            "severity ${anomaly!!.severity}, factors ${anomaly.contributingFactors}",
            anomaly.severity.severity >= ThreatLevel.MEDIUM.severity
        )
        assertTrue(anomaly.contributingFactors.toString(), anomaly.contributingFactors.any { it.startsWith("Signal spiked") })
        assertTrue(anomaly.contributingFactors.toString(), anomaly.contributingFactors.any { it.startsWith("Very strong signal") })
        assertTrue(anomaly.contributingFactors.toString(), anomaly.contributingFactors.any { it.contains("typical of test equipment") })
        assertEquals(3, anomaly.tac)
    }

    // ==================== place-based rules ====================

    private fun learnPlace() {
        // 12.5 minutes on cell 7001001 (PCI 101), two neighbours on its channel
        repeat(25) {
            locatedStep {
                cell(7_001_001L, pci = 101, arfcn = 1850, located = true,
                    neighbours = listOf(sight(4, 102, 1850), sight(4, 103, 1850)))
            }
        }
    }

    @Test
    fun `known physical identity with another cell ID at a learned place is reported`() {
        learnPlace()

        repeat(3) {
            locatedStep {
                cell(5_550_001L, pci = 101, arfcn = 1850, located = true,
                    neighbours = listOf(sight(4, 102, 1850)))
            }
        }

        val anomaly = monitor.anomalies.value.firstOrNull { NeighbourhoodFactors.IDENTITY_REUSED in it.contributingFactors }
        assertNotNull("reported: ${monitor.anomalies.value}", anomaly)
        assertEquals(5_550_001L, anomaly!!.cellId)
    }

    @Test
    fun `the same cells at the learned place keep reporting nothing`() {
        learnPlace()
        repeat(5) {
            locatedStep {
                cell(7_001_001L, pci = 101, arfcn = 1850, located = true,
                    neighbours = listOf(sight(4, 103, 1850)))
            }
        }
        assertTrue(monitor.anomalies.value.toString(), monitor.anomalies.value.isEmpty())
    }

    @Test
    fun `switched off in settings the place rules add nothing`() {
        monitor.setNeighbourhoodRules(neighbourhood = false, timingAdvanceMismatch = false)
        learnPlace()
        repeat(3) {
            locatedStep {
                cell(5_550_001L, pci = 101, arfcn = 1850, located = true,
                    neighbours = listOf(sight(4, 102, 1850)))
            }
        }
        assertTrue(factors().toString(), NeighbourhoodFactors.IDENTITY_REUSED !in factors())
    }

    @Test
    fun `only 2G cells where 4G was the norm follows up the downgrade report`() {
        learnPlace()
        repeat(4) {
            locatedStep(stepMs = 15_000L) {
                cell(7_002_001L, gsm, tac = null, lac = 4100, pci = 11, arfcn = 62, located = true,
                    neighbours = listOf(sight(2, 12, 62)))
            }
        }

        assertEquals(1, monitor.anomalies.value.count { it.type == AnomalyType.ENCRYPTION_DOWNGRADE })
        assertTrue(
            factors().toString(),
            factors().any { it.startsWith("No 4G/5G cell reported here now") }
        )
    }

    @Test
    fun `without a location fix the place rules stay silent`() {
        repeat(25) {
            step(stepMs = 30_000L) {
                cell(7_001_001L, pci = 101, arfcn = 1850, neighbours = listOf(sight(4, 102, 1850)))
            }
        }
        repeat(3) {
            step(stepMs = 30_000L) {
                cell(5_550_001L, pci = 101, arfcn = 1850, neighbours = listOf(sight(4, 102, 1850)))
            }
        }
        assertTrue(factors().toString(), NeighbourhoodFactors.IDENTITY_REUSED !in factors())
    }
}
