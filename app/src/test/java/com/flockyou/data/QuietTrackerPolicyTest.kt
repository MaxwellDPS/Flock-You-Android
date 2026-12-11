package com.flockyou.data

import androidx.datastore.preferences.core.mutablePreferencesOf
import com.flockyou.ai.correlation.CorrelatedThreat
import com.flockyou.ai.correlation.CorrelationType
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Quiet trackers: an ordinary nearby tracker of a brand switched to quiet is quiet and hidden;
 * every exception keeps the detection loud and listed. All data here is invented.
 */
class QuietTrackerPolicyTest {

    private val air = DeviceType.AIRTAG
    private val tile = DeviceType.TILE_TRACKER
    private val tag = DeviceType.SAMSUNG_SMARTTAG
    private val allThree = setOf(air, tile, tag)

    private fun methodFor(type: DeviceType) = when (type) {
        DeviceType.AIRTAG -> DetectionMethod.AIRTAG_DETECTED
        DeviceType.TILE_TRACKER -> DetectionMethod.TILE_DETECTED
        DeviceType.SAMSUNG_SMARTTAG -> DetectionMethod.SMARTTAG_DETECTED
        else -> DetectionMethod.BLE_DEVICE_NAME
    }

    private fun ble(
        id: String,
        type: DeviceType = DeviceType.AIRTAG,
        method: DetectionMethod = methodFor(type),
        level: ThreatLevel = ThreatLevel.MEDIUM,
        confirmed: Boolean = false
    ) = Detection(
        id = id,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = method,
        deviceType = type,
        macAddress = "02:00:00:00:00:01",
        manufacturer = "Example",
        rssi = -70,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = level,
        threatScore = 55,
        confirmedThreat = confirmed
    )

    private fun correlation(type: CorrelationType, vararg members: Detection) = CorrelatedThreat(
        id = "corr-${type.name}",
        detections = members.toList(),
        correlationType = type,
        correlationScore = 0.6f,
        timeWindow = 60_000L,
        spatialProximity = null,
        analysis = "test",
        combinedThreatLevel = ThreatLevel.HIGH,
        recommendations = emptyList()
    )

    private fun quieted(d: Detection, types: Set<DeviceType> = allThree, correlated: Set<String> = emptySet()) =
        QuietTrackerPolicy.isQuietedTracker(d, types, correlated)

    // ---- settings ----

    @Test
    fun `all switches are off by default and nothing is quieted`() {
        val defaults = DetectionSettings()
        assertFalse(defaults.quietAirTags)
        assertFalse(defaults.quietTiles)
        assertFalse(defaults.quietSmartTags)
        assertTrue(defaults.quietedTrackerTypes().isEmpty())
        for (type in allThree) {
            assertFalse(QuietTrackerPolicy.isQuietedTracker(ble("x", type), defaults, emptySet()))
        }
    }

    @Test
    fun `each settings field maps to its own type`() {
        assertEquals(setOf(air), DetectionSettings(quietAirTags = true).quietedTrackerTypes())
        assertEquals(setOf(tile), DetectionSettings(quietTiles = true).quietedTrackerTypes())
        assertEquals(setOf(tag), DetectionSettings(quietSmartTags = true).quietedTrackerTypes())
        assertEquals(
            allThree,
            DetectionSettings(quietAirTags = true, quietTiles = true, quietSmartTags = true).quietedTrackerTypes()
        )
        assertTrue(QuietTrackerPolicy.isQuietedTracker(ble("t", tile), DetectionSettings(quietTiles = true), emptySet()))
    }

    @Test
    fun `stored switches round-trip through the preferences`() {
        val repo = DetectionSettingsRepository
        val prefs = mutablePreferencesOf()
        assertTrue(repo.parse(prefs).quietedTrackerTypes().isEmpty())

        repo.applyQuietTracker(prefs, tile, true)
        assertEquals(setOf(tile), repo.parse(prefs).quietedTrackerTypes())
        assertTrue(repo.parse(prefs).quietTiles)

        repo.applyQuietTracker(prefs, tag, true)
        assertEquals(setOf(tile, tag), repo.parse(prefs).quietedTrackerTypes())
        assertTrue(repo.parse(prefs).quietSmartTags)
        assertFalse(repo.parse(prefs).quietAirTags)

        repo.applyQuietTracker(prefs, air, true)
        repo.applyQuietTracker(prefs, tile, false)
        assertEquals(setOf(air, tag), repo.parse(prefs).quietedTrackerTypes())

        // A type without a switch writes nothing
        repo.applyQuietTracker(prefs, DeviceType.GENERIC_BLE_TRACKER, true)
        assertEquals(setOf(air, tag), repo.parse(prefs).quietedTrackerTypes())
    }

