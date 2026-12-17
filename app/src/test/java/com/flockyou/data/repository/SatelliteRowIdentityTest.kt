package com.flockyou.data.repository

import android.util.Log
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.model.DetectionAddress
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.DetectionDeduplicator
import com.flockyou.detection.handler.SatelliteDetectionHandler
import com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Satellite findings through the real upsert path: one row per anomaly type per satellite
 * connection, never merged by network name.
 */
class SatelliteRowIdentityTest {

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

    private val handler = SatelliteDetectionHandler(mockk<DetectionSettingsRepository>(relaxed = true))
    private val now = System.currentTimeMillis()
    private val state = SatelliteConnectionState(
        isConnected = true, connectionType = SatelliteConnectionType.T_MOBILE_STARLINK,
        networkName = "T-Mobile SpaceX", provider = SatelliteProvider.STARLINK, subscriptionId = 1
    )

    private fun anomaly(type: SatelliteAnomalyType, severity: AnomalySeverity, episode: String, at: Long = now) =
        SatelliteAnomaly(type = type, severity = severity, timestamp = at, description = type.name, episodeKey = episode)

    private fun detection(a: SatelliteAnomaly) = handler.buildDetection(a, state, null, null)

    /** The real deduplicator (composite / proximity fallbacks included) without the 5 s throttle. */
    private fun unthrottled() = spyk(DetectionDeduplicator()).also { every { it.shouldThrottle(any()) } returns false }

    @Test
    fun `the row key carries type and connection, and the network name stays out of the SSID column`() {
        val d = detection(anomaly(SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION, AnomalySeverity.MEDIUM, "1@100"))
        assertNull(d.ssid)
        assertTrue(DetectionAddress.isSyntheticKey(d.macAddress))
        assertEquals("satellite:UNEXPECTED_SATELLITE_CONNECTION:1@100", d.macAddress)
        assertEquals("T-Mobile SpaceX", SatelliteDetectionHandler.storedNetworkName(d))
    }

    @Test
    fun `two anomaly types of one connection are two rows, the same type again is one`() = runTest {
        val repo = EphemeralDetectionRepository(DetectionDeduplicator())
        val unexpected = anomaly(SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION, AnomalySeverity.MEDIUM, "1@100")
        val covered = anomaly(SatelliteAnomalyType.SATELLITE_IN_COVERED_AREA, AnomalySeverity.MEDIUM, "1@100")
        // Raised in the same evaluation, same level and score: both new, both alert
        assertEquals(UpsertResult.Outcome.NEW, repo.upsertDetectionWithResult(detection(unexpected)).outcome)
        assertEquals(UpsertResult.Outcome.NEW, repo.upsertDetectionWithResult(detection(covered)).outcome)
        assertEquals(2, repo.getAllDetectionsSnapshot().size)

        // A one-sign forced finding afterwards is its own row and its own alert
        val forced = repo.upsertDetectionWithResult(
            detection(anomaly(SatelliteAnomalyType.FORCED_TO_SATELLITE, AnomalySeverity.LOW, "1@100"))
        )
        assertEquals(UpsertResult.Outcome.NEW, forced.outcome)
        assertEquals(3, repo.getAllDetectionsSnapshot().size)
    }

    @Test
    fun `same type in one connection updates one row, a new connection is a new row`() = runTest {
        val repo = EphemeralDetectionRepository(unthrottled())
        val first = repo.upsertDetectionWithResult(
            detection(anomaly(SatelliteAnomalyType.FORCED_TO_SATELLITE, AnomalySeverity.LOW, "1@100"))
        )
        val more = repo.upsertDetectionWithResult(
            detection(anomaly(SatelliteAnomalyType.FORCED_TO_SATELLITE, AnomalySeverity.HIGH, "1@100", now + 10_000))
        )
        assertEquals(UpsertResult.Outcome.ESCALATED, more.outcome)
        assertEquals("enrichment is keyed by this id", first.detection.id, more.detection.id)
        assertEquals(ThreatLevel.HIGH, more.detection.threatLevel)
        assertEquals(1, repo.getAllDetectionsSnapshot().size)

        val same = repo.upsertDetectionWithResult(
            detection(anomaly(SatelliteAnomalyType.FORCED_TO_SATELLITE, AnomalySeverity.HIGH, "1@100", now + 20_000))
        )
        assertEquals(UpsertResult.Outcome.SEEN_AGAIN, same.outcome)

        // The same network on a later day: a new connection, a new sighting with its own alert
        val nextDay = repo.upsertDetectionWithResult(
            detection(anomaly(SatelliteAnomalyType.FORCED_TO_SATELLITE, AnomalySeverity.LOW, "1@86500000", now + 86_400_000))
        )
        assertEquals(UpsertResult.Outcome.NEW, nextDay.outcome)
        assertEquals(2, repo.getAllDetectionsSnapshot().size)
    }

    @Test
    fun `database store - a second anomaly type is not merged by name or by the fuzzy fallback`() = runTest {
        val dao = mockk<DetectionDao>(relaxed = true)
        val repo = DetectionRepository(dao, unthrottled())
        val stored = detection(anomaly(SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION, AnomalySeverity.MEDIUM, "1@100"))
        val covered = detection(anomaly(SatelliteAnomalyType.SATELLITE_IN_COVERED_AREA, AnomalySeverity.MEDIUM, "1@100"))
        coEvery { dao.getUpsertMatchByMac(stored.macAddress!!, false) } returns stored
        coEvery { dao.getUpsertMatchByMac(covered.macAddress!!, false) } returns null
        coEvery { dao.getRecentDetectionsByType(any(), any()) } returns listOf(stored)

        val result = repo.upsertDetectionWithResult(covered)
        assertEquals(UpsertResult.Outcome.NEW, result.outcome)
        coVerify(exactly = 0) { dao.getUpsertMatchBySsid(any(), any()) }
        coVerify { dao.insertDetection(match { it.id == covered.id }) }

        val again = repo.upsertDetectionWithResult(
            detection(anomaly(SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION, AnomalySeverity.MEDIUM, "1@100", now + 10_000))
        )
        assertEquals(UpsertResult.Outcome.SEEN_AGAIN, again.outcome)
        assertEquals(stored.id, again.detection.id)
    }
}
