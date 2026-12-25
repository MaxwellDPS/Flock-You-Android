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

    // ==================== a 4G catcher at ordinary strength ====================

    /** Cells A (7001001, PCI 101) and B (7001002, PCI 102) of TAC 4100, trusted for days at the test place. */
    private fun seedTrustedCells() {
        listOf(7_001_001L to 101, 7_001_002L to 102).forEach { (cellId, pci) ->
            val snapshot = cell(cellId, pci = pci, arfcn = 1850, located = true)
            val key = monitor.trustKey(snapshot)!!
            monitor.trustedCells[key] = CellularMonitor.TrustedCellInfo(
                cellId = key, seenCount = 25, firstSeen = clock - 5 * 24 * 3_600_000L, lastSeen = clock,
                locations = java.util.concurrent.CopyOnWriteArrayList(listOf(lat to lon))
            )
            monitor.seenCellTowerMap[cellId.toString()] = CellularMonitor.SeenCellTower(
                cellId = cellId.toString(), lac = null, tac = 4100, mcc = "734", mnc = "56", operator = null,
                networkType = "LTE", networkGeneration = "4G", firstSeen = 0L, lastSeen = 0L, seenCount = 25,
                minSignal = -100, maxSignal = -80, lastSignal = -95, latitude = lat, longitude = lon,
                isTrusted = true, pci = pci, arfcn = 1850
            )
        }
    }

    private fun handler(): com.flockyou.detection.handler.CellularDetectionHandler {
        val repo = mockk<com.flockyou.data.DetectionSettingsRepository>()
        every { repo.settings } returns kotlinx.coroutines.flow.MutableStateFlow(com.flockyou.data.DetectionSettings())
        return com.flockyou.detection.handler.CellularDetectionHandler(repo).also {
            it.rateLimiter = com.flockyou.detection.handler.CellularReportRateLimiter { clock }
        }
    }

    @Test
    fun `LTE catcher at -75 dBm next to a standing user reaches a stored level`() = kotlinx.coroutines.test.runTest {
        seedTrustedCells()
        learnPlace()
        // New cell ID and PCI on the place's channel, its own tracking area, ordinary strength
        repeat(3) {
            locatedStep {
                cell(9_123_457L, tac = 4321, signal = -75, pci = 377, arfcn = 1850, located = true,
                    neighbours = listOf(sight(4, 102, 1850)))
            }
        }

        val handler = handler()
        val stored = monitor.anomalies.value.mapNotNull { handler.evaluateAnomaly(it).detectionOrNull }
        assertTrue(
            "anomalies: ${monitor.anomalies.value.map { "${it.type} ${it.severity} ${it.contributingFactors}" }}",
            stored.any { it.threatLevel.severity >= ThreatLevel.MEDIUM.severity }
        )
        assertTrue(factors().toString(), factors().any { it.startsWith("Tracking area code 4321 is not used") })
    }

    @Test
    fun `a new small cell of the local tracking area does not reach HIGH`() {
        seedTrustedCells()
        learnPlace()
        repeat(3) {
            locatedStep {
                cell(7_001_009L, tac = 4100, signal = -62, pci = 104, arfcn = 1850, located = true,
                    neighbours = listOf(sight(4, 102, 1850)))
            }
        }
        assertTrue(
            monitor.anomalies.value.toString(),
            monitor.anomalies.value.none { it.severity.severity >= ThreatLevel.HIGH.severity }
        )
    }

    // ==================== the same reused identity on every visit ====================

    private fun visit(cellId: Long) = repeat(3) {
        locatedStep {
            cell(cellId, pci = 101, arfcn = 1850, located = true, neighbours = listOf(sight(4, 102, 1850)))
        }
    }

    private fun reuseReports() = monitor.anomalies.value.filter { it.type == AnomalyType.NEIGHBOURHOOD_ANOMALY }

    @Test
    fun `one conflicting cell ID is one report over several visits, with the earlier cell in the details`() =
        kotlinx.coroutines.test.runTest {
            learnPlace()
            visit(5_550_001L)
            val first = reuseReports().single()
            assertEquals(ThreatLevel.MEDIUM, first.severity)
            repeat(3) {
                visit(7_001_001L)
                visit(5_550_001L)
                assertTrue("still an indicator", monitor.primarySim.neighbourhood.current.identityReused)
            }
            assertEquals(listOf(first.id), reuseReports().map { it.id })

            val line = "Earlier cell at this place: cell ID 7001001, PCI 101, channel 1850"
            assertTrue(first.technicalDetails, first.technicalDetails.contains(line))
            val raw = handler().evaluateAnomaly(first).detectionOrNull?.rawData ?: ""
            assertTrue(raw, raw.contains(line))
        }

    @Test
    fun `a repeated conflict together with a new sign is reported again`() {
        learnPlace()
        visit(5_550_001L)
        visit(7_001_001L)
        // The same cell ID, now far stronger than any ordinary cell
        val before = monitor.anomalies.value.map { it.id }.toSet()
        repeat(3) {
            locatedStep {
                cell(5_550_001L, signal = -50, pci = 101, arfcn = 1850, located = true,
                    neighbours = listOf(sight(4, 102, 1850)))
            }
        }
        val new = monitor.anomalies.value.filter { it.id !in before }
        assertTrue(new.toString(), new.any {
            NeighbourhoodFactors.IDENTITY_REUSED in it.contributingFactors && it.severity.severity >= ThreatLevel.MEDIUM.severity
        })
    }

    @Test
    fun `yet another cell ID on the same physical identity is reported at the same level`() {
        learnPlace()
        visit(5_550_001L)
        visit(7_001_001L)
        visit(5_550_002L)
        assertEquals(listOf(5_550_001L, 5_550_002L), reuseReports().map { it.cellId })
        assertTrue(reuseReports().all { it.severity == ThreatLevel.MEDIUM })
    }
}
