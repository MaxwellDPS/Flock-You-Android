package com.flockyou.adsb.source

import com.flockyou.adsb.decode.CprDecoder
import com.flockyou.adsb.decode.CprEncoder
import com.flockyou.adsb.decode.CprFormat
import com.flockyou.adsb.decode.GeoPoint
import com.flockyou.adsb.live.AdsbLiveSnapshot
import com.flockyou.adsb.live.AdsbPipeline
import com.flockyou.adsb.live.AdsbReceiverState
import com.flockyou.adsb.live.AdsbSourceKind
import com.flockyou.adsb.live.AdsbText
import com.flockyou.adsb.detect.AircraftWatchList
import com.flockyou.adsb.detect.PhoneFix
import com.flockyou.adsb.detect.SurveillanceAircraftRules
import com.flockyou.data.model.DetectionMethod
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The demo source goes through the real tracker: what it shows is what real messages would show. */
@OptIn(ExperimentalCoroutinesApi::class)
class DemoAdsbSourceTest {
    // Made-up centres, not real places of anyone
    private val centres = listOf(GeoPoint(10.0, 20.0), GeoPoint(-33.5, 151.0), GeoPoint(64.0, -21.5), GeoPoint(0.0, 0.0))

    @Test
    fun `the encoder round trips through the decoder`() {
        for (p in centres) {
            val air = CprDecoder.globalAirborne(
                CprEncoder.airborne(p, CprFormat.EVEN), CprEncoder.airborne(p, CprFormat.ODD), latestIsOdd = true
            )
            assertNotNull(air)
            assertTrue(AdsbText.distanceM(p.lat, p.lon, air!!.lat, air.lon) < 10.0)
            val ground = CprDecoder.globalSurface(
                CprEncoder.surface(p, CprFormat.EVEN), CprEncoder.surface(p, CprFormat.ODD), latestIsOdd = true, reference = p
            )
            assertNotNull(ground)
            assertTrue(AdsbText.distanceM(p.lat, p.lon, ground!!.lat, ground.lon) < 5.0)
        }
    }

    private fun runDemo(centre: GeoPoint, forMs: Long): AdsbLiveSnapshot {
        lateinit var snapshot: AdsbLiveSnapshot
        runTest {
            val pipeline = AdsbPipeline()
            pipeline.setReceiverPosition(centre)
            val job = backgroundScope.launch {
                DemoAdsbSource({ centre }).run { message, repaired ->
                    pipeline.onMessage(message, repaired, testScheduler.currentTime)
                }
            }
            advanceTimeBy(forMs)
            snapshot = pipeline.snapshot(
                AdsbReceiverState.RECEIVING, AdsbSourceKind.DEMO, testScheduler.currentTime, 1_000_000L, 0L
            )
            job.cancel()
        }
        return snapshot
    }

    @Test
    fun `every state the screens distinguish is present`() {
        for (centre in centres) {
            val s = runDemo(centre, 20_000)
            val by = s.aircraft.associateBy { it.icaoHex }
            assertEquals(
                "at $centre",
                setOf("000A01", "000A02", "000A03", "000A04", "000A05", "000A06", "000A07", "000A0A", "000A0B"),
                by.keys
            )
            assertEquals(9, s.heard)
            assertEquals(7, s.withPosition)
            assertEquals(2, s.noPosition)
            assertTrue(s.heldBack in 1..2)
            assertTrue(s.isDemo)

            val jet = by.getValue("000A01")
            assertEquals("TEST123", jet.callsign)
            assertEquals(34_000, jet.altitudeFt)
            assertEquals(false, jet.onGround)
            assertEquals(450.0, jet.groundSpeedKt!!, 1.0)
            assertEquals(60.0, jet.trackDeg!!, 1.0)
            assertTrue(jet.trail.size >= 4)
            // Within the 60 km demo area around the centre, so the decode picked the right zone
            assertTrue(AdsbText.distanceM(centre.lat, centre.lon, jet.latitude!!, jet.longitude!!) < 80_000)

            assertEquals(-800, by.getValue("000A02").verticalRateFpm)
            val quiet = by.getValue("000A03")
            assertNull(quiet.callsign)
            assertNull(quiet.altitudeFt)
            assertTrue(quiet.hasPosition)
            assertEquals("GNSS", by.getValue("000A04").altitudeSource)
            assertEquals(2_400, by.getValue("000A04").altitudeFt)
            // One trail point every 5 s plus the current position; the line ends at the marker
            assertEquals(jet.latitude!!, jet.trail[jet.trail.size - 2], 1e-5)
            assertEquals(jet.longitude!!, jet.trail.last(), 1e-5)
            assertTrue("trail ${jet.trail.size}", jet.trail.size in 8..12)
            val trailM = AdsbText.distanceM(jet.trail[0], jet.trail[1], jet.latitude, jet.longitude)
            assertTrue("trail covers $trailM m", trailM > 3_000)
            val ground = by.getValue("000A05")
            assertEquals(true, ground.onGround)
            assertTrue(AdsbText.distanceM(centre.lat, centre.lon, ground.latitude!!, ground.longitude!!) < 20_000)
            val noPosition = by.getValue("000A06")
            assertTrue(!noPosition.hasPosition)
            assertEquals(8_000, noPosition.altitudeFt)
            assertEquals("TEST654", noPosition.callsign)
            val nothing = by.getValue("000A07")
            assertTrue(!nothing.hasPosition)
            assertNull(nothing.callsign)
            assertNull(nothing.altitudeFt)
        }
    }

