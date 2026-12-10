package com.flockyou.baseline

import com.flockyou.baseline.BaselineTestData.NOW
import com.flockyou.baseline.BaselineTestData.home
import com.flockyou.baseline.BaselineTestData.work
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaceBaselineCodecTest {

    @Test
    fun `places round trip`() {
        val places = listOf(home, work.copy(learningPaused = true, createdAt = NOW))
        assertEquals(places, PlaceBaselineCodec.decodePlaces(PlaceBaselineCodec.encodePlaces(places)))
    }

    @Test
    fun `baseline round trips`() {
        val baseline = BaselineTestData.matureBaseline(
            entries = listOf(
                BaselineTestData.baselineEntry(listOf("W:a", "S:b"), detectionIds = listOf("d1", "d2")),
                BaselineTestData.baselineEntry(listOf("B:c"), excluded = true).copy(kind = IdentityKind.BLE, deviceType = "TILE_TRACKER")
            )
        )
        assertEquals(baseline, PlaceBaselineCodec.decodeBaseline(PlaceBaselineCodec.encodeBaseline(baseline), "home"))
        // A baseline that has not matured keeps a null maturity time
        val young = PlaceBaseline(placeId = "home", daysPresent = 1, lastPresentDay = 20000)
        assertEquals(young, PlaceBaselineCodec.decodeBaseline(PlaceBaselineCodec.encodeBaseline(young), "home"))
    }

    @Test
    fun `away and dwell round trip`() {
        val away = mapOf("B:a" to NOW, "B:b" to NOW - 5)
        assertEquals(away, PlaceBaselineCodec.decodeAway(PlaceBaselineCodec.encodeAway(away)))
        val dwell = listOf(DwellCandidate(id = "c1", latitude = 1.5, longitude = 2.5, samples = 3, dwellMinutes = 40, days = 2, lastDay = 9, lastTick = NOW, dismissed = true))
        assertEquals(dwell, PlaceBaselineCodec.decodeDwell(PlaceBaselineCodec.encodeDwell(dwell)))
    }

    @Test
    fun `unreadable input decodes to the empty value`() {
        for (bad in listOf(null, "", "   ", "not json", "{", "42", "{\"a\":1}")) {
            assertTrue("places <$bad>", PlaceBaselineCodec.decodePlaces(bad).isEmpty())
            assertTrue("dwell <$bad>", PlaceBaselineCodec.decodeDwell(bad).isEmpty())
        }
        for (bad in listOf(null, "", "not json", "[1,2]", "[")) {
            assertTrue("away <$bad>", PlaceBaselineCodec.decodeAway(bad).isEmpty())
            assertEquals("baseline <$bad>", PlaceBaseline(placeId = "p"), PlaceBaselineCodec.decodeBaseline(bad, "p"))
        }
    }

    @Test
    fun `missing fields keep their defaults`() {
        val places = PlaceBaselineCodec.decodePlaces("""[{"id":"p1","name":"Cabin","latitude":46.5,"longitude":7.5}]""")
        val place = places.single()
        assertEquals(PlaceKind.CUSTOM, place.kind)
        assertEquals(PlaceBaselinePolicy.DEFAULT_RADIUS_M, place.radiusMeters)
        assertEquals(false, place.learningPaused)

        val baseline = PlaceBaselineCodec.decodeBaseline("""{"entries":[{"keys":["W:a"]}]}""", "p1")
        assertEquals("p1", baseline.placeId)
        val entry = baseline.entries.single()
        assertEquals(IdentityKind.WIFI, entry.kind)
        assertEquals(0, entry.sightings)
        assertEquals(false, entry.excluded)
        assertTrue(entry.detectionIds.isEmpty())
    }

    @Test
    fun `rows that cannot be used are dropped`() {
        val places = PlaceBaselineCodec.decodePlaces(
            """[
                {"id":"ok","name":"Home","kind":"HOME","latitude":52.5,"longitude":13.4,"radiusMeters":100},
                {"id":"","name":"No id","latitude":52.5,"longitude":13.4},
                {"id":"nowhere","name":"Null island","latitude":0.0,"longitude":0.0},
                {"id":"badkind","name":"X","kind":"MOON_BASE","latitude":52.5,"longitude":13.4},
                null
            ]"""
        )
        assertEquals(listOf("ok"), places.map { it.id })

        val baseline = PlaceBaselineCodec.decodeBaseline(
            """{"entries":[{"keys":["W:a"]},{"keys":[]},{"keys":["W:b"],"kind":"SMOKE_SIGNAL"},null]}""", "p"
        )
        assertEquals(listOf(listOf("W:a")), baseline.entries.map { it.keys })
    }

    @Test
    fun `an out of range radius is clamped`() {
        val places = PlaceBaselineCodec.decodePlaces(
            """[{"id":"a","name":"A","latitude":1.0,"longitude":1.0,"radiusMeters":5},
                {"id":"b","name":"B","latitude":1.0,"longitude":1.0,"radiusMeters":999999}]"""
        )
        assertEquals(listOf(PlaceBaselinePolicy.MIN_RADIUS_M, PlaceBaselinePolicy.MAX_RADIUS_M), places.map { it.radiusMeters })
    }

    @Test
    fun `the stored place id always wins over the content`() {
        val json = PlaceBaselineCodec.encodeBaseline(PlaceBaseline(placeId = "other", daysPresent = 2))
        assertEquals("mine", PlaceBaselineCodec.decodeBaseline(json, "mine").placeId)
    }
}
