package com.flockyou.data.repository

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The service-UUID level of the upsert: a sighting may only fold into a row of the same device
 * type that was seen within the last hour, and a SIG-assigned (product family) UUID is no
 * identity without an agreeing name or address. Before, the first UUID alone matched any row
 * that ever advertised it, so a second tracker landed in a weeks-old row: no alert, and the
 * old location overwritten. UUIDs, names and addresses are made up.
 */
class ServiceUuidUpsertMatchTest {

    private val hour = 60 * 60 * 1000L
    private val t0 = 1_700_000_000_000L

    // Vendor-specific 128-bit UUID (not on the Bluetooth base) and a SIG-assigned 16-bit one
    private val vendorUuid = "7d2e1a40-3c5b-4f6e-9a11-0c2b4d6e8f01"
    private val sigUuid = "0000feed-0000-1000-8000-00805f9b34fb"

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

    /** No throttle and no composite-key match, so only the UUID level can merge. */
    private fun uuidLevelOnly() = mockk<DetectionDeduplicator>(relaxed = true).apply {
        every { shouldThrottle(any()) } returns false
        every { findMatch(any(), any()) } returns null
    }

    private fun sighting(
        uuid: String,
        seenAt: Long,
        type: DeviceType = DeviceType.GENERIC_BLE_TRACKER,
        name: String? = null,
        mac: String? = null,
        lat: Double = 10.0,
        patterns: String? = null
    ) = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.BLE_SERVICE_UUID,
        deviceType = type,
        deviceName = name,
        macAddress = mac,
        rssi = -60,
        signalStrength = SignalStrength.GOOD,
        latitude = lat,
        longitude = 20.0,
        threatLevel = ThreatLevel.MEDIUM,
        threatScore = 55,
        serviceUuids = uuid,
        matchedPatterns = patterns,
        timestamp = seenAt,
        lastSeenTimestamp = seenAt
    )

    // ---------------- Policy ----------------

    @Test
    fun `policy - SIG-assigned UUIDs are family UUIDs, vendor 128-bit ones are not`() {
        assertTrue(DetectionUpsertPolicy.isSharedFamilyUuid(sigUuid))
        assertTrue(DetectionUpsertPolicy.isSharedFamilyUuid("0000FD84-0000-1000-8000-00805F9B34FB"))
        assertFalse(DetectionUpsertPolicy.isSharedFamilyUuid(vendorUuid))
    }

    @Test
    fun `policy - the window is one hour and is measured from last seen, not first seen`() {
        assertEquals(hour, DetectionUpsertPolicy.SERVICE_UUID_MATCH_WINDOW_MS)
        // First seen three weeks ago, still seen ten minutes ago: the same device
        val longLived = sighting(vendorUuid, t0 - 21 * 24 * hour).copy(lastSeenTimestamp = t0 - 10 * 60_000)
        assertTrue(DetectionUpsertPolicy.mayMergeByServiceUuid(sighting(vendorUuid, t0), longLived))
        // Exactly at the edge still merges, one millisecond past it does not
        assertTrue(DetectionUpsertPolicy.mayMergeByServiceUuid(sighting(vendorUuid, t0), sighting(vendorUuid, t0 - hour)))
        assertFalse(DetectionUpsertPolicy.mayMergeByServiceUuid(sighting(vendorUuid, t0), sighting(vendorUuid, t0 - hour - 1)))
    }

    @Test
    fun `policy - the UUID must be one the row advertises, not a substring of another`() {
        val stored = sighting("$vendorUuid-extra", t0 - 60_000)
        assertFalse(DetectionUpsertPolicy.mayMergeByServiceUuid(sighting(vendorUuid, t0), stored))
        val second = sighting("0000aaaa-1111-2222-3333-444455556666, ${vendorUuid.uppercase()}", t0 - 60_000)
        assertTrue(DetectionUpsertPolicy.mayMergeByServiceUuid(sighting(vendorUuid, t0), second))
    }

    @Test
    fun `policy - a placeholder name equal to the device type is not identity`() {
        val generic = DeviceType.TILE_TRACKER.displayName
        val stored = sighting(sigUuid, t0 - 60_000, type = DeviceType.TILE_TRACKER, name = generic)
        val incoming = sighting(sigUuid, t0, type = DeviceType.TILE_TRACKER, name = generic)
        assertFalse(DetectionUpsertPolicy.mayMergeByServiceUuid(incoming, stored))
    }

    @Test
    fun `policy - test-mode and real rows never match by UUID`() {
        val stored = sighting(vendorUuid, t0 - 60_000)
        val test = sighting(vendorUuid, t0, patterns = "[TEST_MODE]")
        assertFalse(DetectionUpsertPolicy.mayMergeByServiceUuid(test, stored))
    }

    @Test
    fun `policy - of several candidates the most recently seen one is taken`() {
        val older = sighting(vendorUuid, t0 - 40 * 60_000)
        val newer = sighting(vendorUuid, t0 - 5 * 60_000)
        val match = DetectionUpsertPolicy.serviceUuidMatch(sighting(vendorUuid, t0), listOf(older, newer))
        assertEquals(newer.id, match?.id)
        assertNull(DetectionUpsertPolicy.serviceUuidMatch(sighting(vendorUuid, t0), emptyList()))
    }

    // ---------------- Ephemeral repository ----------------

    @Test
    fun `ephemeral - a recent row of the same type and UUID is seen again (unchanged)`() = runTest {
        val repo = EphemeralDetectionRepository(uuidLevelOnly())
        val first = sighting(vendorUuid, t0)
        repo.upsertDetectionWithResult(first)

        val result = repo.upsertDetectionWithResult(sighting(vendorUuid, t0 + 10 * 60_000, lat = 10.001))

        assertEquals(UpsertResult.Outcome.SEEN_AGAIN, result.outcome)
        val stored = repo.getAllDetectionsSnapshot().single()
        assertEquals(first.id, stored.id)
        assertEquals(2, stored.seenCount)
    }

    @Test
    fun `ephemeral - a row last seen weeks ago is not reused, its location is kept`() = runTest {
        val repo = EphemeralDetectionRepository(uuidLevelOnly())
        val old = sighting(vendorUuid, t0 - 21 * 24 * hour, lat = 10.0)
        repo.upsertDetectionWithResult(old)

        val result = repo.upsertDetectionWithResult(sighting(vendorUuid, t0, lat = 10.5))

        assertEquals(UpsertResult.Outcome.NEW, result.outcome)
        assertTrue(result.shouldAlert)
        val rows = repo.getAllDetectionsSnapshot()
        assertEquals(2, rows.size)
        val kept = rows.single { it.id == old.id }
        assertEquals(10.0, kept.latitude!!, 0.0)
        assertEquals(1, kept.seenCount)
    }

    @Test
    fun `ephemeral - another device type with the same UUID is a new row`() = runTest {
        val repo = EphemeralDetectionRepository(uuidLevelOnly())
        repo.upsertDetectionWithResult(sighting(vendorUuid, t0, type = DeviceType.GENERIC_BLE_TRACKER))

        val result = repo.upsertDetectionWithResult(
            sighting(vendorUuid, t0 + 60_000, type = DeviceType.BODY_CAMERA)
        )

        assertEquals(UpsertResult.Outcome.NEW, result.outcome)
        assertEquals(2, repo.getAllDetectionsSnapshot().size)
    }

    @Test
    fun `ephemeral - a family UUID alone does not merge, with the same advertised name it does`() = runTest {
        val repo = EphemeralDetectionRepository(uuidLevelOnly())
        repo.upsertDetectionWithResult(sighting(sigUuid, t0, type = DeviceType.TILE_TRACKER, name = "Keys-4F"))

        val other = repo.upsertDetectionWithResult(
            sighting(sigUuid, t0 + 60_000, type = DeviceType.TILE_TRACKER, name = "Bag-9C")
        )
        assertEquals(UpsertResult.Outcome.NEW, other.outcome)

        val unnamed = repo.upsertDetectionWithResult(sighting(sigUuid, t0 + 120_000, type = DeviceType.TILE_TRACKER))
        assertEquals(UpsertResult.Outcome.NEW, unnamed.outcome)

        val same = repo.upsertDetectionWithResult(
            sighting(sigUuid, t0 + 180_000, type = DeviceType.TILE_TRACKER, name = "Keys-4F")
        )
        assertEquals(UpsertResult.Outcome.SEEN_AGAIN, same.outcome)
        assertEquals(3, repo.getAllDetectionsSnapshot().size)
    }

    @Test
    fun `ephemeral - a second Tile with a rotated address never folds into the first one's row`() = runTest {
        val repo = EphemeralDetectionRepository(uuidLevelOnly())
        val first = sighting(sigUuid, t0 - 21 * 24 * hour, type = DeviceType.TILE_TRACKER,
            name = "Tile Tracker", mac = "D7:00:00:00:00:01", lat = 10.0)
        repo.upsertDetectionWithResult(first)

        val result = repo.upsertDetectionWithResult(
            sighting(sigUuid, t0, type = DeviceType.TILE_TRACKER, name = "Tile Tracker",
                mac = "E9:00:00:00:00:02", lat = 10.5)
        )

        assertEquals(UpsertResult.Outcome.NEW, result.outcome)
        assertTrue(result.shouldAlert)
        assertEquals(10.0, repo.getAllDetectionsSnapshot().single { it.id == first.id }.latitude!!, 0.0)
    }

    // ---------------- Database repository ----------------

    @Test
    fun `db - the UUID lookup is bounded by device type and the one-hour window`() = runTest {
        val dao = mockk<DetectionDao>(relaxed = true)
        val repo = DetectionRepository(dao, uuidLevelOnly())
        val stored = sighting(vendorUuid, t0 - 10 * 60_000)
        coEvery {
            dao.getUpsertCandidatesByServiceUuid(vendorUuid, DeviceType.GENERIC_BLE_TRACKER.name, t0 - hour, false)
        } returns listOf(stored)

        val incoming = sighting(vendorUuid, t0, lat = 10.001)
        val result = repo.upsertDetectionWithResult(incoming)

        assertEquals(UpsertResult.Outcome.SEEN_AGAIN, result.outcome)
        assertEquals(stored.id, result.detection.id)
        coVerify { dao.updateSeenById(stored.id, t0, -60, "GOOD", 10.001, 20.0) }
        coVerify(exactly = 0) { dao.insertDetection(any()) }
    }

    @Test
    fun `db - nothing recent of that type is a new row and an alert`() = runTest {
        val dao = mockk<DetectionDao>(relaxed = true)
        val repo = DetectionRepository(dao, uuidLevelOnly())
        coEvery { dao.getUpsertCandidatesByServiceUuid(any(), any(), any(), any()) } returns emptyList()

        val result = repo.upsertDetectionWithResult(sighting(vendorUuid, t0))

        assertEquals(UpsertResult.Outcome.NEW, result.outcome)
        assertTrue(result.shouldAlert)
        coVerify { dao.insertDetection(any()) }
    }

    @Test
    fun `db - rows the query returns are still checked (family UUID, stale, other type)`() = runTest {
        val dao = mockk<DetectionDao>(relaxed = true)
        val repo = DetectionRepository(dao, uuidLevelOnly())
        // What an unbounded or substring match could hand back
        coEvery { dao.getUpsertCandidatesByServiceUuid(any(), any(), any(), any()) } returns listOf(
            sighting(sigUuid, t0 - 60_000, type = DeviceType.TILE_TRACKER, name = "Keys-4F"),
            sighting(sigUuid, t0 - 21 * 24 * hour, type = DeviceType.TILE_TRACKER, name = "Bag-9C"),
            sighting(sigUuid, t0 - 60_000, type = DeviceType.GENERIC_BLE_TRACKER, name = "Bag-9C")
        )

        val result = repo.upsertDetectionWithResult(
            sighting(sigUuid, t0, type = DeviceType.TILE_TRACKER, name = "Bag-9C")
        )

        assertEquals(UpsertResult.Outcome.NEW, result.outcome)
        coVerify(exactly = 0) { dao.updateSeenById(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `db - a BLE sighting with an address never uses the UUID lookup`() = runTest {
        val dao = mockk<DetectionDao>(relaxed = true)
        val repo = DetectionRepository(dao, uuidLevelOnly())
        coEvery { dao.getUpsertMatchByMac(any(), any()) } returns null

        val result = repo.upsertDetectionWithResult(
            sighting(sigUuid, t0, type = DeviceType.TILE_TRACKER, mac = "E9:00:00:00:00:02")
        )

        assertEquals(UpsertResult.Outcome.NEW, result.outcome)
        coVerify(exactly = 0) { dao.getUpsertCandidatesByServiceUuid(any(), any(), any(), any()) }
    }
}
