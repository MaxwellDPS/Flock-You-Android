package com.flockyou.testmode.scanner

import android.content.Context
import android.telephony.TelephonyManager
import android.util.Log
import com.flockyou.data.DetectionSettings
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.CellularDao
import com.flockyou.data.repository.FlockYouDatabase
import com.flockyou.detection.handler.CellularDetectionHandler
import com.flockyou.detection.handler.CellularReportRateLimiter
import com.flockyou.testmode.CellularAnomalyType
import com.flockyou.testmode.MockCellularState
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Cellular test mode drives the production CellularMonitor and CellularDetectionHandler:
 * what is stored is what the real detector and the user's settings make of the scenario cell.
 */
class CellularTestFeedTest {

    private val settingsFlow = MutableStateFlow(DetectionSettings())
    private var nowMs = 1_000_000L
    private lateinit var context: Context
    private lateinit var handler: CellularDetectionHandler

    /** The cell of the "cell site simulator" scenarios (TestScenarioProvider). */
    private val stingray = MockCellularState(
        cellId = 999999, lac = 65535, mcc = 310, mnc = 260, signalStrength = -45,
        networkType = "GSM", anomalyType = CellularAnomalyType.ENCRYPTION_DOWNGRADE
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
        context = mockk(relaxed = true)
        every { context.applicationContext } returns context
        every { context.getSystemService(Context.TELEPHONY_SERVICE) } returns mockk<TelephonyManager>(relaxed = true)

        val repo = mockk<DetectionSettingsRepository>()
        every { repo.settings } returns settingsFlow
        handler = CellularDetectionHandler(repo)
        handler.rateLimiter = CellularReportRateLimiter { nowMs }
    }

    @After
    fun tearDown() {
        unmockkObject(FlockYouDatabase.Companion)
        unmockkStatic(Log::class)
    }

    @Test
    fun `scenario text maps to network types, unknown names stay unknown`() {
        assertEquals(TelephonyManager.NETWORK_TYPE_GSM, CellularTestFeed.networkTypeOf("GSM"))
        assertEquals(TelephonyManager.NETWORK_TYPE_GSM, CellularTestFeed.networkTypeOf(" edge "))
        assertEquals(TelephonyManager.NETWORK_TYPE_UMTS, CellularTestFeed.networkTypeOf("3G"))
        assertEquals(TelephonyManager.NETWORK_TYPE_LTE, CellularTestFeed.networkTypeOf("LTE"))
        assertEquals(TelephonyManager.NETWORK_TYPE_NR, CellularTestFeed.networkTypeOf("5G"))
        assertEquals(TelephonyManager.NETWORK_TYPE_UNKNOWN, CellularTestFeed.networkTypeOf("carrier pigeon"))
    }

    @Test
    fun `snapshots carry the scenario cell and restore leading zeros of the network codes`() {
        val scenario = CellularTestFeed.scenarioSnapshot(stingray, 5_000L)
        assertEquals(999999L, scenario.cellId)
        assertEquals(65535, scenario.lac)
        assertNull(scenario.tac)
        assertEquals("310", scenario.mcc)
        assertEquals("260", scenario.mnc)
        assertEquals(-45, scenario.signalStrength)
        assertEquals(TelephonyManager.NETWORK_TYPE_GSM, scenario.networkType)

        val testNetwork = CellularTestFeed.scenarioSnapshot(stingray.copy(mcc = 1, mnc = 1, networkType = "LTE"), 5_000L)
        assertEquals("001", testNetwork.mcc)
        assertEquals("01", testNetwork.mnc)
        assertEquals(65535, testNetwork.tac)
        assertNull(testNetwork.lac)

        val baseline = CellularTestFeed.baselineSnapshot(stingray, 1_000L)
        assertEquals(TelephonyManager.NETWORK_TYPE_LTE, baseline.networkType)
        assertEquals("310", baseline.mcc)
        assertTrue(baseline.cellId != scenario.cellId)
    }

