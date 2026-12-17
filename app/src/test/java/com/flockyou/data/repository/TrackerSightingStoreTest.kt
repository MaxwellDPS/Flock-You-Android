package com.flockyou.data.repository

import com.flockyou.detection.framework.TrackerFollowingLedger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Stored tracker sightings: what is written, when a write is refused, and the retention of the
 * table. The DAO is an in-memory stand-in with the semantics of the SQL in [TrackerSightingDao].
 */
class TrackerSightingStoreTest {

    private class FakeDao : TrackerSightingDao {
        val rows = mutableListOf<TrackerSightingEntity>()
        private var nextId = 1L

        override suspend fun loadSince(since: Long, limit: Int): List<TrackerSightingEntity> =
            rows.filter { it.timestamp >= since }.sortedWith(compareBy({ it.timestamp }, { it.id })).take(limit)

        override suspend fun insert(sighting: TrackerSightingEntity): Long {
            val id = nextId++
            rows.add(sighting.copy(id = id))
            return id
        }

        override suspend fun count(): Int = rows.size

        override suspend fun trimTo(keep: Int) {
            val kept = rows.sortedWith(compareBy({ -it.timestamp }, { -it.id })).take(keep).map { it.id }.toSet()
            rows.removeAll { it.id !in kept }
        }

        override suspend fun deleteOlderThan(before: Long) {
            rows.removeAll { it.timestamp < before }
        }

        override suspend fun deleteAll() = rows.clear()
    }

    private val t0 = 1_700_000_000_000L
    private val dao = FakeDao()
    private val repository = TrackerSightingRepository { dao }
    private val writer = TrackerSightingWriter(repository)

    private fun sighting(at: Long = t0, mac: String = "C4:00:00:00:00:01") = TrackerFollowingLedger.SightingRecord(
        mac = mac, type = "TILE_TRACKER", family = "tile", rssi = -58,
        latitude = 10.5, longitude = 20.5, timestamp = at, accuracyMeters = 8f, lastMotionAt = at - 1_000L
    )

    private fun write(
        record: TrackerFollowingLedger.SightingRecord,
        ticket: Int = writer.ticket(),
        mayStore: Boolean = true,
        storeLocation: Boolean = true
    ): Boolean = runBlocking { writer.write(record, ticket, { mayStore }, { storeLocation }) }

    @Test
    fun `a stored sighting is loaded back as the same record`() {
        assertTrue(write(sighting()))
        assertEquals(listOf(sighting()), runBlocking { writer.load(t0 + 1) })
        assertEquals(sighting(), TrackerSightingEntity.from(sighting()).toRecord())
    }

    @Test
    fun `nothing is written when storing is not allowed`() {
        assertFalse(write(sighting(), mayStore = false))
        assertTrue(dao.rows.isEmpty())
    }

    @Test
    fun `with location storage off the row has no position`() {
        assertTrue(write(sighting(), storeLocation = false))
        val row = dao.rows.single()
        assertNull(row.latitude)
        assertNull(row.longitude)
        assertNull(row.accuracyM)
        assertEquals("C4:00:00:00:00:01", row.mac)
        assertEquals(t0, row.timestamp)
        assertEquals(-58, row.rssi)
    }

    @Test
    fun `a write queued before the history was deleted is dropped`() {
        write(sighting())
        val ticket = writer.ticket()
        runBlocking { writer.deleteAll() }
        assertFalse(write(sighting(t0 + 1), ticket = ticket))
        assertTrue(dao.rows.isEmpty())
        // A sighting made after the delete is stored again
        assertTrue(write(sighting(t0 + 2)))
        assertEquals(1, dao.rows.size)
    }

    @Test
    fun `invalidating pending writes drops them without touching the table`() {
        write(sighting())
        val ticket = writer.ticket()
        writer.invalidatePending()
        assertFalse(write(sighting(t0 + 1), ticket = ticket))
        assertEquals(1, dao.rows.size)
    }

    @Test
    fun `only the ledger window is loaded oldest first`() {
        val old = t0 - TrackerSightingRepository.MAX_AGE_MS - 1
        write(sighting(t0))
        write(sighting(old))
        write(sighting(t0 - 60_000L))
        assertEquals(listOf(t0 - 60_000L, t0), runBlocking { writer.load(t0) }.map { it.timestamp })
    }

    @Test
    fun `rows that left the window are deleted as new ones are written`() {
        val old = t0 - TrackerSightingRepository.MAX_AGE_MS - 1
        write(sighting(old))
        repeat(TrackerSightingRepository.TRIM_EVERY - 2) { write(sighting(t0 + it)) }
        assertTrue(dao.rows.any { it.timestamp == old })
        write(sighting(t0 + 1_000L))
        assertFalse(dao.rows.any { it.timestamp == old })
        assertEquals(TrackerSightingRepository.TRIM_EVERY - 1, dao.rows.size)
    }

    @Test
    fun `retention and clear delete rows`() = runBlocking {
        write(sighting(t0))
        write(sighting(t0 + 10))
        repository.deleteOlderThan(t0 + 5)
        assertEquals(listOf(t0 + 10), dao.rows.map { it.timestamp })
        repository.deleteAll()
        assertTrue(dao.rows.isEmpty())
    }

    @Test
    fun `the store keeps no more than the ledger does`() {
        assertEquals(TrackerFollowingLedger.DEFAULT_MAX_AGE_MS, TrackerSightingRepository.MAX_AGE_MS)
    }
}
