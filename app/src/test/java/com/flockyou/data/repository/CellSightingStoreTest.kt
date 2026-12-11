package com.flockyou.data.repository

import com.flockyou.service.CellSighting
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Storage rules of the cell sighting history: mapping, row caps, ephemeral mode and the
 * write / clear ordering. Synthetic cells only (test network MCC 001 / MNC 01 style ids).
 */
class CellSightingStoreTest {

    /** In-memory stand-in with the ordering and trim semantics of the SQL in [CellSightingDao]. */
    private class FakeDao : CellSightingDao {
        val rows = mutableListOf<CellSightingEntity>()
        private var nextId = 1L
        var inserts = 0

        private fun newestFirst(list: List<CellSightingEntity>) =
            list.sortedWith(compareByDescending<CellSightingEntity> { it.timestamp }.thenByDescending { it.id })

        override fun observeForCell(cellId: String, limit: Int): Flow<List<CellSightingEntity>> =
            flowOf(newestFirst(rows.filter { it.cellId == cellId }).take(limit))

        override suspend fun insert(sighting: CellSightingEntity): Long {
            inserts++
            val id = nextId++
            rows += sighting.copy(id = id)
            return id
        }

        override suspend fun count(): Int = rows.size

        override suspend fun trimCell(cellId: String, keep: Int) {
            val kept = newestFirst(rows.filter { it.cellId == cellId }).take(keep).map { it.id }.toSet()
            rows.removeAll { it.cellId == cellId && it.id !in kept }
        }

        override suspend fun trimTo(keep: Int) {
            val kept = newestFirst(rows).take(keep).map { it.id }.toSet()
            rows.removeAll { it.id !in kept }
        }

        override suspend fun deleteOlderThan(before: Long) {
            rows.removeAll { it.timestamp < before }
        }

        override suspend fun deleteAll() {
            rows.clear()
        }
    }

    private fun sighting(cellId: String = "00101-1", timestamp: Long = 1_000L) = CellSighting(
        cellId = cellId,
        timestamp = timestamp,
        latitude = 10.0,
        longitude = 20.0,
        accuracyM = 12.5f,
        dbm = -95,
        rsrp = -100,
        rsrq = -11,
        sinr = 7,
        timingAdvance = 3,
        networkType = "LTE",
        networkGeneration = "4G",
        simSlot = 0,
        pci = 101,
        arfcn = 5230
    )

    // ==================== Mapping ====================

    @Test
    fun `a sighting survives the round trip through its row`() {
        val original = sighting()
        assertEquals(original, CellSightingEntity.from(original).toSighting())
    }

    @Test
    fun `absent values stay absent in the row`() {
        val bare = sighting().copy(
            latitude = null, longitude = null, accuracyM = null, rsrp = null, rsrq = null, sinr = null,
            timingAdvance = null, simSlot = null, pci = null, arfcn = null
        )
        val entity = CellSightingEntity.from(bare)
        assertEquals(null, entity.latitude)
        assertEquals(null, entity.longitude)
        assertEquals(bare, entity.toSighting())
    }

    @Test
    fun `a new row leaves the id to the database`() {
        assertEquals(0L, CellSightingEntity.from(sighting()).id)
    }

    // ==================== Recording and caps ====================

    @Test
    fun `a recorded sighting is read back newest first`() = runTest {
        val dao = FakeDao()
        val repo = CellSightingRepository(dao)
        assertTrue(repo.record(sighting(timestamp = 1_000L), ephemeral = false))
        assertTrue(repo.record(sighting(timestamp = 3_000L), ephemeral = false))
        assertTrue(repo.record(sighting(timestamp = 2_000L), ephemeral = false))
        assertEquals(listOf(3_000L, 2_000L, 1_000L), repo.observeForCell("00101-1").first().map { it.timestamp })
    }

    @Test
    fun `ephemeral mode records nothing`() = runTest {
        val dao = FakeDao()
        assertFalse(CellSightingRepository(dao).record(sighting(), ephemeral = true))
        assertEquals(0, dao.inserts)
        assertTrue(dao.rows.isEmpty())
    }

