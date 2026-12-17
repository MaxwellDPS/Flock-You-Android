package com.flockyou.adsb.detect

import com.flockyou.adsb.detect.SpeedEnforcementAssessment.Status
import com.flockyou.detection.config.DetectionConstants.Adsb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AircraftSpeedEnforcementAnalyzerTest {

    private fun assess(samples: List<OrbitSample>) = AircraftSpeedEnforcementAnalyzer.assess(samples, samples.last().timeMs)

    @Test
    fun `low slow passes back and forth next to a still phone are the pattern`() {
        val result = assess(SpeedTestData.racetrack())
        assertEquals(Status.PATTERN, result.status)
        val f = result.finding!!
        assertTrue("passes ${f.passes}", f.passes >= Adsb.SPEED_MIN_PASSES)
        assertTrue("segment ${f.segmentM}", f.segmentM in 3_500.0..5_500.0)
        assertTrue("axis ${f.axisDeg}", f.axisDeg < 10.0 || f.axisDeg > 170.0)
        assertFalse(f.phoneMoving)
        assertTrue(f.detail, f.detail.endsWith(SpeedEnforcementFinding.YOU_WERE_NOT_MOVING))
    }

    @Test
    fun `a diagonal road works the same`() {
        assertEquals(Status.PATTERN, assess(SpeedTestData.racetrack(axisDeg = 63.0, eastM = -500.0, northM = 800.0)).status)
    }

    @Test
    fun `too few passes are not the pattern yet`() {
        // About two and a half passes in four minutes
        assertNotEquals(Status.PATTERN, assess(SpeedTestData.racetrack(durationS = 240)).status)
    }

    @Test
    fun `without a current phone fix nothing is judged`() {
        val track = SpeedTestData.racetrack()
        val noFix = track.dropLast(1) + track.last().copy(phoneLatitude = null, phoneLongitude = null)
        assertEquals(Status.PHONE_POSITION_UNKNOWN, assess(noFix).status)
    }

    @Test
    fun `a circle is not a racetrack`() {
        // The orbit analyser's own tracks: a 1 km and a 3 km circle, and a helicopter's tight one
        assertEquals(Status.NO_PATTERN, assess(OrbitTestData.orbit(300.0, 0.0, 1000.0, durationS = 900)).status)
        assertEquals(Status.NO_PATTERN, assess(SpeedTestData.circle(0.0, 500.0, 1_200.0, durationS = 900)).status)
        assertEquals(Status.NO_PATTERN, assess(SpeedTestData.circle(0.0, 500.0, 3_000.0, durationS = 900)).status)
        assertEquals(Status.NO_PATTERN, assess(OrbitTestData.orbit(0.0, 150.0, 300.0, durationS = 600, speedMps = 30.0)).status)
    }

    @Test
    fun `the orbit analyser does not call the racetrack an orbit over the phone`() {
        // Speed passes turn the same way at both ends, so the course adds up like an orbit; the
        // circle fit of a 4 km by 0.6 km racetrack is too poor to pass
        val track = SpeedTestData.racetrack()
        assertNotEquals(OrbitAssessment.Status.ORBIT, AircraftOrbitAnalyzer.assess(track, track.last().timeMs).status)
    }

    @Test
    fun `a straight transit is not the pattern`() {
        assertEquals(Status.NO_PATTERN, assess(OrbitTestData.straight(-8000.0, 300.0, 50.0, 0.0, durationS = 300)).status)
    }

    @Test
    fun `survey lines that step sideways are not the pattern`() {
        // Parallel lines 2 km apart: each pass is over a different line
        assertEquals(Status.NO_PATTERN, assess(SpeedTestData.lawnmower(lines = 6, lengthM = 4_000.0, spacingM = 2_000.0)).status)
    }

    @Test
    fun `too high is not the pattern`() {
        assertEquals(Status.NO_PATTERN, assess(SpeedTestData.racetrack(altitudeFt = { 6_500 })).status)
    }

    @Test
    fun `height is taken above the phone when the phone has an altitude`() {
        // 6,500 ft above sea level over a phone at 1,700 m (5,577 ft): under 1,000 ft above it
        val track = SpeedTestData.racetrack(altitudeFt = { 6_500 }).map { it.copy(phoneAltitudeM = 1_700.0) }
        assertEquals(Status.PATTERN, assess(track).status)
    }

    @Test
    fun `circuits with touch-and-goes are not the pattern`() {
        // Altitude from the runway up to circuit height every lap
        val track = SpeedTestData.racetrack(altitudeFt = { t -> 100 + (t % 200) * 5 })
        assertEquals(Status.NO_PATTERN, assess(track).status)
    }

    @Test
    fun `too fast is not the pattern`() {
        assertEquals(Status.NO_PATTERN, assess(SpeedTestData.racetrack(speedKt = 250.0, halfLengthM = 4_000.0)).status)
        // Without speed messages the speed comes from the positions
        assertEquals(Status.NO_PATTERN, assess(SpeedTestData.racetrack(speedKt = 250.0, halfLengthM = 4_000.0, sendSpeed = false)).status)
        assertEquals(Status.PATTERN, assess(SpeedTestData.racetrack(sendSpeed = false)).status)
    }

    @Test
    fun `far from the phone is not near you`() {
        assertEquals(Status.NO_PATTERN, assess(SpeedTestData.racetrack(eastM = 8_000.0)).status)
        assertEquals(Status.NO_PATTERN, assess(SpeedTestData.racetrack(northM = 9_000.0)).status)
    }

    @Test
    fun `a phone driving along the line counts as along your direction of travel`() {
        // 25 m/s north along the road for 200 s, then back south, staying near the stretch
        val drive = SpeedTestData.PhonePath { t ->
            val p = t % 400
            0.0 to (if (p < 200) -2_500.0 + 25.0 * p else -2_500.0 + 25.0 * (400 - p))
        }
        // Judged at 590 s: driving north for the last two minutes, after five passes
        val track = SpeedTestData.racetrack(phone = drive, durationS = 590)
        val result = assess(track)
        assertEquals(Status.PATTERN, result.status)
        assertTrue(result.finding!!.phoneMoving)
        assertTrue(result.finding!!.detail.endsWith(SpeedEnforcementFinding.ALONG_YOUR_TRAVEL))
    }

    @Test
    fun `a phone driving across the line is not on that road`() {
        val crossing = SpeedTestData.PhonePath { t -> (-1_000.0 + 10.0 * (t % 200)) to 0.0 }
        val track = SpeedTestData.racetrack(phone = crossing).filter { it.timeMs - OrbitTestData.T0 <= 890_000 }
        assertEquals(Status.NO_PATTERN, assess(track).status)
    }
}
