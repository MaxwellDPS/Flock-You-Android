package com.flockyou.ai.correlation

import android.util.Log
import com.flockyou.ai.LlmEngineManager
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.OwnDeviceMatcher
import com.flockyou.detection.framework.TrackerFollowingLedger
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
 * What counts in a correlation: the following verdict and position quality behind a Following
 * Pattern card, the user's own devices, and how old a serious level may be. Invented devices.
 */
class CorrelationMembersTest {

    private val ledger = TrackerFollowingLedger()
    private lateinit var analyzer: CrossDomainAnalyzer
    private val min = 60_000L
    private val now = System.currentTimeMillis()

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
    fun tearDown() = unmockkStatic(Log::class)

    private fun row(
        id: String, protocol: DetectionProtocol, type: DeviceType, method: DetectionMethod,
        level: ThreatLevel, mac: String? = "00:11:22:00:00:01", assessedAt: Long? = null
    ) = Detection(
        id = id, protocol = protocol, detectionMethod = method, deviceType = type, macAddress = mac,
        rssi = -60, signalStrength = SignalStrength.GOOD, threatLevel = level, latitude = 10.0, longitude = 20.0,
        timestamp = now - 180 * min, lastSeenTimestamp = now - 30_000, levelAssessedAt = assessedAt
    )

    private val camera = row("cam", DetectionProtocol.BLUETOOTH_LE, DeviceType.BODY_CAMERA,
        DetectionMethod.BLE_DEVICE_NAME, ThreatLevel.MEDIUM)
    private val tile = row("tile", DetectionProtocol.BLUETOOTH_LE, DeviceType.TILE_TRACKER,
        DetectionMethod.TILE_DETECTED, ThreatLevel.MEDIUM, mac = "C0:00:00:00:40:01")

    private suspend fun following(ownKeys: Set<String> = emptySet()) =
        analyzer.analyzeCorrelations(emptyList(), timeWindowMs = 10 * min, ownKeys = ownKeys)
            .correlatedThreats.filter { it.correlationType == CorrelationType.FOLLOWING_PATTERN }

    private suspend fun coordinated(vararg rows: Detection, ownKeys: Set<String> = emptySet()): ThreatLevel? =
        analyzer.analyzeCorrelations(rows.toList(), timeWindowMs = 10 * min, ownKeys = ownKeys).correlatedThreats
            .firstOrNull { it.correlationType == CorrelationType.COORDINATED_SURVEILLANCE }?.combinedThreatLevel

    /** Heard 20, 12 and 2 minutes ago, [stepDegrees] of latitude apart. */
    private fun heardAtThree(
        device: Detection, stepDegrees: Double, accuracy: Float? = null, motionAt: (Long) -> Long? = { null }
    ) = listOf(20 * min, 12 * min, 2 * min).forEachIndexed { i, ago ->
        analyzer.recordSighting(
            device, device.copy(latitude = 10.0 + i * stepDegrees, timestamp = now - ago),
            accuracyMeters = if (i == 0) accuracy?.let { 10f } else accuracy, lastMotionAt = motionAt(now - ago)
        )
    }

    // ---- Following card ----

    @Test
    fun `a tag in one place passed again has no card, one that travels has`() = runTest {
        fun ledgerSightings(mac: String, step: Double) = listOf(20 * min, 12 * min, 2 * min).forEachIndexed { i, ago ->
            ledger.record(mac, "TILE_TRACKER", mac, -70, 10.0 + i * step, 20.0, now - ago)
        }
        ledgerSightings(tile.macAddress!!, 0.001)
        assertEquals(3, ledger.summary(tile.macAddress!!)!!.distinctPlaces)
        heardAtThree(tile, 0.001)
        assertTrue(following().isEmpty())

        val traveller = tile.copy(id = "tile2", macAddress = "C0:00:00:00:40:02")
        ledgerSightings(traveller.macAddress!!, 0.01)
        heardAtThree(traveller, 0.01)
        assertEquals(listOf("tile2"), following().single().detections.map { it.id })
    }

    @Test
    fun `cell-tower fixes near a place are no new places for another device`() = runTest {
        heardAtThree(camera, 0.004, accuracy = 1_500f)
        assertTrue(following().isEmpty())
        heardAtThree(camera.copy(id = "cam2"), 0.004, accuracy = 10f)
        assertEquals(1, following().size)
    }

