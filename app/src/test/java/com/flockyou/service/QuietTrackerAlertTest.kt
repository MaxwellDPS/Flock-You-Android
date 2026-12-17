package com.flockyou.service

import android.util.Log
import com.flockyou.data.AlertDecision
import com.flockyou.data.AlertPolicy
import com.flockyou.data.NotificationSettings
import com.flockyou.data.QuietTrackerPolicy
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectionDeduplicator
import com.flockyou.data.repository.DetectionUpsertPolicy
import com.flockyou.data.repository.EphemeralDetectionRepository
import com.flockyou.data.repository.UpsertResult
import io.mockk.every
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
 * The alert of a quieted tracker and of one that escalates, composed the way
 * ScanningService.alertUser composes it: AlertPolicy -> AlertPrecisionPolicy -> quiet gate.
 * Invented data only.
 */
class QuietTrackerAlertTest {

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
        QuietedTrackerLedger.clear()
    }

    private fun airTag(
        level: ThreatLevel = ThreatLevel.MEDIUM,
        method: DetectionMethod = DetectionMethod.AIRTAG_DETECTED,
        score: Int = 60,
        type: DeviceType = DeviceType.AIRTAG
    ) = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = method,
        deviceType = type,
        macAddress = "02:00:00:00:00:02",
        rssi = -65,
        signalStrength = SignalStrength.GOOD,
        threatLevel = level,
        threatScore = score
    )

    /** The decision with the setting off: what the app did before this feature. */
    private fun before(d: Detection): AlertDecision = AlertPrecisionPolicy.apply(
        AlertPolicy.decide(
            settings = NotificationSettings(),
            threatLevel = d.threatLevel,
            deviceTypeName = d.deviceType.name,
            protocolName = d.protocol.name,
            isOwnDevice = false,
            inQuietHours = false,
            dndActive = false,
            canShowPopup = true
        ),
        AlertPrecisionPolicy.assess(d, null)
    )

    private val allThree = setOf(DeviceType.AIRTAG, DeviceType.TILE_TRACKER, DeviceType.SAMSUNG_SMARTTAG)

    /** [settingOn]: all three brand switches on; off: none. */
    private fun delivered(d: Detection, settingOn: Boolean, correlated: Set<String> = emptySet()): AlertDecision =
        deliveredWith(d, if (settingOn) allThree else emptySet(), correlated)

    private fun deliveredWith(d: Detection, types: Set<DeviceType>, correlated: Set<String> = emptySet()): AlertDecision =
        QuietTrackerPolicy.gate(before(d), QuietTrackerPolicy.isQuietedTracker(d, types, correlated))

    private fun tile(level: ThreatLevel = ThreatLevel.MEDIUM, method: DetectionMethod = DetectionMethod.TILE_DETECTED, score: Int = 55) =
        airTag(level, method, score, DeviceType.TILE_TRACKER)

    private fun smartTag(level: ThreatLevel = ThreatLevel.MEDIUM, method: DetectionMethod = DetectionMethod.SMARTTAG_DETECTED, score: Int = 55) =
        airTag(level, method, score, DeviceType.SAMSUNG_SMARTTAG)

    @Test
    fun `quieted AirTag raises nothing`() {
        val d = airTag()
        assertTrue("alerts with the setting off", before(d).notify)
        val quiet = delivered(d, settingOn = true)
        assertFalse(quiet.notify)
        assertFalse(quiet.vibrate)
        assertFalse(quiet.popup)
        assertTrue(quiet.silent)
    }

    @Test
    fun `setting off delivers exactly the previous decision`() {
        val d = airTag()
        assertEquals(before(d), delivered(d, settingOn = false))
    }

    @Test
    fun `following, HIGH, correlated and confirmed AirTags alert exactly as with the setting off`() {
        val following = airTag(ThreatLevel.HIGH, DetectionMethod.TRACKER_FOLLOWING, 85)
        val high = airTag(ThreatLevel.HIGH)
        val critical = airTag(ThreatLevel.CRITICAL, score = 95)
        val confirmed = airTag().copy(confirmedThreat = true)
        for (d in listOf(following, high, critical, confirmed)) {
            assertEquals(before(d), delivered(d, settingOn = true))
            assertTrue(delivered(d, settingOn = true).notify)
        }
        val correlated = airTag()
        assertEquals(before(correlated), delivered(correlated, settingOn = true, correlated = setOf(correlated.id)))
    }

    @Test
    fun `ordinary Tile and SmartTag are quieted only by their own switch`() {
        assertTrue("alerts with the switches off", before(tile()).notify)
        assertTrue("alerts with the switches off", before(smartTag()).notify)
        assertFalse(deliveredWith(tile(), setOf(DeviceType.TILE_TRACKER)).notify)
        assertFalse(deliveredWith(smartTag(), setOf(DeviceType.SAMSUNG_SMARTTAG)).notify)
        // another brand's switch changes nothing
        assertEquals(before(tile()), deliveredWith(tile(), setOf(DeviceType.AIRTAG, DeviceType.SAMSUNG_SMARTTAG)))
        assertEquals(before(smartTag()), deliveredWith(smartTag(), setOf(DeviceType.AIRTAG, DeviceType.TILE_TRACKER)))
        assertEquals(before(airTag()), deliveredWith(airTag(), setOf(DeviceType.TILE_TRACKER, DeviceType.SAMSUNG_SMARTTAG)))
    }

    @Test
    fun `following Tile and SmartTag alert exactly as with the switches off`() {
        for (d in listOf(
            tile(ThreatLevel.HIGH, DetectionMethod.TRACKER_FOLLOWING, 85),
            smartTag(ThreatLevel.HIGH, DetectionMethod.TRACKER_FOLLOWING, 85),
            tile(ThreatLevel.HIGH, score = 75),
            smartTag(ThreatLevel.CRITICAL, score = 90)
        )) {
            assertEquals(before(d), delivered(d, settingOn = true))
            assertTrue(delivered(d, settingOn = true).notify)
        }
    }

    @Test
    fun `generic and unknown trackers are not gated with all three on`() {
        for (type in listOf(DeviceType.GENERIC_BLE_TRACKER, DeviceType.TRACKING_DEVICE)) {
            val d = airTag(type = type, method = DetectionMethod.BLE_DEVICE_NAME)
            assertEquals(before(d), delivered(d, settingOn = true))
        }
    }

    @Test
    fun `existing quiet Tile row that escalates to following alerts`() {
        val existing = tile()
        assertFalse(delivered(existing, settingOn = true).notify)
        val raised = DetectionUpsertPolicy.escalate(
            existing, tile(ThreatLevel.HIGH, DetectionMethod.TRACKER_FOLLOWING, 85)
        )!!
        assertEquals(existing.id, raised.id)
        assertEquals(before(raised), delivered(raised, settingOn = true))
        assertTrue(delivered(raised, settingOn = true).notify)
    }

    @Test
    fun `existing quiet row that escalates to following alerts as with the setting off`() = runTest {
        val repo = EphemeralDetectionRepository(DetectionDeduplicator())

        // First sighting: stored, quiet
        val first = repo.upsertDetectionWithResult(airTag())
        assertEquals(UpsertResult.Outcome.NEW, first.outcome)
        assertFalse(delivered(first.detection, settingOn = true).notify)

        // The same AirTag is now following: the stored row is raised and offered for alerting
        val escalated = repo.upsertDetectionWithResult(
            airTag(ThreatLevel.HIGH, DetectionMethod.TRACKER_FOLLOWING, 85)
        )
        assertEquals(UpsertResult.Outcome.ESCALATED, escalated.outcome)
        assertTrue("the service alerts on ESCALATED", escalated.shouldAlert)
        assertEquals("same row", first.detection.id, escalated.detection.id)
        assertEquals(DetectionMethod.TRACKER_FOLLOWING, escalated.detection.detectionMethod)

        // The gate is evaluated on the raised row: not quieted, same alert as before the feature
        assertFalse(QuietTrackerPolicy.isQuietedTracker(escalated.detection, allThree, emptySet()))
        val alert = delivered(escalated.detection, settingOn = true)
        assertEquals(before(escalated.detection), alert)
        assertTrue(alert.notify)
        assertFalse(alert.silent)
    }

    @Test
    fun `existing quiet row raised to HIGH by level alone alerts`() {
        val existing = airTag(ThreatLevel.LOW, score = 35)
        assertTrue(QuietTrackerPolicy.isQuietedTracker(existing, allThree, emptySet()))

        // The merge rule both repositories use for a more serious re-sighting
        val raised = DetectionUpsertPolicy.escalate(existing, airTag(ThreatLevel.HIGH, score = 80))!!
        assertEquals(existing.id, raised.id)
        assertEquals(before(raised), delivered(raised, settingOn = true))
        assertTrue(delivered(raised, settingOn = true).notify)
    }

    private fun correlation(type: com.flockyou.ai.correlation.CorrelationType, vararg members: Detection) =
        com.flockyou.ai.correlation.CorrelatedThreat(
            id = "corr-${type.name}",
            detections = members.toList(),
            correlationType = type,
            correlationScore = 0.6f,
            timeWindow = 60_000L,
            spatialProximity = null,
            analysis = "test",
            combinedThreatLevel = ThreatLevel.HIGH,
            recommendations = emptyList()
        )

    /** The members [alertQuietedTrackersInCorrelations] would alert for, by the same rule. */
    private fun released(threats: List<com.flockyou.ai.correlation.CorrelatedThreat>): List<String> {
        val counted = QuietTrackerPolicy.releasingCorrelations(threats)
        return threats.flatMap { it.detections }.filter { it.id in counted }.distinctBy { it.id }
            .filterNot { QuietTrackerPolicy.isQuietedTracker(it, allThree, counted.keys) }
            .filter { QuietedTrackerLedger.takeIfQuieted(it.id) }
            .map { it.id }
    }

    @Test
    fun `walking through a crowd next to a camera releases no held-back alert`() {
        val a = airTag(); val b = airTag(); val t = tile()
        val camera = airTag(ThreatLevel.HIGH, DetectionMethod.SSID_PATTERN, 80, DeviceType.FLOCK_SAFETY_CAMERA)
            .copy(protocol = DetectionProtocol.WIFI, macAddress = null, ssid = "Example-0001")
        listOf(a, b, t).forEach { QuietedTrackerLedger.markQuieted(it.id) }
        val threats = com.flockyou.ai.correlation.CorrelationType.values()
            .filter { it != com.flockyou.ai.correlation.CorrelationType.FOLLOWING_PATTERN &&
                it != com.flockyou.ai.correlation.CorrelationType.IMSI_CATCHER_COMBO &&
                it != com.flockyou.ai.correlation.CorrelationType.MULTI_BAND_JAMMING }
            .map { correlation(it, a, b, t, camera) }
        assertEquals(4, threats.size)
        assertTrue(released(threats).isEmpty())
        // still held: a later following pattern releases it
        for (d in listOf(a, b, t)) {
            assertFalse(delivered(d, settingOn = true, correlated = QuietTrackerPolicy.correlatedIds(threats)).notify)
        }
    }

    @Test
    fun `a following pattern releases the held-back alert of that tracker only, once, with the old decision`() {
        val follower = tile(); val passerBy = airTag()
        listOf(follower, passerBy).forEach { QuietedTrackerLedger.markQuieted(it.id) }
        val threats = listOf(
            correlation(com.flockyou.ai.correlation.CorrelationType.SPATIAL_CLUSTERING, follower, passerBy),
            correlation(com.flockyou.ai.correlation.CorrelationType.FOLLOWING_PATTERN, follower)
        )
        assertEquals(listOf(follower.id), released(threats))
        assertTrue("only once", released(threats).isEmpty())
        val ids = QuietTrackerPolicy.correlatedIds(threats)
        assertEquals(before(follower), delivered(follower, settingOn = true, correlated = ids))
        assertTrue(delivered(follower, settingOn = true, correlated = ids).notify)
        assertFalse(delivered(passerBy, settingOn = true, correlated = ids).notify)
    }

    @Test
    fun `held-back alert is released once when the AirTag joins a correlation`() {
        QuietedTrackerLedger.markQuieted("air-1")
        assertTrue(QuietedTrackerLedger.takeIfQuieted("air-1"))
        assertFalse("only once", QuietedTrackerLedger.takeIfQuieted("air-1"))
        assertFalse("never quieted, nothing to release", QuietedTrackerLedger.takeIfQuieted("air-2"))
    }

    @Test
    fun `hold-back is logged once per device per interval, not per sighting`() {
        val t0 = 5_000_000L
        assertTrue("first hold-back", QuietedTrackerLedger.markQuieted("air-1", t0))
        // A burst of re-sightings, several per second
        repeat(200) { assertFalse(QuietedTrackerLedger.markQuieted("air-1", t0 + it * 250L)) }
        assertTrue("another device is logged on its own", QuietedTrackerLedger.markQuieted("tile-1", t0 + 1_000))
        assertFalse(QuietedTrackerLedger.markQuieted("air-1", t0 + QuietedTrackerLedger.LOG_INTERVAL_MS - 1))
        assertTrue("still held after the interval", QuietedTrackerLedger.markQuieted("air-1", t0 + QuietedTrackerLedger.LOG_INTERVAL_MS))
        assertFalse(QuietedTrackerLedger.markQuieted("air-1", t0 + QuietedTrackerLedger.LOG_INTERVAL_MS + 1))
    }

    @Test
    fun `hold-back is logged again after the alert was released, and stays releasable between log lines`() {
        val t0 = 5_000_000L
        assertTrue(QuietedTrackerLedger.markQuieted("air-1", t0))
        assertFalse(QuietedTrackerLedger.markQuieted("air-1", t0 + 1_000))
        assertTrue("an unlogged sighting keeps the id held", QuietedTrackerLedger.takeIfQuieted("air-1"))
        // State changed (released, then quieted again): worth a line at once
        assertTrue(QuietedTrackerLedger.markQuieted("air-1", t0 + 2_000))
        // A clock that moved backwards does not silence the line for good
        assertTrue(QuietedTrackerLedger.markQuieted("air-1", t0 - 60_000))
    }
}
