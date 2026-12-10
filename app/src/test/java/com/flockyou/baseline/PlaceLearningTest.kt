package com.flockyou.baseline

import com.flockyou.baseline.BaselineTestData.AWAY_LAT
import com.flockyou.baseline.BaselineTestData.AWAY_LON
import com.flockyou.baseline.BaselineTestData.DAY
import com.flockyou.baseline.BaselineTestData.HOME_LAT
import com.flockyou.baseline.BaselineTestData.HOME_LON
import com.flockyou.baseline.BaselineTestData.HOUR
import com.flockyou.baseline.BaselineTestData.MINUTE
import com.flockyou.baseline.BaselineTestData.NOW
import com.flockyou.baseline.BaselineTestData.home
import com.flockyou.baseline.BaselineTestData.keysOf
import com.flockyou.baseline.BaselineTestData.wifi
import com.flockyou.baseline.BaselineTestData.work
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class PlaceLearningTest {

    private val utc = TimeZone.getTimeZone("UTC")

    private fun sighting(
        timestamp: Long,
        keys: List<String> = listOf("W:aaaa"),
        placeId: String = "home",
        detectionId: String? = "d1",
        label: String = "Doorbell"
    ) = SightingObservation(placeId, IdentityKind.WIFI, keys, label, "RING_DOORBELL", detectionId, timestamp)

    private fun record(baseline: PlaceBaseline, observation: SightingObservation) =
        PlaceLearning.recordSighting(baseline, observation, PlaceLearning.localDay(observation.timestamp, utc))

    // ==================== Local day ====================

    @Test
    fun `local day follows the time zone`() {
        val berlin = TimeZone.getTimeZone("Europe/Berlin")
        // 2026-01-15 23:30 UTC is already the 16th in Berlin
        val lateEvening = NOW + 11 * HOUR + 30 * MINUTE
        assertEquals(PlaceLearning.localDay(NOW, utc), PlaceLearning.localDay(lateEvening, utc))
        assertEquals(PlaceLearning.localDay(NOW, berlin) + 1, PlaceLearning.localDay(lateEvening, berlin))
        // Negative timestamps round towards the earlier day
        assertEquals(-1L, PlaceLearning.localDay(-1L, utc))
    }

    // ==================== Sightings ====================

    @Test
    fun `first sighting creates an entry`() {
        val baseline = record(PlaceBaseline(placeId = "home"), sighting(NOW))
        val entry = baseline.entries.single()
        assertEquals(1, entry.sightings)
        assertEquals(1, entry.daysSeen)
        assertEquals(NOW, entry.firstSeen)
        assertEquals(NOW, entry.lastSeen)
        assertEquals(listOf("d1"), entry.detectionIds)
        assertFalse(PlaceBaselinePolicy.isBaseline(entry, NOW))
    }

    @Test
    fun `sightings closer together than the interval are counted once`() {
        var baseline = record(PlaceBaseline(placeId = "home"), sighting(NOW))
        repeat(20) { i -> baseline = record(baseline, sighting(NOW + (i + 1) * 20_000L)) }
        val entry = baseline.entries.single()
        // 20 sightings within 7 minutes: still one counted sighting, but last-seen moves
        assertEquals(1, entry.sightings)
        assertEquals(NOW + 400_000L, entry.lastSeen)

        baseline = record(baseline, sighting(NOW + PlaceBaselinePolicy.SIGHTING_MIN_INTERVAL_MS))
        assertEquals(2, baseline.entries.single().sightings)
    }

    @Test
    fun `a continuous burst on one day never makes a device baseline`() {
        var baseline = PlaceBaseline(placeId = "home")
        // Seen every 10 minutes for 20 hours on a single day
        repeat(120) { i -> baseline = record(baseline, sighting(NOW - 12 * HOUR + i * 10 * MINUTE)) }
        val entry = baseline.entries.single()
        assertTrue(entry.sightings >= PlaceBaselinePolicy.MIN_SIGHTINGS)
        assertEquals(1, entry.daysSeen)
        assertFalse(PlaceBaselinePolicy.isBaseline(entry, NOW + 8 * HOUR))
    }

    @Test
    fun `a device becomes baseline on its third day with enough sightings`() {
        var baseline = PlaceBaseline(placeId = "home")
        val start = NOW - 2 * DAY
        // Two sightings a day, an hour apart
        for (day in 0..2) {
            baseline = record(baseline, sighting(start + day * DAY))
            if (day < 2) assertFalse(PlaceBaselinePolicy.isBaseline(baseline.entries.single(), start + day * DAY))
            baseline = record(baseline, sighting(start + day * DAY + HOUR))
        }
        val entry = baseline.entries.single()
        assertEquals(3, entry.daysSeen)
        assertEquals(6, entry.sightings)
        assertTrue(PlaceBaselinePolicy.isBaseline(entry, NOW + HOUR))
    }

    @Test
    fun `three days with too few sightings is not baseline`() {
        var baseline = PlaceBaseline(placeId = "home")
        for (day in 0..2) baseline = record(baseline, sighting(NOW - 2 * DAY + day * DAY))
        val entry = baseline.entries.single()
        assertEquals(3, entry.daysSeen)
        assertEquals(3, entry.sightings)
        assertFalse(PlaceBaselinePolicy.isBaseline(entry, NOW))
    }

    @Test
    fun `a sighting with any shared key updates the same entry and merges keys`() {
        var baseline = record(PlaceBaseline(placeId = "home"), sighting(NOW, keys = listOf("B:mac1", "S:name")))
        baseline = record(baseline, sighting(NOW + HOUR, keys = listOf("S:name", "B:mac2"), detectionId = "d2"))
        val entry = baseline.entries.single()
        assertEquals(setOf("B:mac1", "S:name", "B:mac2"), entry.keys.toSet())
        assertEquals(listOf("d1", "d2"), entry.detectionIds)
        assertEquals(2, entry.sightings)
    }

    @Test
    fun `keys and detection ids per entry are bounded`() {
        var baseline = PlaceBaseline(placeId = "home")
        repeat(20) { i ->
            baseline = record(baseline, sighting(NOW + i * HOUR, keys = listOf("S:stable", "B:mac$i"), detectionId = "d$i"))
        }
        val entry = baseline.entries.single()
        assertEquals(PlaceLearning.MAX_KEYS_PER_ENTRY, entry.keys.size)
        // The key every sighting carries is never pushed out by the rotating ones
        assertTrue("S:stable" in entry.keys)
        assertTrue("B:mac19" in entry.keys)
        assertEquals(PlaceLearning.MAX_DETECTION_IDS_PER_ENTRY, entry.detectionIds.size)
        assertEquals("d19", entry.detectionIds.last())
    }

    @Test
    fun `different identities get separate entries`() {
        var baseline = record(PlaceBaseline(placeId = "home"), sighting(NOW, keys = listOf("W:a")))
        baseline = record(baseline, sighting(NOW, keys = listOf("W:b")))
        assertEquals(2, baseline.entries.size)
    }

    @Test
    fun `an observation without keys is ignored`() {
        val baseline = PlaceBaseline(placeId = "home")
        assertEquals(baseline, record(baseline, sighting(NOW, keys = emptyList())))
    }

    @Test
    fun `an out of order observation does not move an entry back`() {
        var baseline = record(PlaceBaseline(placeId = "home"), sighting(NOW, label = "New label"))
        baseline = record(baseline, sighting(NOW - 3 * DAY, label = "Old label"))
        val entry = baseline.entries.single()
        assertEquals(NOW, entry.lastSeen)
        assertEquals("New label", entry.label)
        assertEquals(1, entry.daysSeen)
    }

    @Test
    fun `the user's not-normal mark survives further sightings`() {
        var baseline = record(PlaceBaseline(placeId = "home"), sighting(NOW - 5 * DAY))
        baseline = baseline.copy(entries = baseline.entries.map { it.copy(excluded = true) })
        for (day in 0..4) {
            baseline = record(baseline, sighting(NOW - 4 * DAY + day * DAY))
            baseline = record(baseline, sighting(NOW - 4 * DAY + day * DAY + HOUR))
        }
        val entry = baseline.entries.single()
        assertTrue(entry.excluded)
        assertTrue(entry.sightings >= PlaceBaselinePolicy.MIN_SIGHTINGS)
        assertFalse(PlaceBaselinePolicy.isBaseline(entry, NOW))
    }

    @Test
    fun `the entry list is bounded and keeps baseline and excluded entries`() {
        val established = BaselineTestData.baselineEntry(listOf("W:keep"), lastSeen = NOW - 20 * DAY)
        val excluded = BaselineTestData.baselineEntry(listOf("W:excluded"), lastSeen = NOW - 25 * DAY, excluded = true)
        var baseline = PlaceBaseline(placeId = "home", entries = listOf(established, excluded))
        repeat(PlaceLearning.MAX_ENTRIES_PER_PLACE + 50) { i ->
            baseline = record(baseline, sighting(NOW + i * 1000L, keys = listOf("W:new$i")))
        }
        assertEquals(PlaceLearning.MAX_ENTRIES_PER_PLACE, baseline.entries.size)
        assertNotNull(baseline.entries.firstOrNull { "W:keep" in it.keys })
        assertNotNull(baseline.entries.firstOrNull { "W:excluded" in it.keys })
        // The oldest one-off sightings were dropped, the newest kept
        assertNull(baseline.entries.firstOrNull { "W:new0" in it.keys })
        assertNotNull(baseline.entries.firstOrNull { "W:new${PlaceLearning.MAX_ENTRIES_PER_PLACE + 49}" in it.keys })
    }

    // ==================== Presence and pruning ====================

    @Test
    fun `a place matures on its third day of presence`() {
        var baseline = PlaceBaseline(placeId = "home")
        fun present(t: Long) { baseline = PlaceLearning.recordPresence(baseline, t, PlaceLearning.localDay(t, utc)) }

        present(NOW)
        present(NOW + HOUR) // same day
        assertEquals(1, baseline.daysPresent)
        present(NOW + DAY)
        assertFalse(PlaceBaselinePolicy.isPlaceMature(baseline))
        assertNull(baseline.maturedAt)
        present(NOW + 2 * DAY)
        assertTrue(PlaceBaselinePolicy.isPlaceMature(baseline))
        assertEquals(NOW + 2 * DAY, baseline.maturedAt)
        // Maturity time does not move afterwards
        present(NOW + 9 * DAY)
        assertEquals(NOW + 2 * DAY, baseline.maturedAt)
        assertEquals(4, baseline.daysPresent)
    }

    @Test
    fun `entries not seen for a long time are forgotten, excluded ones are kept`() {
        val old = BaselineTestData.baselineEntry(listOf("W:old"), lastSeen = NOW - PlaceBaselinePolicy.ENTRY_FORGET_MS - HOUR)
        val oldExcluded = old.copy(keys = listOf("W:oldx"), excluded = true)
        val recent = BaselineTestData.baselineEntry(listOf("W:recent"))
        val pruned = PlaceLearning.prune(PlaceBaseline(placeId = "home", entries = listOf(old, oldExcluded, recent)), NOW)
        assertEquals(listOf(listOf("W:oldx"), listOf("W:recent")), pruned.entries.map { it.keys })
    }

    // ==================== Away ====================

    @Test
    fun `away sightings are merged, expire and are bounded`() {
        val merged = PlaceLearning.recordAway(
            away = mapOf("B:a" to NOW - DAY, "B:stale" to NOW - PlaceBaselinePolicy.AWAY_MEMORY_MS - HOUR),
            observed = mapOf("B:a" to NOW - 2 * DAY, "B:b" to NOW),
            now = NOW
        )
        assertEquals(mapOf("B:a" to NOW - DAY, "B:b" to NOW), merged)

        val many = (0 until PlaceLearning.MAX_AWAY_KEYS + 40).associate { "B:$it" to NOW - it * 1000L }
        val bounded = PlaceLearning.recordAway(emptyMap(), many, NOW)
        assertEquals(PlaceLearning.MAX_AWAY_KEYS, bounded.size)
        assertTrue("B:0" in bounded)
        assertFalse("B:${PlaceLearning.MAX_AWAY_KEYS + 39}" in bounded)
    }

    // ==================== Dwell and suggestions ====================

    private fun dwellFor(days: Int, hoursPerDay: Int, lat: Double = AWAY_LAT, lon: Double = AWAY_LON, places: List<Place> = emptyList()): List<DwellCandidate> {
        var candidates = emptyList<DwellCandidate>()
        for (day in 0 until days) {
            for (tick in 0..(hoursPerDay * 12)) {
                val t = NOW + day * DAY + tick * 5 * MINUTE
                candidates = PlaceLearning.recordDwell(
                    candidates, DwellObservation(lat + (tick % 3) * 0.0001, lon, t), places, PlaceLearning.localDay(t, utc)
                )
            }
        }
        return candidates
    }

    @Test
    fun `long dwell on several days is suggested`() {
        val candidates = dwellFor(days = 3, hoursPerDay = 3)
        val candidate = candidates.single()
        assertEquals(3, candidate.days)
        assertEquals(9 * 60, candidate.dwellMinutes)
        assertEquals(listOf(candidate), PlaceLearning.suggestions(candidates, emptyList()))
        // The centre stays on the cluster
        assertTrue(PlaceBaselinePolicy.distanceMeters(candidate.latitude, candidate.longitude, AWAY_LAT, AWAY_LON) < 30.0)
    }

    @Test
    fun `short or single-day dwell is not suggested`() {
        assertTrue(PlaceLearning.suggestions(dwellFor(days = 1, hoursPerDay = 12), emptyList()).isEmpty())
        assertTrue(PlaceLearning.suggestions(dwellFor(days = 3, hoursPerDay = 1), emptyList()).isEmpty())
    }

    @Test
    fun `passing by repeatedly does not accumulate dwell time`() {
        var candidates = emptyList<DwellCandidate>()
        // One sample a day for 30 days (a spot on the commute)
        for (day in 0 until 30) {
            val t = NOW + day * DAY
            candidates = PlaceLearning.recordDwell(candidates, DwellObservation(AWAY_LAT, AWAY_LON, t), emptyList(), PlaceLearning.localDay(t, utc))
        }
        assertEquals(0, candidates.single().dwellMinutes)
        assertTrue(PlaceLearning.suggestions(candidates, emptyList()).isEmpty())
    }

    @Test
    fun `no dwell is recorded inside an existing place`() {
        assertTrue(dwellFor(days = 3, hoursPerDay = 3, lat = HOME_LAT, lon = HOME_LON, places = listOf(home)).isEmpty())
    }

    @Test
    fun `a spot that became a place or was dismissed is not suggested`() {
        val candidates = dwellFor(days = 3, hoursPerDay = 3)
        val saved = home.copy(id = "new", latitude = AWAY_LAT, longitude = AWAY_LON)
        assertTrue(PlaceLearning.suggestions(candidates, listOf(saved)).isEmpty())
        assertTrue(PlaceLearning.suggestions(candidates.map { it.copy(dismissed = true) }, emptyList()).isEmpty())
    }

    @Test
    fun `distant spots are separate candidates and the list is bounded`() {
        var candidates = emptyList<DwellCandidate>()
        repeat(PlaceLearning.MAX_DWELL_CANDIDATES + 5) { i ->
            val t = NOW + i * HOUR
            candidates = PlaceLearning.recordDwell(
                candidates, DwellObservation(10.0 + i * 0.01, 20.0, t), emptyList(), PlaceLearning.localDay(t, utc)
            )
        }
        assertEquals(PlaceLearning.MAX_DWELL_CANDIDATES, candidates.size)
        // The oldest spots were dropped
        assertTrue(candidates.none { it.latitude < 10.04 })
    }

    @Test
    fun `invalid positions are ignored`() {
        assertTrue(PlaceLearning.recordDwell(emptyList(), DwellObservation(0.0, 0.0, NOW), emptyList()).isEmpty())
        assertTrue(PlaceLearning.recordDwell(emptyList(), DwellObservation(Double.NaN, 1.0, NOW), emptyList()).isEmpty())
    }

    // ==================== Batch ====================

    private fun batchOf(vararg sightings: SightingObservation) = LearningBatch(
        sightings = sightings.toList(),
        presence = sightings.map { PresenceObservation(it.placeId, it.timestamp) }
    )

    @Test
    fun `a batch records presence and sightings per place`() {
        val state = PlaceLearning.applyBatch(
            LearnedState(),
            batchOf(sighting(NOW), sighting(NOW, placeId = "work", keys = listOf("W:w"))),
            places = listOf(home, work), suggestPlaces = false, now = NOW, zone = utc
        )
        assertEquals(setOf("home", "work"), state.baselines.keys)
        assertEquals(1, state.baselines.getValue("home").daysPresent)
        assertEquals(1, state.baselines.getValue("home").entries.size)
    }

    @Test
    fun `nothing is learned at a paused place, what was learned stays`() {
        val before = LearnedState(baselines = mapOf("home" to BaselineTestData.matureBaseline(entries = listOf(BaselineTestData.baselineEntry(listOf("W:old"))))))
        val state = PlaceLearning.applyBatch(
            before, batchOf(sighting(NOW, keys = listOf("W:new"))),
            places = listOf(home.copy(learningPaused = true)), suggestPlaces = false, now = NOW, zone = utc
        )
        assertEquals(before.baselines, state.baselines)
    }

    @Test
    fun `observations for a deleted place are dropped and its baseline removed`() {
        val before = LearnedState(baselines = mapOf("gone" to BaselineTestData.matureBaseline("gone")))
        val state = PlaceLearning.applyBatch(
            before, batchOf(sighting(NOW, placeId = "gone")),
            places = listOf(home), suggestPlaces = false, now = NOW, zone = utc
        )
        assertTrue(state.baselines.isEmpty())
    }

    @Test
    fun `a late batch after a wipe does not bring anything back`() {
        val state = PlaceLearning.applyBatch(
            LearnedState(),
            LearningBatch(
                sightings = listOf(sighting(NOW)),
                presence = listOf(PresenceObservation("home", NOW)),
                away = mapOf("B:tracker" to NOW),
                dwell = listOf(DwellObservation(AWAY_LAT, AWAY_LON, NOW))
            ),
            places = emptyList(), suggestPlaces = false, now = NOW, zone = utc
        )
        assertEquals(LearnedState(), state)
    }

    @Test
    fun `dwell is only kept while suggestions are enabled`() {
        val batch = LearningBatch(dwell = listOf(DwellObservation(AWAY_LAT, AWAY_LON, NOW)))
        val on = PlaceLearning.applyBatch(LearnedState(), batch, listOf(home), suggestPlaces = true, now = NOW, zone = utc)
        assertEquals(1, on.dwell.size)
        val off = PlaceLearning.applyBatch(on, batch, listOf(home), suggestPlaces = false, now = NOW, zone = utc)
        assertTrue(off.dwell.isEmpty())
        // Suggestions work before the first place exists
        val noPlaces = PlaceLearning.applyBatch(LearnedState(), batch, emptyList(), suggestPlaces = true, now = NOW, zone = utc)
        assertEquals(1, noPlaces.dwell.size)
    }

    // ==================== End to end (pure) ====================

    @Test
    fun `a device seen at home for three days becomes suppressible, and not before`() {
        val detection = wifi()
        val keys = keysOf(detection)
        var state = LearnedState()
        val start = NOW - 3 * DAY
        var snapshot = BaselineSnapshot(places = listOf(home))

        for (day in 0..2) {
            for (visit in 0..1) {
                val t = start + day * DAY + visit * HOUR
                // Decision made before this sighting is learned, as in the service
                val assessment = PlaceBaselinePolicy.assessAt(detection, snapshot, HOME_LAT, HOME_LON, t)
                assertFalse("day $day visit $visit", assessment.suppressible)
                state = PlaceLearning.applyBatch(
                    state,
                    batchOf(SightingObservation("home", IdentityKind.WIFI, keys, "Doorbell", null, detection.id, t)),
                    listOf(home), suggestPlaces = false, now = t, zone = utc
                )
                snapshot = snapshot.copy(baselines = state.baselines)
            }
        }
        val after = PlaceBaselinePolicy.assessAt(detection, snapshot, HOME_LAT, HOME_LON, NOW)
        assertTrue(after.suppressible)
        // ...but only at home
        assertFalse(PlaceBaselinePolicy.assessAt(detection, snapshot, AWAY_LAT, AWAY_LON, NOW).suppressible)
        // A device that turns up now is new, because the place has matured meanwhile
        val newcomer = wifi(bssid = "DE:AD:BE:EF:00:01", id = "newcomer")
        assertEquals(BaselineStatus.NEW_AT_PLACE, PlaceBaselinePolicy.assessAt(newcomer, snapshot, HOME_LAT, HOME_LON, NOW).status)
    }

    // ==================== PendingLearning ====================

    @Test
    fun `pending sightings of one identity collapse and keep the detection id`() {
        val pending = PendingLearning()
        pending.addSighting(sighting(NOW, detectionId = "row"))
        pending.addSighting(sighting(NOW + 1000, detectionId = null))
        pending.addSighting(sighting(NOW, keys = listOf("W:other")))
        pending.addSighting(sighting(NOW, keys = emptyList()))
        pending.addPresence("home", NOW)
        pending.addPresence("home", NOW + 5000)
        pending.addAway(listOf("B:t"), NOW)
        pending.addAway(emptyList(), NOW)
        pending.addDwell(DwellObservation(AWAY_LAT, AWAY_LON, NOW))

        val batch = pending.drain()
        assertEquals(2, batch.sightings.size)
        val collapsed = batch.sightings.first { "W:aaaa" in it.keys }
        assertEquals(NOW + 1000, collapsed.timestamp)
        assertEquals("row", collapsed.detectionId)
        assertEquals(listOf(PresenceObservation("home", NOW + 5000)), batch.presence)
        assertEquals(mapOf("B:t" to NOW), batch.away)
        assertEquals(1, batch.dwell.size)
        assertTrue(pending.drain().isEmpty)
    }

    @Test
    fun `pending learning is bounded`() {
        val pending = PendingLearning(maxSightings = 10)
        repeat(50) { pending.addSighting(sighting(NOW, keys = listOf("W:$it"))) }
        repeat(200) { pending.addDwell(DwellObservation(AWAY_LAT, AWAY_LON, NOW + it)) }
        val batch = pending.drain()
        assertEquals(10, batch.sightings.size)
        assertTrue(batch.dwell.size <= 64)
    }
}
