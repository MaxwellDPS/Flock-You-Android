package com.flockyou.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sighting series: the in-memory log, merging of sources, thinning. Invented values only. */
class SightingSeriesTest {

    private fun point(t: Long, lat: Double? = null, lon: Double? = null, rssi: Int? = -70) = SightingPoint(t, lat, lon, rssi)

    // ---- log ----

    @Test
    fun `sightings are kept in order per detection`() {
        val log = DetectionSightingLog()
        log.record("a", 1_000, 1.0, 2.0, -60)
        log.record("b", 1_500, null, null, null)
        log.record("a", 2_000, 1.1, 2.1, -65)
        assertEquals(listOf(point(1_000, 1.0, 2.0, -60), point(2_000, 1.1, 2.1, -65)), log.series("a"))
        assertEquals(listOf(point(1_500, rssi = null)), log.series("b"))
        assertTrue(log.series("unknown").isEmpty())
    }

    @Test
    fun `half a position is no position and an older sighting is not inserted`() {
        val log = DetectionSightingLog()
        log.record("a", 2_000, 1.0, null, -60)
        log.record("a", 1_000, 1.0, 2.0, -60)
        assertEquals(listOf(point(2_000, rssi = -60)), log.series("a"))
    }

    @Test
    fun `a long series stays bounded, keeps its first and its newest sighting and its spread`() {
        val max = 40
        val log = DetectionSightingLog(maxPointsPerDetection = max)
        val n = 5_000
        for (i in 0 until n) log.record("a", i * 5_000L, 1.0, 2.0, -70)
        val series = log.series("a")
        assertTrue("held ${series.size}", series.size in (max / 2)..max)
        assertEquals(0L, series.first().timestamp)
        assertEquals((n - 1) * 5_000L, series.last().timestamp)
        assertEquals(series.sortedBy { it.timestamp }, series)
        // No hole larger than a quarter of the whole span
        val span = series.last().timestamp - series.first().timestamp
        val largestGap = series.zipWithNext { a, b -> b.timestamp - a.timestamp }.max()
        assertTrue("gap $largestGap of $span", largestGap <= span / 4)
    }

    @Test
    fun `the detection recorded longest ago goes when the log is full`() {
        val log = DetectionSightingLog(maxDetections = 3)
        log.record("a", 1, null, null, null)
        log.record("b", 2, null, null, null)
        log.record("c", 3, null, null, null)
        log.record("a", 4, null, null, null) // a is in use again
        log.record("d", 5, null, null, null)
        assertEquals(3, log.size)
        assertTrue(log.series("b").isEmpty())
        assertEquals(2, log.series("a").size)
    }

    @Test
    fun `forget, retention, dropping positions and clear`() {
        val log = DetectionSightingLog()
        log.record("old", 1_000, 1.0, 2.0, -60)
        log.record("new", 9_000, 1.0, 2.0, -60)
        log.record("gone", 9_000, 1.0, 2.0, -60)
        log.forget("gone")
        log.pruneOlderThan(5_000)
        assertTrue(log.series("old").isEmpty())
        assertTrue(log.series("gone").isEmpty())
        log.dropLocations()
        assertEquals(listOf(point(9_000, rssi = -60)), log.series("new"))
        log.clear()
        assertEquals(0, log.size)
    }

    // ---- merge ----

    @Test
    fun `sources are merged in time order and one sighting seen twice is one point`() {
        val own = listOf(point(1_000, rssi = -60), point(40_000, rssi = -62))
        val ledger = listOf(point(1_400, 1.0, 2.0, -61), point(20_000, 1.5, 2.5, -80))
        val merged = SightingSeries.merge(listOf(own, ledger))
        assertEquals(
            listOf(point(1_000, 1.0, 2.0, -60), point(20_000, 1.5, 2.5, -80), point(40_000, rssi = -62)),
            merged
        )
    }

    @Test
    fun `positions can be removed from a series`() {
        val series = listOf(point(1, 1.0, 2.0), point(2))
        assertFalse(SightingSeries.withoutLocations(series).any { it.hasLocation })
        assertEquals(listOf(1L, 2L), SightingSeries.withoutLocations(series).map { it.timestamp })
    }

    // ---- thin ----

    @Test
    fun `a short series is not thinned`() {
        val series = (0 until 10).map { point(it * 1_000L) }
        assertEquals(series, SightingSeries.thin(series, 60))
    }

    @Test
    fun `hundreds of sightings are thinned evenly over time, ends kept`() {
        // A dense first hour (every 5 s) and a sparse second hour (every 10 min)
        val dense = (0 until 720).map { point(it * 5_000L) }
        val sparse = (1..6).map { point(3_600_000L + it * 600_000L) }
        val series = dense + sparse
        val thinned = SightingSeries.thin(series, 60)
        assertTrue(thinned.size <= 60)
        assertEquals(series.first(), thinned.first())
        assertEquals(series.last(), thinned.last())
        assertEquals(thinned.sortedBy { it.timestamp }, thinned)
        // The sparse hour is not crowded out by the dense one
        assertEquals(6, thinned.count { it.timestamp > 3_600_000L })
        assertTrue(thinned.count { it.timestamp <= 3_600_000L } >= 25)
    }

    @Test
    fun `the strongest sighting of a time slot is the one kept`() {
        val series = listOf(point(0, rssi = -90)) +
            (1..98).map { point(it * 1_000L, rssi = if (it == 50) -40 else -85) } +
            listOf(point(99_000, rssi = -90))
        val thinned = SightingSeries.thin(series, 3)
        assertEquals(listOf(0L, 50_000L, 99_000L), thinned.map { it.timestamp })
    }

    @Test
    fun `tiny limits`() {
        val series = (0 until 10).map { point(it * 1_000L) }
        assertTrue(SightingSeries.thin(series, 0).isEmpty())
        assertEquals(listOf(series.last()), SightingSeries.thin(series, 1))
        assertEquals(listOf(series.first(), series.last()), SightingSeries.thin(series, 2))
    }
}