    @Test
    fun `the oldest sightings of a cell are dropped beyond the per-cell cap`() = runTest {
        val dao = FakeDao()
        val repo = CellSightingRepository(dao)
        repeat(8) { i -> repo.record(sighting(timestamp = 1_000L + i), ephemeral = false, maxPerCell = 5) }
        repo.record(sighting(cellId = "00101-2", timestamp = 1L), ephemeral = false, maxPerCell = 5)
        assertEquals(listOf(1_007L, 1_006L, 1_005L, 1_004L, 1_003L), repo.observeForCell("00101-1").first().map { it.timestamp })
        // Another cell's rows are not counted against this cell
        assertEquals(1, repo.observeForCell("00101-2").first().size)
    }

    @Test
    fun `the oldest sightings overall are dropped beyond the total cap`() = runTest {
        val dao = FakeDao()
        val repo = CellSightingRepository(dao)
        repeat(10) { i ->
            repo.record(sighting(cellId = "00101-$i", timestamp = 1_000L + i), ephemeral = false, maxTotal = 4)
        }
        assertEquals(listOf(1_006L, 1_007L, 1_008L, 1_009L), dao.rows.map { it.timestamp }.sorted())
    }

    @Test
    fun `the table never grows past the default caps`() = runTest {
        val dao = FakeDao()
        val repo = CellSightingRepository(dao)
        repeat(CellSightingRepository.MAX_PER_CELL + 20) { i -> repo.record(sighting(timestamp = i.toLong()), ephemeral = false) }
        assertEquals(CellSightingRepository.MAX_PER_CELL, dao.rows.size)
        assertTrue(CellSightingRepository.MAX_PER_CELL <= CellSightingRepository.MAX_TOTAL)
    }

    @Test
    fun `retention and clear delete rows`() = runTest {
        val dao = FakeDao()
        val repo = CellSightingRepository(dao)
        repo.record(sighting(timestamp = 1_000L), ephemeral = false)
        repo.record(sighting(timestamp = 5_000L), ephemeral = false)
        repo.deleteOlderThan(2_000L)
        assertEquals(listOf(5_000L), dao.rows.map { it.timestamp })
        repo.deleteAll()
        assertTrue(dao.rows.isEmpty())
    }

    @Test
    fun `deleting the detection history deletes the sightings`() = runTest {
        val dao = FakeDao()
        CellSightingRepository(dao).record(sighting(timestamp = 1_000L), ephemeral = false)
        CellSightingRepository(dao).record(sighting(timestamp = 9_000L), ephemeral = false)
        val detectionDao = io.mockk.mockk<DetectionDao>(relaxed = true)
        val detections = DetectionRepository(detectionDao, DetectionDeduplicator(), null, dao)
        detections.deleteOldDetections(5_000L)
        assertEquals(listOf(9_000L), dao.rows.map { it.timestamp })
        detections.deleteAllDetections()
        assertTrue(dao.rows.isEmpty())
    }

    // ==================== Writer: write / clear ordering ====================

    @Test
    fun `the writer stores a sighting`() = runTest {
        val dao = FakeDao()
        val writer = CellSightingWriter { CellSightingRepository(dao) }
        assertTrue(writer.write(sighting(), writer.ticket(), { false }, { true }))
        assertEquals(1, dao.rows.size)
    }

    @Test
    fun `a write observed before a clear is dropped when it runs after it`() = runTest {
        val dao = FakeDao()
        val writer = CellSightingWriter { CellSightingRepository(dao) }
        val ticket = writer.ticket()
        writer.deleteAll()
        assertFalse(writer.write(sighting(), ticket, { false }, { true }))
        assertTrue(dao.rows.isEmpty())
        // Sightings observed after the clear are stored again
        assertTrue(writer.write(sighting(), writer.ticket(), { false }, { true }))
        assertEquals(1, dao.rows.size)
    }

    @Test
    fun `the writer rechecks ephemeral mode at write time`() = runTest {
        val dao = FakeDao()
        val writer = CellSightingWriter { CellSightingRepository(dao) }
        assertFalse(writer.write(sighting(), writer.ticket(), { true }, { true }))
        assertEquals(0, dao.inserts)
    }

