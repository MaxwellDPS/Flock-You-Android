package com.flockyou.data.repository

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * "Recent" and "expired" go by last seen. Rows keep `timestamp` = first seen; judged by that,
 * the retention delete removed the row of a device that is still being seen and the
 * correlation window lost it. The in-memory store is tested here; the Room queries
 * (DetectionDao.getRecentDetections / deleteOldDetections) state the same rule in SQL.
 */
class DetectionLastSeenRecencyTest {

    private val hour = 60 * 60 * 1000L
    private val now = 1_700_000_000_000L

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

    private fun noThrottle() = mockk<DetectionDeduplicator>(relaxed = true).apply {
        every { shouldThrottle(any()) } returns false
        every { findMatch(any(), any()) } returns null
    }

    private fun row(id: String, firstSeen: Long, lastSeen: Long = firstSeen) = Detection(
        id = id,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = DeviceType.BODY_CAMERA,
        macAddress = "AA:00:00:00:00:${id.takeLast(2)}",
        rssi = -60,
        signalStrength = SignalStrength.GOOD,
        threatLevel = ThreatLevel.MEDIUM,
        timestamp = firstSeen,
        lastSeenTimestamp = lastSeen
    )

    private suspend fun repoWith(vararg rows: Detection) = EphemeralDetectionRepository(noThrottle()).also { repo ->
        rows.forEach { repo.upsertDetectionWithResult(it) }
    }

    @Test
    fun `policy - last seen is the later of the two times`() {
        assertEquals(now, DetectionUpsertPolicy.lastSeenAt(row("r-01", now - 9 * hour, now)))
        assertEquals(now, DetectionUpsertPolicy.lastSeenAt(row("r-02", now, 0)))
    }

    @Test
    fun `retention keeps a row first seen before the cutoff that is still being seen`() = runTest {
        val active = row("r-01", firstSeen = now - 30 * 24 * hour, lastSeen = now - 5 * 60_000)
        val gone = row("r-02", firstSeen = now - 30 * 24 * hour, lastSeen = now - 29 * 24 * hour)
        val fresh = row("r-03", firstSeen = now - hour)
        val repo = repoWith(active, gone, fresh)

        repo.deleteOldDetections(now - 7 * 24 * hour)

        assertEquals(setOf("r-01", "r-03"), repo.getAllDetectionsSnapshot().map { it.id }.toSet())
    }

    @Test
    fun `retention still deletes a row seen once before the cutoff (unchanged)`() = runTest {
        val repo = repoWith(row("r-01", now - 8 * 24 * hour), row("r-02", now - 6 * 24 * hour))
        repo.deleteOldDetections(now - 7 * 24 * hour)
        assertEquals(listOf("r-02"), repo.getAllDetectionsSnapshot().map { it.id })
    }

    @Test
    fun `recent detections include a long-lived row seen inside the window`() = runTest {
        val persisting = row("r-01", firstSeen = now - 2 * hour, lastSeen = now - 60_000)
        val gone = row("r-02", firstSeen = now - 2 * hour, lastSeen = now - hour)
        val fresh = row("r-03", firstSeen = now - 5 * 60_000)
        val repo = repoWith(persisting, gone, fresh)

        val recent = repo.getRecentDetections(now - 10 * 60_000).first()

        assertEquals(setOf("r-01", "r-03"), recent.map { it.id }.toSet())
    }
}