    @Test
    fun `a 2G scenario is detected by the production monitor as a downgrade and marked as test data`() = runBlocking {
        val feed = CellularTestFeed(context)

        val first = feed.feed(stingray, handler)

        val downgrade = first.singleOrNull { it.detectionMethod == DetectionMethod.CELL_ENCRYPTION_DOWNGRADE }
        assertTrue("downgrade detection, got $first", downgrade != null)
        assertTrue(downgrade!!.matchedPatterns, downgrade.matchedPatterns!!.startsWith("[TEST_MODE,"))
        assertTrue(
            "level ${downgrade.threatLevel}",
            downgrade.threatLevel.severity >= ThreatLevel.MEDIUM.severity
        )

        // The phone stays on the cell: the transition is not reported a second time
        nowMs += 3_000L
        val second = feed.feed(stingray, handler)
        assertTrue(second.toString(), second.none { it.detectionMethod == DetectionMethod.CELL_ENCRYPTION_DOWNGRADE })
    }

    @Test
    fun `reset gives the next scenario a detector without history`() = runBlocking {
        val feed = CellularTestFeed(context)
        feed.feed(stingray, handler)
        feed.reset()
        nowMs += 600_000L

        val again = feed.feed(stingray, handler)
        assertTrue(again.toString(), again.any { it.detectionMethod == DetectionMethod.CELL_ENCRYPTION_DOWNGRADE })
    }

    @Test
    fun `cellular detection switched off stores nothing`() = runBlocking {
        settingsFlow.value = DetectionSettings(enableCellularDetection = false)
        assertTrue(CellularTestFeed(context).feed(stingray, handler).isEmpty())
    }

    @Test
    fun `without a handler nothing is stored`() = runBlocking {
        assertTrue(CellularTestFeed(context).feed(stingray, null).isEmpty())
    }

    @Test
    fun `a signal spike scenario makes the production monitor see a spike`() = runBlocking {
        val feed = CellularTestFeed(context)
        val spike = MockCellularState(
            cellId = 999999, lac = 65535, mcc = 310, mnc = 260, signalStrength = -50,
            networkType = "LTE", anomalyType = CellularAnomalyType.SIGNAL_SPIKE
        )
        val stored = feed.feed(spike, handler)
        val raised = feed.replayMonitor!!.anomalies.value
        assertTrue(raised.toString(), raised.any { it.analysis?.signalSpikeDetected == true })
        assertTrue(raised.toString(), raised.any { it.type == com.flockyou.service.CellularMonitor.AnomalyType.SIGNAL_SPIKE })
        assertTrue(stored.toString(), stored.any { it.detectionMethod == DetectionMethod.CELL_SIGNAL_ANOMALY })
    }

    @Test
    fun `a rapid switching scenario makes the production monitor see rapid switching`() = runBlocking {
        val feed = CellularTestFeed(context)
        val rapid = MockCellularState(
            cellId = 7_340_001, lac = 4100, mcc = 310, mnc = 260, signalStrength = -85,
            networkType = "LTE", anomalyType = CellularAnomalyType.RAPID_TOWER_SWITCHING
        )
        feed.feed(rapid, handler)
        val raised = feed.replayMonitor!!.anomalies.value
        assertTrue(
            raised.map { it.type }.toString(),
            raised.any { it.type == com.flockyou.service.CellularMonitor.AnomalyType.RAPID_CELL_SWITCHING }
        )
    }

    @Test
    fun `test traffic does not record into the live handler's limiter`() = runBlocking {
        val spike = MockCellularState(
            cellId = 999999, lac = 65535, mcc = 310, mnc = 260, signalStrength = -50,
            networkType = "LTE", anomalyType = CellularAnomalyType.SIGNAL_SPIKE
        )
        CellularTestFeed(context).feed(spike, handler)
        // A real report of the same method and level right after is not deferred by the test one
        val live = handler.evaluateAnomaly(
            com.flockyou.service.CellularMonitor.CellularAnomaly(
                type = com.flockyou.service.CellularMonitor.AnomalyType.SIGNAL_SPIKE,
                severity = ThreatLevel.MEDIUM,
                confidence = com.flockyou.service.CellularMonitor.AnomalyConfidence.MEDIUM,
                description = "real", technicalDetails = "", cellId = 1L, previousCellId = 2L,
                signalStrength = -80, previousSignalStrength = -90, networkType = "LTE",
                previousNetworkType = "LTE", mccMnc = "310-260", latitude = null, longitude = null,
                contributingFactors = listOf("real")
            )
        )
        assertTrue(live.toString(), live is com.flockyou.detection.handler.CellularEvaluation.Reported)
    }
}
