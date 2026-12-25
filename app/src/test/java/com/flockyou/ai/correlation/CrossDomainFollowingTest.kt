package com.flockyou.ai.correlation

import android.util.Log
import com.flockyou.ai.LlmEngineManager
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.framework.TrackerFollowingLedger
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Following Pattern card: one place count shared with the tracker row (ledger), the shared
 * place rule for other devices, one card per device, no card for the user's own device.
 */
class CrossDomainFollowingTest {

    private val ledger = TrackerFollowingLedger()
    private lateinit var analyzer: CrossDomainAnalyzer
    private val min = 60_000L

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        analyzer = CrossDomainAnalyzer(mockk<LlmEngineManager>(relaxed = true), ledger)
        analyzer.updateConfig(CorrelationConfig(enableLlmEnhancement = false))
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun row(id: String, mac: String, type: DeviceType) = Detection(
        id = id,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = type,
        macAddress = mac,
        rssi = -60,
        signalStrength = SignalStrength.GOOD,
        threatLevel = ThreatLevel.MEDIUM
    )

    private suspend fun following() = analyzer.analyzeCorrelations(emptyList(), timeWindowMs = 10 * min)
        .correlatedThreats.filter { it.correlationType == CorrelationType.FOLLOWING_PATTERN }

    @Test
    fun `tracker card shows the ledger count, the same number as the tracker row`() = runTest {
        val now = System.currentTimeMillis()
        val mac = "D7:00:00:00:00:0A"
        val tile = row("tile", mac, DeviceType.TILE_TRACKER)
        // A drive: a sighting every 30 s for 40 minutes, ~200 m apart (test-drive shape:
        // the card said 18 places while the row said 5)
        for (i in 0 until 80) {
            val t = now - 40 * min + i * 30_000L
            val lat = 10.0 + i * 0.002
            ledger.record(mac, "TILE_TRACKER", "tile", -70, lat, 20.0, t)
            analyzer.recordSighting(tile, tile.copy(latitude = lat, longitude = 20.0, timestamp = t))
        }
        val expected = ledger.summary(mac)!!.distinctPlaces
        val cards = following()
        assertEquals(1, cards.size)
        assertEquals(expected, cards.single().metadata?.locationCount)
        // 40 minutes with the 5-minute spacing: at most 8 places, never one per sighting
        assertTrue(expected in 3..8)
    }

    @Test
    fun `driving past a device for a few minutes is not a following pattern`() = runTest {
        val now = System.currentTimeMillis()
        val device = row("cam", "00:11:22:00:00:01", DeviceType.BODY_CAMERA)
        for (i in 0 until 8) {
            val t = now - 4 * min + i * 30_000L
            analyzer.recordSighting(device, device.copy(latitude = 10.0 + i * 0.003, longitude = 20.0, timestamp = t))
        }
        assertTrue(following().isEmpty())
    }

    @Test
    fun `a device travelling with the user to three places is still reported`() = runTest {
        // The threat the rule was written for, at its old level (3 places)
        val now = System.currentTimeMillis()
        val device = row("cam", "00:11:22:00:00:01", DeviceType.BODY_CAMERA)
        listOf(20 * min, 12 * min, 2 * min).forEachIndexed { i, ago ->
            analyzer.recordSighting(device, device.copy(latitude = 10.0 + i * 0.01, longitude = 20.0, timestamp = now - ago))
        }
        val cards = following()
        assertEquals(1, cards.size)
        assertEquals(3, cards.single().metadata?.locationCount)
    }

    @Test
    fun `rows of one tracker's linked addresses give one card`() = runTest {
        val now = System.currentTimeMillis()
        val a = "C1:00:00:00:00:01"
        val b = "D2:00:00:00:00:02"
        // Place 0 and 1 under the first address, rotation, place 2 under the second
        ledger.record(a, "AIRTAG", "f", -60, 10.00, 20.0, now - 26 * min)
        ledger.record(a, "AIRTAG", "f", -60, 10.01, 20.0, now - 18 * min)
        ledger.record(b, "AIRTAG", "f", -61, 10.01, 20.0, now - 18 * min + 30_000)
        ledger.record(b, "AIRTAG", "f", -60, 10.02, 20.0, now - 8 * min)
        // The link (made at the sighting above) has held for the probation time
        ledger.record(b, "AIRTAG", "f", -60, 10.02, 20.0, now - 2 * min)
        assertEquals(ledger.deviceKeyFor(a), ledger.deviceKeyFor(b))
        val rowA = row("row-a", a, DeviceType.AIRTAG)
        val rowB = row("row-b", b, DeviceType.AIRTAG)
        analyzer.recordSighting(rowA, rowA.copy(latitude = 10.01, longitude = 20.0, timestamp = now - 3 * min))
        analyzer.recordSighting(rowB, rowB.copy(latitude = 10.02, longitude = 20.0, timestamp = now - 2 * min))

        val cards = following()
        assertEquals(1, cards.size)
        assertEquals(3, cards.single().metadata?.locationCount)
    }