    @Test
    fun `indoor drift of a still phone is no new place, the same distance after moving is`() = runTest {
        heardAtThree(camera, 0.001, accuracy = 20f, motionAt = { now - 60 * min })
        assertTrue(following().isEmpty())
        heardAtThree(camera.copy(id = "cam2"), 0.001, accuracy = 20f, motionAt = { it - 10_000 })
        assertEquals(1, following().size)
    }

    @Test
    fun `a coarse first fix does not swallow real places once a better one is known`() = runTest {
        fun at(lat: Double, ago: Long, accuracy: Float) = analyzer.recordSighting(
            camera, camera.copy(latitude = lat, timestamp = now - ago), accuracyMeters = accuracy
        )
        at(10.0, 20 * min, 1_500f)
        at(10.0001, 19 * min, 10f)
        at(10.005, 12 * min, 10f)
        at(10.010, 2 * min, 10f)
        assertEquals(3, following().single().metadata?.locationCount)
    }

    @Test
    fun `the user's own device of any type has no following card, by exact address only`() = runTest {
        heardAtThree(camera, 0.01)
        val byAddress = setOf(OwnDeviceMatcher.key(OwnDeviceMatcher.TYPE_MAC, camera.macAddress!!))
        assertTrue(following(byAddress).isEmpty())
        assertEquals(1, following(setOf(OwnDeviceMatcher.key(OwnDeviceMatcher.TYPE_BLE_ID, "BODY_CAMERA|||"))).size)
        assertEquals(1, following(setOf(OwnDeviceMatcher.key(OwnDeviceMatcher.TYPE_MAC, "00:11:22:00:00:99"))).size)
        // Only the card: the device still counts in other patterns, and an attack is never "mine"
        assertEquals(ThreatLevel.CRITICAL, coordinated(cell(), camera, ownKeys = byAddress))
        assertFalse(CorrelationMembers.isOwnForFollowingCard(
            camera.copy(detectionMethod = DetectionMethod.FLIPPER_BLE_SPAM), byAddress))
    }

    // ---- Coordinated pattern ----

    private fun cell(level: ThreatLevel = ThreatLevel.HIGH, assessedAt: Long? = null) = row(
        "cell", DetectionProtocol.CELLULAR, DeviceType.STINGRAY_IMSI, DetectionMethod.CELL_ENCRYPTION_DOWNGRADE,
        level, mac = "cell-row", assessedAt = assessedAt
    )

    @Test
    fun `the user's own network is no part of a pattern, an attack on it is`() = runTest {
        val bssid = "00:11:22:00:00:05"
        val own = setOf(OwnDeviceMatcher.key(OwnDeviceMatcher.TYPE_BSSID, bssid))
        val hotspot = row("car", DetectionProtocol.WIFI, DeviceType.TRACKING_DEVICE, DetectionMethod.WIFI_FOLLOWING,
            ThreatLevel.MEDIUM, mac = bssid)
        assertEquals(ThreatLevel.CRITICAL, coordinated(cell(), hotspot))
        assertEquals(null, coordinated(cell(), hotspot, ownKeys = own))
        val evilTwin = row("twin", DetectionProtocol.WIFI, DeviceType.ROGUE_AP, DetectionMethod.WIFI_EVIL_TWIN,
            ThreatLevel.MEDIUM, mac = bssid)
        assertEquals(ThreatLevel.CRITICAL, coordinated(cell(), evilTwin, ownKeys = own))
    }

    @Test
    fun `a serious level lifts the pattern only while it was assessed recently`() = runTest {
        assertEquals(ThreatLevel.MEDIUM, coordinated(cell(assessedAt = now - 180 * min), camera))
        assertEquals(ThreatLevel.CRITICAL, coordinated(cell(assessedAt = now - 5 * min), camera))
        assertEquals(ThreatLevel.CRITICAL, coordinated(cell(assessedAt = null), camera))
        // No serious member at all: the owner's rule is unchanged
        assertEquals(ThreatLevel.MEDIUM, coordinated(cell(ThreatLevel.MEDIUM, assessedAt = now), camera))
    }

    @Test
    fun `a device known by its name or address counts at its level however long it is there`() = runTest {
        val flock = row("flock", DetectionProtocol.WIFI, DeviceType.FLOCK_SAFETY_CAMERA, DetectionMethod.SSID_PATTERN,
            ThreatLevel.HIGH, assessedAt = now - 180 * min)
        assertEquals(ThreatLevel.CRITICAL, coordinated(cell(ThreatLevel.MEDIUM, assessedAt = now), flock))
        assertEquals(ThreatLevel.HIGH, CorrelationMembers.liftingLevel(flock, now, 10 * min))
    }
}
