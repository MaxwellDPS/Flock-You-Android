package com.flockyou.service

import android.util.Log
import com.flockyou.data.AlertDecision
import com.flockyou.data.AlertPolicy
import com.flockyou.data.NotificationSettings
import com.flockyou.data.QuietAirTagPolicy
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
 * The alert of a quieted AirTag and of one that escalates, composed the way
 * ScanningService.alertUser composes it: AlertPolicy -> AlertPrecisionPolicy -> quiet gate.
 * Invented data only.
 */
class QuietAirTagAlertTest {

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
        QuietedAirTagLedger.clear()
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

    private fun delivered(d: Detection, settingOn: Boolean, correlated: Set<String> = emptySet()): AlertDecision =
        QuietAirTagPolicy.gate(before(d), QuietAirTagPolicy.isQuietedAirTag(d, settingOn, correlated))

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
    fun `other tracker types are not gated`() {
        val tile = airTag(type = DeviceType.TILE_TRACKER, method = DetectionMethod.TILE_DETECTED)
        assertEquals(before(tile), delivered(tile, settingOn = true))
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
        assertFalse(QuietAirTagPolicy.isQuietedAirTag(escalated.detection, true, emptySet()))
        val alert = delivered(escalated.detection, settingOn = true)
        assertEquals(before(escalated.detection), alert)
        assertTrue(alert.notify)
        assertFalse(alert.silent)
    }

    @Test
    fun `existing quiet row raised to HIGH by level alone alerts`() {
        val existing = airTag(ThreatLevel.LOW, score = 35)
        assertTrue(QuietAirTagPolicy.isQuietedAirTag(existing, true, emptySet()))

        // The merge rule both repositories use for a more serious re-sighting
        val raised = DetectionUpsertPolicy.escalate(existing, airTag(ThreatLevel.HIGH, score = 80))!!
        assertEquals(existing.id, raised.id)
        assertEquals(before(raised), delivered(raised, settingOn = true))
        assertTrue(delivered(raised, settingOn = true).notify)
    }

    @Test
    fun `held-back alert is released once when the AirTag joins a correlation`() {
        QuietedAirTagLedger.markQuieted("air-1")
        assertTrue(QuietedAirTagLedger.takeIfQuieted("air-1"))
        assertFalse("only once", QuietedAirTagLedger.takeIfQuieted("air-1"))
        assertFalse("never quieted, nothing to release", QuietedAirTagLedger.takeIfQuieted("air-2"))
    }
}
