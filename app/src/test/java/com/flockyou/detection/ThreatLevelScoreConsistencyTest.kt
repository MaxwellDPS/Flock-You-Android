package com.flockyou.detection

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectionDao
import com.flockyou.data.repository.DetectionDeduplicator
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.repository.DetectionUpsertPolicy
import com.flockyou.data.repository.EphemeralDetectionRepository
import com.flockyou.data.repository.UpsertResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * One rule for level vs score (v0.0.5 test drive: ROGUE AP 85 / MEDIUM, SURVEILLANCE VAN 85 /
 * MEDIUM, TRACKING DEVICE 80 / MEDIUM next to other 85 / HIGH rows): the level is authoritative
 * and the stored / alerted score always lies in its band.
 */
class ThreatLevelScoreConsistencyTest {

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
    }

    @After
    fun tearDown() = unmockkStatic(Log::class)

    /** Shape of RogueWifiMonitor.anomalyToDetection: level from confidence, score from the type. */
    private fun rogueWifi(level: ThreatLevel, score: Int, method: DetectionMethod, type: DeviceType, bssid: String) =
        Detection(
            protocol = DetectionProtocol.WIFI,
            detectionMethod = method,
            deviceType = type,
            macAddress = bssid,
            ssid = "TestNet-$bssid",
            rssi = -60,
            signalStrength = SignalStrength.GOOD,
            threatLevel = level,
            threatScore = score
        )

    @Test
    fun `every level and score pair ends up consistent`() {
        for (level in ThreatLevel.entries) {
            for (score in -5..105) {
                val aligned = ThreatScoring.alignScore(score, level)
                assertEquals("$level/$score", level, ThreatScoring.scoreToSeverity(aligned))
            }
            // Scores already in the band are not touched
            val band = ThreatScoring.scoreBand(level)
            for (score in band) assertEquals(score, ThreatScoring.alignScore(score, level))
        }
    }

    @Test
    fun `test drive rows keep their level and get a score that agrees`() = runTest {
        val repo = EphemeralDetectionRepository(DetectionDeduplicator())
        val rows = listOf(
            rogueWifi(ThreatLevel.MEDIUM, 85, DetectionMethod.WIFI_EVIL_TWIN, DeviceType.ROGUE_AP, "02:00:00:00:00:01"),
            rogueWifi(ThreatLevel.MEDIUM, 85, DetectionMethod.WIFI_SURVEILLANCE_VAN, DeviceType.SURVEILLANCE_VAN, "02:00:00:00:00:02"),
            rogueWifi(ThreatLevel.MEDIUM, 80, DetectionMethod.WIFI_FOLLOWING, DeviceType.TRACKING_DEVICE, "02:00:00:00:00:03"),
            rogueWifi(ThreatLevel.HIGH, 85, DetectionMethod.MAC_PREFIX, DeviceType.FLEET_VEHICLE, "02:00:00:00:00:04")
        )
        // Subsystem path (insertDetectionWithAnalysis -> insertDetection) and handler path (upsert)
        repo.insertDetection(rows[0])
        repo.insertDetection(rows[1])
        repo.upsertDetectionWithResult(rows[2])
        repo.upsertDetectionWithResult(rows[3])

        for (stored in repo.getAllDetectionsSnapshot()) {
            assertEquals(stored.threatLevel, ThreatScoring.scoreToSeverity(stored.threatScore))
        }
        val byMac = repo.getAllDetectionsSnapshot().associateBy { it.macAddress }
        assertEquals(ThreatLevel.MEDIUM, byMac["02:00:00:00:00:01"]!!.threatLevel)
        assertEquals(69, byMac["02:00:00:00:00:01"]!!.threatScore)
        assertEquals(69, byMac["02:00:00:00:00:03"]!!.threatScore)
        assertEquals(85, byMac["02:00:00:00:00:04"]!!.threatScore)
    }

    @Test
    fun `escalation moves level and score together`() = runTest {
        val repo = EphemeralDetectionRepository(DetectionDeduplicator())
        val mac = "02:00:00:00:00:05"
        repo.upsertDetectionWithResult(rogueWifi(ThreatLevel.MEDIUM, 60, DetectionMethod.BLE_DEVICE_NAME, DeviceType.AIRTAG, mac))
        // Raised to HIGH by a sighting that carries a CRITICAL-band score
        val r = repo.upsertDetectionWithResult(
            rogueWifi(ThreatLevel.HIGH, 95, DetectionMethod.TRACKER_FOLLOWING, DeviceType.AIRTAG, mac)
        )
        assertEquals(UpsertResult.Outcome.ESCALATED, r.outcome)
        val stored = repo.getAllDetectionsSnapshot().single()
        assertEquals(ThreatLevel.HIGH, stored.threatLevel)
        assertEquals(89, stored.threatScore)
        assertEquals(stored, r.detection)

        // The pure policy agrees
        val escalated = DetectionUpsertPolicy.escalate(
            rogueWifi(ThreatLevel.LOW, 49, DetectionMethod.BLE_DEVICE_NAME, DeviceType.AIRTAG, mac),
            rogueWifi(ThreatLevel.MEDIUM, 55, DetectionMethod.TRACKER_FOLLOWING, DeviceType.AIRTAG, mac)
        )!!
        assertEquals(ThreatLevel.MEDIUM, ThreatScoring.scoreToSeverity(escalated.threatScore))
    }

    @Test
    fun `database writes carry the reconciled score`() = runTest {
        val dao = mockk<DetectionDao>(relaxed = true)
        val repo = DetectionRepository(dao, DetectionDeduplicator())
        coEvery { dao.getUpsertMatchByMac(any(), any()) } returns null
        coEvery { dao.getUpsertMatchBySsid(any(), any()) } returns null
        coEvery { dao.getUpsertCandidatesByServiceUuid(any(), any(), any(), any()) } returns emptyList()
        coEvery { dao.getRecentDetectionsByType(any(), any()) } returns emptyList()
        val newRow = rogueWifi(ThreatLevel.MEDIUM, 85, DetectionMethod.WIFI_EVIL_TWIN, DeviceType.ROGUE_AP, "02:00:00:00:00:06")
        val result = repo.upsertDetectionWithResult(newRow)
        assertEquals(69, result.detection.threatScore)
        coVerify { dao.insertDetection(match { it.id == newRow.id && it.threatScore == 69 && it.threatLevel == ThreatLevel.MEDIUM }) }

        repo.updateDetection(newRow.copy(threatLevel = ThreatLevel.LOW))
        coVerify { dao.updateDetection(match { it.threatScore == 49 && it.threatLevel == ThreatLevel.LOW }) }

        // Escalation via the targeted update
        val stored = rogueWifi(ThreatLevel.LOW, 35, DetectionMethod.BLE_DEVICE_NAME, DeviceType.AIRTAG, "02:00:00:00:00:07")
        coEvery { dao.getUpsertMatchByMac(stored.macAddress!!, false) } returns stored
        repo.upsertDetectionWithResult(
            rogueWifi(ThreatLevel.HIGH, 97, DetectionMethod.TRACKER_FOLLOWING, DeviceType.AIRTAG, stored.macAddress!!)
        )
        coVerify {
            dao.updateEscalationById(
                id = stored.id, timestamp = any(), rssi = any(), signalStrength = any(), latitude = any(), longitude = any(),
                threatLevel = ThreatLevel.HIGH, threatScore = 89,
                detectionMethod = DetectionMethod.TRACKER_FOLLOWING, matchedPatterns = any()
            )
        }
    }
}
