package com.flockyou.detection.framework

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.EphemeralDetectionRepository
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import com.flockyou.data.repository.DetectionDeduplicator as StoreDeduplicator
import com.flockyou.detection.DetectionDeduplicator as LegacyDeduplicator

/**
 * Item 2 of the v0.0.5 test drive: one AirTag row absorbed sightings of other AirTags.
 * The merging level was the store's composite key (and, for UUID-advertising trackers such as
 * Tile, the first-service-UUID level). Fixture addresses are made up.
 */
class BleIdentityPolicyTest {

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun airTag(mac: String, rssi: Int, method: DetectionMethod = DetectionMethod.AIRTAG_DETECTED) = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = method,
        deviceType = DeviceType.AIRTAG,
        deviceName = "Apple AirTag",
        macAddress = mac,
        rssi = rssi,
        signalStrength = SignalStrength.GOOD,
        threatLevel = ThreatLevel.MEDIUM,
        threatScore = 60,
        manufacturer = "Apple"
    )

    private fun tile(mac: String) = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.TILE_DETECTED,
        deviceType = DeviceType.TILE_TRACKER,
        deviceName = "Tile Tracker",
        macAddress = mac,
        rssi = -70,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = ThreatLevel.MEDIUM,
        threatScore = 55,
        manufacturer = "Tile",
        serviceUuids = "0000feed-0000-1000-8000-00805f9b34fb"
    )

    @Test
    fun `composite level no longer merges two AirTags with different addresses`() {
        // Before the fix: name 0.35 + manufacturer 0.2 + method 0.1 + protocol 0.05 = 0.70 of
        // 0.85 = 0.82 >= 0.70, even with a 48 dB RSSI difference -> merged.
        val stored = airTag("C3:00:00:00:00:38", rssi = -42)
        val other = airTag("C9:00:00:00:00:9E", rssi = -90)
        assertNull(StoreDeduplicator().findMatch(other, listOf(stored)))
        assertNull(StoreDeduplicator().findMatch(other.copy(rssi = -43), listOf(stored)))
    }

    @Test
    fun `composite level still matches the same address`() {
        val stored = airTag("C3:00:00:00:00:38", rssi = -60)
        assertNotNull(StoreDeduplicator().findMatch(airTag("c3:00:00:00:00:38", rssi = -61), listOf(stored)))
    }

    @Test
    fun `composite level is unchanged for WiFi`() {
        fun wifi(bssid: String) = Detection(
            protocol = DetectionProtocol.WIFI,
            detectionMethod = DetectionMethod.SSID_PATTERN,
            deviceType = DeviceType.FLOCK_SAFETY_CAMERA,
            deviceName = "Flock camera",
            macAddress = bssid,
            rssi = -60,
            signalStrength = SignalStrength.GOOD,
            threatLevel = ThreatLevel.HIGH,
            manufacturer = "Flock"
        )
        assertNotNull(StoreDeduplicator().findMatch(wifi("00:11:22:00:00:02"), listOf(wifi("00:11:22:00:00:01"))))
    }

    @Test
    fun `AirTags from the test drive stay separate rows in the store`() = runTest {
        val repo = EphemeralDetectionRepository(StoreDeduplicator())
        val macs = listOf("C3:90:00:00:00:01", "C9:0C:00:00:00:02", "CA:71:00:00:00:03",
            "C1:93:00:00:00:04", "EF:8B:00:00:00:05", "EB:15:00:00:00:06")
        macs.forEachIndexed { i, mac -> repo.upsertDetectionWithResult(airTag(mac, if (i % 2 == 0) -42 else -90)) }
        val rows = repo.getAllDetectionsSnapshot()
        assertEquals(macs.size, rows.size)
        assertTrue(rows.all { it.seenCount == 1 })
    }

    @Test
    fun `two Tiles sharing the Tile service UUID stay separate rows`() = runTest {
        val repo = EphemeralDetectionRepository(StoreDeduplicator())
        repo.upsertDetectionWithResult(tile("D7:00:00:00:00:0A"))
        repo.upsertDetectionWithResult(tile("E1:00:00:00:00:0B"))
        assertEquals(2, repo.getAllDetectionsSnapshot().size)
    }

    @Test
    fun `same address still updates its row`() = runTest {
        val repo = EphemeralDetectionRepository(StoreDeduplicator())
        repo.upsertDetectionWithResult(tile("D7:00:00:00:00:0A"))
        repo.upsertDetectionWithResult(tile("D7:00:00:00:00:0A").copy(detectionMethod = DetectionMethod.TRACKER_FOLLOWING, threatScore = 75))
        assertEquals(1, repo.getAllDetectionsSnapshot().size)
    }

    @Test
    fun `detection-level deduplicator applies the same rule`() {
        val a = tile("D7:00:00:00:00:0A")
        val b = tile("E1:00:00:00:00:0B")
        assertNull(LegacyDeduplicator().findMatch(b, listOf(a)))
        assertNotNull(LegacyDeduplicator().findMatch(a, listOf(a)))
    }

    @Test
    fun `policy only binds BLE detections that carry an address`() {
        assertTrue(BleIdentityPolicy.requiresExactAddressMatch(tile("D7:00:00:00:00:0A")))
        assertTrue(!BleIdentityPolicy.requiresExactAddressMatch(tile("D7:00:00:00:00:0A").copy(macAddress = null)))
        assertTrue(!BleIdentityPolicy.requiresExactAddressMatch(tile("D7:00:00:00:00:0A").copy(protocol = DetectionProtocol.WIFI)))
    }
}
