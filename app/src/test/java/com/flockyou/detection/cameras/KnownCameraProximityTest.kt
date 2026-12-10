package com.flockyou.detection.cameras

import com.flockyou.data.cameras.KnownCamera
import com.flockyou.data.cameras.KnownCameraGeo
import com.flockyou.data.cameras.KnownCameraHit
import com.flockyou.data.cameras.KnownCameraType
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectionUpsertPolicy
import com.flockyou.detection.cameras.KnownCameraProximityEngine.Fix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class KnownCameraProximityTest {

    private val minute = 60_000L

    /** ~111 m per 0.001 degree of latitude. */
    private fun camera(
        id: String,
        lat: Double,
        lon: Double = 0.0,
        type: KnownCameraType = KnownCameraType.ALPR,
        manufacturer: String? = null
    ) = KnownCamera(lat, lon, type, null, manufacturer, null, id)

    private fun queryOver(cameras: List<KnownCamera>) = { lat: Double, lon: Double, radius: Double ->
        cameras.map { KnownCameraHit(it, KnownCameraGeo.distanceMeters(lat, lon, it.latitude, it.longitude)) }
            .filter { it.distanceMeters <= radius }
            .sortedBy { it.distanceMeters }
    }

    private fun fix(lat: Double, time: Long, speed: Float? = null, bearing: Float? = null, lon: Double = 0.0) =
        Fix(lat, lon, speed, bearing, time)

    // ==================== Proximity and cooldown ====================

    @Test
    fun `alerts once when a camera comes into range`() {
        val engine = KnownCameraProximityEngine()
        val query = queryOver(listOf(camera("a", 10.0010)))

        assertNull("500 m away", engine.onFix(fix(9.9965, 0), 150.0, false, query))
        val alert = engine.onFix(fix(10.0000, 1 * minute), 150.0, false, query)
        assertNotNull(alert)
        assertEquals("a", alert!!.nearest.camera.sourceId)
        assertEquals(111.0, alert.nearest.distanceMeters, 2.0)
        assertEquals(1, alert.totalInRange)
    }

    @Test
    fun `staying next to a camera never alerts again`() {
        val engine = KnownCameraProximityEngine()
        val query = queryOver(listOf(camera("a", 10.0005)))

        assertNotNull(engine.onFix(fix(10.0, 0), 150.0, false, query))
        // Parked for three hours, a fix every 5 minutes: far longer than the cooldown
        for (i in 1..36) {
            assertNull("fix $i", engine.onFix(fix(10.0, i * 5 * minute), 150.0, false, query))
        }
    }

    @Test
    fun `passing the same camera again alerts only after the cooldown`() {
        val engine = KnownCameraProximityEngine(cooldownMs = 30 * minute)
        val query = queryOver(listOf(camera("a", 10.0005)))

        assertNotNull(engine.onFix(fix(10.0, 0), 150.0, false, query))
        assertNull(engine.onFix(fix(10.1, 2 * minute), 150.0, false, query)) // left
        assertNull("back after 10 min", engine.onFix(fix(10.0, 10 * minute), 150.0, false, query))
        assertNull(engine.onFix(fix(10.1, 12 * minute), 150.0, false, query)) // left again
        // The cooldown runs from the last time it was in range (minute 10)
        assertNull("29 min after last seen", engine.onFix(fix(10.0, 39 * minute), 150.0, false, query))
        assertNull(engine.onFix(fix(10.1, 41 * minute), 150.0, false, query))
        assertNotNull("31 min after last seen", engine.onFix(fix(10.0, 70 * minute + 1), 150.0, false, query))
    }

    @Test
    fun `cameras in range together are one alert`() {
        val engine = KnownCameraProximityEngine()
        val query = queryOver(listOf(camera("a", 10.0003), camera("b", 10.0006), camera("c", 10.0009)))

        val alert = engine.onFix(fix(10.0, 0), 150.0, false, query)!!
        assertEquals(3, alert.newCameras.size)
        assertEquals("a", alert.nearest.camera.sourceId)
        assertEquals(listOf("a", "b", "c"), alert.newCameras.map { it.camera.sourceId })
        assertNull(engine.onFix(fix(10.0, 2 * minute), 150.0, false, query))
    }

    @Test
    fun `dense area does not alert more often than the minimum interval`() {
        val engine = KnownCameraProximityEngine(minAlertIntervalMs = minute)
        // A camera every ~55 m along a street, walked at one fix every 15 s
        val cameras = (0 until 40).map { camera("c$it", 10.0 + it * 0.0005) }
        val query = queryOver(cameras)

        var alerts = 0
        val reported = HashSet<String>()
        for (step in 0 until 80) {
            val alert = engine.onFix(fix(10.0 + step * 0.00025, step * 15_000L), 100.0, false, query)
            if (alert != null) {
                alerts++
                alert.newCameras.forEach { assertTrue("reported twice: ${it.camera.sourceId}", reported.add(it.camera.sourceId!!)) }
            }
        }
        // 80 fixes over 20 minutes: at most one alert per minute
        assertTrue("alerts = $alerts", alerts in 2..20)
        // Cameras held back by the interval were reported with a later alert, not dropped
        assertTrue("reported ${reported.size}", reported.size >= 35)
    }

    @Test
    fun `generic cameras alert only when asked for`() {
        val query = queryOver(listOf(camera("cctv", 10.0005, type = KnownCameraType.SURVEILLANCE)))
        assertNull(KnownCameraProximityEngine().onFix(fix(10.0, 0), 150.0, false, query))
        assertNotNull(KnownCameraProximityEngine().onFix(fix(10.0, 0), 150.0, true, query))
    }

    @Test
    fun `nothing in the dataset means no alert`() {
        assertNull(KnownCameraProximityEngine().onFix(fix(10.0, 0), 150.0, true, queryOver(emptyList())))
    }

    // ==================== Speed-aware look-ahead ====================

    @Test
    fun `look-ahead grows with speed and is capped`() {
        val engine = KnownCameraProximityEngine(lookAheadSeconds = 30.0, maxLookAheadMeters = 1000.0)
        assertEquals(0.0, engine.lookAheadMeters(fix(0.0, 0)), 0.0)
        assertEquals("walking", 0.0, engine.lookAheadMeters(fix(0.0, 0, speed = 1.4f, bearing = 0f)), 0.0)
        assertEquals("no heading", 0.0, engine.lookAheadMeters(fix(0.0, 0, speed = 20f)), 0.0)
        assertEquals(600.0, engine.lookAheadMeters(fix(0.0, 0, speed = 20f, bearing = 0f)), 0.01)
        assertEquals(1000.0, engine.lookAheadMeters(fix(0.0, 0, speed = 40f, bearing = 0f)), 0.01)
    }

    @Test
    fun `driving towards a camera alerts before reaching the radius`() {
        val ahead = camera("ahead", 10.0045) // ~500 m north
        val query = queryOver(listOf(ahead))

        // Heading north at 20 m/s: 600 m look-ahead
        assertNotNull(KnownCameraProximityEngine().onFix(fix(10.0, 0, speed = 20f, bearing = 0f), 150.0, false, query))
        // Same speed heading south: the camera is behind
        assertNull(KnownCameraProximityEngine().onFix(fix(10.0, 0, speed = 20f, bearing = 180f), 150.0, false, query))
        // Heading east: off to the side
        assertNull(KnownCameraProximityEngine().onFix(fix(10.0, 0, speed = 20f, bearing = 90f), 150.0, false, query))
        // Standing still: outside the plain radius
        assertNull(KnownCameraProximityEngine().onFix(fix(10.0, 0), 150.0, false, query))
    }

    @Test
    fun `a camera inside the radius alerts whatever the heading`() {
        val query = queryOver(listOf(camera("behind", 9.9995)))
        assertNotNull(KnownCameraProximityEngine().onFix(fix(10.0, 0, speed = 20f, bearing = 0f), 150.0, false, query))
    }

    // ==================== Advisory detection ====================

    private fun alertFor(vararg cameras: KnownCamera): KnownCameraProximityEngine.Alert =
        KnownCameraProximityEngine().onFix(fix(10.0, 0), 150.0, true, queryOver(cameras.toList()))!!

    @Test
    fun `advisory is an INFO detection that correlation rules ignore`() {
        val alert = alertFor(camera("node/1", 10.0005, manufacturer = "Flock Safety"))
        val d = KnownCameraAdvisory.toDetection(alert, 150.0, 10.0, 0.0, 5_000L, "node/1", storeLocation = true)

        assertEquals(ThreatLevel.INFO, d.threatLevel)
        assertTrue(d.threatLevel.severity < ThreatLevel.LOW.severity)
        assertEquals(DetectionMethod.KNOWN_CAMERA_LOCATION, d.detectionMethod)
        assertEquals(DeviceType.FLOCK_SAFETY_CAMERA, d.deviceType)
        assertEquals("Known ALPR nearby", d.deviceName)
        assertEquals(10.0005, d.latitude!!, 1e-9)
        assertNull(d.macAddress)
        assertNull(d.ssid)
        assertTrue(d.matchedPatterns!!.contains(KnownCameraAdvisory.MARKER))
        assertTrue(d.manufacturer!!.contains("node/1"))
        assertNotNull("kept out of the analysis queue", d.analyzedAt)
        assertTrue(KnownCameraAdvisory.isAdvisory(d))
        assertFalse(KnownCameraCorroboration.isCandidate(d))
    }

    @Test
    fun `advisory hides the place when locations are not stored`() {
        val alert = alertFor(camera("node/123456", 10.0005))
        val d = KnownCameraAdvisory.toDetection(alert, 150.0, 10.0, 0.0, 5_000L, "9f3a", storeLocation = false)
        assertNull(d.latitude)
        assertNull(d.longitude)
        assertFalse(d.manufacturer!!.contains("123456"))
        assertFalse(d.matchedPatterns!!.contains("123456"))
    }

    @Test
    fun `advisories for different cameras do not share a dedupe composite`() {
        val a = KnownCameraAdvisory.toDetection(alertFor(camera("a", 10.0005)), 150.0, 10.0, 0.0, 1L, "a", true)
        val b = KnownCameraAdvisory.toDetection(alertFor(camera("b", 10.0006)), 150.0, 10.0, 0.0, 2L, "b", true)
        assertEquals(a.deviceType, b.deviceType)
        assertNotEquals(a.manufacturer, b.manufacturer)
    }

    @Test
    fun `advisory titles and device types`() {
        assertEquals(DeviceType.LICENSE_PLATE_READER, KnownCameraAdvisory.deviceTypeFor(camera("a", 1.0)))
        assertEquals(
            DeviceType.CCTV_CAMERA,
            KnownCameraAdvisory.deviceTypeFor(camera("a", 1.0, type = KnownCameraType.SURVEILLANCE))
        )
        val three = alertFor(camera("a", 10.0003), camera("b", 10.0006), camera("c", 10.0009))
        assertEquals("3 known ALPRs nearby", KnownCameraAdvisory.title(three, 150.0))
        assertTrue(KnownCameraAdvisory.summary(three, 10.0, 0.0).endsWith("+2 more"))

        val mixed = alertFor(camera("a", 10.0003), camera("b", 10.0006, type = KnownCameraType.SURVEILLANCE))
        assertEquals("2 known cameras nearby", KnownCameraAdvisory.title(mixed, 150.0))

        val ahead = KnownCameraProximityEngine().onFix(
            fix(10.0, 0, speed = 20f, bearing = 0f), 150.0, false, queryOver(listOf(camera("x", 10.0045)))
        )!!
        assertEquals("Known ALPR ahead", KnownCameraAdvisory.title(ahead, 150.0))
        assertTrue(KnownCameraAdvisory.summary(ahead, 10.0, 0.0).contains(" m N"))
    }

    @Test
    fun `dataset text cannot break the stored pattern list`() {
        val alert = alertFor(camera("a", 10.0005, manufacturer = "Evil \"Corp\", [Inc]"))
        val d = KnownCameraAdvisory.toDetection(alert, 150.0, 10.0, 0.0, 1L, "a", true)
        val inner = d.matchedPatterns!!.removePrefix("[\"").removeSuffix("\"]")
        // Items are separated by "," only
        inner.split("\",\"").forEach { item ->
            assertFalse(item, item.contains('"'))
            assertFalse(item, item.contains(','))
        }
    }

    // ==================== Corroboration ====================

    private fun liveFlock(score: Int = 60, level: ThreatLevel = ThreatLevel.MEDIUM, patterns: String? = "[\"Flock SSID\"]") =
        Detection(
            protocol = DetectionProtocol.WIFI,
            detectionMethod = DetectionMethod.SSID_PATTERN,
            deviceType = DeviceType.FLOCK_SAFETY_CAMERA,
            ssid = "Flock-1234",
            rssi = -60,
            signalStrength = SignalStrength.GOOD,
            latitude = 10.0,
            longitude = 0.0,
            threatLevel = level,
            threatScore = score,
            matchedPatterns = patterns
        )

    private val hit = KnownCameraHit(camera("node/77", 10.0003, manufacturer = "Flock Safety"), 33.4)

    @Test
    fun `only located live ALPR detections are candidates`() {
        assertTrue(KnownCameraCorroboration.isCandidate(liveFlock()))
        assertTrue(KnownCameraCorroboration.isCandidate(liveFlock().copy(deviceType = DeviceType.LICENSE_PLATE_READER)))
        assertFalse(KnownCameraCorroboration.isCandidate(liveFlock().copy(latitude = null)))
        assertFalse(KnownCameraCorroboration.isCandidate(liveFlock().copy(deviceType = DeviceType.AIRTAG)))
        assertFalse(KnownCameraCorroboration.isCandidate(liveFlock().copy(deviceType = DeviceType.RING_DOORBELL)))
    }

    @Test
    fun `a match annotates the detection and raises the score`() {
        val before = liveFlock(score = 60, level = ThreatLevel.MEDIUM)
        val after = KnownCameraCorroboration.apply(before, hit, includeIdentity = true)

        assertEquals(72, after.threatScore) // 60 x 1.2
        assertEquals(ThreatLevel.HIGH, after.threatLevel) // crossed the 70 boundary
        assertTrue(after.matchedPatterns!!.startsWith("[\"Flock SSID\",\""))
        assertTrue(after.matchedPatterns!!.endsWith("\"]"))
        assertTrue(after.matchedPatterns!!.contains(KnownCameraCorroboration.MARKER))
        assertTrue(after.matchedPatterns!!.contains("node/77"))
        assertTrue(after.matchedPatterns!!.contains("33 m away"))
        // Everything else is untouched
        assertEquals(before.copy(threatScore = 72, threatLevel = ThreatLevel.HIGH, matchedPatterns = after.matchedPatterns), after)
    }

    @Test
    fun `corroboration never lowers and never reaches critical`() {
        // Level already above what the score implies: kept
        val high = KnownCameraCorroboration.apply(liveFlock(score = 40, level = ThreatLevel.HIGH), hit, true)
        assertEquals(ThreatLevel.HIGH, high.threatLevel)
        assertEquals(48, high.threatScore)

        // 80 -> 96 crosses the CRITICAL boundary, but a mapped camera must not trigger the popup
        val capped = KnownCameraCorroboration.apply(liveFlock(score = 80, level = ThreatLevel.HIGH), hit, true)
        assertEquals(96, capped.threatScore)
        assertEquals(ThreatLevel.HIGH, capped.threatLevel)

        // Already critical stays critical; the score is capped at 100
        val critical = KnownCameraCorroboration.apply(liveFlock(score = 95, level = ThreatLevel.CRITICAL), hit, true)
        assertEquals(ThreatLevel.CRITICAL, critical.threatLevel)
        assertEquals(100, critical.threatScore)

        // No boundary crossed: level unchanged
        val low = KnownCameraCorroboration.apply(liveFlock(score = 30, level = ThreatLevel.LOW), hit, true)
        assertEquals(36, low.threatScore)
        assertEquals(ThreatLevel.LOW, low.threatLevel)
    }

    @Test
    fun `corroboration is applied once`() {
        val once = KnownCameraCorroboration.apply(liveFlock(), hit, true)
        assertFalse(KnownCameraCorroboration.isCandidate(once))
        assertSame(once, KnownCameraCorroboration.apply(once, hit, true))
    }

    @Test
    fun `annotation leaves out the place when locations are not stored`() {
        val after = KnownCameraCorroboration.apply(liveFlock(), hit, includeIdentity = false)
        assertTrue(after.matchedPatterns!!.contains(KnownCameraCorroboration.MARKER))
        assertFalse(after.matchedPatterns!!.contains("node/77"))
        assertFalse(after.matchedPatterns!!.contains("m away"))
    }

    @Test
    fun `annotation works for empty, non-json and merged pattern strings`() {
        assertEquals("[\"note\"]", KnownCameraCorroboration.appendPattern(null, "note"))
        assertEquals("[\"note\"]", KnownCameraCorroboration.appendPattern("[]", "note"))
        assertEquals("[\"a\",\"note\"]", KnownCameraCorroboration.appendPattern("[\"a\"]", "note"))
        assertEquals("free text; note", KnownCameraCorroboration.appendPattern("free text", "note"))

        // The annotation survives the repository's pattern merge on a later, more serious sighting
        val annotated = KnownCameraCorroboration.apply(liveFlock(), hit, true).matchedPatterns
        val merged = DetectionUpsertPolicy.mergeMatchedPatterns(annotated, "[\"Deauth burst\"]")!!
        assertTrue(merged.contains(KnownCameraCorroboration.MARKER))
        assertTrue(merged.contains("Deauth burst"))
        assertEquals(3, merged.removePrefix("[").removeSuffix("]").split(",").size)
    }
}
