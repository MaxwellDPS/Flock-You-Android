package com.flockyou.ai.correlation

import android.util.Log
import com.flockyou.ai.LlmEngineManager
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.framework.TrackerFollowingLedger
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Following Pattern card: one place count shared with the tracker row (ledger), the shared
 * place rule for other devices, one card per device, no card for the user's own device.
 */
class CrossDomainFollowingTest {

    private val ledger = TrackerFollowingLedger()
    private lateinit var analyzer: CrossDomainAnalyzer
    private val min = 60_000L

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        analyzer = CrossDomainAnalyzer(mockk<LlmEngineManager>(relaxed = true), ledger)
        analyzer.updateConfig(CorrelationConfig(enableLlmEnhancement = false))
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun row(id: String, mac: String, type: DeviceType) = Detection(
        id = id,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = type,
        macAddress = mac,
        rssi = -60,
        signalStrength = SignalStrength.GOOD,
        threatLevel = ThreatLevel.MEDIUM
    )

    private suspend fun following() = analyzer.analyzeCorrelations(emptyList(), timeWindowMs = 10 * min)
        .correlatedThreats.filter { it.correlationType == CorrelationType.FOLLOWING_PATTERN }

    @Test
    fun `tracker card shows the ledger count, the same number as the tracker row`() = runTest {
        val now = System.currentTimeMillis()
        val mac = "D7:00:00:00:00:0A"
        val tile = row("tile", mac, DeviceType.TILE_TRACKER)
        // A drive: a sighting every 30 s for 40 minutes, ~200 m apart (test-drive shape:
        // the card said 18 places while the row said 5)
        for (i in 0 until 80) {
            val t = now - 40 * min + i * 30_000L
            val lat = 10.0 + i * 0.002
            ledger.record(mac, "TILE_TRACKER", "tile", -70, lat, 20.0, t)
            analyzer.recordSighting(tile, tile.copy(latitude = lat, longitude = 20.0, timestamp = t))
        }
        val expected = ledger.summary(mac)!!.distinctPlaces
        val cards = following()
        assertEquals(1, cards.size)
        assertEquals(expected, cards.single().metadata?.locationCount)
        // 40 minutes with the 5-minute spacing: at most 8 places, never one per sighting
        assertTrue(expected in 3..8)
    }

    @Test
    fun `driving past a device for a few minutes is not a following pattern`() = runTest {
        val now = System.currentTimeMillis()
        val device = row("cam", "00:11:22:00:00:01", DeviceType.BODY_CAMERA)
        for (i in 0 until 8) {
            val t = now - 4 * min + i * 30_000L
            analyzer.recordSighting(device, device.copy(latitude = 10.0 + i * 0.003, longitude = 20.0, timestamp = t))
        }
        assertTrue(following().isEmpty())
    }

    @Test
    fun `a device travelling with the user to three places is still reported`() = runTest {
        // The threat the rule was written for, at its old level (3 places)
        val now = System.currentTimeMillis()
        val device = row("cam", "00:11:22:00:00:01", DeviceType.BODY_CAMERA)
        listOf(20 * min, 12 * min, 2 * min).forEachIndexed { i, ago ->
            analyzer.recordSighting(device, device.copy(latitude = 10.0 + i * 0.01, longitude = 20.0, timestamp = now - ago))
        }
        val cards = following()
        assertEquals(1, cards.size)
        assertEquals(3, cards.single().metadata?.locationCount)
    }

    @Test
    fun `rows of one tracker's linked addresses give one card`() = runTest {
        val now = System.currentTimeMillis()
        val a = "C1:00:00:00:00:01"
        val b = "D2:00:00:00:00:02"
        // Place 0 and 1 under the first address, rotation, place 2 under the second
        ledger.record(a, "AIRTAG", "f", -60, 10.00, 20.0, now - 20 * min)
        ledger.record(a, "AIRTAG", "f", -60, 10.01, 20.0, now - 12 * min)
        ledger.record(b, "AIRTAG", "f", -61, 10.01, 20.0, now - 12 * min + 30_000)
        ledger.record(b, "AIRTAG", "f", -60, 10.02, 20.0, now - 2 * min)
        assertEquals(ledger.deviceKeyFor(a), ledger.deviceKeyFor(b))
        val rowA = row("row-a", a, DeviceType.AIRTAG)
        val rowB = row("row-b", b, DeviceType.AIRTAG)
        analyzer.recordSighting(rowA, rowA.copy(latitude = 10.01, longitude = 20.0, timestamp = now - 3 * min))
        analyzer.recordSighting(rowB, rowB.copy(latitude = 10.02, longitude = 20.0, timestamp = now - 2 * min))

        val cards = following()
        assertEquals(1, cards.size)
        assertEquals(3, cards.single().metadata?.locationCount)
    }

    @Test
    fun `the user's own device raises no following card`() = runTest {
        val now = System.currentTimeMillis()
        val device = row("own", "00:11:22:00:00:02", DeviceType.BODY_CAMERA)
        listOf(20 * min, 12 * min, 2 * min).forEachIndexed { i, ago ->
            analyzer.recordSighting(
                device, device.copy(latitude = 10.0 + i * 0.01, longitude = 20.0, timestamp = now - ago),
                isOwnDevice = true
            )
        }
        assertTrue(following().isEmpty())
    }
}
