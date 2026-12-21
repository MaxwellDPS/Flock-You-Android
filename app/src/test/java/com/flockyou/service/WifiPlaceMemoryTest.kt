package com.flockyou.service

import com.flockyou.data.repository.WifiPlaceSightingDao
import com.flockyou.data.repository.WifiPlaceSightingEntity
import com.flockyou.data.repository.WifiPlaceSightingRepository
import com.flockyou.service.WifiPlaceMemory.Observation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Where each access point was heard ([WifiPlaceMemory]) and its storage ([WifiPlaceStore],
 * [WifiPlaceSightingRepository]) against an in-memory DAO.
 */
class WifiPlaceMemoryTest {

    private class FakeDao : WifiPlaceSightingDao {
        val rows = mutableListOf<WifiPlaceSightingEntity>()
        private var nextId = 1L
        var reads = 0

        override suspend fun forBssids(bssids: List<String>): List<WifiPlaceSightingEntity> {
            reads++
            return rows.filter { it.bssid in bssids }
        }

        override suspend fun insertAll(rows: List<WifiPlaceSightingEntity>): List<Long> = rows.map { row ->
            val id = nextId++
            this.rows.add(row.copy(id = id))
            id
        }

        override suspend fun touch(id: Long, lastSeen: Long, sightingCount: Int, lastRssi: Int, accuracyM: Double?): Int {
            val index = rows.indexOfFirst { it.id == id }
            if (index < 0) return 0
            rows[index] = rows[index].copy(lastSeen = lastSeen, sightingCount = sightingCount, lastRssi = lastRssi, accuracyM = accuracyM)
            return 1
        }

        override suspend fun count(): Int = rows.size

        override suspend fun trimTo(keep: Int) {
            val kept = rows.sortedWith(compareByDescending<WifiPlaceSightingEntity> { it.lastSeen }.thenByDescending { it.id })
                .take(keep)
            rows.retainAll(kept.toSet())
        }

        override suspend fun deleteOlderThan(before: Long) {
            rows.removeAll { it.lastSeen < before }
        }

        override suspend fun deleteAll() = rows.clear()
    }

    private val t0 = 1_800_000_000_000L
    private val minute = 60_000L
    private val bssid = "A0:11:22:33:44:80"

    // 0.001 degrees of latitude is about 111 m
    private val homeLat = 40.0
    private val officeLat = 40.05
    private val lon = -75.0

    private fun at(lat: Double, time: Long, id: String = bssid, rssi: Int = -60) =
        Observation(bssid = id, latitude = lat, longitude = lon, rssi = rssi, timestamp = time)

    // ==================== Memory ====================

    @Test
    fun `sightings around one spot are one place`() {
        val memory = WifiPlaceMemory()
        memory.observe(at(homeLat, t0), mayStore = true)
        memory.observe(at(homeLat + 0.0005, t0 + minute), mayStore = true)
        memory.observe(at(homeLat - 0.001, t0 + 2 * minute), mayStore = true)
        assertEquals(1, memory.placeCount(bssid))
        assertEquals(1, memory.bssidCount())
    }

    @Test
    fun `sighting far away is a second place`() {
        val memory = WifiPlaceMemory()
        memory.observe(at(homeLat, t0), mayStore = true)
        memory.observe(at(officeLat, t0 + 60 * minute), mayStore = true)
        assertEquals(2, memory.placeCount(bssid))
        assertEquals(listOf(homeLat to lon, officeLat to lon), memory.positions(bssid))
    }

