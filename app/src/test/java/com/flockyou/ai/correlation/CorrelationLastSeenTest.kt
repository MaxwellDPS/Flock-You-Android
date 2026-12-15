package com.flockyou.ai.correlation

import android.util.Log
import com.flockyou.ai.LlmEngineManager
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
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
 * Correlation asks "was it there recently / at the same time", which is a last-seen question.
 * Rows keep `timestamp` = first seen; judged by that, a device that stays dropped out of the
 * analysis ten minutes after it appeared. Coordinates are made up.
 */
class CorrelationLastSeenTest {

    private lateinit var analyzer: CrossDomainAnalyzer
    private val min = 60_000L

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        analyzer = CrossDomainAnalyzer(mockk<LlmEngineManager>(relaxed = true))
        analyzer.updateConfig(CorrelationConfig(enableLlmEnhancement = false))
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun row(
        id: String,
        protocol: DetectionProtocol,
        type: DeviceType,
        method: DetectionMethod,
        firstSeen: Long,
        lastSeen: Long = firstSeen,
        level: ThreatLevel = ThreatLevel.HIGH
    ) = Detection(
        id = id,
        protocol = protocol,
        detectionMethod = method,
        deviceType = type,
        macAddress = "mac-$id",
        rssi = -60,
        signalStrength = SignalStrength.GOOD,
        latitude = 10.0,
        longitude = 20.0,
        threatLevel = level,
        timestamp = firstSeen,
        lastSeenTimestamp = lastSeen
    )

    private fun cell(firstSeen: Long, lastSeen: Long = firstSeen) = row(
        "cell", DetectionProtocol.CELLULAR, DeviceType.STINGRAY_IMSI,
        DetectionMethod.CELL_ENCRYPTION_DOWNGRADE, firstSeen, lastSeen, ThreatLevel.CRITICAL
    )

    private fun gnss(firstSeen: Long, lastSeen: Long = firstSeen) = row(
        "gnss", DetectionProtocol.GNSS, DeviceType.GNSS_SPOOFER, DetectionMethod.GNSS_SPOOFING, firstSeen, lastSeen
    )

    private suspend fun imsiCombos(detections: List<Detection>) =
        analyzer.analyzeCorrelations(detections).correlatedThreats
            .filter { it.correlationType == CorrelationType.IMSI_CATCHER_COMBO }

    // ---------------- Timing rule ----------------

    @Test
    fun `presence span is zero when the rows were present together`() {
        val a = cell(firstSeen = 0, lastSeen = 60 * min)
        val b = gnss(firstSeen = 55 * min, lastSeen = 58 * min)
        assertEquals(0L, CorrelationTiming.presenceSpanMs(listOf(a, b)))
    }

    @Test
    fun `presence span is the gap between one leaving and the next arriving`() {
        val a = cell(firstSeen = 0, lastSeen = 10 * min)
        val b = gnss(firstSeen = 13 * min, lastSeen = 30 * min)
        assertEquals(3 * min, CorrelationTiming.presenceSpanMs(listOf(a, b)))
        assertEquals(3 * min, CorrelationTiming.presenceSpanMs(listOf(b, a)))
    }

    @Test
    fun `for rows seen once the span is latest minus earliest timestamp (unchanged)`() {
        val rows = listOf(cell(2 * min), gnss(9 * min), cell(5 * min))
        assertEquals(7 * min, CorrelationTiming.presenceSpanMs(rows))
        assertEquals(0L, CorrelationTiming.presenceSpanMs(emptyList()))
    }

    @Test
    fun `last seen is never before first seen`() {
        assertEquals(9 * min, CorrelationTiming.lastSeenAt(cell(firstSeen = 9 * min, lastSeen = 0)))
        assertEquals(12 * min, CorrelationTiming.lastSeenAt(cell(firstSeen = 9 * min, lastSeen = 12 * min)))
    }

    // ---------------- Analysis ----------------

    @Test
    fun `a cell anomaly that started an hour ago and is still seen correlates with new GNSS spoofing`() = runTest {
        val now = System.currentTimeMillis()
        // First seen an hour ago: outside the 10 minute window by first seen, inside by last seen
        val combos = imsiCombos(listOf(cell(firstSeen = now - 60 * min, lastSeen = now - 30_000), gnss(now - min)))

        assertEquals(1, combos.size)
        assertEquals(ThreatLevel.CRITICAL, combos[0].combinedThreatLevel)
        assertEquals(setOf("cell", "gnss"), combos[0].detections.map { it.id }.toSet())
    }

    @Test
    fun `two rows first seen within the window still correlate (unchanged)`() = runTest {
        val now = System.currentTimeMillis()
        assertEquals(1, imsiCombos(listOf(cell(now - 2 * min), gnss(now - min))).size)
    }

    @Test
    fun `a row not seen within the window is still left out (unchanged)`() = runTest {
        val now = System.currentTimeMillis()
        val gone = cell(firstSeen = now - 60 * min, lastSeen = now - 40 * min)
        assertTrue(imsiCombos(listOf(gone, gnss(now - min))).isEmpty())
    }

    @Test
    fun `persisting devices of two protocols at one place are still a coordinated pattern`() = runTest {
        val now = System.currentTimeMillis()
        val detections = listOf(
            row("ble", DetectionProtocol.BLUETOOTH_LE, DeviceType.BODY_CAMERA, DetectionMethod.BLE_DEVICE_NAME,
                firstSeen = now - 50 * min, lastSeen = now - 20_000),
            row("wifi", DetectionProtocol.WIFI, DeviceType.SURVEILLANCE_VAN, DetectionMethod.SSID_PATTERN,
                firstSeen = now - 25 * min, lastSeen = now - 10_000)
        )
        val coordinated = analyzer.analyzeCorrelations(detections).correlatedThreats
            .filter { it.correlationType == CorrelationType.COORDINATED_SURVEILLANCE }
        assertEquals(1, coordinated.size)
    }
}
