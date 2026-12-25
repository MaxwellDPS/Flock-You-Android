package com.flockyou.adsb.detect

import com.flockyou.adsb.live.AdsbLiveSnapshot
import com.flockyou.adsb.live.AdsbReceiverState
import com.flockyou.adsb.live.LiveAircraft
import com.flockyou.data.model.DetectionAddress
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.MatchedPatterns
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.sigpack.PackEntry
import com.flockyou.data.sigpack.PackEntryType
import com.flockyou.data.sigpack.SignaturePack
import com.flockyou.detection.config.DetectionConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SurveillanceAircraftRulesTest {

    private val phone = PhoneFix(OrbitTestData.PHONE_LAT, OrbitTestData.PHONE_LON, OrbitTestData.T0)

    private fun watchList(surveillance: Boolean, vararg icao: String) = AircraftWatchList(
        listOf(
            AircraftWatchList.Source(
                SignaturePack(
                    "org.test", "Test list", 1, "t", "2026-12-10", 1, "",
                    icao.map { PackEntry(PackEntryType.ICAO_ADDRESS, it, it, DeviceType.SURVEILLANCE_AIRCRAFT, 0, "", null) },
                    surveillance
                ),
                verified = true
            )
        )
    )

    private fun snapshot(atMs: Long, vararg aircraft: LiveAircraft) =
        AdsbLiveSnapshot(state = AdsbReceiverState.RECEIVING, aircraft = aircraft.toList(), atWallMs = atMs)

    private fun aircraft(sample: OrbitSample, icao: String = "ABC123", squawk: String? = null) = LiveAircraft(
        icaoHex = icao, callsign = "TEST789", latitude = sample.latitude, longitude = sample.longitude,
        positionAgeS = 0, onGround = false, altitudeFt = 2400, squawk = squawk
    )

    /** Feeds [track] once a second (each sample held for its 5 s) and collects what was emitted. */
    private fun run(
        rules: SurveillanceAircraftRules,
        track: List<OrbitSample>,
        list: AircraftWatchList = AircraftWatchList.EMPTY,
        toggles: SurveillanceAircraftRules.Toggles = SurveillanceAircraftRules.Toggles.ALL,
        phoneFix: Boolean = true,
        squawk: String? = null,
        storeLocation: Boolean = true,
    ): List<SurveillanceAircraftRules.Emission> = track.flatMap { s ->
        val now = s.timeMs
        rules.evaluate(
            snapshot(now, aircraft(s, squawk = squawk)),
            if (phoneFix) phone.copy(wallMs = now) else null,
            list, toggles, storeLocation
        )
    }

    @Test
    fun `orbit over the phone produces one MEDIUM aircraft row`() {
        val rules = SurveillanceAircraftRules()
        val out = run(rules, OrbitTestData.orbit(300.0, 0.0, 1000.0, durationS = 360))
        assertTrue(out.isNotEmpty())
        val first = out.first().detection
        assertEquals(DetectionMethod.ADSB_ORBIT, first.detectionMethod)
        assertEquals(ThreatLevel.MEDIUM, first.threatLevel)
        assertEquals(DeviceType.SURVEILLANCE_AIRCRAFT, first.deviceType)
        assertEquals(DetectionProtocol.RF, first.protocol)
        assertEquals(DetectionAddress.AIRCRAFT_ROW_PREFIX + "ABC123", first.macAddress)
        assertEquals(OrbitTestData.PHONE_LAT, first.latitude!!, 1e-9)
        // Rate-limited: the same verdict is re-reported at most once a minute
        assertTrue("emitted ${out.size} times", out.size <= 1 + 360_000 / DetectionConstants.Adsb.DETECTION_REFRESH_MS)
        assertTrue(out.all { it.detection.macAddress == first.macAddress })
    }

    @Test
    fun `no phone fix gives no orbit detection`() {
        val out = run(SurveillanceAircraftRules(), OrbitTestData.orbit(300.0, 0.0, 1000.0, durationS = 360), phoneFix = false)
        assertTrue(out.isEmpty())
    }

    @Test
    fun `a stale phone fix counts as none`() {
        val rules = SurveillanceAircraftRules()
        val track = OrbitTestData.orbit(300.0, 0.0, 1000.0, durationS = 360)
        val out = track.flatMap { s ->
            rules.evaluate(snapshot(s.timeMs, aircraft(s)), phone.copy(wallMs = OrbitTestData.T0 - 10 * 60_000),
                AircraftWatchList.EMPTY, SurveillanceAircraftRules.Toggles.ALL, true)
        }
        assertTrue(out.isEmpty())
    }

    @Test
    fun `an orbit is judged whatever the difference between the phone clock and satellite time`() {
        val sec = 1_000_000_000L
        // A fix taken two seconds ago, on phones whose clock is off by any amount
        for (offBy in listOf(-3_600_000L, -5_000L, 0L, 5_000L, 3_600_000L)) {
            val rules = SurveillanceAircraftRules()
            val out = OrbitTestData.orbit(300.0, 0.0, 1000.0, durationS = 360).flatMap { s ->
                val now = s.timeMs + offBy
                val elapsed = s.timeMs * 1_000_000L
                val fixAt = PhoneFix.wallTimeOfFix(now, elapsed, elapsed - 2 * sec)
                assertEquals(now - 2_000, fixAt)
                rules.evaluate(snapshot(now, aircraft(s)), phone.copy(wallMs = fixAt),
                    AircraftWatchList.EMPTY, SurveillanceAircraftRules.Toggles.ALL, true)
            }
            assertEquals("clock off by $offBy ms", DetectionMethod.ADSB_ORBIT, out.first().detection.detectionMethod)
        }
        // What the satellite time of the fix did on a phone two seconds behind: nothing judged
        val behind = SurveillanceAircraftRules()
        assertTrue(OrbitTestData.orbit(300.0, 0.0, 1000.0, durationS = 360).flatMap { s ->
            behind.evaluate(snapshot(s.timeMs, aircraft(s)), phone.copy(wallMs = s.timeMs + 2_000),
                AircraftWatchList.EMPTY, SurveillanceAircraftRules.Toggles.ALL, true)
        }.isEmpty())
    }

    @Test
    fun `straight pass on no list gives nothing`() {
        assertTrue(run(SurveillanceAircraftRules(), OrbitTestData.straight(-8000.0, 0.0, 70.0, 0.0, 240)).isEmpty())
    }

    @Test
    fun `listed aircraft is reported at once, and raised when it starts circling`() {
        val rules = SurveillanceAircraftRules()
        val out = run(rules, OrbitTestData.orbit(300.0, 0.0, 1000.0, durationS = 360), watchList(surveillance = false, "ABC123"))
        assertEquals(DetectionMethod.ADSB_WATCH_LIST, out.first().detection.detectionMethod)
        assertEquals(ThreatLevel.MEDIUM, out.first().detection.threatLevel)
        val raised = out.first { it.detection.detectionMethod == DetectionMethod.ADSB_WATCH_LIST_ORBIT }.detection
        assertEquals(ThreatLevel.HIGH, raised.threatLevel)
        val lines = MatchedPatterns.parse(raised.matchedPatterns)
        assertTrue(lines.toString(), lines.any { it.startsWith("On watch list \"Test list\"") })
        assertTrue(lines.toString(), lines.any { it.startsWith(SurveillanceAircraftScoring.ORBIT_HEADLINE) })
    }

    @Test
    fun `switched-off signals are not used`() {
        val off = SurveillanceAircraftRules.Toggles(watchList = false, orbit = false, emergencySquawk = false)
        assertTrue(run(SurveillanceAircraftRules(), OrbitTestData.orbit(300.0, 0.0, 1000.0, 360), watchList(true, "ABC123"),
            toggles = off, squawk = "7700").isEmpty())
        val listOnly = SurveillanceAircraftRules.Toggles(watchList = true, orbit = false, emergencySquawk = false)
        val out = run(SurveillanceAircraftRules(), OrbitTestData.orbit(300.0, 0.0, 1000.0, 360), watchList(true, "ABC123"), listOnly)
        assertTrue(out.all { it.detection.detectionMethod == DetectionMethod.ADSB_WATCH_LIST })
    }

    @Test
    fun `emergency squawk alone is INFO`() {
        val out = run(SurveillanceAircraftRules(), OrbitTestData.straight(-8000.0, 0.0, 70.0, 0.0, 60), squawk = "7700")
        assertEquals(ThreatLevel.INFO, out.first().detection.threatLevel)
        assertEquals(DetectionMethod.ADSB_EMERGENCY_SQUAWK, out.first().detection.detectionMethod)
    }

    @Test
    fun `with location storage off the row carries no aircraft position and no orbit distances`() {
        val out = run(SurveillanceAircraftRules(), OrbitTestData.orbit(300.0, 0.0, 1000.0, durationS = 360), storeLocation = false)
        val detection = out.first().detection
        val snapshot = AircraftSnapshot.fromRawData(detection.rawData)!!
        assertNull(snapshot.aircraftLatitude)
        assertNull(snapshot.orbitCentreDistanceM)
        assertNull(snapshot.orbitRadiusM)
        assertNotNull(snapshot.orbitLaps)
        assertTrue(detection.matchedPatterns!!.contains(SurveillanceAircraftScoring.DISTANCES_NOT_STORED))
    }

    @Test
    fun `stored row marks the aircraft for the map, and clear forgets it`() {
        val rules = SurveillanceAircraftRules()
        val track = OrbitTestData.orbit(300.0, 0.0, 1000.0, durationS = 360)
        val emission = run(rules, track, watchList(true, "ABC123")).first()
        rules.onStored(emission.icaoHex, emission.detection.copy(id = "row-1"))
        val marked = rules.mark(snapshot(track.last().timeMs, aircraft(track.last()), aircraft(track.last(), icao = "DEF456")))
        assertEquals("row-1", marked.aircraft[0].detectionId)
        assertEquals(ThreatLevel.HIGH, marked.aircraft[0].flaggedLevel)
        assertEquals("On your watch list", marked.aircraft[0].detectionHeadline)
        assertNull(marked.aircraft[1].detectionId)

        rules.clear()
        assertEquals(0, rules.trackedAircraft)
        assertNull(rules.mark(snapshot(track.last().timeMs, aircraft(track.last()))).aircraft[0].detectionId)
    }

    @Test
    fun `aircraft not heard for a while is forgotten`() {
        val rules = SurveillanceAircraftRules()
        val s = OrbitTestData.sample(0, 0.0, 0.0, true)
        rules.evaluate(snapshot(s.timeMs, aircraft(s)), phone, AircraftWatchList.EMPTY, SurveillanceAircraftRules.Toggles.ALL, true)
        assertEquals(1, rules.trackedAircraft)
        rules.evaluate(snapshot(s.timeMs + DetectionConstants.Adsb.STATE_MAX_IDLE_MS + 1), phone, AircraftWatchList.EMPTY,
            SurveillanceAircraftRules.Toggles.ALL, true)
        assertEquals(0, rules.trackedAircraft)
    }

    private val leRegistry = LeAircraftRegistry.parse(
        "# downloaded: 2026-12-17\nicao,n_number,registrant,make_model,aircraft_type,rule\nABC123,N1SP,NEW YORK STATE POLICE,BELL 407,Rotorcraft,STATE_POLICE\n"
            .reader().buffered()
    )

    @Test
    fun `an aircraft on the built-in law-enforcement list is MEDIUM at once, HIGH when it circles`() {
        val rules = SurveillanceAircraftRules()
        val out = OrbitTestData.orbit(300.0, 0.0, 1000.0, durationS = 360).flatMap { s ->
            rules.evaluate(snapshot(s.timeMs, aircraft(s)), phone.copy(wallMs = s.timeMs), AircraftWatchList.EMPTY,
                SurveillanceAircraftRules.Toggles.ALL, true, leRegistry)
        }
        assertEquals(DetectionMethod.ADSB_LE_REGISTRY, out.first().detection.detectionMethod)
        assertEquals(ThreatLevel.MEDIUM, out.first().detection.threatLevel)
        val raised = out.first { it.detection.detectionMethod == DetectionMethod.ADSB_LE_REGISTRY_ORBIT }.detection
        assertEquals(ThreatLevel.HIGH, raised.threatLevel)
        assertEquals("NEW YORK STATE POLICE", AircraftSnapshot.fromRawData(raised.rawData)!!.leRegistrant)
        // Its toggle off: only the orbit
        val off = SurveillanceAircraftRules.Toggles.ALL.copy(leRegistry = false)
        val other = SurveillanceAircraftRules()
        val plain = OrbitTestData.orbit(300.0, 0.0, 1000.0, durationS = 360).flatMap { s ->
            other.evaluate(snapshot(s.timeMs, aircraft(s)), phone.copy(wallMs = s.timeMs),
                AircraftWatchList.EMPTY, off, true, leRegistry)
        }
        assertTrue(plain.isNotEmpty())
        assertTrue(plain.all { it.detection.detectionMethod == DetectionMethod.ADSB_ORBIT })
    }

    @Test
    fun `speed passes next to the phone become a MEDIUM speed-enforcement row`() {
        val rules = SurveillanceAircraftRules()
        val track = SpeedTestData.racetrack(durationS = 900)
        val out = track.flatMap { s ->
            val a = aircraft(s).copy(altitudeFt = s.altitudeFt, groundSpeedKt = s.groundSpeedKt)
            rules.evaluate(snapshot(s.timeMs, a), phone.copy(wallMs = s.timeMs), AircraftWatchList.EMPTY,
                SurveillanceAircraftRules.Toggles.ALL, true)
        }
        val first = out.first().detection
        assertEquals(DetectionMethod.ADSB_SPEED_ENFORCEMENT, first.detectionMethod)
        assertEquals(ThreatLevel.MEDIUM, first.threatLevel)
        assertTrue(MatchedPatterns.parse(first.matchedPatterns).any { it.startsWith(SurveillanceAircraftScoring.SPEED_ENFORCEMENT_HEADLINE) })
        val off = SurveillanceAircraftRules.Toggles.ALL.copy(speedEnforcement = false)
        val second = SurveillanceAircraftRules()
        val none = track.flatMap { s ->
            val a = aircraft(s).copy(altitudeFt = s.altitudeFt, groundSpeedKt = s.groundSpeedKt)
            second.evaluate(snapshot(s.timeMs, a), phone.copy(wallMs = s.timeMs), AircraftWatchList.EMPTY, off, true)
        }
        assertTrue(none.isEmpty())
    }
}