    @Test
    fun `places become sightings older than the given time, first and last per place`() {
        val memory = WifiPlaceMemory()
        memory.observe(at(homeLat, t0), mayStore = true)
        memory.observe(at(homeLat, t0 + 10 * minute, rssi = -70), mayStore = true)
        memory.observe(at(officeLat, t0 + 120 * minute), mayStore = true)

        val all = memory.sightingsBefore(bssid, t0 + 24 * 60 * minute)
        assertEquals(listOf(t0, t0 + 10 * minute, t0 + 120 * minute), all.map { it.timestamp })
        assertEquals(homeLat, all[0].latitude, 0.0)
        assertEquals(homeLat, all[0].userLatitude!!, 0.0)
        assertEquals(officeLat, all[2].latitude, 0.0)

        // What the caller still holds in full is left out, so nothing is counted twice
        assertEquals(listOf(t0), memory.sightingsBefore(bssid, t0 + 5 * minute).map { it.timestamp })
        assertTrue(memory.sightingsBefore(bssid, t0).isEmpty())
        assertTrue(memory.sightingsBefore("C4:55:66:77:88:10", t0 + minute).isEmpty())
    }

    @Test
    fun `retention forgets places not seen since the cutoff`() {
        val memory = WifiPlaceMemory()
        memory.observe(at(homeLat, t0), mayStore = true)
        memory.observe(at(officeLat, t0 + 120 * minute), mayStore = true)
        memory.prune(t0 + 60 * minute)
        assertEquals(1, memory.placeCount(bssid))
        memory.prune(t0 + 240 * minute)
        assertEquals(0, memory.bssidCount())
    }

    @Test
    fun `places per access point are capped, keeping the most recent`() {
        val memory = WifiPlaceMemory(maxPlacesPerBssid = 2)
        memory.observe(at(40.00, t0), mayStore = true)
        memory.observe(at(40.05, t0 + minute), mayStore = true)
        memory.observe(at(40.10, t0 + 2 * minute), mayStore = true)
        assertEquals(listOf(40.05 to lon, 40.10 to lon), memory.positions(bssid))
    }

    @Test
    fun `nothing is written for an access point whose stored places were not loaded`() {
        // Otherwise a place that is already stored would be stored a second time
        val memory = WifiPlaceMemory()
        memory.observe(at(homeLat, t0), mayStore = true)
        assertTrue(memory.pendingWrites().isEmpty)
        memory.hydrate(listOf(bssid), emptyList())
        assertEquals(1, memory.pendingWrites().inserts.size)
    }

    @Test
    fun `clear forgets everything`() {
        val memory = WifiPlaceMemory()
        memory.observe(at(homeLat, t0), mayStore = true)
        memory.hydrate(listOf(bssid), emptyList())
        memory.clear()
        assertEquals(0, memory.bssidCount())
        assertEquals(listOf(bssid), memory.unhydrated(listOf(bssid)))
    }

    // ==================== Storage ====================

    private fun store(memory: WifiPlaceMemory, dao: FakeDao) = WifiPlaceStore(memory, WifiPlaceSightingRepository(dao))

    @Test
    fun `new place is stored once and rewritten only after the touch interval`() = runBlocking {
        val dao = FakeDao()
        val memory = WifiPlaceMemory()
        val store = store(memory, dao)

        memory.observe(at(homeLat, t0), mayStore = true)
        assertTrue(store.sync(listOf(bssid), t0, 0L) { true })
        assertEquals(1, dao.rows.size)
        assertEquals(t0, dao.rows[0].firstSeen)

        // Seen again a minute later: no write yet
        memory.observe(at(homeLat, t0 + minute), mayStore = true)
        store.sync(listOf(bssid), t0 + minute, 0L) { true }
        assertEquals(1, dao.rows.size)
        assertEquals(t0, dao.rows[0].lastSeen)

        memory.observe(at(homeLat, t0 + 6 * minute, rssi = -72), mayStore = true)
        store.sync(listOf(bssid), t0 + 6 * minute, 0L) { true }
        assertEquals(1, dao.rows.size)
        assertEquals(t0 + 6 * minute, dao.rows[0].lastSeen)
        assertEquals(3, dao.rows[0].sightingCount)
        assertEquals(-72, dao.rows[0].lastRssi)
        // Stored places are read once per access point
        assertEquals(1, dao.reads)
    }

