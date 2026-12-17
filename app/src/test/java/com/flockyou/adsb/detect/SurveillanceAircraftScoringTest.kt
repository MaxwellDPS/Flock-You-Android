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

    private val le = LeRegistryHit(
        LeRegistryEntry("A00001", "N1SP", "NEW YORK STATE POLICE", "BELL 407", "Rotorcraft", "STATE_POLICE"),
        LeRegistryInfo(null, "2026-12-17", null, 1)
    )
    private val speed = SpeedEnforcementFinding(passes = 4, segmentM = 4_000.0, axisDeg = 0.0, phoneMoving = true, spanMs = 400_000)

    @Test
    fun `law-enforcement registration alone is MEDIUM`() {
        val v = assess(AircraftSignals(leRegistry = le))
        assertEquals(ThreatLevel.MEDIUM, v.level)
        assertEquals(DetectionMethod.ADSB_LE_REGISTRY, v.method)
    }

    @Test
    fun `law-enforcement registration with an orbit or the speed pattern is HIGH, never CRITICAL`() {
        val withOrbit = assess(AircraftSignals(leRegistry = le, orbit = orbit))
        assertEquals(ThreatLevel.HIGH, withOrbit.level)
        assertEquals(DetectionMethod.ADSB_LE_REGISTRY_ORBIT, withOrbit.method)
        val withSpeed = assess(AircraftSignals(leRegistry = le, speedEnforcement = speed))
        assertEquals(ThreatLevel.HIGH, withSpeed.level)
        assertEquals(DetectionMethod.ADSB_LE_REGISTRY_SPEED_ENFORCEMENT, withSpeed.method)
        val all = assess(AircraftSignals(watchList = hit(true), leRegistry = le, orbit = orbit, speedEnforcement = speed))
        assertEquals(ThreatLevel.HIGH, all.level)
        assertTrue(all.score < 90)
    }

    @Test
    fun `the speed pattern alone is MEDIUM, and HIGH with any list`() {
        val alone = assess(AircraftSignals(speedEnforcement = speed))
        assertEquals(ThreatLevel.MEDIUM, alone.level)
        assertEquals(DetectionMethod.ADSB_SPEED_ENFORCEMENT, alone.method)
        val listed = assess(AircraftSignals(watchList = hit(false), speedEnforcement = speed))
        assertEquals(ThreatLevel.HIGH, listed.level)
        assertEquals(DetectionMethod.ADSB_WATCH_LIST_SPEED_ENFORCEMENT, listed.method)
        // An orbit and the speed pattern together: the speed pattern describes the flight
        assertEquals(DetectionMethod.ADSB_SPEED_ENFORCEMENT, assess(AircraftSignals(orbit = orbit, speedEnforcement = speed)).method)
    }

    @Test
    fun `a surveillance list still wins over the registration alone, and the existing levels stay`() {
        assertEquals(DetectionMethod.ADSB_WATCH_LIST, assess(AircraftSignals(watchList = hit(true), leRegistry = le)).method)
        // Another list next to the registration: both MEDIUM, the registration (higher score) names it
        val other = assess(AircraftSignals(watchList = hit(false), leRegistry = le))
        assertEquals(ThreatLevel.MEDIUM, other.level)
        assertEquals(DetectionMethod.ADSB_LE_REGISTRY, other.method)
        assertEquals(78, assess(AircraftSignals(watchList = hit(true))).score)
        assertEquals(58, assess(AircraftSignals(watchList = hit(false))).score)
        assertEquals(62, assess(AircraftSignals(orbit = orbit)).score)
        assertEquals(85, assess(AircraftSignals(watchList = hit(false), orbit = orbit)).score)
    }

    @Test
    fun `an unverified list is capped, the built-in list is not`() {
        val capped = assess(AircraftSignals(watchList = hit(true, verified = false), speedEnforcement = speed))
        assertTrue(capped.score <= com.flockyou.data.sigpack.SignaturePackLimits.MAX_UNVERIFIED_SCORE)
        assertEquals(ThreatLevel.HIGH, capped.level)
    }

    @Test
    fun `pattern lines name every signal`() {
        val lines = SurveillanceAircraftScoring.patternLines(
            AircraftSignals(leRegistry = le, speedEnforcement = speed), storeDistances = false
        )
        assertEquals(le.text, lines[0])
        assertEquals(
            "${SurveillanceAircraftScoring.SPEED_ENFORCEMENT_HEADLINE}: 4 passes over a 4.0 km stretch, along your direction of travel",
            lines[1]
        )
    }
}
