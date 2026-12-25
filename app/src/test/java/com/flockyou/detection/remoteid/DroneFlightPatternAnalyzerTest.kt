package com.flockyou.detection.remoteid

import com.flockyou.detection.remoteid.DroneFlightAssessment.Status
import com.flockyou.detection.remoteid.FlightTrackFixtures as F
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class DroneFlightPatternAnalyzerTest {

    private fun assessFinal(points: List<RemoteIdTrackPoint>) =
        DroneFlightPatternAnalyzer.assess(points, now = points.last().timeMs)

    private fun assertNeverFinds(points: List<RemoteIdTrackPoint>, vararg patterns: DroneFlightPattern) {
        val wanted = if (patterns.isEmpty()) DroneFlightPattern.values().toList() else patterns.toList()
        F.assessEachStep(points).forEachIndexed { i, assessment ->
            for (pattern in wanted) {
                assertNull("$pattern found at step $i: ${assessment.finding(pattern)}", assessment.finding(pattern))
            }
        }
    }

    // ==================== Intercept ====================

    @Test
    fun `straight-in approach is an intercept with range and closing speed`() {
        // From 600 m north, flying straight at the phone at 12 m/s
        val points = F.track(durationS = 30) { t -> 0.0 to (600.0 - 12.0 * t) }
        val assessment = assessFinal(points)
        assertEquals(Status.PATTERN, assessment.status)
        val finding = assessment.finding(DroneFlightPattern.INTERCEPT)
        assertNotNull(finding)
        assertEquals("240 m, closing at 12 m/s", finding!!.detail)
        assertEquals("Drone approaching your position: 240 m, closing at 12 m/s", finding.text)
        assertNull(assessment.finding(DroneFlightPattern.CIRCLING))
        assertNull(assessment.finding(DroneFlightPattern.FOLLOWING))
    }

    @Test
    fun `approach is not reported before enough samples and time`() {
        val points = F.track(durationS = 30) { t -> 0.0 to (600.0 - 12.0 * t) }
        val steps = F.assessEachStep(points)
        // Three samples over two seconds: nothing can be judged
        assertEquals(Status.NOT_ENOUGH_DATA, steps[2].status)
        // Below the minimum span no intercept even though the course is perfect
        assertNull(steps[6].finding(DroneFlightPattern.INTERCEPT))
        assertNotNull(steps[12].finding(DroneFlightPattern.INTERCEPT))
    }

    @Test
    fun `approach with a slightly offset course still counts while the closest approach is near`() {
        // Aimed 30 m to the side of the phone
        val points = F.track(durationS = 25) { t -> 30.0 to (500.0 - 10.0 * t) }
        assertNotNull(assessFinal(points).finding(DroneFlightPattern.INTERCEPT))
    }

    @Test
    fun `fly-past at a distance is never an intercept`() {
        // West to east, 300 m north of the phone: the range shrinks for half of the pass
        val points = F.track(durationS = 70) { t -> (-420.0 + 12.0 * t) to 300.0 }
        assertNeverFinds(points)
    }

    @Test
    fun `drone passing overhead is an intercept only while it is still coming`() {
        val points = F.track(durationS = 80) { t -> 0.0 to (480.0 - 12.0 * t) }
        val steps = F.assessEachStep(points)
        assertNotNull(steps[25].finding(DroneFlightPattern.INTERCEPT))
        // 30 s after passing overhead it is flying away
        assertNull(steps[70].finding(DroneFlightPattern.INTERCEPT))
        assertEquals(Status.NO_PATTERN, steps[80].status)
    }

    @Test
    fun `slow drift towards the phone is not an intercept`() {
        // 1 m/s: a drone creeping, or the user walking towards a hovering drone
        val points = F.track(durationS = 60) { t -> 0.0 to (200.0 - 1.0 * t) }
        assertNeverFinds(points, DroneFlightPattern.INTERCEPT)
    }

    @Test
    fun `distant drone pointing this way is not an intercept until arrival is near in time`() {
        // 2 km out at 10 m/s: more than three minutes away
        val points = F.track(durationS = 30) { t -> 0.0 to (2000.0 - 10.0 * t) }
        assertNeverFinds(points, DroneFlightPattern.INTERCEPT)
    }

    @Test
    fun `closing on a moving phone is judged on relative motion`() {
        // Phone drives east at 10 m/s; the drone chases from 400 m behind at 22 m/s
        val points = F.track(
            durationS = 25,
            phone = { t -> (10.0 * t) to 0.0 }
        ) { t -> (-400.0 + 22.0 * t) to 0.0 }
        val finding = assessFinal(points).finding(DroneFlightPattern.INTERCEPT)
        assertNotNull(finding)
        assertEquals("100 m, closing at 12 m/s", finding!!.detail)
    }

    @Test
    fun `driving towards a hovering drone is not the drone approaching`() {
        // The same relative motion flown by the drone at a still phone is an approach
        val flown = F.track(durationS = 38) { t -> 0.0 to (600.0 - 14.0 * t) }
        assertNotNull(assessFinal(flown).finding(DroneFlightPattern.INTERCEPT))

        // Car at 14 m/s, then a bicycle at 5 m/s; the drone hovers with position noise
        for ((speed, durationS) in listOf(14.0 to 38, 5.0 to 60)) {
            val random = Random(11)
            val start = -(speed * durationS + 70.0)
            val points = F.track(durationS = durationS, phone = { t -> 0.0 to (start + speed * t) }) {
                ((random.nextDouble() - 0.5) * 6.0) to ((random.nextDouble() - 0.5) * 6.0)
            }
            assertNeverFinds(points, DroneFlightPattern.INTERCEPT)
        }
    }

    @Test
    fun `catching up with a drone that flies away is not the drone approaching`() {
        val points = F.track(durationS = 30, phone = { t -> 0.0 to (20.0 * t) }) { t -> 0.0 to (450.0 + 8.0 * t) }
        assertNeverFinds(points, DroneFlightPattern.INTERCEPT)
    }

    @Test
    fun `drone flying at a walking user is an intercept`() {
        // The user walks towards the drone at 1.5 m/s; a slow and a normal approach
        for (droneSpeed in listOf(2.0, 8.0)) {
            val closing = droneSpeed + 1.5
            val from = 40.0 + 30.0 * closing
            val points = F.track(durationS = 30, phone = { t -> 0.0 to (1.5 * t) }) { t -> 0.0 to (from - droneSpeed * t) }
            assertNotNull("$droneSpeed m/s", assessFinal(points).finding(DroneFlightPattern.INTERCEPT))
        }
    }

    @Test
    fun `drone flying at an oncoming car is an intercept`() {
        // Car at 20 m/s, drone at 10 m/s, head on
        val points = F.track(durationS = 20, phone = { t -> 0.0 to (20.0 * t) }) { t -> 0.0 to (800.5 - 10.0 * t) }
        val finding = assessFinal(points).finding(DroneFlightPattern.INTERCEPT)
        assertNotNull(finding)
        assertEquals("200 m, closing at 30 m/s", finding!!.detail)
    }

    @Test
    fun `the drone's own share of the closing speed decides`() {
        // Still user: all of it is the drone's
        assertTrue(DroneFlightPatternAnalyzer.dronesOwnApproach(3.0, 3.0, spanS = 10.0))
        // Fast road: a quarter of the user's speed is enough, less is not
        assertTrue(DroneFlightPatternAnalyzer.dronesOwnApproach(8.0, 38.0, spanS = 10.0))
        assertFalse(DroneFlightPatternAnalyzer.dronesOwnApproach(5.0, 35.0, spanS = 10.0))
        // Position noise of a hovering drone
        assertFalse(DroneFlightPatternAnalyzer.dronesOwnApproach(1.0, 4.0, spanS = 30.0))
        assertFalse(DroneFlightPatternAnalyzer.dronesOwnApproach(1.6, 6.0, spanS = 8.0))
    }

    // ==================== Hover / jitter ====================

    @Test
    fun `hovering drone triggers nothing`() {
        val points = F.track(durationS = 300, stepS = 2) { 80.0 to 0.0 }
        assertNeverFinds(points)
        assertEquals(Status.NO_PATTERN, assessFinal(points).status)
    }

    @Test
    fun `jittery stationary fixes trigger nothing`() {
        val random = Random(42)
        // Up to 8 m of position noise in each axis around a point 60 m from the phone
        val points = F.track(durationS = 300) {
            (60.0 + (random.nextDouble() - 0.5) * 16.0) to ((random.nextDouble() - 0.5) * 16.0)
        }
        assertNeverFinds(points)
    }

    @Test
    fun `jittery fixes close to the phone trigger nothing`() {
        val random = Random(7)
        // 25 m away with noise that at times puts the drone inside the minimum orbit radius
        val points = F.track(durationS = 300) {
            (25.0 + (random.nextDouble() - 0.5) * 16.0) to ((random.nextDouble() - 0.5) * 16.0)
        }
        assertNeverFinds(points)
    }

    // ==================== Circling ====================

    @Test
    fun `orbit around the phone is circling with laps and radius`() {
        // 150 m radius at 10 m/s: one lap takes about 94 s
        val points = F.track(durationS = 100, stepS = 2, drone = F.orbit(0.0, 0.0, 150.0, 10.0))
        val steps = F.assessEachStep(points)
        // A third of a lap is not an orbit
        assertNull(steps[15].finding(DroneFlightPattern.CIRCLING))
        val finding = steps.last().finding(DroneFlightPattern.CIRCLING)
        assertNotNull(finding)
        assertEquals("Drone circling your position: 1 lap, radius about 150 m", finding!!.text)
        assertNull(steps.last().finding(DroneFlightPattern.INTERCEPT))
        assertNull(steps.last().finding(DroneFlightPattern.FOLLOWING))
    }

    @Test
    fun `several laps are counted`() {
        // 60 m radius at 8 m/s: a lap takes about 47 s
        val points = F.track(durationS = 145, stepS = 1, drone = F.orbit(0.0, 0.0, 60.0, 8.0))
        assertEquals("3 laps, radius about 60 m", assessFinal(points).finding(DroneFlightPattern.CIRCLING)!!.detail)
    }

    @Test
    fun `off-centre orbit that still encloses the phone is circling`() {
        // Centre 40 m from the phone, radius 120 m: range varies between 80 m and 160 m
        val points = F.track(durationS = 110, stepS = 2, drone = F.orbit(40.0, 0.0, 120.0, 10.0))
        assertNotNull(assessFinal(points).finding(DroneFlightPattern.CIRCLING))
    }

    @Test
    fun `orbit around a point far from the phone is not circling the phone`() {
        // The drone circles its operator 600 m away
        val points = F.track(durationS = 300, stepS = 2, drone = F.orbit(600.0, 0.0, 100.0, 10.0))
        assertNeverFinds(points, DroneFlightPattern.CIRCLING, DroneFlightPattern.FOLLOWING)
    }

    @Test
    fun `orbit next to the phone that does not enclose it is not circling the phone`() {
        // Centre 200 m away, radius 120 m: the phone is outside the circle
        val points = F.track(durationS = 300, stepS = 2, drone = F.orbit(200.0, 0.0, 120.0, 10.0))
        assertNeverFinds(points, DroneFlightPattern.CIRCLING)
    }

    @Test
    fun `walking around a hovering drone is not the drone circling`() {
        // The phone walks a 40 m circle around a drone that does not move
        val walk = F.orbit(0.0, 0.0, 40.0, 1.4)
        val points = F.track(durationS = 240, stepS = 2, phone = { t -> walk(t) }) { 0.0 to 0.0 }
        assertNeverFinds(points, DroneFlightPattern.CIRCLING)
    }

    @Test
    fun `orbit around a walking phone is circling`() {
        val points = F.track(
            durationS = 120,
            stepS = 2,
            phone = { t -> (1.4 * t) to 0.0 }
        ) { t ->
            val (e, n) = F.orbit(0.0, 0.0, 80.0, 9.0)(t)
            (e + 1.4 * t) to n
        }
        assertNotNull(assessFinal(points).finding(DroneFlightPattern.CIRCLING))
    }

    @Test
    fun `half an orbit then a reception gap is not circling`() {
        val orbit = F.orbit(0.0, 0.0, 150.0, 10.0)
        val firstHalf = F.track(durationS = 40, stepS = 2, drone = orbit)
        // 40 s without reception, then the second half
        val secondHalf = F.track(durationS = 100, stepS = 2, drone = orbit).filter { it.timeMs >= F.T0 + 80_000L }
        val points = firstHalf + secondHalf
        assertNull(assessFinal(points).finding(DroneFlightPattern.CIRCLING))
    }

    // ==================== Survey grid ====================

    @Test
    fun `survey grid with legs across the line of sight triggers nothing`() {
        val grid = F.surveyGrid(east0 = -150.0, north0 = 600.0, legM = 300.0, spacingM = 30.0, speedMps = 8.0, legsNorthSouth = false)
        assertNeverFinds(F.track(durationS = 300, drone = grid))
    }

    @Test
    fun `survey grid with legs towards the phone but offset triggers nothing`() {
        val grid = F.surveyGrid(east0 = 400.0, north0 = 300.0, legM = 300.0, spacingM = 30.0, speedMps = 8.0, legsNorthSouth = true)
        assertNeverFinds(F.track(durationS = 300, drone = grid))
    }

    @Test
    fun `survey grid flown over the phone is not circling`() {
        // Legs sweep back and forth across the phone: bearings swing, they do not go round
        val grid = F.surveyGrid(east0 = -150.0, north0 = -105.0, legM = 300.0, spacingM = 30.0, speedMps = 8.0, legsNorthSouth = false)
        assertNeverFinds(F.track(durationS = 300, drone = grid), DroneFlightPattern.CIRCLING)
    }

    // ==================== Following ====================

    @Test
    fun `drone keeping station on a walking phone is following, not circling or intercept`() {
        // The phone walks east at 1.4 m/s; the drone stays 60 m behind and 20 m to the side
        val points = F.track(
            durationS = 200,
            stepS = 2,
            phone = { t -> (1.4 * t) to 0.0 }
        ) { t -> (1.4 * t - 60.0) to 20.0 }
        val steps = F.assessEachStep(points)
        // After a minute the phone has moved only 84 m: too little to call it following
        assertNull(steps[30].finding(DroneFlightPattern.FOLLOWING))
        val assessment = steps.last()
        val finding = assessment.finding(DroneFlightPattern.FOLLOWING)
        assertNotNull(finding)
        assertEquals("Drone following you: within 60 m for 3 min while you moved 280 m", finding!!.text)
        assertNull(assessment.finding(DroneFlightPattern.CIRCLING))
        assertNull(assessment.finding(DroneFlightPattern.INTERCEPT))
        assertEquals(DroneFlightPattern.FOLLOWING, assessment.primary!!.pattern)
    }

    @Test
    fun `walking past a hovering drone is not following`() {
        val points = F.track(durationS = 200, stepS = 2, phone = { t -> (1.4 * t - 140.0) to 0.0 }) { 0.0 to 50.0 }
        assertNeverFinds(points, DroneFlightPattern.FOLLOWING)
    }

    @Test
    fun `stationary phone with a nearby drone is not following`() {
        val points = F.track(durationS = 300, stepS = 2, drone = F.orbit(0.0, 0.0, 100.0, 5.0))
        assertNeverFinds(points, DroneFlightPattern.FOLLOWING)
    }

    // ==================== Not judged ====================

    @Test
    fun `unknown phone position is reported as not judged`() {
        // A perfect approach, but the phone has no fix
        val points = F.track(durationS = 30, phone = { null }) { t -> 0.0 to (600.0 - 12.0 * t) }
        F.assessEachStep(points).forEach {
            assertEquals(Status.PHONE_POSITION_UNKNOWN, it.status)
            assertTrue(it.findings.isEmpty())
        }
    }

    @Test
    fun `phone position lost during an approach stops the judgement`() {
        val points = F.track(durationS = 30, phone = { t -> if (t < 20) 0.0 to 0.0 else null }) { t -> 0.0 to (600.0 - 12.0 * t) }
        val steps = F.assessEachStep(points)
        assertNotNull(steps[19].finding(DroneFlightPattern.INTERCEPT))
        assertEquals(Status.PHONE_POSITION_UNKNOWN, steps[20].status)
        assertEquals(Status.PHONE_POSITION_UNKNOWN, steps[30].status)
    }

    @Test
    fun `empty and too short tracks are not enough data`() {
        assertEquals(Status.NOT_ENOUGH_DATA, DroneFlightPatternAnalyzer.assess(emptyList(), now = F.T0).status)
        val two = F.track(durationS = 1) { t -> 0.0 to (600.0 - 12.0 * t) }
        assertEquals(Status.NOT_ENOUGH_DATA, assessFinal(two).status)
    }

    @Test
    fun `positions every 30 seconds are not enough to call an approach`() {
        // Sideload WiFi-only reception: one position per scan
        val points = F.track(durationS = 90, stepS = 30) { t -> 0.0 to (1200.0 - 12.0 * t) }
        assertNeverFinds(points)
    }

    @Test
    fun `old track is not judged as current`() {
        val points = F.track(durationS = 30) { t -> 0.0 to (600.0 - 12.0 * t) }
        // Same approach, looked at a minute after the last position
        val later = DroneFlightPatternAnalyzer.assess(points, now = points.last().timeMs + 60_000L)
        assertTrue(later.findings.isEmpty())
    }

    @Test
    fun `drone on the ground is not judged`() {
        val points = F.track(durationS = 30) { t -> 0.0 to (600.0 - 12.0 * t) }
        val assessment = DroneFlightPatternAnalyzer.assess(points, now = points.last().timeMs, airborne = false)
        assertEquals(Status.NOT_FLYING, assessment.status)
        assertTrue(assessment.findings.isEmpty())
    }

    @Test
    fun `only enabled patterns are looked for`() {
        val approach = F.track(durationS = 30) { t -> 0.0 to (600.0 - 12.0 * t) }
        val withoutIntercept = DroneFlightPatternAnalyzer.assess(
            approach, now = approach.last().timeMs,
            enabled = setOf(DroneFlightPattern.CIRCLING, DroneFlightPattern.FOLLOWING)
        )
        assertEquals(Status.NO_PATTERN, withoutIntercept.status)
        assertFalse(withoutIntercept.findings.any { it.pattern == DroneFlightPattern.INTERCEPT })
    }
}