    @Test
    fun `places stored before a restart are known again when the access point is next heard`() = runBlocking {
        val dao = FakeDao()
        val before = WifiPlaceMemory()
        val beforeStore = store(before, dao)
        // Heard twice at home; the place keeps its accuracy across the restart
        before.observe(at(homeLat, t0), mayStore = true)
        beforeStore.sync(listOf(bssid), t0, 0L) { true }
        before.observe(at(homeLat, t0 + 6 * minute), mayStore = true)
        beforeStore.sync(listOf(bssid), t0 + 6 * minute, 0L) { true }

        // New process: heard at the office a day later
        val day = 24 * 60 * minute
        val after = WifiPlaceMemory()
        after.observe(at(officeLat, t0 + day), mayStore = true)
        assertEquals(1, after.placeCount(bssid))
        store(after, dao).sync(listOf(bssid), t0 + day, 0L) { true }

        assertEquals(2, after.placeCount(bssid))
        assertEquals(2, dao.rows.size)
        val sightings = after.sightingsBefore(bssid, t0 + 2 * day)
        assertEquals(listOf(t0, t0 + 6 * minute, t0 + day), sightings.map { it.timestamp })
        assertFalse(sightings.first().accuracyUnknown)
        assertTrue(WifiFollowingScorer.reappearedElsewhere(sightings))
    }

    @Test
    fun `a place stored with an accurate fix counts after a restart even when heard once`() = runBlocking {
        val dao = FakeDao()
        val before = WifiPlaceMemory()
        before.observe(at(officeLat, t0).copy(accuracyM = 8f), mayStore = true)
        store(before, dao).sync(listOf(bssid), t0, 0L) { true }
        assertEquals(8.0, dao.rows.single().accuracyM!!, 0.0)

        val day = 24 * 60 * minute
        val after = WifiPlaceMemory()
        after.observe(at(homeLat, t0 + day).copy(accuracyM = 8f), mayStore = true)
        store(after, dao).sync(listOf(bssid), t0 + day, 0L) { true }
        val sightings = after.sightingsBefore(bssid, t0 + 2 * day)
        assertEquals(8f, sightings.first().accuracyM!!, 0f)
        assertFalse(sightings.first().accuracyUnknown)
        assertTrue(WifiFollowingScorer.reappearedElsewhere(sightings))
    }

    @Test
    fun `a stored place heard once does not make a reappearance after a restart`() = runBlocking {
        // A row stored before schema 18 has no accuracy (NULL): a single one is not evidence
        // of movement on its own
        val dao = FakeDao()
        dao.insertAll(listOf(WifiPlaceSightingEntity(
            bssid = bssid, latitude = officeLat, longitude = lon,
            firstSeen = t0, lastSeen = t0, sightingCount = 1, lastRssi = -60, accuracyM = null
        )))

        val day = 24 * 60 * minute
        val after = WifiPlaceMemory()
        after.observe(at(homeLat, t0 + day), mayStore = true)
        store(after, dao).sync(listOf(bssid), t0 + day, 0L) { true }
        val sightings = after.sightingsBefore(bssid, t0 + 2 * day)
        assertEquals(2, sightings.size)
        assertFalse(WifiFollowingScorer.reappearedElsewhere(sightings))
    }

    @Test
    fun `accuracy is kept per place and the best fix wins`() {
        val memory = WifiPlaceMemory()
        memory.observe(at(homeLat, t0).copy(accuracyM = 400f), mayStore = true)
        assertEquals(400f, memory.sightingsBefore(bssid, t0 + 1).single().accuracyM!!, 0f)
        memory.observe(at(homeLat, t0 + minute).copy(accuracyM = 8f), mayStore = true)
        val s = memory.sightingsBefore(bssid, t0 + 2 * minute)
        assertEquals(8f, s.first().accuracyM!!, 0f)
        assertEquals(2, s.first().supportCount)
        assertFalse(s.first().accuracyUnknown)
    }

