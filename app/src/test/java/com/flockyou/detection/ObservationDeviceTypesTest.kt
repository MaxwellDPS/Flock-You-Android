package com.flockyou.detection

import android.util.Log
import com.flockyou.ai.LlmEngineManager
import com.flockyou.ai.correlation.CorrelationConfig
import com.flockyou.ai.correlation.CorrelationType
import com.flockyou.ai.correlation.CrossDomainAnalyzer
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectionDao
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.repository.DetectionUpsertPolicy
import com.flockyou.data.repository.EphemeralDetectionRepository
import com.flockyou.data.repository.UpsertResult
import com.flockyou.detection.profile.DeviceTypeProfileRegistry
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Neutral observation types for cellular / GNSS readings below HIGH, attacker types at HIGH,
 * on escalation and for attack-evidence methods. Identifiers here are invented.
 */
class ObservationDeviceTypesTest {

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun cell(
        id: String = java.util.UUID.randomUUID().toString(),
        method: DetectionMethod = DetectionMethod.CELL_RAPID_SWITCHING,
        level: ThreatLevel = ThreatLevel.MEDIUM,
        score: Int = 55,
        at: Long = System.currentTimeMillis()
    ) = Detection(
        id = id,
        timestamp = at,
        lastSeenTimestamp = at,
        protocol = DetectionProtocol.CELLULAR,
        detectionMethod = method,
        deviceType = ObservationDeviceTypes.cellularType(method, level),
        macAddress = "00000000-0000-4000-8000-000000000001",
        rssi = -80,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = level,
        threatScore = score,
        latitude = 10.0,
        longitude = 20.0
    )

    private fun gnss(method: DetectionMethod, level: ThreatLevel, attacker: DeviceType, at: Long = System.currentTimeMillis()) = Detection(
        timestamp = at,
        lastSeenTimestamp = at,
        protocol = DetectionProtocol.GNSS,
        detectionMethod = method,
        deviceType = ObservationDeviceTypes.gnssType(method, level, attacker),
        rssi = 30,
        signalStrength = SignalStrength.UNKNOWN,
        threatLevel = level,
        threatScore = if (level.severity >= ThreatLevel.HIGH.severity) 80 else 50,
        latitude = 10.0,
        longitude = 20.0
    )

    @Test
    fun `MEDIUM rapid switching is an observation, the same evidence at HIGH is a cell site simulator`() {
        assertEquals(DeviceType.CELLULAR_ANOMALY, cell().deviceType)
        assertEquals(DeviceType.STINGRAY_IMSI, cell(level = ThreatLevel.HIGH, score = 80).deviceType)
        // Attack evidence by itself keeps the attacker type at any level
        assertEquals(DeviceType.STINGRAY_IMSI, cell(method = DetectionMethod.CELL_ENCRYPTION_DOWNGRADE).deviceType)
        assertEquals(DeviceType.STINGRAY_IMSI, cell(method = DetectionMethod.CELL_SUSPICIOUS_NETWORK, level = ThreatLevel.LOW).deviceType)
    }

    @Test
    fun `GNSS multipath, signal loss and inconsistent measurements below HIGH are observations`() {
        assertEquals(DeviceType.GNSS_ANOMALY, gnss(DetectionMethod.GNSS_MULTIPATH, ThreatLevel.MEDIUM, DeviceType.GNSS_JAMMER).deviceType)
        assertEquals(DeviceType.GNSS_ANOMALY, gnss(DetectionMethod.GNSS_SIGNAL_LOSS, ThreatLevel.LOW, DeviceType.GNSS_JAMMER).deviceType)
        assertEquals(DeviceType.GNSS_ANOMALY,
            gnss(DetectionMethod.GNSS_MEASUREMENT_INCONSISTENCY, ThreatLevel.MEDIUM, DeviceType.GNSS_SPOOFER).deviceType)
        assertEquals(DeviceType.GNSS_JAMMER, gnss(DetectionMethod.GNSS_SIGNAL_LOSS, ThreatLevel.HIGH, DeviceType.GNSS_JAMMER).deviceType)
        assertEquals(DeviceType.GNSS_SPOOFER, gnss(DetectionMethod.GNSS_SPOOFING, ThreatLevel.MEDIUM, DeviceType.GNSS_SPOOFER).deviceType)
        assertEquals(DeviceType.GNSS_SPOOFER, gnss(DetectionMethod.GNSS_POSITION_JUMP, ThreatLevel.MEDIUM, DeviceType.GNSS_SPOOFER).deviceType)
    }