    // ---- the predicate ----

    @Test
    fun `each switch quiets only its own type`() {
        for (on in allThree) {
            for (type in allThree) {
                assertEquals("switch $on, detection $type", on == type, quieted(ble("x", type), types = setOf(on)))
            }
        }
    }

    @Test
    fun `ordinary trackers are quieted at MEDIUM, LOW and INFO`() {
        for (type in allThree) {
            assertTrue(quieted(ble("x", type)))
            assertTrue(quieted(ble("x", type, level = ThreatLevel.LOW)))
            assertTrue(quieted(ble("x", type, level = ThreatLevel.INFO)))
        }
    }

    @Test
    fun `a following tracker is never quieted, for every type`() {
        for (type in allThree) {
            assertFalse(quieted(ble("x", type, method = DetectionMethod.TRACKER_FOLLOWING)))
            // even if its level were low
            assertFalse(quieted(ble("x", type, method = DetectionMethod.TRACKER_FOLLOWING, level = ThreatLevel.LOW)))
        }
    }

    @Test
    fun `every other behavioural method keeps it loud, for every type`() {
        for (type in allThree) {
            assertFalse(quieted(ble("x", type, method = DetectionMethod.BEHAVIOR_ANALYSIS)))
            assertFalse(quieted(ble("x", type, method = DetectionMethod.FLIPPER_APPLE_SPAM)))
        }
    }

    @Test
    fun `HIGH and CRITICAL are never quieted, for every type`() {
        for (type in allThree) {
            assertFalse(quieted(ble("x", type, level = ThreatLevel.HIGH)))
            assertFalse(quieted(ble("x", type, level = ThreatLevel.CRITICAL)))
        }
    }

    @Test
    fun `user-confirmed threat is never quieted, for every type`() {
        for (type in allThree) assertFalse(quieted(ble("x", type, confirmed = true)))
    }

    @Test
    fun `correlated tracker is never quieted, for every type`() {
        for (type in allThree) {
            assertFalse(quieted(ble("x", type), correlated = setOf("x")))
            assertTrue("another id does not count", quieted(ble("x", type), correlated = setOf("y")))
        }
    }

    @Test
    fun `other tracker types and unknown devices are untouched with all three on`() {
        for (type in listOf(
            DeviceType.GENERIC_BLE_TRACKER,
            DeviceType.TRACKING_DEVICE,
            DeviceType.UNKNOWN_SURVEILLANCE,
            DeviceType.BLUETOOTH_BEACON
        )) {
            assertFalse(type.name, quieted(ble("x", type)))
            // not even if such a type were passed in as "quieted"
            assertFalse(type.name, quieted(ble("x", type), types = allThree + type))
        }
        assertEquals(allThree, QuietTrackerPolicy.quietableDeviceTypes)
    }

    // ---- which correlations count ----

    @Test
    fun `following pattern correlation counts`() {
        for (type in allThree) {
            val d = ble("x", type)
            val ids = QuietTrackerPolicy.correlatedIds(listOf(correlation(CorrelationType.FOLLOWING_PATTERN, d)))
            assertEquals(setOf("x"), ids)
            assertFalse(quieted(d, correlated = ids))
        }
    }

    @Test
    fun `a crowd of ordinary trackers is not a correlation that counts`() {
        val a = ble("a"); val b = ble("b"); val c = ble("c")
        val mixed = listOf(ble("a"), ble("t", tile), ble("s", tag))
        for (type in listOf(
            CorrelationType.TRACKER_NETWORK,
            CorrelationType.SPATIAL_CLUSTERING,
            CorrelationType.TIMING_CORRELATION
        )) {
            assertTrue(type.name, QuietTrackerPolicy.correlatedIds(listOf(correlation(type, a, b, c))).isEmpty())
            assertTrue(
                "mixed brands ${type.name}",
                QuietTrackerPolicy.correlatedIds(listOf(correlation(type, *mixed.toTypedArray()))).isEmpty()
            )
        }
    }

