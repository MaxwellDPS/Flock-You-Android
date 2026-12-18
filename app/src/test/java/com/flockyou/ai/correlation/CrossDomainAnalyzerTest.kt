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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CrossDomainAnalyzerTest {

    private lateinit var analyzer: CrossDomainAnalyzer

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

    private fun detection(
        id: String,
        protocol: DetectionProtocol,
        type: DeviceType,
        level: ThreatLevel = ThreatLevel.HIGH,
        lat: Double? = 40.0,
        lon: Double? = -75.0,
        timestamp: Long = System.currentTimeMillis()
    ) = Detection(
        id = id,
        protocol = protocol,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = type,
        macAddress = "mac-$id",
        rssi = -60,
        signalStrength = SignalStrength.GOOD,
        latitude = lat,
        longitude = lon,
        threatLevel = level,
        timestamp = timestamp,
        lastSeenTimestamp = timestamp
    )

    @Test
    fun `following pattern fires from sighting history of a single deduplicated row`() = runTest {
        val now = System.currentTimeMillis()
        val row = detection("tag-1", DetectionProtocol.BLUETOOTH_LE, DeviceType.AIRTAG, lat = 40.0, lon = -75.0)
        // Same stored row seen at three places ~1 km apart over the last half hour
        analyzer.recordSighting(row, row.copy(latitude = 40.000, longitude = -75.0, timestamp = now - 30 * 60_000))
        analyzer.recordSighting(row, row.copy(latitude = 40.010, longitude = -75.0, timestamp = now - 15 * 60_000))
        analyzer.recordSighting(row, row.copy(latitude = 40.020, longitude = -75.0, timestamp = now - 60_000))

        val result = analyzer.analyzeCorrelations(emptyList())
        val following = result.correlatedThreats.filter { it.correlationType == CorrelationType.FOLLOWING_PATTERN }
        assertEquals(1, following.size)
        assertEquals(ThreatLevel.HIGH, following[0].combinedThreatLevel)
        assertEquals(3, following[0].metadata?.locationCount)
        assertTrue(analyzer.hasSightingHistory)
    }

    @Test
    fun `no following pattern while sightings stay in one place`() = runTest {
        val now = System.currentTimeMillis()
        val row = detection("tag-2", DetectionProtocol.BLUETOOTH_LE, DeviceType.AIRTAG)
        repeat(20) { i ->
            analyzer.recordSighting(row, row.copy(latitude = 40.0 + i * 0.00001, timestamp = now - i * 60_000L))
        }
        val result = analyzer.analyzeCorrelations(emptyList())
        assertFalse(result.correlatedThreats.any { it.correlationType == CorrelationType.FOLLOWING_PATTERN })
    }

    @Test
    fun `correlation ids are stable across passes and depend on members`() = runTest {
        val dets = listOf(
            detection("c1", DetectionProtocol.CELLULAR, DeviceType.STINGRAY_IMSI, ThreatLevel.CRITICAL),
            detection("w1", DetectionProtocol.WIFI, DeviceType.ROGUE_AP),
            detection("b1", DetectionProtocol.BLUETOOTH_LE, DeviceType.AIRTAG)
        )
        val first = analyzer.analyzeCorrelations(dets).correlatedThreats.map { it.id }.toSet()
        val second = analyzer.analyzeCorrelations(dets.reversed()).correlatedThreats.map { it.id }.toSet()
        assertTrue(first.isNotEmpty())
        assertEquals(first, second)

        assertEquals(stableCorrelationId("x", listOf("a", "b")), stableCorrelationId("x", listOf("b", "a")))
        assertNotEquals(stableCorrelationId("x", listOf("a", "b")), stableCorrelationId("y", listOf("a", "b")))
        assertNotEquals(stableCorrelationId("x", listOf("a", "b")), stableCorrelationId("x", listOf("a", "c")))
    }

    /** A spatial cluster of three invented devices around [lat]. */
    private fun clusterAt(tag: String, lat: Double) = listOf(
        detection("$tag-1", DetectionProtocol.WIFI, DeviceType.ROGUE_AP, ThreatLevel.CRITICAL, lat = lat),
        detection("$tag-2", DetectionProtocol.WIFI, DeviceType.ROGUE_AP, ThreatLevel.MEDIUM, lat = lat + 0.0002),
        detection("$tag-3", DetectionProtocol.WIFI, DeviceType.ROGUE_AP, ThreatLevel.MEDIUM, lat = lat + 0.0004)
    )

    private suspend fun spatialCluster(detections: List<Detection>): CorrelatedThreat =
        analyzer.analyzeCorrelations(detections).correlatedThreats
            .single { it.correlationType == CorrelationType.SPATIAL_CLUSTERING }

    @Test
    fun `trackers and following networks at the phone's position are not a hotspot`() = runTest {
        // 2026-12-18: tracker and "following" rows, all stamped with the position the phone sat at
        val rows = (1..6).map { detection("t$it", DetectionProtocol.BLUETOOTH_LE, DeviceType.APPLE_FIND_MY_DEVICE, ThreatLevel.CRITICAL) } +
            (1..6).map { detection("f$it", DetectionProtocol.WIFI, DeviceType.TRACKING_DEVICE, ThreatLevel.CRITICAL) }
        assertTrue(analyzer.analyzeCorrelations(rows).correlatedThreats
            .none { it.correlationType == CorrelationType.SPATIAL_CLUSTERING })
        // Equipment among them still clusters, without the trackers
        val cluster = spatialCluster(rows + clusterAt("a", 40.0))
        assertEquals(3, cluster.detections.size)
    }

    @Test
    fun `spatial cluster alert is offered once while its members churn`() = runTest {
        val first = spatialCluster(clusterAt("a", 40.0))
        assertEquals(ThreatLevel.CRITICAL, first.combinedThreatLevel)
        assertTrue(analyzer.shouldAlertForCorrelation(first))
        assertFalse(analyzer.shouldAlertForCorrelation(first))

        // Next pass: one device gone, another appeared - a different correlation id
        val churned = spatialCluster(clusterAt("a", 40.0).drop(1) + detection(
            "a-4", DetectionProtocol.WIFI, DeviceType.ROGUE_AP, ThreatLevel.CRITICAL, lat = 40.0001))
        assertNotEquals(first.id, churned.id)
        assertFalse(analyzer.shouldAlertForCorrelation(churned))

        // The drive: all members new and a kilometre on, a minute later
        val next = spatialCluster(clusterAt("b", 40.01))
        assertNotEquals(first.id, next.id)
        assertFalse("inside the cooldown", analyzer.shouldAlertForCorrelation(next))
    }

    @Test
    fun `a new correlation type is offered while a cluster alert stands, and clear resets`() = runTest {
        val cluster = spatialCluster(clusterAt("a", 40.0))
        assertTrue(analyzer.shouldAlertForCorrelation(cluster))
        val other = cluster.copy(id = "other", correlationType = CorrelationType.IMSI_CATCHER_COMBO)
        assertTrue(analyzer.shouldAlertForCorrelation(other))
        assertFalse(analyzer.shouldAlertForCorrelation(other))

        analyzer.clear()
        assertTrue(analyzer.shouldAlertForCorrelation(cluster))
    }

    @Test
    fun `alert candidate takes the cluster centre, or the mean member position`() = runTest {
        val cluster = spatialCluster(clusterAt("a", 40.0))
        val candidate = cluster.toAlertCandidate()
        assertEquals(setOf("a-1", "a-2", "a-3"), candidate.memberIds)
        assertEquals(40.0002, candidate.latitude!!, 1e-6)
        assertEquals(-75.0, candidate.longitude!!, 1e-6)

        val noCentre = cluster.copy(metadata = null).toAlertCandidate()
        assertEquals(40.0002, noCentre.latitude!!, 1e-6)
        val noPositions = cluster.copy(
            metadata = null,
            detections = cluster.detections.map { it.copy(latitude = null, longitude = null) }
        ).toAlertCandidate()
        assertEquals(null, noPositions.latitude)
        assertEquals(null, noPositions.longitude)
    }

    @Test
    fun `empty pass clears stale threats`() = runTest {
        val dets = listOf(
            detection("c1", DetectionProtocol.CELLULAR, DeviceType.STINGRAY_IMSI, ThreatLevel.CRITICAL),
            detection("w1", DetectionProtocol.WIFI, DeviceType.ROGUE_AP)
        )
        analyzer.analyzeCorrelations(dets)
        assertTrue(analyzer.correlatedThreats.value.isNotEmpty())
        analyzer.analyzeCorrelations(emptyList())
        assertTrue(analyzer.correlatedThreats.value.isEmpty())
    }
}
