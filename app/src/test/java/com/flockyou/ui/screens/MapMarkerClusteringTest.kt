package com.flockyou.ui.screens

import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class MapMarkerClusteringTest {

    private fun point(
        id: String,
        lat: Double,
        lon: Double,
        level: ThreatLevel = ThreatLevel.LOW
    ) = MapPoint(id = id, latitude = lat, longitude = lon, threatLevel = level, title = "T", snippet = "S")

    @Test
    fun `points far apart give separate clusters`() {
        val points = listOf(
            point("a", 47.6000, -122.3000),
            point("b", 47.7000, -122.4000),
            point("c", 40.0000, -100.0000)
        )
        val clusters = clusterMarkers(points, zoom = 10)
        assertEquals(3, clusters.size)
        assertTrue(clusters.all { it.isSingle })
        assertEquals(setOf("p:a", "p:b", "p:c"), clusters.map { it.id }.toSet())
    }

    @Test
    fun `close points merge below the individual zoom`() {
        val points = listOf(
            point("a", 47.60011, -122.30011, ThreatLevel.LOW),
            point("b", 47.60013, -122.30014, ThreatLevel.CRITICAL),
            point("c", 47.60017, -122.30018, ThreatLevel.MEDIUM)
        )
        val clusters = clusterMarkers(points, zoom = 12)
        assertEquals(1, clusters.size)
        val cluster = clusters.single()
        assertEquals(3, cluster.count)
        // Highest by severity, not by enum ordinal
        assertEquals(ThreatLevel.CRITICAL, cluster.highestThreatLevel)
        assertEquals((47.60011 + 47.60013 + 47.60017) / 3, cluster.latitude, 1e-9)
    }

    @Test
    fun `close points stay individual from the individual zoom up`() {
        val points = listOf(
            point("a", 47.60011, -122.30011),
            point("b", 47.60013, -122.30014)
        )
        val clusters = clusterMarkers(points, zoom = MAP_INDIVIDUAL_ZOOM)
        assertEquals(2, clusters.size)
        assertEquals(listOf("p:a", "p:b"), clusters.map { it.id })
    }

    @Test
    fun `cluster ids stay stable when an unrelated point is added`() {
        val base = listOf(
            point("a", 47.60011, -122.30011),
            point("b", 47.60013, -122.30014),
            point("solo", 47.7, -122.4)
        )
        val before = clusterMarkers(base, zoom = 12).map { it.id }.toSet()
        val after = clusterMarkers(base + point("far", -33.9, 151.2), zoom = 12).map { it.id }.toSet()
        assertTrue(after.containsAll(before))
        assertEquals(before.size + 1, after.size)
    }

    @Test
    fun `negative coordinates bucket and round trip ids`() {
        val points = listOf(
            point("a", -33.86881, 151.20931),
            point("b", -33.86882, 151.20932),
            point("c", -33.86881, -151.20931)
        )
        val clusters = clusterMarkers(points, zoom = 10)
        assertEquals(2, clusters.size)
        assertEquals(clusters.size, clusters.map { it.id }.toSet().size)
    }

    @Test
    fun `effective zoom only changes across the threshold`() {
        assertEquals(effectiveClusterZoom(4), effectiveClusterZoom(14))
        assertEquals(effectiveClusterZoom(15), effectiveClusterZoom(19))
        assertTrue(effectiveClusterZoom(14) != effectiveClusterZoom(15))
    }

    @Test
    fun `5000 points cluster quickly`() {
        val random = Random(42)
        val points = List(5_000) {
            point("p$it", 47.0 + random.nextDouble() * 0.5, -122.0 - random.nextDouble() * 0.5)
        }
        clusterMarkers(points, zoom = 10) // warm-up (class loading, JIT)
        val start = System.nanoTime()
        val clusters = clusterMarkers(points, zoom = 10)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertEquals(5_000, clusters.sumOf { it.count })
        assertTrue("clustering took $elapsedMs ms", elapsedMs < 100)
    }
}
