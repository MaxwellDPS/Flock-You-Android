package com.flockyou.detection.tpms

import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectionUpsertPolicy
import com.flockyou.data.repository.DetectionDeduplicator
import com.flockyou.detection.ImpactFactors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TpmsEngineTest {

    private val t0 = 1_700_000_000_000L
    private val min = 60_000L

    private fun sighting(id: String, minutes: Long, meters: Int) = TpmsSighting(
        sensorId = id,
        protocol = "Schrader GG4",
        pressureKpa = 230.0,
        temperatureC = 20.0,
        frequencyHz = 433_920_000L,
        rssi = -70,
        timestamp = t0 + minutes * min,
        latitude = 52.0 + meters / 111_320.0,
        longitude = 13.0
    )

    /**
     * An engine whose user has been driving for half an hour, with a position fix every
     * minute as in the app (the monitor polls every 30 s). [see] keeps the fixes coming up
     * to each sighting, so no trip starts at a sighting unless a test arranges it.
     */
    private class Drive(val engine: TpmsEngine, private val t0: Long, startMinute: Long = -30, startMeters: Int = -15_000) {
        private var minute = startMinute
        private var meters = startMeters.toDouble()

        init {
            engine.onLocation(t0 + minute * 60_000L, lat(meters), 13.0)
        }

        private fun lat(m: Double) = 52.0 + m / 111_320.0

        fun driveTo(toMinute: Long, toMeters: Int) {
            val steps = (toMinute - minute).toInt()
            val from = meters
            for (i in 1..steps) {
                meters = from + (toMeters - from) * i / steps
                engine.onLocation(t0 + (minute + i) * 60_000L, lat(meters), 13.0)
            }
            minute = maxOf(minute, toMinute)
            meters = toMeters.toDouble()
        }
    }

    private fun TpmsEngine.driving() = Drive(this, t0)

    private fun Drive.see(id: String, minutes: Long, meters: Int): TpmsEvent? {
        driveTo(minutes, meters)
        return engine.onSighting(sighting(id, minutes, meters))
    }

    @Test
    fun `passing cars are reported once each and never as following`() {
        val e = TpmsEngine()
        val first = e.onSighting(sighting("B0000001", 0, 0))
        assertTrue(first is TpmsEvent.Passing)
        assertNull(e.onSighting(sighting("B0000001", 1, 200)))
        assertTrue(e.onSighting(sighting("B0000002", 2, 900)) is TpmsEvent.Passing)
        assertEquals(2, e.sensorCount)
    }

    @Test
    fun `foreign sensor at three places raises following once and again only when evidence grows`() {
        val d = TpmsEngine().driving()
        assertTrue(d.see("F0000001", 0, 0) is TpmsEvent.Passing)
        assertNull(d.see("F0000001", 7, 4_000))
        val ev = d.see("F0000001", 15, 9_000)
        assertTrue(ev is TpmsEvent.Following)
        assertFalse((ev as TpmsEvent.Following).assessment.ownVehicleCandidate)
        assertEquals(ThreatLevel.MEDIUM, ev.assessment.threatLevel)
        // Same place again: nothing new
        assertNull(d.see("F0000001", 16, 9_100))
        // Re-encounter elsewhere: escalates
        val again = d.see("F0000001", 90, 40_000)
        assertEquals(ThreatLevel.HIGH, (again as TpmsEvent.Following).assessment.threatLevel)
        assertEquals(TpmsOwnership.FOREIGN, d.engine.ownership("F0000001"))
    }

    @Test
    fun `own sensors are recorded but never reported`() {
        val e = TpmsEngine()
        e.setOwnership(manual = setOf("AA000001"), learned = setOf("AA000002"), rejected = emptySet())
        for (id in listOf("AA000001", "AA000002")) {
            assertNull(e.onSighting(sighting(id, 0, 0)))
            assertNull(e.onSighting(sighting(id, 7, 4_000)))
            assertNull(e.onSighting(sighting(id, 15, 9_000)))
            assertNull(e.onSighting(sighting(id, 90, 20_000)))
        }
        assertEquals(TpmsOwnership.OWN_MANUAL, e.ownership("AA000001"))
        assertEquals(TpmsOwnership.OWN_LEARNED, e.ownership("AA000002"))
        assertEquals(4, e.snapshot().first { it.record.sensorId == "AA000001" }.record.sightingCount)
    }

    @Test
    fun `sensor heard at the trip start is held at low until the baseline is complete`() {
        // Parked at the origin, then driving: the sensor is heard right as the trip starts
        val d = Drive(TpmsEngine(), t0, startMinute = -30, startMeters = 0)
        d.driveTo(-1, 0)
        d.see("AA000001", 1, 400)
        d.see("AA000001", 7, 4_000)
        val ev = d.see("AA000001", 15, 9_000) as TpmsEvent.Following
        assertTrue(ev.assessment.ownVehicleCandidate)
        assertEquals(ThreatLevel.LOW, ev.assessment.threatLevel)
        assertEquals(TpmsOwnership.CANDIDATE, d.engine.ownership("AA000001"))

        // The user marks four other sensors as the own vehicle: no more benefit of the doubt
        d.engine.setOwnership(setOf("0000000A", "0000000B", "0000000C", "0000000D"), emptySet(), emptySet())
        val after = d.see("AA000001", 21, 14_000) as TpmsEvent.Following
        assertFalse(after.assessment.ownVehicleCandidate)
        assertEquals(ThreatLevel.MEDIUM, after.assessment.threatLevel)
    }

    @Test
    fun `benefit of the doubt ends after the first trips`() {
        val config = TpmsConfig(candidateGraceTrips = 0)
        val d = Drive(TpmsEngine(config), t0, startMinute = -30, startMeters = 0)
        d.driveTo(-1, 0)
        d.see("AA000001", 1, 400)
        d.see("AA000001", 7, 4_000)
        val ev = d.see("AA000001", 15, 9_000) as TpmsEvent.Following
        assertFalse(ev.assessment.ownVehicleCandidate)
        assertEquals(ThreatLevel.MEDIUM, ev.assessment.threatLevel)
    }

    @Test
    fun `rejected sensor gets no benefit of the doubt`() {
        val d = Drive(TpmsEngine(), t0, startMinute = -30, startMeters = 0)
        d.engine.setOwnership(emptySet(), emptySet(), rejected = setOf("AA000001"))
        d.driveTo(-1, 0)
        d.see("AA000001", 1, 400)
        d.see("AA000001", 7, 4_000)
        val ev = d.see("AA000001", 15, 9_000) as TpmsEvent.Following
        assertFalse(ev.assessment.ownVehicleCandidate)
        assertEquals(ThreatLevel.MEDIUM, ev.assessment.threatLevel)
    }

    /** Three trips on three days, alternating between two start places 30 km apart. */
    private fun threeTripStarts(e: TpmsEngine, id: String): Set<String>? {
        var learned: Set<String>? = null
        for (trip in 0L..2L) {
            val base = if (trip % 2 == 0L) 0 else 30_000
            val start = trip * 24 * 60
            val d = Drive(e, t0, startMinute = start - 30, startMeters = base)   // parked
            d.driveTo(start - 1, base)
            val events = listOf(d.see(id, start + 1, base + 400), d.see(id, start + 3, base + 1_500))
            events.filterIsInstance<TpmsEvent.Learned>().firstOrNull()?.let { learned = it.sensorIds }
        }
        return learned
    }

    @Test
    fun `own sensors are learned from trip starts and then silent`() {
        val e = TpmsEngine()
        assertEquals(setOf("AA000001"), threeTripStarts(e, "AA000001"))
        assertEquals(TpmsOwnership.OWN_LEARNED, e.ownership("AA000001"))
        assertNull(e.onSighting(sighting("AA000001", 4 * 24 * 60, 60_000)))
    }

    @Test
    fun `nothing is learned after the learning period`() {
        val e = TpmsEngine(TpmsConfig(autoLearnTrips = 0))
        assertNull(threeTripStarts(e, "AA000001"))
        assertNotEquals(TpmsOwnership.OWN_LEARNED, e.ownership("AA000001"))
    }

    @Test
    fun `state round trip keeps following evidence`() {
        val d = TpmsEngine().driving()
        d.see("F0000001", 0, 0)
        d.see("F0000001", 7, 4_000)
        val restored = TpmsEngine().also { it.importState(d.engine.exportState()) }
        assertTrue(restored.onSighting(sighting("F0000001", 15, 9_000)) is TpmsEvent.Following)
    }

    @Test
    fun `sanitize repairs state with missing fields`() {
        val json = """{"records":[{"sensorId":"F0000001","sightingCount":0,"lastSeen":5},{"protocol":"x"}],"baseline":{"stats":{"A":{"tripStartHits":2}}}}"""
        val raw = com.google.gson.Gson().fromJson(json, TpmsEngineState::class.java)
        val state = TpmsStateStore.sanitize(raw)!!
        assertEquals(1, state.records.size)
        assertEquals("TPMS", state.records[0].protocol)
        assertEquals(1, state.records[0].sightingCount)
        assertTrue(state.records[0].places.isEmpty())
        assertEquals(2, state.baseline.stats["A"]!!.tripStartHits)
        assertTrue(state.baseline.stats["A"]!!.startPlaces.isEmpty())
        TpmsEngine().importState(state)
    }

    @Test
    fun `prune drops expired foreign sensors and keeps own ones`() {
        val e = TpmsEngine()
        e.setOwnership(setOf("AA000001"), emptySet(), emptySet())
        e.onSighting(sighting("AA000001", 0, 0))
        e.onSighting(sighting("B0000001", 0, 0))
        e.prune(t0 + 15L * 24 * 60 * min)
        assertEquals(listOf("AA000001"), e.snapshot().map { it.record.sensorId })
    }

    @Test
    fun `sensor cap evicts the least recently seen`() {
        val e = TpmsEngine(TpmsConfig(maxSensors = 3))
        for (i in 1..5) e.onSighting(sighting("B000000$i", i.toLong(), i * 1_000))
        assertEquals(setOf("B0000003", "B0000004", "B0000005"), e.snapshot().map { it.record.sensorId }.toSet())
    }

    // ---- detection rows ----

    private fun followingEvent(id: String): TpmsEvent.Following {
        val d = TpmsEngine().driving()
        d.see(id, 0, 0)
        d.see(id, 7, 4_000)
        return d.see(id, 15, 9_000) as TpmsEvent.Following
    }

    @Test
    fun `following detection row`() {
        val ev = followingEvent("F0000001")
        val d = TpmsDetectionFactory.following(ev.record, ev.assessment, 52.08, 13.0)
        assertEquals(DetectionProtocol.RF, d.protocol)
        assertEquals(DetectionMethod.RF_TPMS_FOLLOWING, d.detectionMethod)
        assertEquals(DeviceType.VEHICLE_TPMS, d.deviceType)
        assertEquals(ThreatLevel.MEDIUM, d.threatLevel)
        assertEquals(50, d.threatScore)
        assertEquals(3, d.seenCount)
        assertTrue(d.deviceName!!.contains("F0000001"))
        assertFalse(DetectionUpsertPolicy.isTestMode(d))
        assertTrue(DetectionUpsertPolicy.isTestMode(TpmsDetectionFactory.following(ev.record, ev.assessment, null, null, testMode = true)))
    }

    @Test
    fun `passing row is one info row per day without position`() {
        val e = TpmsEngine()
        val a = TpmsDetectionFactory.passing((e.onSighting(sighting("B0000001", 0, 0)) as TpmsEvent.Passing).record)
        val b = TpmsDetectionFactory.passing((e.onSighting(sighting("B0000002", 30, 9_000)) as TpmsEvent.Passing).record)
        assertEquals(a.macAddress, b.macAddress)
        assertEquals(ThreatLevel.INFO, a.threatLevel)
        assertNull(a.latitude)
        val nextDay = TpmsDetectionFactory.passing(
            (e.onSighting(sighting("B0000003", 24 * 60 + 30, 0)) as TpmsEvent.Passing).record
        )
        assertNotEquals(a.macAddress, nextDay.macAddress)
    }

    @Test
    fun `rows of different sensors are never merged by the repository fallback keys`() {
        val dedup = DetectionDeduplicator()
        // Same first hex digits: the row keys must still differ
        val a = followingEvent("F0000001").let { TpmsDetectionFactory.following(it.record, it.assessment, null, null) }
        val b = followingEvent("F0000002").let { TpmsDetectionFactory.following(it.record, it.assessment, null, null) }
        val passing = TpmsDetectionFactory.passing(followingEvent("F0000001").record)
        val learned = TpmsDetectionFactory.learned("F0000001", t0)
        val keys = listOf(a, b, passing, learned).map { it.macAddress }
        assertEquals(4, keys.toSet().size)
        // The repository's fallback: candidates pass canFuzzyMerge before findMatch sees them
        fun fallback(row: Detection, others: List<Detection>) =
            dedup.findMatch(row, others.filter { DetectionUpsertPolicy.canFuzzyMerge(row, it) })
        assertNull(fallback(b, listOf(a, passing, learned)))
        assertNull(fallback(passing, listOf(a, b, learned)))
    }

    @Test
    fun `impact factor is the tracker tier`() {
        assertEquals(1.5, ImpactFactors.get(DeviceType.VEHICLE_TPMS), 0.0)
        assertEquals(ImpactFactors.get(DeviceType.SURVEILLANCE_VAN), ImpactFactors.get(DeviceType.VEHICLE_TPMS), 0.0)
    }

    @Test
    fun `analysis text carries the evidence and the limits`() {
        val ev = followingEvent("F0000001")
        val a = TpmsDetectionFactory.analysis(ev.record, ev.assessment)
        val text = a.toPromptSection()
        assertTrue(text.contains("F0000001"))
        assertTrue(text.contains("Distinct places"))
        assertTrue(text.contains("LIMITS"))
        assertTrue(a.toCompactSection().startsWith("TPMS:id=F0000001,seen=3x3loc"))
    }
}