    @Test
    fun `places stored by an earlier version are purged once`() = runBlocking {
        val dao = FakeDao()
        dao.rows += WifiPlaceSightingEntity(
            id = 99, bssid = bssid, latitude = officeLat, longitude = lon,
            firstSeen = t0, lastSeen = t0, sightingCount = 1, lastRssi = -60
        )
        val marker = java.io.File(java.nio.file.Files.createTempDirectory("wifi-place").toFile(), WifiPlaceStore.LEGACY_PURGE_MARKER)
        val memory = WifiPlaceMemory()
        val store = WifiPlaceStore(memory, WifiPlaceSightingRepository(dao), marker)
        memory.observe(at(homeLat, t0 + minute), mayStore = true)
        store.sync(listOf(bssid), t0 + minute, 0L) { true }
        assertTrue(marker.exists())
        assertEquals(listOf(homeLat), dao.rows.map { it.latitude })
        assertEquals(1, memory.placeCount(bssid))

        // Not again: a place stored after the purge stays
        val again = WifiPlaceStore(WifiPlaceMemory(), WifiPlaceSightingRepository(dao), marker)
        again.sync(listOf(bssid), t0 + 2 * minute, 0L) { true }
        assertEquals(1, dao.rows.size)
    }

    @Test
    fun `stored place at the same spot is merged, not duplicated`() = runBlocking {
        val dao = FakeDao()
        val before = WifiPlaceMemory()
        before.observe(at(homeLat, t0), mayStore = true)
        store(before, dao).sync(listOf(bssid), t0, 0L) { true }

        val after = WifiPlaceMemory()
        after.observe(at(homeLat + 0.0003, t0 + 60 * minute), mayStore = true)
        store(after, dao).sync(listOf(bssid), t0 + 60 * minute, 0L) { true }

        assertEquals(1, after.placeCount(bssid))
        assertEquals(1, dao.rows.size)
        assertEquals(t0, dao.rows[0].firstSeen)
        assertEquals(t0 + 60 * minute, dao.rows[0].lastSeen)
        assertEquals(2, dao.rows[0].sightingCount)
    }

    @Test
    fun `nothing is stored while storage is not allowed, also not afterwards`() = runBlocking {
        val dao = FakeDao()
        val memory = WifiPlaceMemory()
        val store = store(memory, dao)

        // Ephemeral mode / location storage off
        memory.observe(at(homeLat, t0), mayStore = false)
        assertFalse(store.sync(listOf(bssid), t0, 0L) { false })
        assertTrue(dao.rows.isEmpty())
        assertEquals(0, dao.reads)

        // Mode switched back: the place observed meanwhile stays in memory only
        memory.observe(at(homeLat, t0 + minute), mayStore = true)
        store.sync(listOf(bssid), t0 + minute, 0L) { true }
        assertTrue(dao.rows.isEmpty())

        // A place first seen after the switch is stored
        memory.observe(at(officeLat, t0 + 2 * minute), mayStore = true)
        store.sync(listOf(bssid), t0 + 2 * minute, 0L) { true }
        assertEquals(listOf(officeLat), dao.rows.map { it.latitude })
    }

    @Test
    fun `row deleted by a history wipe is not resurrected with its old history`() = runBlocking {
        val dao = FakeDao()
        val memory = WifiPlaceMemory()
        val store = store(memory, dao)
        memory.observe(at(homeLat, t0), mayStore = true)
        store.sync(listOf(bssid), t0, 0L) { true }

        // The UI process cleared the history
        dao.rows.clear()
        memory.observe(at(homeLat, t0 + 6 * minute), mayStore = true)
        store.sync(listOf(bssid), t0 + 6 * minute, 0L) { true }
        assertTrue(dao.rows.isEmpty())

        store.sync(listOf(bssid), t0 + 7 * minute, 0L) { true }
        val row = dao.rows.single()
        assertEquals(t0 + 6 * minute, row.firstSeen)
        assertEquals(1, row.sightingCount)
    }

