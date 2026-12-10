package com.flockyou.data

import com.flockyou.ai.correlation.CorrelatedThreat
import com.flockyou.ai.correlation.CorrelationType
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Quiet AirTags: an ordinary nearby AirTag is quiet and hidden; every exception keeps the
 * detection loud and listed. All data here is invented.
 */
class QuietAirTagPolicyTest {

    private fun ble(
        id: String,
        type: DeviceType = DeviceType.AIRTAG,
        method: DetectionMethod = DetectionMethod.AIRTAG_DETECTED,
        level: ThreatLevel = ThreatLevel.MEDIUM,
        confirmed: Boolean = false
    ) = Detection(
        id = id,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = method,
        deviceType = type,
        macAddress = "02:00:00:00:00:01",
        manufacturer = "Example",
        rssi = -70,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = level,
        threatScore = 55,
        confirmedThreat = confirmed
    )

    private fun correlation(type: CorrelationType, vararg members: Detection) = CorrelatedThreat(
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

    private fun quieted(d: Detection, on: Boolean = true, correlated: Set<String> = emptySet()) =
        QuietAirTagPolicy.isQuietedAirTag(d, on, correlated)

    // ---- the predicate ----

    @Test
    fun `ordinary AirTag is quieted when the setting is on`() {
        assertTrue(quieted(ble("a")))
        assertTrue(quieted(ble("a", level = ThreatLevel.LOW)))
        assertTrue(quieted(ble("a", level = ThreatLevel.INFO)))
    }

    @Test
    fun `setting off changes nothing`() {
        assertFalse(quieted(ble("a"), on = false))
        assertFalse(QuietAirTagPolicy.isQuietedAirTag(ble("a"), DetectionSettings(), emptySet()))
        assertFalse("off by default", DetectionSettings().quietAirTags)
        assertTrue(QuietAirTagPolicy.isQuietedAirTag(ble("a"), DetectionSettings(quietAirTags = true), emptySet()))
    }

    @Test
    fun `a following AirTag is never quieted`() {
        assertFalse(quieted(ble("a", method = DetectionMethod.TRACKER_FOLLOWING)))
        // even if its level were low
        assertFalse(quieted(ble("a", method = DetectionMethod.TRACKER_FOLLOWING, level = ThreatLevel.LOW)))
    }

    @Test
    fun `every other behavioural method keeps it loud`() {
        assertFalse(quieted(ble("a", method = DetectionMethod.BEHAVIOR_ANALYSIS)))
        assertFalse(quieted(ble("a", method = DetectionMethod.FLIPPER_APPLE_SPAM)))
    }

    @Test
    fun `HIGH and CRITICAL are never quieted`() {
        assertFalse(quieted(ble("a", level = ThreatLevel.HIGH)))
        assertFalse(quieted(ble("a", level = ThreatLevel.CRITICAL)))
    }

    @Test
    fun `user-confirmed threat is never quieted`() {
        assertFalse(quieted(ble("a", confirmed = true)))
    }

    @Test
    fun `correlated AirTag is never quieted`() {
        assertFalse(quieted(ble("a"), correlated = setOf("a")))
        assertTrue("another id does not count", quieted(ble("a"), correlated = setOf("b")))
    }

    @Test
    fun `other trackers and unknown devices are untouched`() {
        assertFalse(quieted(ble("t", type = DeviceType.TILE_TRACKER, method = DetectionMethod.TILE_DETECTED)))
        assertFalse(quieted(ble("s", type = DeviceType.SAMSUNG_SMARTTAG, method = DetectionMethod.SMARTTAG_DETECTED)))
        assertFalse(quieted(ble("g", type = DeviceType.GENERIC_BLE_TRACKER, method = DetectionMethod.BLE_DEVICE_NAME)))
        assertFalse(quieted(ble("d", type = DeviceType.TRACKING_DEVICE, method = DetectionMethod.BLE_DEVICE_NAME)))
        assertFalse(quieted(ble("u", type = DeviceType.UNKNOWN_SURVEILLANCE, method = DetectionMethod.BLE_DEVICE_NAME)))
        assertEquals(setOf(DeviceType.AIRTAG), QuietAirTagPolicy.quietableDeviceTypes)
    }

    // ---- which correlations count ----

    @Test
    fun `following pattern correlation counts`() {
        val a = ble("a")
        val ids = QuietAirTagPolicy.correlatedIds(listOf(correlation(CorrelationType.FOLLOWING_PATTERN, a)))
        assertEquals(setOf("a"), ids)
        assertFalse(quieted(a, correlated = ids))
    }

    @Test
    fun `a crowd of ordinary AirTags is not a correlation that counts`() {
        val a = ble("a"); val b = ble("b"); val c = ble("c")
        for (type in listOf(
            CorrelationType.TRACKER_NETWORK,
            CorrelationType.SPATIAL_CLUSTERING,
            CorrelationType.TIMING_CORRELATION
        )) {
            assertTrue(type.name, QuietAirTagPolicy.correlatedIds(listOf(correlation(type, a, b, c))).isEmpty())
        }
    }

    @Test
    fun `a group with any other device or a loud AirTag counts for all its members`() {
        val a = ble("a"); val b = ble("b")
        val tile = ble("t", type = DeviceType.TILE_TRACKER, method = DetectionMethod.TILE_DETECTED)
        assertEquals(
            setOf("a", "b", "t"),
            QuietAirTagPolicy.correlatedIds(listOf(correlation(CorrelationType.SPATIAL_CLUSTERING, a, b, tile)))
        )
        val following = ble("f", method = DetectionMethod.TRACKER_FOLLOWING, level = ThreatLevel.HIGH)
        assertEquals(
            setOf("a", "f"),
            QuietAirTagPolicy.correlatedIds(listOf(correlation(CorrelationType.TRACKER_NETWORK, a, following)))
        )
        val camera = Detection(
            id = "w",
            protocol = DetectionProtocol.WIFI,
            detectionMethod = DetectionMethod.SSID_PATTERN,
            deviceType = DeviceType.FLOCK_SAFETY_CAMERA,
            ssid = "Example-0001",
            rssi = -60,
            signalStrength = SignalStrength.GOOD,
            threatLevel = ThreatLevel.HIGH
        )
        assertEquals(
            setOf("a", "w"),
            QuietAirTagPolicy.correlatedIds(listOf(correlation(CorrelationType.COORDINATED_SURVEILLANCE, a, camera)))
        )
    }

    // ---- the shared list filter and hidden count ----

    private val list = listOf(
        ble("air-1"),
        ble("air-2", level = ThreatLevel.LOW),
        ble("air-following", method = DetectionMethod.TRACKER_FOLLOWING, level = ThreatLevel.HIGH),
        ble("air-confirmed", confirmed = true),
        ble("air-correlated"),
        ble("tile", type = DeviceType.TILE_TRACKER, method = DetectionMethod.TILE_DETECTED)
    )
    private val correlated = setOf("air-correlated")

    @Test
    fun `filter hides only quieted AirTags and keeps order`() {
        val visible = QuietAirTagPolicy.visible(list, settingOn = true, correlatedIds = correlated, showHidden = false)
        assertEquals(listOf("air-following", "air-confirmed", "air-correlated", "tile"), visible.map { it.id })
        assertEquals(2, QuietAirTagPolicy.hiddenCount(list, true, correlated))
    }

    @Test
    fun `show hidden returns everything and the count stays`() {
        assertEquals(list, QuietAirTagPolicy.visible(list, true, correlated, showHidden = true))
        assertEquals(2, QuietAirTagPolicy.hiddenCount(list, true, correlated))
    }

    @Test
    fun `setting off hides nothing and counts nothing`() {
        assertEquals(list, QuietAirTagPolicy.visible(list, false, correlated, showHidden = false))
        assertEquals(0, QuietAirTagPolicy.hiddenCount(list, false, correlated))
    }

    @Test
    fun `visible plus hidden is the whole list`() {
        val visible = QuietAirTagPolicy.visible(list, true, correlated, showHidden = false)
        assertEquals(list.size, visible.size + QuietAirTagPolicy.hiddenCount(list, true, correlated))
    }
}
