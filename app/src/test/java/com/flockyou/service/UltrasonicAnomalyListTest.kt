package com.flockyou.service

import android.content.Context
import com.flockyou.data.model.ThreatLevel
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bounded anomaly list and stale-fix handling of the production [UltrasonicDetector]. */
class UltrasonicAnomalyListTest {

    private fun detector() = UltrasonicDetector(mockk<Context>(relaxed = true))

    private fun anomaly(i: Int) = UltrasonicDetector.UltrasonicAnomaly(
        id = "a$i",
        type = UltrasonicDetector.UltrasonicAnomalyType.TRACKING_BEACON,
        severity = ThreatLevel.HIGH,
        confidence = UltrasonicDetector.AnomalyConfidence.HIGH,
        description = "d",
        technicalDetails = "t",
        frequency = 18_000,
        amplitudeDb = -30.0,
        latitude = null,
        longitude = null
    )

    @Test
    fun `unprocessed anomalies are never trimmed below the hard limit`() {
        val d = detector()
        val n = UltrasonicDetector.MAX_DETECTED_ANOMALIES + 10
        repeat(n) { d.addDetectedAnomaly(anomaly(it)) }
        assertEquals(n, d.anomalies.value.size)
    }

    @Test
    fun `processed anomalies are trimmed oldest first`() {
        val d = detector()
        val max = UltrasonicDetector.MAX_DETECTED_ANOMALIES
        repeat(max) { d.addDetectedAnomaly(anomaly(it)); d.markAnomalyHandled("a$it") }
        d.addDetectedAnomaly(anomaly(max))
        val ids = d.anomalies.value.map { it.id }
        assertEquals(max, ids.size)
        assertFalse("oldest processed anomaly dropped", "a0" in ids)
        assertTrue("newest kept", "a$max" in ids)
    }

    @Test
    fun `hard limit bounds memory when nothing is processed`() {
        val d = detector()
        repeat(UltrasonicDetector.ANOMALY_LIST_HARD_LIMIT + 50) { d.addDetectedAnomaly(anomaly(it)) }
        assertEquals(UltrasonicDetector.ANOMALY_LIST_HARD_LIMIT, d.anomalies.value.size)
        assertEquals("a${UltrasonicDetector.ANOMALY_LIST_HARD_LIMIT + 49}", d.anomalies.value.last().id)
    }

    @Test
    fun `a re-pushed old fix is not a fresh location sample`() {
        val d = detector()
        var clock = 1_000_000L
        d.elapsedClock = { clock }
        d.updateLocation(1.0, 2.0, fixElapsedRealtimeMs = clock)
        assertNotNull(d.freshLocation())

        // Same cached fix pushed again much later: stays old
        clock += UltrasonicDetector.LOCATION_STALENESS_THRESHOLD_MS + 1
        d.updateLocation(1.0, 2.0, fixElapsedRealtimeMs = 1_000_000L)
        assertNull(d.freshLocation())

        // A genuinely new fix counts again
        d.updateLocation(3.0, 4.0, fixElapsedRealtimeMs = clock)
        assertEquals(3.0 to 4.0, d.freshLocation())
    }
}