    @Test
    fun `places written back by a sync between the other process's delete and the service clear are removed`() = runBlocking {
        val dao = FakeDao()
        val memory = WifiPlaceMemory()
        val store = store(memory, dao)
        memory.observe(at(homeLat, t0), mayStore = true)
        store.sync(listOf(bssid), t0, 0L) { true }
        // Observed before the clear, not stored yet
        memory.observe(at(officeLat, t0 + minute), mayStore = true)

        // The UI process deletes the rows (DetectionRepository.deleteAllDetections) ...
        dao.rows.clear()
        // ... a sync of the service runs before the clear message arrives: the office place
        // goes back in with its pre-clear position
        store.sync(listOf(bssid), t0 + 2 * minute, 0L) { true }
        assertTrue(dao.rows.any { it.latitude == officeLat })

        // The service handles the clear message (ScanningService: clearWifiPlaceSightings(rows = true))
        memory.clear()
        store.deleteAll(rows = true)
        assertTrue(dao.rows.isEmpty())

        // Later syncs only write what is observed after the clear
        memory.observe(at(homeLat, t0 + 10 * minute), mayStore = true)
        store.sync(listOf(bssid), t0 + 10 * minute, 0L) { true }
        val row = dao.rows.single()
        assertEquals(homeLat, row.latitude, 0.0)
        assertEquals(t0 + 10 * minute, row.firstSeen)
    }

    @Test
    fun `first sighting near a position spans stored visits and ignores other places`() {
        val memory = WifiPlaceMemory()
        memory.hydrate(
            listOf(bssid),
            listOf(WifiPlaceMemory.StoredPlace(1, bssid, homeLat, lon, t0, t0 + minute, 3, -60))
        )
        memory.observe(at(homeLat, t0 + 48 * 60 * minute), mayStore = true)
        assertEquals(t0, memory.firstSeenNear(bssid, homeLat, lon))
        assertEquals(null, memory.firstSeenNear(bssid, officeLat, lon))
        assertEquals(null, memory.firstSeenNear("A0:11:22:33:44:81", homeLat, lon))
    }

    @Test
    fun `wipe clears memory and rows`() = runBlocking {
        val dao = FakeDao()
        val memory = WifiPlaceMemory()
        val store = store(memory, dao)
        memory.observe(at(homeLat, t0), mayStore = true)
        store.sync(listOf(bssid), t0, 0L) { true }

        store.deleteAll(rows = true)
        assertEquals(0, memory.bssidCount())
        assertTrue(dao.rows.isEmpty())
    }

    @Test
    fun `places older than the retention limit are neither loaded nor kept`() = runBlocking {
        val dao = FakeDao()
        dao.insertAll(
            listOf(
                WifiPlaceSightingEntity(
                    bssid = bssid, latitude = homeLat, longitude = lon,
                    firstSeen = t0, lastSeen = t0, sightingCount = 4, lastRssi = -60
                )
            )
        )
        val day = 24 * 60 * minute
        val memory = WifiPlaceMemory()
        memory.observe(at(officeLat, t0 + 40 * day), mayStore = true)
        store(memory, dao).sync(listOf(bssid), t0 + 40 * day, oldestKept = t0 + 10 * day) { true }

        assertEquals(1, memory.placeCount(bssid))
        assertEquals(listOf(officeLat), dao.rows.map { it.latitude })
    }

    @Test
    fun `row count is capped, dropping the least recently seen`() = runBlocking {
        val dao = FakeDao()
        val repository = WifiPlaceSightingRepository(dao)
        repository.insert(
            (0 until 20).map {
                WifiPlaceSightingEntity(
                    bssid = "A0:11:22:33:44:%02X".format(it), latitude = homeLat, longitude = lon,
                    firstSeen = t0 + it, lastSeen = t0 + it, sightingCount = 1, lastRssi = -60
                )
            }
        )
        repository.enforceLimits(oldest = 0L, maxTotal = 10)
        assertEquals(9, dao.rows.size)
        assertEquals(t0 + 11, dao.rows.minOf { it.lastSeen })
    }
}
