package com.flockyou.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CellSightingPolicyTest {

    private val minute = 60_000L
    private val home = LastSighting(timestampMs = 0L, latitude = 47.6062, longitude = -122.3321)

    @Test
    fun `cell change records a sighting`() {
        assertTrue(shouldRecordSighting("111", home, "222", 1_000L, home.latitude, home.longitude))
    }

    @Test
    fun `first observation records a sighting`() {
        assertTrue(shouldRecordSighting(null, null, "111", 0L, null, null))
    }

    @Test
    fun `same cell without a previous sighting records one`() {
        assertTrue(shouldRecordSighting("111", null, "111", 0L, null, null))
    }

    @Test
    fun `same cell and place within 15 minutes is not recorded`() {
        assertFalse(shouldRecordSighting("111", home, "111", 14 * minute, home.latitude, home.longitude))
    }

    @Test
    fun `same cell after 15 minutes is recorded`() {
        assertTrue(shouldRecordSighting("111", home, "111", 15 * minute, home.latitude, home.longitude))
    }

    @Test
    fun `moving 200 m on the same cell is recorded`() {
        // ~0.0018 degrees of latitude is ~200 m
        val lat = home.latitude!! + 0.0019
        assertTrue(CellSightingPolicy.haversineMeters(home.latitude!!, home.longitude!!, lat, home.longitude!!) >= 200.0)
        assertTrue(shouldRecordSighting("111", home, "111", minute, lat, home.longitude))
    }

    @Test
    fun `moving less than 200 m on the same cell is not recorded`() {
        val lat = home.latitude!! + 0.001 // ~111 m
        assertFalse(shouldRecordSighting("111", home, "111", minute, lat, home.longitude))
    }

    @Test
    fun `missing location now falls back to the time rule`() {
        assertFalse(shouldRecordSighting("111", home, "111", minute, null, null))
        assertTrue(shouldRecordSighting("111", home, "111", 16 * minute, null, null))
    }

    @Test
    fun `missing location in the last sighting falls back to the time rule`() {
        val noFix = LastSighting(0L, null, null)
        assertFalse(shouldRecordSighting("111", noFix, "111", minute, 10.0, 10.0))
        assertTrue(shouldRecordSighting("111", noFix, "111", 15 * minute, 10.0, 10.0))
    }

    @Test
    fun `haversine of one degree of latitude is about 111 km`() {
        assertEquals(111_195.0, CellSightingPolicy.haversineMeters(0.0, 0.0, 1.0, 0.0), 100.0)
    }
}