    @Test
    fun `the user's own device raises no following card`() = runTest {
        val now = System.currentTimeMillis()
        val device = row("own", "00:11:22:00:00:02", DeviceType.BODY_CAMERA)
        listOf(20 * min, 12 * min, 2 * min).forEachIndexed { i, ago ->
            analyzer.recordSighting(
                device, device.copy(latitude = 10.0 + i * 0.01, longitude = 20.0, timestamp = now - ago),
                isOwnDevice = true
            )
        }
        assertTrue(following().isEmpty())
    }

    // ---- What a pattern may be built from ----

    /** Two rows that make a CRITICAL coordinated pattern: a cellular and a WiFi finding at one place. */
    private fun coordinatedPair(): List<Detection> {
        val now = System.currentTimeMillis()
        fun finding(id: String, protocol: DetectionProtocol, type: DeviceType, method: DetectionMethod) = Detection(
            id = id, protocol = protocol, detectionMethod = method, deviceType = type, macAddress = "row-$id",
            rssi = -60, signalStrength = SignalStrength.GOOD, threatLevel = ThreatLevel.HIGH,
            latitude = 10.0, longitude = 20.0, timestamp = now - 30_000, lastSeenTimestamp = now - 30_000
        )
        return listOf(
            finding("cell", DetectionProtocol.CELLULAR, DeviceType.STINGRAY_IMSI, DetectionMethod.CELL_ENCRYPTION_DOWNGRADE),
            finding("wifi", DetectionProtocol.WIFI, DeviceType.ROGUE_AP, DetectionMethod.WIFI_EVIL_TWIN)
        )
    }

    private suspend fun levels(rows: List<Detection>) =
        analyzer.analyzeCorrelations(rows, timeWindowMs = 10 * min).correlatedThreats.map { it.combinedThreatLevel }

    @Test
    fun `replayed test data and false positives marked by the user make no pattern`() = runTest {
        val (cell, wifi) = coordinatedPair()
        assertTrue("two real findings", ThreatLevel.CRITICAL in levels(listOf(cell, wifi)))

        assertTrue(levels(listOf(cell, wifi.copy(matchedPatterns = "[TEST_MODE] replay"))).isEmpty())
        assertTrue(levels(listOf(cell, wifi.copy(fpCategory = "USER_MARKED_FP"))).isEmpty())
        // An automatic estimate is not a verdict, and a confirmed threat wins over an old mark
        assertTrue(ThreatLevel.CRITICAL in levels(listOf(cell, wifi.copy(fpCategory = "WEAK_SIGNAL", fpScore = 0.7f))))
        assertTrue(ThreatLevel.CRITICAL in levels(listOf(cell, wifi.copy(fpCategory = "USER_MARKED_FP", confirmedThreat = true))))
    }

    @Test
    fun `trackers that only share a maker are MEDIUM, one that follows the user stays HIGH`() = runTest {
        val now = System.currentTimeMillis()
        fun tag(i: Int) = row("t$i", "E3:00:00:00:00:0$i", DeviceType.AIRTAG)
            .copy(manufacturer = "Apple", timestamp = now - 60_000, lastSeenTimestamp = now - 30_000)
        val follower = tag(1)
        listOf(13 * min, 7 * min, 1 * min).forEachIndexed { i, ago ->
            ledger.record(follower.macAddress!!, "AIRTAG", "fam", -62, 10.0 + i * 0.005, 20.0, now - ago)
            analyzer.recordSighting(follower, follower.copy(latitude = 10.0 + i * 0.005, longitude = 20.0, timestamp = now - ago))
        }
        val byType = analyzer.analyzeCorrelations(listOf(follower, tag(2), tag(3)), timeWindowMs = 10 * min)
            .correlatedThreats.associate { it.correlationType to it.combinedThreatLevel }
        assertEquals(ThreatLevel.MEDIUM, byType[CorrelationType.TRACKER_NETWORK])
        assertEquals(ThreatLevel.HIGH, byType[CorrelationType.FOLLOWING_PATTERN])
    }

