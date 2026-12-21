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
    /** Apple Find My devices that are not AirTags: quieted by the AirTag switch, deliberately. */
    private val findMy = DeviceType.APPLE_FIND_MY_DEVICE
    private val airTagSwitch = setOf(air, findMy)

    private fun methodFor(type: DeviceType) = when (type) {
        DeviceType.AIRTAG -> DetectionMethod.AIRTAG_DETECTED
        DeviceType.TILE_TRACKER -> DetectionMethod.TILE_DETECTED
        DeviceType.SAMSUNG_SMARTTAG -> DetectionMethod.SMARTTAG_DETECTED
        // What the BLE handler stores for AirPods and other non-AirTag Find My devices
        DeviceType.APPLE_FIND_MY_DEVICE -> DetectionMethod.UNKNOWN_TRACKER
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
        assertFalse(defaults.quietOtherTrackers)
        assertTrue(defaults.quietedTrackerTypes().isEmpty())
        for (type in allThree) {
            assertFalse(QuietTrackerPolicy.isQuietedTracker(ble("x", type), defaults, emptySet()))
        }
    }

    @Test
    fun `each settings field maps to its own type`() {
        // The AirTag switch covers the whole Apple Find My family, as when those were AIRTAG rows
        assertEquals(airTagSwitch, DetectionSettings(quietAirTags = true).quietedTrackerTypes())
        assertEquals(setOf(tile), DetectionSettings(quietTiles = true).quietedTrackerTypes())
        assertEquals(setOf(tag), DetectionSettings(quietSmartTags = true).quietedTrackerTypes())
        assertEquals(
            allThree + findMy,
            DetectionSettings(quietAirTags = true, quietTiles = true, quietSmartTags = true).quietedTrackerTypes()
        )
        assertTrue(QuietTrackerPolicy.isQuietedTracker(ble("t", tile), DetectionSettings(quietTiles = true), emptySet()))
        // "Other trackers": the standard-frame trackers of no known make, a switch of their own
        val generic = DeviceType.GENERIC_BLE_TRACKER
        assertEquals(setOf(generic), DetectionSettings(quietOtherTrackers = true).quietedTrackerTypes())
        assertTrue(QuietTrackerPolicy.isQuietedTracker(ble("g", generic), DetectionSettings(quietOtherTrackers = true), emptySet()))
        assertFalse(QuietTrackerPolicy.isQuietedTracker(ble("g", generic), DetectionSettings(quietAirTags = true), emptySet()))
        // and it follows the same exemptions: following and HIGH stay loud
        assertFalse(QuietTrackerPolicy.isQuietedTracker(
            ble("g", generic).copy(detectionMethod = DetectionMethod.TRACKER_FOLLOWING),
            DetectionSettings(quietOtherTrackers = true), emptySet()
        ))
        assertFalse(QuietTrackerPolicy.isQuietedTracker(
            ble("g", generic).copy(threatLevel = com.flockyou.data.model.ThreatLevel.HIGH),
            DetectionSettings(quietOtherTrackers = true), emptySet()
        ))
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
        assertEquals(airTagSwitch + tag, repo.parse(prefs).quietedTrackerTypes())

        // A type without a switch writes nothing
        repo.applyQuietTracker(prefs, DeviceType.TRACKING_DEVICE, true)
        assertEquals(airTagSwitch + tag, repo.parse(prefs).quietedTrackerTypes())
        // The "Other trackers" switch
        repo.applyQuietTracker(prefs, DeviceType.GENERIC_BLE_TRACKER, true)
        assertTrue(repo.parse(prefs).quietOtherTrackers)
        repo.applyQuietTracker(prefs, DeviceType.GENERIC_BLE_TRACKER, false)
        assertEquals(airTagSwitch + tag, repo.parse(prefs).quietedTrackerTypes())

        // A Find My device's own type flips the AirTag switch: there is no separate one
        repo.applyQuietTracker(prefs, findMy, false)
        assertFalse(repo.parse(prefs).quietAirTags)
        assertEquals(setOf(tag), repo.parse(prefs).quietedTrackerTypes())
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
        // GENERIC_BLE_TRACKER has its own switch ("Other trackers"), tested above
        for (type in listOf(
            DeviceType.TRACKING_DEVICE,
            DeviceType.UNKNOWN_SURVEILLANCE,
            DeviceType.BLUETOOTH_BEACON
        )) {
            assertFalse(type.name, quieted(ble("x", type)))
            // not even if such a type were passed in as "quieted"
            assertFalse(type.name, quieted(ble("x", type), types = allThree + type))
        }
        assertEquals(allThree + findMy + DeviceType.GENERIC_BLE_TRACKER, QuietTrackerPolicy.quietableDeviceTypes)
        // Generic trackers only through their own switch: the three brand switches never quiet them
        val generic = ble("g", DeviceType.GENERIC_BLE_TRACKER)
        assertFalse(QuietTrackerPolicy.isQuietedTracker(
            generic, DetectionSettings(quietAirTags = true, quietTiles = true, quietSmartTags = true), emptySet()))
        assertFalse(quieted(generic, types = allThree + findMy))
    }

    @Test
    fun `the AirTag switch quiets other Apple Find My devices and no other switch does`() {
        assertEquals(airTagSwitch, QuietTrackerPolicy.typesOfSwitch(air))
        assertEquals(setOf(air, tile, tag, DeviceType.GENERIC_BLE_TRACKER), QuietTrackerPolicy.switchCoverage.keys)
        // Each brand switch covers its brand only; "Other trackers" covers the generic type only
        assertEquals(setOf(DeviceType.GENERIC_BLE_TRACKER), QuietTrackerPolicy.typesOfSwitch(DeviceType.GENERIC_BLE_TRACKER))
        val airPods = ble("x", findMy)
        assertTrue(QuietTrackerPolicy.isQuietedTracker(airPods, DetectionSettings(quietAirTags = true), emptySet()))
        assertFalse(QuietTrackerPolicy.isQuietedTracker(airPods, DetectionSettings(quietTiles = true, quietSmartTags = true), emptySet()))
        // The safety rules apply to it as to an AirTag
        assertFalse(quieted(ble("x", findMy, method = DetectionMethod.TRACKER_FOLLOWING), types = airTagSwitch))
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

    private val coPresence = listOf(
        CorrelationType.TRACKER_NETWORK,
        CorrelationType.SPATIAL_CLUSTERING,
        CorrelationType.TIMING_CORRELATION,
        CorrelationType.COORDINATED_SURVEILLANCE
    )

    private fun camera(id: String = "w", level: ThreatLevel = ThreatLevel.HIGH) = Detection(
        id = id,
        protocol = DetectionProtocol.WIFI,
        detectionMethod = DetectionMethod.SSID_PATTERN,
        deviceType = DeviceType.FLOCK_SAFETY_CAMERA,
        ssid = "Example-0001",
        rssi = -60,
        signalStrength = SignalStrength.GOOD,
        threatLevel = level
    )

    @Test
    fun `a crowd of ordinary trackers is not a correlation that counts`() {
        val a = ble("a"); val b = ble("b"); val c = ble("c")
        val mixed = listOf(ble("a"), ble("t", tile), ble("s", tag))
        for (type in coPresence) {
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

    // Walk test: trackers of passers-by were made loud by being near a camera, a doorbell, a
    // generic tracker. Being near other things once says nothing about the tracker.

    @Test
    fun `a crowd plus one camera stays quiet, in every co-presence correlation`() {
        val a = ble("a"); val t = ble("t", tile); val s = ble("s", tag)
        for (type in coPresence) {
            val threats = listOf(correlation(type, a, t, s, camera()))
            val ids = QuietTrackerPolicy.correlatedIds(threats)
            assertTrue(type.name, ids.isEmpty())
            for (d in listOf(a, t, s)) assertTrue("${type.name} ${d.id}", quieted(d, correlated = ids))
            assertTrue(type.name, QuietTrackerPolicy.releasingCorrelations(threats).isEmpty())
        }
    }

    @Test
    fun `a crowd plus a generic tracker or a doorbell stays quiet`() {
        val a = ble("a"); val t = ble("t", tile)
        val generic = ble("g", DeviceType.GENERIC_BLE_TRACKER)
        val doorbell = camera("r").copy(deviceType = DeviceType.RING_DOORBELL, threatLevel = ThreatLevel.LOW)
        for (type in coPresence) {
            for (other in listOf(generic, doorbell)) {
                val ids = QuietTrackerPolicy.correlatedIds(listOf(correlation(type, a, t, other)))
                assertTrue("${type.name} ${other.id}", quieted(a, correlated = ids))
                assertTrue("${type.name} ${other.id}", quieted(t, correlated = ids))
                // the other member was never quieted and is not affected
                assertFalse("${type.name} ${other.id}", quieted(other, correlated = ids))
            }
        }
    }

    @Test
    fun `a crowd plus a tracker of a brand that is not quieted - the quieted ones stay quiet, the other alerts as before`() {
        // AirTags and SmartTags quiet, Tile loud
        val switches = setOf(air, tag)
        val a = ble("a"); val s = ble("s", tag); val t = ble("t", tile)
        for (type in coPresence) {
            val ids = QuietTrackerPolicy.correlatedIds(listOf(correlation(type, a, s, t)))
            assertTrue(type.name, quieted(a, types = switches, correlated = ids))
            assertTrue(type.name, quieted(s, types = switches, correlated = ids))
            // exactly as with no correlation at all: its switch is off, so it is not quieted
            assertFalse(type.name, quieted(t, types = switches, correlated = ids))
            assertEquals(quieted(t, types = switches), quieted(t, types = switches, correlated = ids))
        }
    }

    @Test
    fun `a loud tracker in the group does not make the ordinary ones loud, and stays loud itself`() {
        val a = ble("a"); val s = ble("s", tag)
        val followingTile = ble("f", tile, method = DetectionMethod.TRACKER_FOLLOWING, level = ThreatLevel.HIGH)
        val confirmedTag = ble("c", tag, confirmed = true)
        val highAir = ble("h", level = ThreatLevel.HIGH)
        for (type in coPresence) {
            val ids = QuietTrackerPolicy.correlatedIds(
                listOf(correlation(type, a, s, followingTile, confirmedTag, highAir))
            )
            assertTrue(type.name, quieted(a, correlated = ids))
            assertTrue(type.name, quieted(s, correlated = ids))
            // loud for their own reasons, with or without the correlation
            for (loud in listOf(followingTile, confirmedTag, highAir)) {
                assertFalse("${type.name} ${loud.id}", quieted(loud, correlated = ids))
                assertFalse("${type.name} ${loud.id}", quieted(loud))
            }
        }
    }

    @Test
    fun `a following pattern that contains the tracker makes it loud, also next to a crowd correlation`() {
        for (type in allThree) {
            val follower = ble("x", type)
            val passerBy = ble("p", type)
            val threats = listOf(
                correlation(CorrelationType.SPATIAL_CLUSTERING, follower, passerBy, camera()),
                correlation(CorrelationType.TRACKER_NETWORK, follower, passerBy),
                correlation(CorrelationType.FOLLOWING_PATTERN, follower)
            )
            val ids = QuietTrackerPolicy.correlatedIds(threats)
            assertEquals(setOf("x"), ids)
            assertFalse(quieted(follower, correlated = ids))
            assertTrue(quieted(passerBy, correlated = ids))
            assertEquals(
                mapOf("x" to CorrelationType.FOLLOWING_PATTERN),
                QuietTrackerPolicy.releasingCorrelations(threats)
            )
        }
    }

    @Test
    fun `an escalated row is loud whatever the correlations say`() {
        for (type in allThree) {
            val following = ble("x", type, method = DetectionMethod.TRACKER_FOLLOWING)
            val high = ble("x", type, level = ThreatLevel.HIGH)
            val confirmed = ble("x", type, confirmed = true)
            for (row in listOf(following, high, confirmed)) {
                assertFalse(quieted(row))
                for (corr in coPresence) {
                    val ids = QuietTrackerPolicy.correlatedIds(listOf(correlation(corr, row, ble("p"), camera())))
                    assertFalse(corr.name, quieted(row, correlated = ids))
                }
            }
        }
    }

    @Test
    fun `only the co-presence types are excluded - every other correlation type counts`() {
        val a = ble("a")
        for (type in CorrelationType.values()) {
            val ids = QuietTrackerPolicy.correlatedIds(listOf(correlation(type, a, camera())))
            assertEquals(type.name, type !in coPresence, "a" in ids)
        }
        // so exactly these release a held-back alert today (a jamming finding has jamming,
        // GNSS loss and cellular rows as members, never a tracker: BroadbandJammingRule)
        assertEquals(
            setOf(
                CorrelationType.FOLLOWING_PATTERN, CorrelationType.IMSI_CATCHER_COMBO,
                CorrelationType.BROADBAND_JAMMING
            ),
            CorrelationType.values().toSet() - coPresence.toSet()
        )
    }

    @Test
    fun `the card of a mixed group is unchanged - shown, same rating, same members`() {
        val a = ble("a"); val t = ble("t", tile)
        for (type in coPresence) {
            val card = correlation(type, a, t, camera())
            assertFalse(type.name, QuietTrackerPolicy.isQuietedCard(card, allThree))
            val shown = QuietTrackerPolicy.visibleCards(listOf(card), allThree, showHidden = false)
            assertEquals(type.name, listOf(card), shown)
            assertEquals(ThreatLevel.HIGH, shown.single().combinedThreatLevel)
            assertEquals(listOf("a", "t", "w"), shown.single().detections.map { it.id })
        }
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
