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
        // The precise fix at 300 m takes the place of the coarse one; 700 m is a second place
        val points = listOf(point(0, 0.0, 2_000.0), point(6, 300.0, 10.0), point(12, 700.0, 10.0))
        assertEquals(2, DistinctPlaces.count(points))
        // Precise places outside the coarse circle are counted beside it
        assertEquals(3, DistinctPlaces.count(listOf(point(0, 0.0, 2_000.0), point(6, 2_300.0, 10.0), point(12, 2_900.0, 10.0))))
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

    private fun still(tMin: Int, metersNorth: Double, lastMotionMin: Int) =
        DistinctPlaces.Point(tMin * minute, north(metersNorth), -122.0, 0.0, lastMotionMin * minute)

    @Test
    fun `a phone that has not moved counts one place whatever the fixes say`() {
        // Exact-looking fixes 80 to 300 m apart, no motion since before the first sighting
        val points = listOf(still(10, 0.0, 0), still(16, 80.0, 0), still(22, 300.0, 0), still(28, -250.0, 0))
        assertEquals(1, DistinctPlaces.count(points))
    }

    @Test
    fun `motion between sightings lets a new place count`() {
        val points = listOf(still(10, 0.0, 0), still(16, 80.0, 13), still(22, 300.0, 20))
        assertEquals(3, DistinctPlaces.count(points))
    }

    @Test
    fun `motion before the last counted place does not count again`() {
        // Moved once (minute 13), then lay still: the later drift is not a third place
        val points = listOf(still(10, 0.0, 0), still(16, 80.0, 13), still(22, 200.0, 13), still(28, -150.0, 13))
        assertEquals(2, DistinctPlaces.count(points))
    }

    @Test
    fun `a journey the sensor missed still counts beyond the override distance`() {
        val points = listOf(still(10, 0.0, 0), still(16, 700.0, 0), still(22, 1_500.0, 0))
        assertEquals(3, DistinctPlaces.count(points))
    }

    @Test
    fun `a cell-tower fix around the held position is not a second place`() {
        // Pixel 8 lying at home, 2026-12-18: satellite fix (10 m), then at a service start a
        // network fix 767 m away with 1,509 m accuracy, then satellite fixes at home again
        val points = listOf(point(0, 0.0, 10.0), point(59, 767.0, 1509.0), point(62, 5.0, 8.1), point(100, -3.0, 4.2))
        assertEquals(1, DistinctPlaces.count(points))
    }

    @Test
    fun `a cell-tower fix further away than its own accuracy is a second place`() {
        assertEquals(2, DistinctPlaces.count(listOf(point(0, 0.0, 10.0), point(30, 4000.0, 1509.0))))
    }

    @Test
    fun `a precise fix inside a counted cell-tower fix is the same place`() {
        // Pixel 9 Pro XL indoors, 2026-12-18: 19,593 m accuracy, then a satellite fix 195 m
        // away, then cell-tower fixes 376 m away (2,038 m accuracy)
        val points = listOf(point(0, 0.0, 19_593.0), point(7, 195.0, 2.0), point(15, 376.0, 2_038.0))
        assertEquals(1, DistinctPlaces.count(points))
    }
}