    @Test
    fun `one tracker under two addresses and the user's own tags are not several trackers`() = runTest {
        val now = System.currentTimeMillis()
        suspend fun network(vararg rows: Detection) = analyzer.analyzeCorrelations(rows.toList(), timeWindowMs = 10 * min)
            .correlatedThreats.filter { it.correlationType == CorrelationType.TRACKER_NETWORK }
        fun apple(id: String, mac: String) = row(id, mac, DeviceType.AIRTAG)
            .copy(manufacturer = "Apple", timestamp = now - 5 * min, lastSeenTimestamp = now - 60_000)
        val a = "C1:00:00:00:00:01"
        val b = "D2:00:00:00:00:02"
        ledger.record(a, "AIRTAG", "f", -60, 10.01, 20.0, now - 9 * min)
        ledger.record(b, "AIRTAG", "f", -61, 10.01, 20.0, now - 9 * min + 30_000)
        ledger.record(b, "AIRTAG", "f", -60, 10.01, 20.0, now - 1 * min)
        assertEquals(ledger.deviceKeyFor(a), ledger.deviceKeyFor(b))
        assertTrue(network(apple("a", a), apple("b", b)).isEmpty())

        val stranger = apple("s", "E4:00:00:00:00:01")
        assertEquals(2, network(apple("a", a), apple("b", b), stranger).single().detections.size)

        val mine = apple("mine", "E4:00:00:00:00:02")
        analyzer.recordSighting(mine, mine.copy(latitude = 10.0, longitude = 20.0, timestamp = now - 60_000), isOwnDevice = true)
        assertTrue(network(mine, stranger).isEmpty())
    }

    @Test
    fun `a pattern of MEDIUM findings is MEDIUM, one HIGH member makes it CRITICAL`() = runTest {
        val now = System.currentTimeMillis()
        val (cell, wifi) = coordinatedPair()
        val tag = row("tag", "E4:00:00:00:00:04", DeviceType.AIRTAG)
            .copy(latitude = 10.0, longitude = 20.0, timestamp = now - 30_000, lastSeenTimestamp = now - 30_000)
        suspend fun coordinated(vararg rows: Detection) = analyzer.analyzeCorrelations(rows.toList(), timeWindowMs = 10 * min)
            .correlatedThreats.single { it.correlationType == CorrelationType.COORDINATED_SURVEILLANCE }
        fun Detection.medium() = copy(threatLevel = ThreatLevel.MEDIUM)

        for (other in listOf(tag, wifi.medium())) {
            val weak = coordinated(cell.medium(), other)
            assertEquals(ThreatLevel.MEDIUM, weak.combinedThreatLevel)
            assertTrue(weak.recommendations.none { "monitored" in it || "leaving" in it })
            assertTrue("surveillance" !in weak.analysis.lowercase())
        }
        assertEquals(ThreatLevel.CRITICAL, coordinated(cell, tag).combinedThreatLevel)
        assertEquals(ThreatLevel.CRITICAL, coordinated(cell.medium(), wifi).combinedThreatLevel)
    }

    @Test
    fun `the user's own tag is no part of any pattern, located or not`() = runTest {
        val now = System.currentTimeMillis()
        val cell = coordinatedPair().first().copy(threatLevel = ThreatLevel.MEDIUM)
        val tag = row("tag", "E4:00:00:00:00:03", DeviceType.AIRTAG)
            .copy(latitude = 10.0, longitude = 20.0, timestamp = now - 30_000, lastSeenTimestamp = now - 30_000)
        assertTrue("a stranger's tag", levels(listOf(cell, tag)).isNotEmpty())

        // Marked as theirs; this sighting had no position
        analyzer.recordSighting(tag, tag.copy(latitude = null, longitude = null), isOwnDevice = true)
        assertTrue(levels(listOf(cell, tag)).isEmpty())
    }

    // ---- Quiet trackers: what releases a held-back alert (QuietTrackerPolicy) ----

