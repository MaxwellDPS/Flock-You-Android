package com.flockyou.ui.screens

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

class DetectionDetailStateTest {

    private val now = 1_700_000_000_000L

    private fun d(
        id: String,
        type: DeviceType = DeviceType.AIRTAG,
        mac: String? = null,
        lat: Double? = null,
        lon: Double? = null,
        manufacturer: String? = null,
        ts: Long = now
    ) = Detection(
        id = id,
        timestamp = ts,
        lastSeenTimestamp = ts,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = type,
        macAddress = mac,
        latitude = lat,
        longitude = lon,
        manufacturer = manufacturer,
        rssi = -60,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = ThreatLevel.MEDIUM,
        threatScore = 50
    )

    @Test
    fun `dedupeRelated drops self and repeats, keeping first occurrence order`() {
        val a = d("a")
        val b = d("b")
        val self = d("self")
        assertEquals(listOf("a", "b"), dedupeRelated("self", listOf(a, self, b, a, b)).map { it.id })
        assertTrue(dedupeRelated("x", emptyList()).isEmpty())
    }

    @Test
    fun `relatedFromList orders by relevance and is not capped below the limit`() {
        val self = d("self", mac = "AA:BB:CC:00:11:22", lat = 40.0, lon = -90.0, manufacturer = "Apple")
        val sameMac = d("mac", type = DeviceType.TILE_TRACKER, mac = "aa:bb:cc:00:11:22")
        val nearby = d("near", type = DeviceType.RING_DOORBELL, lat = 40.001, lon = -90.001)
        val far = d("far", type = DeviceType.RING_DOORBELL, lat = 41.0, lon = -90.0)
        val sameMaker = d("maker", manufacturer = "Apple", ts = now - 10)
        val sameType = d("type", ts = now - 20)
        val many = (1..20).map { d("t$it", ts = now - 100 - it) }
        val all = listOf(self, far, sameType, sameMaker, nearby, sameMac) + many
        val related = relatedFromList(self, all, limit = 100)
        assertEquals(listOf("mac", "near", "maker", "type"), related.take(4).map { it.id })
        assertFalse(related.any { it.id == "self" || it.id == "far" })
        // Every same-type row is kept (no cap of 5 or 10)
        assertEquals(4 + many.size, related.size)
        assertEquals(related.size, related.map { it.id }.toSet().size)
        assertEquals(3, relatedFromList(self, all, limit = 3).size)
    }

    @Test
    fun `resolver uses the live row, falls back to the store once, and reports deletion`() {
        val row = d("x")
        val resolver = DetailDetectionResolver()
        // Not in the live list yet: the store is asked once
        assertTrue(resolver.needsFallback(null))
        assertEquals(DetailLookupResult.Loading, resolver.resolve(null))
        resolver.onFallback(row)
        assertEquals(DetailLookupResult.Found(row), resolver.resolve(null))
        assertFalse(resolver.needsFallback(null))

        // The live row arrives and wins
        val live = row.copy(userNote = "n")
        assertEquals(DetailLookupResult.Found(live), resolver.resolve(live))

        // Seen live and then gone: deleted, no new store lookup
        assertFalse(resolver.needsFallback(null))
        assertEquals(DetailLookupResult.NotFound, resolver.resolve(null))
    }

    @Test
    fun `resolver reports not found when the store has nothing`() {
        val resolver = DetailDetectionResolver()
        assertTrue(resolver.needsFallback(null))
        resolver.onFallback(null)
        assertEquals(DetailLookupResult.NotFound, resolver.resolve(null))
        assertFalse(resolver.needsFallback(null))
    }

    @Test
    fun `detail state defaults to loading with nothing selected`() {
        val s = DetectionDetailUiState()
        assertTrue(s.isLoading)
        assertEquals(null, s.detection)
        assertTrue(s.related.isEmpty())
        assertFalse(s.isAnalyzing)
    }
}