    @Test
    fun `a position that stops arriving goes stale`() {
        // 000A03 sends positions for 45 s, then none for 45 s
        val s = runDemo(centres[0], 80_000)
        val quiet = s.aircraft.first { it.icaoHex == "000A03" }
        assertTrue(quiet.hasPosition)
        assertTrue("age ${quiet.positionAgeS}", quiet.positionStale())
        assertTrue(s.aircraft.first { it.icaoHex == "000A01" }.positionAgeS!! <= 1)
    }

    @Test
    fun `clear forgets everything`() {
        val pipeline = AdsbPipeline()
        pipeline.clear()
        val s = pipeline.snapshot(AdsbReceiverState.OFF, null, 0, 0, null)
        assertEquals(0, s.heard)
        assertEquals(0L, s.messagesReceived)
        assertNull(s.lastMessageAgeS)
    }

    /**
     * Demo traffic end to end through the real tracker and the surveillance-aircraft rules, on
     * simulated time: 000A0A ends up with an orbit verdict and 000A0B with a speed-enforcement
     * verdict; no other demo aircraft is flagged. The phone stays at the centre.
     */
    @Test
    fun `demo traffic raises the orbit and the speed-enforcement detections`() {
        for (centre in centres.take(3)) {
            val methods = HashMap<String, MutableSet<DetectionMethod>>()
            runTest {
                val pipeline = AdsbPipeline()
                pipeline.setReceiverPosition(centre)
                val rules = SurveillanceAircraftRules()
                val job = backgroundScope.launch {
                    DemoAdsbSource({ centre }).run { message, repaired ->
                        pipeline.onMessage(message, repaired, testScheduler.currentTime)
                    }
                }
                val wall0 = 1_700_000_000_000L
                repeat(12 * 60) {
                    advanceTimeBy(1_000)
                    val now = testScheduler.currentTime
                    val snapshot = pipeline.snapshot(AdsbReceiverState.RECEIVING, AdsbSourceKind.DEMO, now, wall0 + now, wall0)
                    val out = rules.evaluate(
                        snapshot, PhoneFix(centre.lat, centre.lon, wall0 + now), AircraftWatchList.EMPTY,
                        SurveillanceAircraftRules.Toggles.ALL, storeLocation = true
                    )
                    for (e in out) methods.getOrPut(e.icaoHex) { HashSet() } += e.detection.detectionMethod
                }
                job.cancel()
            }
            assertEquals("at $centre: $methods", setOf("000A0A", "000A0B"), methods.keys)
            assertTrue("at $centre: $methods", DetectionMethod.ADSB_ORBIT in methods.getValue("000A0A"))
            assertEquals("at $centre: $methods", setOf(DetectionMethod.ADSB_SPEED_ENFORCEMENT), methods.getValue("000A0B"))
        }
    }
}