    @Test
    fun `a quieted tracker that follows the user is released by its following pattern, passers-by are not`() = runTest {
        val now = System.currentTimeMillis()
        val quietedTypes = setOf(DeviceType.AIRTAG, DeviceType.TILE_TRACKER, DeviceType.SAMSUNG_SMARTTAG)
        // The follower: the same AirTag at three of the user's places, six minutes apart
        val followerMac = "E1:00:00:00:00:01"
        val follower = row("follower", followerMac, DeviceType.AIRTAG).copy(manufacturer = "Example")
        var last = follower
        listOf(13 * min, 7 * min, 1 * min).forEachIndexed { i, ago ->
            val lat = 10.0 + i * 0.005
            ledger.record(followerMac, "AIRTAG", "fam", -62, lat, 20.0, now - ago)
            last = follower.copy(latitude = lat, longitude = 20.0, timestamp = now - ago)
            analyzer.recordSighting(follower, last)
        }
        // The street right now: two AirTags and a Tile of passers-by and a camera, each seen once
        val here = 10.0 + 2 * 0.005
        fun once(d: Detection, i: Int) = d.copy(latitude = here + i * 0.0001, longitude = 20.0, timestamp = now - 20_000L - i * 1_000L)
        val passers = listOf(
            once(row("p1", "E2:00:00:00:00:01", DeviceType.AIRTAG).copy(manufacturer = "Example"), 1),
            once(row("p2", "E2:00:00:00:00:02", DeviceType.AIRTAG).copy(manufacturer = "Example"), 2),
            once(row("p3", "E2:00:00:00:00:03", DeviceType.TILE_TRACKER).copy(manufacturer = "Example2"), 3)
        )
        val camera = once(
            Detection(
                id = "cam", protocol = DetectionProtocol.WIFI, detectionMethod = DetectionMethod.SSID_PATTERN,
                deviceType = DeviceType.FLOCK_SAFETY_CAMERA, ssid = "Example-0001", rssi = -60,
                signalStrength = SignalStrength.GOOD, threatLevel = ThreatLevel.HIGH
            ),
            4
        )
        passers.forEach { analyzer.recordSighting(it, it) }

        val threats = analyzer.analyzeCorrelations(passers + camera + last, timeWindowMs = 10 * min).correlatedThreats
        val types = threats.map { it.correlationType }.toSet()
        // The walk: the passers-by ARE members of co-presence correlations with the camera
        // (not a spatial cluster: trackers are left out of the hotspot rule since 2026-12-18)
        assertTrue(types.toString(), CorrelationType.COORDINATED_SURVEILLANCE in types)
        assertTrue(types.toString(), CorrelationType.SPATIAL_CLUSTERING !in types)
        assertTrue(types.toString(), CorrelationType.FOLLOWING_PATTERN in types)
        assertTrue(threats.any { t -> t.correlationType != CorrelationType.FOLLOWING_PATTERN &&
            t.detections.any { it.id == "cam" } && t.detections.any { it.id == "p1" } })

        val releasing = com.flockyou.data.QuietTrackerPolicy.releasingCorrelations(threats)
        assertEquals(mapOf("follower" to CorrelationType.FOLLOWING_PATTERN), releasing)
        assertTrue(!com.flockyou.data.QuietTrackerPolicy.isQuietedTracker(last, quietedTypes, releasing.keys))
        for (p in passers) {
            assertTrue(p.id, com.flockyou.data.QuietTrackerPolicy.isQuietedTracker(p, quietedTypes, releasing.keys))
        }
    }

    @Test
    fun `a tracker seen once next to a camera on a walk has no following pattern`() = runTest {
        val now = System.currentTimeMillis()
        // A walk: every 30 s another passer-by's AirTag, 40 m further on, each seen once
        val rows = (0 until 20).map { i ->
            val mac = "E3:00:00:00:00:%02X".format(i)
            val t = now - 10 * min + i * 30_000L
            val d = row("w$i", mac, DeviceType.AIRTAG).copy(latitude = 10.0 + i * 0.0004, longitude = 20.0, timestamp = t)
            ledger.record(mac, "AIRTAG", "fam", -60 - (i % 5) * 6, d.latitude, d.longitude, t)
            analyzer.recordSighting(d, d)
            d
        }
        val threats = analyzer.analyzeCorrelations(rows, timeWindowMs = 10 * min).correlatedThreats
        assertTrue(threats.none { it.correlationType == CorrelationType.FOLLOWING_PATTERN })
        assertTrue(com.flockyou.data.QuietTrackerPolicy.correlatedIds(threats).isEmpty())
    }
}