    @Test
    fun `the crowd rule does not depend on which switches are on`() {
        // AirTags quiet, Tile loud: a crowd of both still does not count, so the AirTag stays
        // quiet and the Tile is simply not quieted because its own switch is off
        val a = ble("a"); val t = ble("t", tile)
        val ids = QuietTrackerPolicy.correlatedIds(listOf(correlation(CorrelationType.SPATIAL_CLUSTERING, a, t)))
        assertTrue(ids.isEmpty())
        assertTrue(quieted(a, types = setOf(air), correlated = ids))
        assertFalse(quieted(t, types = setOf(air), correlated = ids))
    }

    @Test
    fun `a group with any other device or a loud tracker counts for all its members`() {
        val a = ble("a"); val t = ble("t", tile); val s = ble("s", tag)
        val generic = ble("g", DeviceType.GENERIC_BLE_TRACKER)
        assertEquals(
            setOf("a", "t", "g"),
            QuietTrackerPolicy.correlatedIds(listOf(correlation(CorrelationType.SPATIAL_CLUSTERING, a, t, generic)))
        )
        val followingTile = ble("f", tile, method = DetectionMethod.TRACKER_FOLLOWING, level = ThreatLevel.HIGH)
        assertEquals(
            setOf("a", "s", "f"),
            QuietTrackerPolicy.correlatedIds(listOf(correlation(CorrelationType.TRACKER_NETWORK, a, s, followingTile)))
        )
        val confirmedTag = ble("c", tag, confirmed = true)
        assertEquals(
            setOf("t", "c"),
            QuietTrackerPolicy.correlatedIds(listOf(correlation(CorrelationType.TIMING_CORRELATION, t, confirmedTag)))
        )
        val camera = Detection(
            id = "w",
            protocol = DetectionProtocol.WIFI,
            detectionMethod = DetectionMethod.SSID_PATTERN,
            deviceType = DeviceType.FLOCK_SAFETY_CAMERA,
            ssid = "Example-0001",
            rssi = -60,
            signalStrength = SignalStrength.GOOD,
            threatLevel = ThreatLevel.HIGH
        )
        assertEquals(
            setOf("t", "w"),
            QuietTrackerPolicy.correlatedIds(listOf(correlation(CorrelationType.COORDINATED_SURVEILLANCE, t, camera)))
        )
    }

    // ---- the shared list filter and hidden count ----

    private val list = listOf(
        ble("air-1"),
        ble("air-2", level = ThreatLevel.LOW),
        ble("air-following", method = DetectionMethod.TRACKER_FOLLOWING, level = ThreatLevel.HIGH),
        ble("air-confirmed", confirmed = true),
        ble("air-correlated"),
        ble("tile-1", tile),
        ble("tile-following", tile, method = DetectionMethod.TRACKER_FOLLOWING, level = ThreatLevel.HIGH),
        ble("tag-1", tag),
        ble("generic", DeviceType.GENERIC_BLE_TRACKER)
    )
    private val correlated = setOf("air-correlated")

    @Test
    fun `filter hides only quieted trackers of the switched brands and keeps order`() {
        val onlyAir = QuietTrackerPolicy.visible(list, setOf(air), correlated, showHidden = false)
        assertEquals(
            listOf("air-following", "air-confirmed", "air-correlated", "tile-1", "tile-following", "tag-1", "generic"),
            onlyAir.map { it.id }
        )
        assertEquals(2, QuietTrackerPolicy.hiddenCount(list, setOf(air), correlated))

        val all = QuietTrackerPolicy.visible(list, allThree, correlated, showHidden = false)
        assertEquals(
            listOf("air-following", "air-confirmed", "air-correlated", "tile-following", "generic"),
            all.map { it.id }
        )
        assertEquals(4, QuietTrackerPolicy.hiddenCount(list, allThree, correlated))
    }

    @Test
    fun `show hidden returns everything and the count stays`() {
        assertEquals(list, QuietTrackerPolicy.visible(list, allThree, correlated, showHidden = true))
        assertEquals(4, QuietTrackerPolicy.hiddenCount(list, allThree, correlated))
    }

