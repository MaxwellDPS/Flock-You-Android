package com.flockyou.service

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
 * Test drive item 7 (WiFi part): a following network reported again after the cooldown left
 * the stored row at First Seen = Last Seen and seen count 1, because the repeat was dropped.
 */
class WifiAnomalyResightingTest {

    private val t0 = 1_700_000_000_000L

    private fun following(time: Long, locations: Int, rssi: Int = -31, score: Int = 80) = Detection(
        id = "row-$time",
        timestamp = time,
        lastSeenTimestamp = time,
        protocol = DetectionProtocol.WIFI,
        detectionMethod = DetectionMethod.WIFI_FOLLOWING,
        deviceType = DeviceType.TRACKING_DEVICE,
        macAddress = "5A:11:22:33:44:55",
        ssid = "kettle9",
        rssi = rssi,
        signalStrength = WifiRssi.signalStrength(rssi),
        latitude = 32.70,
        longitude = -117.10,
        threatLevel = ThreatLevel.HIGH,
        threatScore = score,
        matchedPatterns = "Seen at $locations distinct locations, High path correlation (90%)"
    )

    @Test
    fun `repeat report refreshes last seen, seen count and the analysis text`() {
        val stored = following(t0, locations = 16)
        val repeat = following(t0 + 10 * 60_000L, locations = 18).copy(latitude = 32.75)

        val merged = WifiAnomalyResighting.merge(stored, repeat)

        assertEquals("keeps the stored row", stored.id, merged.id)
        assertEquals(t0, merged.timestamp)
        assertEquals(t0 + 10 * 60_000L, merged.lastSeenTimestamp)
        assertEquals(2, merged.seenCount)
        assertEquals(32.75, merged.latitude!!, 0.0)
        assertTrue(merged.matchedPatterns!!.contains("18 distinct locations"))
        assertFalse("old count must not pile up", merged.matchedPatterns!!.contains("16 distinct"))
    }

    @Test
    fun `unknown signal on the repeat does not overwrite the measured one`() {
        val stored = following(t0, locations = 16, rssi = -31)
        val repeat = following(t0 + 60_000L, locations = 17, rssi = 0)

        val merged = WifiAnomalyResighting.merge(stored, repeat)

        assertEquals(-31, merged.rssi)
        assertEquals(SignalStrength.EXCELLENT, merged.signalStrength)
    }

    @Test
    fun `score never goes down and level is kept`() {
        val stored = following(t0, locations = 16, score = 85)
        val repeat = following(t0 + 60_000L, locations = 17, score = 70).copy(threatLevel = ThreatLevel.MEDIUM)

        val merged = WifiAnomalyResighting.merge(stored, repeat)

        assertEquals(85, merged.threatScore)
        assertEquals(ThreatLevel.HIGH, merged.threatLevel)
    }

    @Test
    fun `repeat without a position keeps the stored one`() {
        val stored = following(t0, locations = 16)
        val repeat = following(t0 + 60_000L, locations = 17).copy(latitude = null, longitude = null)

        val merged = WifiAnomalyResighting.merge(stored, repeat)

        assertEquals(32.70, merged.latitude!!, 0.0)
        assertEquals(-117.10, merged.longitude!!, 0.0)
    }

    @Test
    fun `a report below the stored level does not replace the reason for that level`() {
        val stored = following(t0, locations = 16)
        val weaker = following(t0 + 60_000L, locations = 3, score = 60).copy(threatLevel = ThreatLevel.MEDIUM)

        val merged = WifiAnomalyResighting.merge(stored, weaker)

        assertEquals(ThreatLevel.HIGH, merged.threatLevel)
        assertEquals(stored.matchedPatterns, merged.matchedPatterns)
        assertEquals("still a sighting", 2, merged.seenCount)
        assertEquals("text where there was none", weaker.matchedPatterns,
            WifiAnomalyResighting.merge(stored.copy(matchedPatterns = null), weaker).matchedPatterns)
    }
}
