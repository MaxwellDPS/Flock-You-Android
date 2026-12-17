package com.flockyou.adsb.detect

import com.flockyou.adsb.detect.OrbitAssessment.Status
import com.flockyou.adsb.detect.OrbitTestData.T0
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AircraftOrbitAnalyzerTest {

    private fun assess(samples: List<OrbitSample>, config: AircraftOrbitAnalyzer.Config = AircraftOrbitAnalyzer.Config()) =
        AircraftOrbitAnalyzer.assess(samples, samples.last().timeMs, config)

    @Test
    fun `repeated circles over the phone are an orbit`() {
        // 1 km radius, centre 300 m from the phone, 6 minutes at 50 m/s: about 2.9 laps
        val result = assess(OrbitTestData.orbit(300.0, 0.0, 1000.0, durationS = 360))
        assertEquals(Status.ORBIT, result.status)
        assertNotNull(result.finding)
        val finding = result.finding!!
        assertTrue("radius ${finding.radiusM}", finding.radiusM in 900.0..1100.0)
        assertTrue("centre ${finding.centreDistanceM}", finding.centreDistanceM in 200.0..400.0)
        assertTrue("laps ${finding.laps}", finding.laps >= 2)
    }

    @Test
    fun `a helicopter's tight orbit counts too`() {
        assertEquals(Status.ORBIT, assess(OrbitTestData.orbit(0.0, 150.0, 300.0, durationS = 240, speedMps = 30.0)).status)
    }

    @Test
    fun `straight pass over the phone is not an orbit`() {
        val result = assess(OrbitTestData.straight(-8000.0, -100.0, 70.0, 0.0, durationS = 240))
        assertEquals(Status.NO_ORBIT, result.status)
    }

    @Test
    fun `one turn onto a new heading is not an orbit`() {
        // Half a circle, then straight on
        val half = OrbitTestData.orbit(0.0, 0.0, 1000.0, durationS = 60)
        val last = half.last()
        val straight = (1..30).map { i -> OrbitTestData.sample(60 + 5 * i, -50.0 * 5 * i, -1000.0, true) }
        assertEquals(Status.NO_ORBIT, AircraftOrbitAnalyzer.assess(half + straight, last.timeMs + 150_000).status)
    }

    @Test
    fun `orbit centred far from the phone is not over the phone`() {
        val result = assess(OrbitTestData.orbit(10_000.0, 0.0, 1000.0, durationS = 360))
        assertEquals(Status.NO_ORBIT, result.status)
    }

    @Test
    fun `the centre distance is configurable`() {
        val samples = OrbitTestData.orbit(3_000.0, 0.0, 1000.0, durationS = 360)
        assertEquals(Status.NO_ORBIT, assess(samples).status)
        assertEquals(Status.ORBIT, assess(samples, AircraftOrbitAnalyzer.Config(maxCentreDistanceM = 4_000.0)).status)
    }

    @Test
    fun `no phone fix means nothing is judged`() {
        val result = assess(OrbitTestData.orbit(300.0, 0.0, 1000.0, durationS = 360, withPhone = false))
        assertEquals(Status.PHONE_POSITION_UNKNOWN, result.status)
    }

    @Test
    fun `too short a track is not enough data`() {
        assertEquals(Status.NOT_ENOUGH_DATA, assess(OrbitTestData.orbit(300.0, 0.0, 1000.0, durationS = 40)).status)
        assertEquals(Status.NOT_ENOUGH_DATA, AircraftOrbitAnalyzer.assess(emptyList(), T0).status)
    }

    @Test
    fun `a track that stopped long ago is not judged now`() {
        val samples = OrbitTestData.orbit(300.0, 0.0, 1000.0, durationS = 360)
        assertEquals(Status.NOT_ENOUGH_DATA, AircraftOrbitAnalyzer.assess(samples, samples.last().timeMs + 5 * 60_000).status)
    }
}
