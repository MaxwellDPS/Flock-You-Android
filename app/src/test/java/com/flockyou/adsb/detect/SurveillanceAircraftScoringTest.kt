package com.flockyou.adsb.detect

import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SurveillanceAircraftScoringTest {

    private fun hit(surveillance: Boolean, verified: Boolean = true) =
        WatchListHit("org.test", "Test list", 1, surveillance, verified, null)

    private val orbit = OrbitFinding(laps = 2, radiusM = 1200.0, centreDistanceM = 300.0, spanMs = 300_000)

    private fun assess(signals: AircraftSignals) = SurveillanceAircraftScoring.assess(signals)!!

    @Test
    fun `surveillance list is HIGH, another list MEDIUM`() {
        assertEquals(ThreatLevel.HIGH, assess(AircraftSignals(watchList = hit(true))).level)
        assertEquals(DetectionMethod.ADSB_WATCH_LIST, assess(AircraftSignals(watchList = hit(true))).method)
        assertEquals(ThreatLevel.MEDIUM, assess(AircraftSignals(watchList = hit(false))).level)
    }

    @Test
    fun `an orbit alone is MEDIUM, one weak indicator is not a high score`() {
        val v = assess(AircraftSignals(orbit = orbit))
        assertEquals(ThreatLevel.MEDIUM, v.level)
        assertEquals(DetectionMethod.ADSB_ORBIT, v.method)
    }

    @Test
    fun `any list plus an orbit is HIGH and never CRITICAL`() {
        for (surveillance in listOf(true, false)) {
            val v = assess(AircraftSignals(watchList = hit(surveillance), orbit = orbit, emergency = EmergencySquawk.GENERAL_EMERGENCY))
            assertEquals(ThreatLevel.HIGH, v.level)
            assertEquals(DetectionMethod.ADSB_WATCH_LIST_ORBIT, v.method)
            assertTrue(v.score < 90)
        }
    }

    @Test
    fun `emergency squawk alone is INFO only and adds nothing to other signals`() {
        for (code in EmergencySquawk.values()) {
            val v = assess(AircraftSignals(emergency = code))
            assertEquals(ThreatLevel.INFO, v.level)
            assertEquals(DetectionMethod.ADSB_EMERGENCY_SQUAWK, v.method)
        }
        assertEquals(
            assess(AircraftSignals(orbit = orbit)).score,
            assess(AircraftSignals(orbit = orbit, emergency = EmergencySquawk.UNLAWFUL_INTERFERENCE)).score
        )
    }

    @Test
    fun `squawk codes other than 7500, 7600 and 7700 are not emergencies`() {
        assertEquals(EmergencySquawk.GENERAL_EMERGENCY, EmergencySquawk.of("7700"))
        assertNull(EmergencySquawk.of("1200"))
        assertNull(EmergencySquawk.of("7777"))
        assertNull(EmergencySquawk.of(null))
    }

    @Test
    fun `no signal is no verdict`() {
        assertNull(SurveillanceAircraftScoring.assess(AircraftSignals()))
    }

    @Test
    fun `an unverified list never goes above HIGH`() {
        val v = assess(AircraftSignals(watchList = hit(true, verified = false), orbit = orbit))
        assertTrue(v.score <= 89)
        assertEquals(ThreatLevel.HIGH, v.level)
    }

    @Test
    fun `orbit numbers are left out when distances must not be stored`() {
        val signals = AircraftSignals(orbit = orbit)
        val stored = SurveillanceAircraftScoring.patternLines(signals, storeDistances = true).single()
        assertTrue(stored, stored.contains("centre 300 m from you"))
        val withheld = SurveillanceAircraftScoring.patternLines(signals, storeDistances = false).single()
        assertTrue(withheld, withheld.contains("2 laps") && !withheld.contains(" m from you") && !withheld.contains("km"))
    }
}
