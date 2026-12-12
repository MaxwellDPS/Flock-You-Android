package com.flockyou.detection.framework

import org.junit.Assert.assertEquals
import org.junit.Test

/** Position error must not count as movement ([DistinctPlaces]). */
class DistinctPlacesAccuracyTest {
    private val minute = 60_000L
    // About 1.11 m of latitude per 0.00001 degree
    private fun north(meters: Double) = 37.0 + meters / 111_195.0

    private fun point(tMin: Int, metersNorth: Double, accuracy: Double = 0.0) =
        DistinctPlaces.Point(tMin * minute, north(metersNorth), -122.0, accuracy)

    @Test
    fun `indoor drift with a coarse fix stays one place`() {
        // Phone on a desk: fixes wander 60 to 90 m, each reported with 46 m accuracy
        val points = listOf(
            point(0, 0.0, 46.0), point(6, 70.0, 46.0), point(12, -60.0, 46.0),
            point(18, 90.0, 46.0), point(24, -80.0, 46.0)
        )
        assertEquals(1, DistinctPlaces.count(points))
    }

    @Test
    fun `the same drift without accuracy counts as before`() {
        val points = listOf(point(0, 0.0), point(6, 70.0), point(12, -60.0))
        assertEquals(3, DistinctPlaces.count(points))
    }

    @Test
    fun `real movement with good fixes still counts every place`() {
        val points = listOf(point(0, 0.0, 8.0), point(6, 400.0, 8.0), point(12, 900.0, 12.0))
        assertEquals(3, DistinctPlaces.count(points))
    }

    @Test
    fun `a move just past radius plus both accuracies is a new place`() {
        assertEquals(1, DistinctPlaces.count(listOf(point(0, 0.0, 10.0), point(6, 69.0, 10.0))))
        assertEquals(2, DistinctPlaces.count(listOf(point(0, 0.0, 10.0), point(6, 72.0, 10.0))))
    }

    @Test
    fun `a very coarse fix cannot swallow places beyond the cap`() {
        // First fix is a cell-tower position, 2 km wide: its allowance is capped at 100 m
        val points = listOf(point(0, 0.0, 2_000.0), point(6, 300.0, 10.0), point(12, 700.0, 10.0))
        assertEquals(3, DistinctPlaces.count(points))
    }

    @Test
    fun `ledger carries the accuracy of each sighting`() {
        val ledger = TrackerFollowingLedger()
        fun see(tMin: Int, metersNorth: Double, accuracy: Float?) = ledger.record(
            "AA:BB:CC:00:00:01", "AIRTAG", "fam", -60, north(metersNorth), -122.0, tMin * minute + 1, accuracy
        )
        see(0, 0.0, 46f); see(6, 70.0, 46f); see(12, -60.0, 46f)
        assertEquals(1, ledger.summary("AA:BB:CC:00:00:01")!!.distinctPlaces)

        val moving = TrackerFollowingLedger()
        fun go(tMin: Int, metersNorth: Double) = moving.record(
            "AA:BB:CC:00:00:02", "AIRTAG", "fam", -60, north(metersNorth), -122.0, tMin * minute + 1, 8f
        )
        go(0, 0.0); go(6, 400.0); go(12, 900.0)
        assertEquals(3, moving.summary("AA:BB:CC:00:00:02")!!.distinctPlaces)
    }
}