    @Test
    fun `clearing through the writer deletes the stored rows`() = runTest {
        // The path of CellularMonitor.clearPersistedData() / clearHistory() (deletePersistedSightings)
        val dao = FakeDao()
        val writer = CellSightingWriter { CellSightingRepository(dao) }
        writer.write(sighting(timestamp = 1_000L), writer.ticket(), { false }, { true })
        writer.write(sighting(cellId = "00101-2", timestamp = 2_000L), writer.ticket(), { false }, { true })
        writer.deleteAll()
        assertTrue(dao.rows.isEmpty())
    }

    @Test
    fun `nothing observed in ephemeral mode is written when the mode is switched off`() = runTest {
        val dao = FakeDao()
        val writer = CellSightingWriter { CellSightingRepository(dao) }
        var ephemeral = true
        // Entering ephemeral mode clears the persisted data
        writer.deleteAll()
        repeat(3) { i -> assertFalse(writer.write(sighting(timestamp = 1_000L + i), writer.ticket(), { ephemeral }, { true })) }

        ephemeral = false
        // Nothing was held back: leaving the mode writes nothing by itself
        assertEquals(0, dao.inserts)
        assertTrue(dao.rows.isEmpty())
        // Only what is observed from now on is stored
        assertTrue(writer.write(sighting(timestamp = 9_000L), writer.ticket(), { ephemeral }, { true }))
        assertEquals(listOf(9_000L), dao.rows.map { it.timestamp })
    }

    @Test
    fun `a write queued before ephemeral mode was entered does not survive it`() = runTest {
        val dao = FakeDao()
        val writer = CellSightingWriter { CellSightingRepository(dao) }
        var ephemeral = false
        val queued = writer.ticket()
        // setEphemeralMode(true): flag set, then clearPersistedData()
        ephemeral = true
        writer.deleteAll()
        // Even if the mode is already off again when the queued write finally runs
        ephemeral = false
        assertFalse(writer.write(sighting(), queued, { ephemeral }, { true }))
        assertTrue(dao.rows.isEmpty())
    }

    // ==================== Store location with detections ====================

    @Test
    fun `with location storage off a sighting is stored without the position`() = runTest {
        val dao = FakeDao()
        val writer = CellSightingWriter { CellSightingRepository(dao) }
        assertTrue(writer.write(sighting(timestamp = 4_000L), writer.ticket(), { false }, { false }))
        val row = dao.rows.single()
        assertEquals(null, row.latitude)
        assertEquals(null, row.longitude)
        assertEquals(null, row.accuracyM)
        // Cell, time and signal are kept
        assertEquals("00101-1", row.cellId)
        assertEquals(4_000L, row.timestamp)
        assertEquals(-95, row.dbm)
        assertEquals(-100, row.rsrp)
        assertEquals(3, row.timingAdvance)
        assertEquals(101, row.pci)
    }

    @Test
    fun `with location storage on the position is stored`() = runTest {
        val dao = FakeDao()
        val writer = CellSightingWriter { CellSightingRepository(dao) }
        writer.write(sighting(), writer.ticket(), { false }, { true })
        val row = dao.rows.single()
        assertEquals(10.0, row.latitude!!, 0.0)
        assertEquals(20.0, row.longitude!!, 0.0)
        assertEquals(12.5f, row.accuracyM)
    }

    @Test
    fun `the location setting is read when the row is written`() = runTest {
        val dao = FakeDao()
        val writer = CellSightingWriter { CellSightingRepository(dao) }
        var storeLocation = true
        val ticket = writer.ticket()
        // Switched off between the observation and the write
        storeLocation = false
        writer.write(sighting(), ticket, { false }, { storeLocation })
        assertEquals(null, dao.rows.single().latitude)
    }

    @Test
    fun `withoutLocation removes only the position`() {
        val original = sighting()
        val stripped = original.withoutLocation()
        assertEquals(original.copy(latitude = null, longitude = null, accuracyM = null), stripped)
        assertEquals(stripped, stripped.withoutLocation())
    }

    @Test
    fun `the writer does not open the store until it is used`() {
        var opened = 0
        val writer = CellSightingWriter { opened++; CellSightingRepository(FakeDao()) }
        writer.ticket()
        assertEquals(0, opened)
    }
}
