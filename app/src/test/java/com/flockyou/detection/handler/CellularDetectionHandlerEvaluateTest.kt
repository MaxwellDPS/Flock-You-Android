package com.flockyou.detection.handler

import android.util.Log
import com.flockyou.data.CellularPattern
import com.flockyou.data.DetectionSettings
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.CellularMonitor
import com.flockyou.service.CellularMonitor.AnomalyConfidence
import com.flockyou.service.CellularMonitor.AnomalyType
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Scoring, gating, rate limiting and REJECTED/DEFERRED outcomes of
 * CellularDetectionHandler.evaluateAnomaly, driven through the production code.
 */
class CellularDetectionHandlerEvaluateTest {

    private val settingsFlow = MutableStateFlow(DetectionSettings())
    private var nowMs = 1_000_000L
    private lateinit var handler: CellularDetectionHandler

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        val repo = mockk<DetectionSettingsRepository>()
        every { repo.settings } returns settingsFlow
        handler = CellularDetectionHandler(repo)
        handler.rateLimiter = CellularReportRateLimiter { nowMs }
    }

    @After
    fun tearDown() = unmockkStatic(Log::class)

    private fun analysis(score: Int) = CellularMonitor.CellularAnomalyAnalysis(
        encryptionDowngradeChain = emptyList(),
        downgradeWithSignalSpike = false,
        downgradeWithNewTower = false,
        imsiCatcherScore = score,
        distanceMeters = 0.0,
        speedKmh = 0.0,
        movementType = CellularMonitor.MovementType.STATIONARY,
        impossibleSpeed = false,
        timeBetweenSamplesMs = 0L,
        cellTrustScore = 0,
        cellSeenCount = 0,
        isInFamiliarArea = false,
        nearbyTrustedCells = 0,
        cellAgeSeconds = 0L,
        currentEncryption = CellularMonitor.EncryptionStrength.STRONG,
        previousEncryption = null,
        encryptionDowngraded = false,
        vulnerabilityNote = null,
        networkGenerationChange = null,
        lacTacChanged = false,
        operatorChanged = false,
        isRoaming = false,
        signalDeltaDbm = 0,
        signalSpikeDetected = false,
        currentSignalDbm = -80,
        signalQuality = "Good"
    )

    private fun anomaly(
        type: AnomalyType,
        severity: ThreatLevel,
        score: Int?,
        confidence: AnomalyConfidence = AnomalyConfidence.MEDIUM
    ) = CellularMonitor.CellularAnomaly(
        type = type,
        severity = severity,
        confidence = confidence,
        description = "test",
        technicalDetails = "",
        cellId = 1234L,
        previousCellId = 1233L,
        signalStrength = -80,
        previousSignalStrength = -90,
        networkType = "LTE",
        previousNetworkType = "LTE",
        mccMnc = "310-260",
        latitude = null,
        longitude = null,
        contributingFactors = listOf("one"),
        analysis = score?.let { analysis(it) }
    )

    @Test
    fun `MEDIUM anomaly uses the monitor score and passes the gate`() = runTest {
        // Local formula for SIGNAL_SPIKE with MEDIUM confidence and one factor gives 20,
        // which used to fail the >= 30 gate. The monitor scored it 60.
        val result = handler.evaluateAnomaly(anomaly(AnomalyType.SIGNAL_SPIKE, ThreatLevel.MEDIUM, 60))
        assertTrue(result is CellularEvaluation.Reported)
        val det = (result as CellularEvaluation.Reported).detection
        assertEquals(60, det.threatScore)
        assertEquals(ThreatLevel.MEDIUM, det.threatLevel)
    }

    @Test
    fun `CRITICAL anomaly is stored with a CRITICAL-band score`() = runTest {
        val result = handler.evaluateAnomaly(anomaly(AnomalyType.SIGNAL_SPIKE, ThreatLevel.CRITICAL, 94))
        val det = (result as CellularEvaluation.Reported).detection
        assertEquals(94, det.threatScore)
        assertEquals(ThreatLevel.CRITICAL, det.threatLevel)
    }

    @Test
    fun `without analysis the fallback score is aligned with the threat level`() = runTest {
        val result = handler.evaluateAnomaly(anomaly(AnomalyType.SIGNAL_SPIKE, ThreatLevel.CRITICAL, null))
        val det = (result as CellularEvaluation.Reported).detection
        assertEquals(ThreatLevel.CRITICAL, det.threatLevel)
        assertTrue("score ${det.threatScore} must sort as CRITICAL", det.threatScore >= 90)
    }

    @Test
    fun `low severity is a final rejection`() = runTest {
        val result = handler.evaluateAnomaly(anomaly(AnomalyType.SIGNAL_SPIKE, ThreatLevel.LOW, 40))
        assertTrue(result is CellularEvaluation.Rejected)
        assertTrue(result.isFinal)
    }

    @Test
    fun `disabled pattern is a final rejection`() = runTest {
        settingsFlow.value = DetectionSettings(
            enabledCellularPatterns = CellularPattern.values().toSet() - CellularPattern.SIGNAL_SPIKE
        )
        val result = handler.evaluateAnomaly(anomaly(AnomalyType.SIGNAL_SPIKE, ThreatLevel.HIGH, 75))
        assertTrue(result is CellularEvaluation.Rejected)
    }

    @Test
    fun `cellular detection disabled is a final rejection`() = runTest {
        settingsFlow.value = DetectionSettings(enableCellularDetection = false)
        val result = handler.evaluateAnomaly(anomaly(AnomalyType.ENCRYPTION_DOWNGRADE, ThreatLevel.CRITICAL, 95))
        assertTrue(result is CellularEvaluation.Rejected)
    }

    @Test
    fun `repeat of the same severity inside the window is deferred, not rejected`() = runTest {
        assertTrue(handler.evaluateAnomaly(anomaly(AnomalyType.SIGNAL_SPIKE, ThreatLevel.HIGH, 75)) is CellularEvaluation.Reported)
        nowMs += 20_000
        val second = handler.evaluateAnomaly(anomaly(AnomalyType.SIGNAL_SPIKE, ThreatLevel.HIGH, 75))
        assertTrue(second is CellularEvaluation.Deferred)
        assertTrue(!second.isFinal)
        nowMs += 41_000 // past the 60 s default
        assertTrue(handler.evaluateAnomaly(anomaly(AnomalyType.SIGNAL_SPIKE, ThreatLevel.HIGH, 75)) is CellularEvaluation.Reported)
    }

    @Test
    fun `more severe anomaly bypasses the window`() = runTest {
        handler.evaluateAnomaly(anomaly(AnomalyType.SIGNAL_SPIKE, ThreatLevel.HIGH, 75))
        nowMs += 5_000
        assertTrue(handler.evaluateAnomaly(anomaly(AnomalyType.SIGNAL_SPIKE, ThreatLevel.CRITICAL, 92)) is CellularEvaluation.Reported)
    }

    @Test
    fun `second encryption downgrade ten seconds later is reported`() = runTest {
        handler.evaluateAnomaly(anomaly(AnomalyType.ENCRYPTION_DOWNGRADE, ThreatLevel.HIGH, 75))
        nowMs += 10_000
        assertTrue(handler.evaluateAnomaly(anomaly(AnomalyType.ENCRYPTION_DOWNGRADE, ThreatLevel.HIGH, 75)) is CellularEvaluation.Reported)
    }

    @Test
    fun `OEM modem null cipher is never rate limited`() = runTest {
        handler.evaluateAnomaly(anomaly(AnomalyType.MODEM_NULL_CIPHER, ThreatLevel.HIGH, null))
        nowMs += 1_000
        assertTrue(handler.evaluateAnomaly(anomaly(AnomalyType.MODEM_NULL_CIPHER, ThreatLevel.HIGH, null)) is CellularEvaluation.Reported)
    }

    @Test
    fun `wall clock moving backwards does not mute the limiter`() {
        // The limiter only sees the injected (elapsedRealtime) clock; System time is irrelevant.
        var t = 50_000L
        val limiter = CellularReportRateLimiter { t }
        limiter.record(DetectionMethod.CELL_SIGNAL_ANOMALY, ThreatLevel.HIGH)
        t += 61_000
        assertTrue(limiter.isAllowed(DetectionMethod.CELL_SIGNAL_ANOMALY, AnomalyType.SIGNAL_SPIKE, ThreatLevel.HIGH, 60_000))
    }

    @Test
    fun `alignScoreWithThreatLevel clamps into each band`() {
        assertEquals(90, alignScoreWithThreatLevel(35, ThreatLevel.CRITICAL))
        assertEquals(89, alignScoreWithThreatLevel(99, ThreatLevel.HIGH))
        assertEquals(55, alignScoreWithThreatLevel(55, ThreatLevel.MEDIUM))
        assertEquals(30, alignScoreWithThreatLevel(10, ThreatLevel.LOW))
        assertEquals(29, alignScoreWithThreatLevel(80, ThreatLevel.INFO))
    }

    @Test
    fun `cellular rows use the cellular signal scale and carry their source`() = runTest {
        // -80 dBm is GOOD LTE coverage; the WiFi/BLE scale called it VERY_WEAK
        val det = (handler.evaluateAnomaly(anomaly(AnomalyType.SIGNAL_SPIKE, ThreatLevel.MEDIUM, 60))
            as CellularEvaluation.Reported).detection
        assertEquals(com.flockyou.data.model.SignalStrength.GOOD, det.signalStrength)
        assertEquals(com.flockyou.data.model.DetectionSource.CELLULAR, det.detectionSource)
    }

    // ==================== Pattern toggles ====================

    @Test
    fun `stationary cell change and impossible speed are reported with the default settings`() = runTest {
        // Both were gated by a toggle that is off by default, so neither was ever stored
        val stationary = handler.evaluateAnomaly(anomaly(AnomalyType.STATIONARY_CELL_CHANGE, ThreatLevel.MEDIUM, 55))
        assertTrue("$stationary", stationary is CellularEvaluation.Reported)
        // Same detection method, more severe: not held back by the window
        val impossible = handler.evaluateAnomaly(anomaly(AnomalyType.CELL_TOWER_CHANGE, ThreatLevel.HIGH, 75))
        assertTrue("$impossible", impossible is CellularEvaluation.Reported)
        assertEquals(
            DetectionMethod.CELL_TOWER_CHANGE, (impossible as CellularEvaluation.Reported).detection.detectionMethod
        )
    }

    @Test
    fun `unknown cell toggle switches the three untrusted-cell rules`() = runTest {
        settingsFlow.value = DetectionSettings(
            enabledCellularPatterns = CellularPattern.values().toSet() - CellularPattern.UNKNOWN_CELL_TOWER
        )
        for (type in listOf(
            AnomalyType.STATIONARY_CELL_CHANGE, AnomalyType.CELL_TOWER_CHANGE, AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA
        )) {
            val result = handler.evaluateAnomaly(anomaly(type, ThreatLevel.HIGH, 75))
            assertTrue("$type: $result", result is CellularEvaluation.Rejected)
        }
    }

    @Test
    fun `every pattern toggle is used by the handler or by a producer`() {
        val gatedHere = AnomalyType.entries.mapNotNull { handler.mapAnomalyToPattern(it) }.toSet()
        // The SDM_* toggles gate Shannon modem anomalies (convertShannonAnomalyToDetection)
        val unused = CellularPattern.values().filter { it !in gatedHere && !it.name.startsWith("SDM_") }
        assertTrue("toggles that gate nothing: $unused", unused.isEmpty())
    }

    @Test
    fun `stored text states the area code and no cipher`() = runTest {
        val withArea = anomaly(AnomalyType.ENCRYPTION_DOWNGRADE, ThreatLevel.HIGH, 75).copy(lac = 4100)
        val det = (handler.evaluateAnomaly(withArea) as CellularEvaluation.Reported).detection
        val raw = det.rawData ?: ""
        assertTrue(raw, raw.contains("LAC: 4100"))
        assertTrue(raw, raw.contains("Cipher: not readable by the app"))
        assertTrue(raw, !raw.contains("A5/") && !raw.contains("AES"))
        assertTrue(det.deviceName ?: "", det.deviceName?.contains("cipher unknown") == true)
    }

    @Test
    fun `combined report passes on ESSENTIAL when any contributing pattern is enabled`() = runTest {
        settingsFlow.value = DetectionSettings(
            enabledCellularPatterns = com.flockyou.data.ProtectionPreset.ESSENTIAL.getEnabledCellularPatterns()
        )
        // Primary type rapid switching is not in ESSENTIAL; a contributing unknown-cell fact is
        val combined = anomaly(AnomalyType.RAPID_CELL_SWITCHING, ThreatLevel.HIGH, 75).copy(
            contributingTypes = listOf(AnomalyType.RAPID_CELL_SWITCHING, AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA)
        )
        assertTrue(handler.evaluateAnomaly(combined) is CellularEvaluation.Reported)

        // Made of disabled patterns only: still rejected
        val disabledOnly = anomaly(AnomalyType.RAPID_CELL_SWITCHING, ThreatLevel.HIGH, 75).copy(
            contributingTypes = listOf(AnomalyType.RAPID_CELL_SWITCHING, AnomalyType.SIGNAL_SPIKE)
        )
        assertTrue(handler.evaluateAnomaly(disabledOnly) is CellularEvaluation.Rejected)
    }

    @Test
    fun `a separate limiter keeps test traffic out of the live limiter`() = runTest {
        val testLimiter = CellularReportRateLimiter { nowMs }
        val first = handler.evaluateAnomaly(anomaly(AnomalyType.SIGNAL_SPIKE, ThreatLevel.MEDIUM, 60), testLimiter)
        assertTrue(first is CellularEvaluation.Reported)
        // The live limiter recorded nothing: the same report right after is not deferred
        val live = handler.evaluateAnomaly(anomaly(AnomalyType.SIGNAL_SPIKE, ThreatLevel.MEDIUM, 60))
        assertTrue(live is CellularEvaluation.Reported)
    }

    @Test
    fun `a re-sighting is stored under the anomaly it re-sights and does not alert`() {
        val first = anomaly(AnomalyType.SUSPICIOUS_NETWORK, ThreatLevel.CRITICAL, 95)
        val again = anomaly(AnomalyType.SUSPICIOUS_NETWORK, ThreatLevel.CRITICAL, 95).copy(resightingOf = first.id)
        assertEquals(first.id, cellularStoreKey(first))
        assertEquals(first.id, cellularStoreKey(again))
        assertTrue(cellularDetectionAlerts(isNew = true, level = ThreatLevel.HIGH))
        assertTrue(!cellularDetectionAlerts(isNew = false, level = ThreatLevel.CRITICAL))
        assertTrue(!cellularDetectionAlerts(isNew = true, level = ThreatLevel.MEDIUM))
    }
}