    @Test
    fun `all switches off hides nothing and counts nothing`() {
        assertEquals(list, QuietTrackerPolicy.visible(list, emptySet(), correlated, showHidden = false))
        assertEquals(0, QuietTrackerPolicy.hiddenCount(list, emptySet(), correlated))
    }

    @Test
    fun `visible plus hidden is the whole list`() {
        for (types in listOf(setOf(air), setOf(tile, tag), allThree)) {
            val visible = QuietTrackerPolicy.visible(list, types, correlated, showHidden = false)
            assertEquals(list.size, visible.size + QuietTrackerPolicy.hiddenCount(list, types, correlated))
        }
    }

    // ---- Pattern cards ----

    @Test
    fun `a tracker network or cluster made only of quieted ordinary trackers is hidden`() {
        val a = ble("a"); val b = ble("b")
        for (type in listOf(CorrelationType.TRACKER_NETWORK, CorrelationType.SPATIAL_CLUSTERING)) {
            assertTrue(QuietTrackerPolicy.isQuietedCard(correlation(type, a, b), setOf(air)))
        }
    }

    @Test
    fun `no switch on hides no card`() {
        val card = correlation(CorrelationType.TRACKER_NETWORK, ble("a"), ble("b"))
        assertFalse(QuietTrackerPolicy.isQuietedCard(card, emptySet()))
        assertEquals(listOf(card), QuietTrackerPolicy.visibleCards(listOf(card), emptySet(), showHidden = false))
    }

    @Test
    fun `a member of a brand that is not quieted keeps the card`() {
        val card = correlation(CorrelationType.TRACKER_NETWORK, ble("a"), ble("t", type = tile))
        assertFalse(QuietTrackerPolicy.isQuietedCard(card, setOf(air)))
        assertTrue(QuietTrackerPolicy.isQuietedCard(card, setOf(air, tile)))
    }

    @Test
    fun `any exempt or other member keeps the card at every switch setting`() {
        val keepers = listOf(
            ble("f", method = DetectionMethod.TRACKER_FOLLOWING),
            ble("h", level = ThreatLevel.HIGH),
            ble("c", confirmed = true),
            ble("g", type = DeviceType.GENERIC_BLE_TRACKER),
            ble("x", type = DeviceType.FLOCK_SAFETY_CAMERA)
        )
        for (keeper in keepers) {
            val card = correlation(CorrelationType.SPATIAL_CLUSTERING, ble("a"), keeper)
            assertFalse(keeper.id, QuietTrackerPolicy.isQuietedCard(card, allThree))
        }
    }

    @Test
    fun `other kinds of correlation and cards without members are never hidden`() {
        val a = ble("a"); val b = ble("b")
        for (type in CorrelationType.values()) {
            if (type == CorrelationType.TRACKER_NETWORK || type == CorrelationType.SPATIAL_CLUSTERING) continue
            assertFalse(type.name, QuietTrackerPolicy.isQuietedCard(correlation(type, a, b), allThree))
        }
        assertFalse(QuietTrackerPolicy.isQuietedCard(correlation(CorrelationType.TRACKER_NETWORK), allThree))
    }

    @Test
    fun `a member that has escalated in the store since the card was built keeps the card`() {
        val a = ble("a"); val b = ble("b")
        val card = correlation(CorrelationType.TRACKER_NETWORK, a, b)
        val now = mapOf("a" to a, "b" to b.copy(detectionMethod = DetectionMethod.TRACKER_FOLLOWING))
        assertFalse(QuietTrackerPolicy.isQuietedCard(card, allThree) { now[it] })
        assertTrue(QuietTrackerPolicy.isQuietedCard(card, allThree) { mapOf("a" to a, "b" to b)[it] })
    }

    @Test
    fun `show returns every card and order is kept`() {
        val hidden = correlation(CorrelationType.TRACKER_NETWORK, ble("a"), ble("b"))
        val kept = correlation(CorrelationType.FOLLOWING_PATTERN, ble("a"), ble("b"))
        assertEquals(listOf(kept), QuietTrackerPolicy.visibleCards(listOf(hidden, kept), allThree, showHidden = false))
        assertEquals(listOf(hidden, kept), QuietTrackerPolicy.visibleCards(listOf(hidden, kept), allThree, showHidden = true))
    }
}