    @Test
    fun `a neutral row stored at HIGH gets the attacker type, an attacker row never turns neutral`() {
        val raw = cell().copy(threatLevel = ThreatLevel.HIGH, threatScore = 80)
        assertEquals(DeviceType.STINGRAY_IMSI, DetectionUpsertPolicy.prepareNew(raw).deviceType)
        val legacy = cell().copy(deviceType = DeviceType.STINGRAY_IMSI)
        assertEquals(DeviceType.STINGRAY_IMSI, DetectionUpsertPolicy.prepareNew(legacy).deviceType)
        assertEquals(DeviceType.GNSS_JAMMER, ObservationDeviceTypes.forLevel(
            gnss(DetectionMethod.GNSS_MULTIPATH, ThreatLevel.MEDIUM, DeviceType.GNSS_JAMMER).copy(threatLevel = ThreatLevel.HIGH)).deviceType)
    }

    @Test
    fun `escalation to HIGH changes the type`() = runTest {
        val stored = cell(id = "row")
        val high = cell(id = "new", level = ThreatLevel.HIGH, score = 82, at = stored.timestamp + 1_000)
        val up = DetectionUpsertPolicy.escalate(stored, high)!!
        assertEquals(DeviceType.STINGRAY_IMSI, up.deviceType)

        val repo = EphemeralDetectionRepository(com.flockyou.data.repository.DetectionDeduplicator())
        repo.insertDetection(stored)
        val r = repo.upsertDetectionWithResult(high)
        assertEquals(UpsertResult.Outcome.ESCALATED, r.outcome)
        assertEquals(DeviceType.STINGRAY_IMSI, repo.getAllDetectionsSnapshot().single().deviceType)

        val dao = mockk<DetectionDao>(relaxed = true)
        coEvery { dao.getUpsertMatchByMac(stored.macAddress!!, false) } returns stored
        DetectionRepository(dao, com.flockyou.data.repository.DetectionDeduplicator()).upsertDetectionWithResult(high)
        coVerify { dao.updateDeviceTypeById("row", DeviceType.STINGRAY_IMSI) }
    }

    @Test
    fun `neutral types are not IMSI-catcher corroboration, HIGH rows still are`() = runTest {
        val analyzer = CrossDomainAnalyzer(mockk<LlmEngineManager>(relaxed = true))
        analyzer.updateConfig(CorrelationConfig(enableLlmEnhancement = false))
        val calm = analyzer.analyzeCorrelations(listOf(
            cell(), gnss(DetectionMethod.GNSS_MULTIPATH, ThreatLevel.MEDIUM, DeviceType.GNSS_JAMMER)
        ))
        assertFalse(calm.correlatedThreats.any { it.correlationType == CorrelationType.IMSI_CATCHER_COMBO })

        val attack = analyzer.analyzeCorrelations(listOf(
            cell(level = ThreatLevel.HIGH, score = 85),
            gnss(DetectionMethod.GNSS_JAMMING, ThreatLevel.HIGH, DeviceType.GNSS_JAMMER)
        ))
        assertTrue(attack.correlatedThreats.any { it.correlationType == CorrelationType.IMSI_CATCHER_COMBO })
    }

    @Test
    fun `neutral types keep the attacker impact factors and have their own profiles`() {
        assertEquals(ImpactFactors.get(DeviceType.STINGRAY_IMSI), ImpactFactors.get(DeviceType.CELLULAR_ANOMALY), 0.0)
        assertEquals(2.0, ImpactFactors.get(DeviceType.CELLULAR_ANOMALY), 0.0)
        assertEquals(1.8, ImpactFactors.get(DeviceType.GNSS_ANOMALY), 0.0)
        for (type in ObservationDeviceTypes.neutralTypes) {
            val profile = DeviceTypeProfileRegistry.getProfile(type)
            assertEquals(type, profile.deviceType)
            assertTrue(profile.description.contains("not proof of an attack"))
        }
    }
}
