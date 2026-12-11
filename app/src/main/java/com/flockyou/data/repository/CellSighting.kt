package com.flockyou.data.repository

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import com.flockyou.service.CellSighting
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One recorded sighting of a serving cell: when the phone was on the cell, the signal it saw
 * and where the phone was (the user's position, never a tower position). Shown on the
 * Sightings tab of the tower detail screen.
 *
 * One row per observation, not per cell: the per-cell summary (first / last seen, count,
 * latest signal and position) is already `seen_cell_towers`; this table is the list of places
 * and times behind it. CellSightingPolicy decides when an observation is recorded (cell
 * change, 15 minutes on the same cell, or 200 m moved), and [CellSightingRepository] bounds
 * the table.
 *
 * The position columns are null when the user's "store location with detections" setting is
 * off (CellSightingWriter.write).
 *
 * Cell identity and location are sensitive: the rows exist only in the encrypted database,
 * are not written in ephemeral mode, are not part of any export, and are deleted with the
 * detection history (clear, retention, quick wipe, screen-lock purge) and with the cellular
 * history.
 */
@Entity(
    tableName = "cell_sightings",
    indices = [Index(value = ["cellId", "timestamp"]), Index(value = ["timestamp"])]
)
data class CellSightingEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val cellId: String,
    /** Wall-clock time of the observation. */
    val timestamp: Long,
    val latitude: Double?,
    val longitude: Double?,
    val accuracyM: Float?,
    val dbm: Int,
    val rsrp: Int?,
    val rsrq: Int?,
    val sinr: Int?,
    val timingAdvance: Int?,
    val networkType: String,
    val networkGeneration: String,
    val simSlot: Int?,
    val pci: Int?,
    val arfcn: Int?
) {
    fun toSighting(): CellSighting = CellSighting(
        cellId = cellId,
        timestamp = timestamp,
        latitude = latitude,
        longitude = longitude,
        accuracyM = accuracyM,
        dbm = dbm,
        rsrp = rsrp,
        rsrq = rsrq,
        sinr = sinr,
        timingAdvance = timingAdvance,
        networkType = networkType,
        networkGeneration = networkGeneration,
        simSlot = simSlot,
        pci = pci,
        arfcn = arfcn
    )

    companion object {
        fun from(sighting: CellSighting): CellSightingEntity = CellSightingEntity(
            cellId = sighting.cellId,
            timestamp = sighting.timestamp,
            latitude = sighting.latitude,
            longitude = sighting.longitude,
            accuracyM = sighting.accuracyM,
            dbm = sighting.dbm,
            rsrp = sighting.rsrp,
            rsrq = sighting.rsrq,
            sinr = sighting.sinr,
            timingAdvance = sighting.timingAdvance,
            networkType = sighting.networkType,
            networkGeneration = sighting.networkGeneration,
            simSlot = sighting.simSlot,
            pci = sighting.pci,
            arfcn = sighting.arfcn
        )
    }
}

@Dao
interface CellSightingDao {
    /** Newest first. */
    @Query("SELECT * FROM cell_sightings WHERE cellId = :cellId ORDER BY timestamp DESC, id DESC LIMIT :limit")
    fun observeForCell(cellId: String, limit: Int): Flow<List<CellSightingEntity>>

    @Insert
    suspend fun insert(sighting: CellSightingEntity): Long

    @Query("SELECT COUNT(*) FROM cell_sightings")
    suspend fun count(): Int

    /** Keep the [keep] most recent sightings of one cell. */
    @Query(
        "DELETE FROM cell_sightings WHERE cellId = :cellId AND id NOT IN " +
            "(SELECT id FROM cell_sightings WHERE cellId = :cellId ORDER BY timestamp DESC, id DESC LIMIT :keep)"
    )
    suspend fun trimCell(cellId: String, keep: Int)

    /** Keep the [keep] most recent sightings overall. */
    @Query(
        "DELETE FROM cell_sightings WHERE id NOT IN " +
            "(SELECT id FROM cell_sightings ORDER BY timestamp DESC, id DESC LIMIT :keep)"
    )
    suspend fun trimTo(keep: Int)

    @Query("DELETE FROM cell_sightings WHERE timestamp < :before")
    suspend fun deleteOlderThan(before: Long)

    @Query("DELETE FROM cell_sightings")
    suspend fun deleteAll()
}

/**
 * Stored cell sightings. Both processes use it: the scanning service writes (through
 * [CellSightingWriter]), the UI reads; Room's multi-instance invalidation carries the service's
 * writes to the UI's Flow, as for drone flights.
 */
@Singleton
class CellSightingRepository @Inject constructor(private val dao: CellSightingDao) {

    /** Newest first, at most [limit] rows. */
    fun observeForCell(cellId: String, limit: Int = MAX_PER_CELL): Flow<List<CellSightingEntity>> =
        dao.observeForCell(cellId, limit)

    /**
     * Store [sighting] and enforce the row caps. Nothing is written in ephemeral mode.
     *
     * @return false when nothing was written
     */
    suspend fun record(
        sighting: CellSighting,
        ephemeral: Boolean,
        maxPerCell: Int = MAX_PER_CELL,
        maxTotal: Int = MAX_TOTAL
    ): Boolean {
        if (ephemeral) return false
        dao.insert(CellSightingEntity.from(sighting))
        dao.trimCell(sighting.cellId, maxPerCell)
        if (dao.count() > maxTotal) dao.trimTo(maxTotal)
        return true
    }

    suspend fun deleteOlderThan(before: Long) = dao.deleteOlderThan(before)

    suspend fun deleteAll() = dao.deleteAll()

    companion object {
        /** Sightings kept per cell; the oldest are dropped on write. */
        const val MAX_PER_CELL = 500

        /**
         * Sightings kept overall; the oldest are dropped on write. Rows older than the user's
         * retention period are removed by DataRetentionWorker as well.
         */
        const val MAX_TOTAL = 20_000
    }
}

/** The sighting without the user's position: latitude, longitude and accuracy removed. */
fun CellSighting.withoutLocation(): CellSighting = copy(latitude = null, longitude = null, accuracyM = null)

/**
 * Serialises the scanning service's sighting writes with "delete everything".
 *
 * Writes are launched on an IO scope, so a write queued just before the history is cleared
 * could otherwise land after the delete and survive it. A write carries the [ticket] taken
 * when the sighting was observed; [deleteAll] invalidates every ticket taken before it.
 *
 * @param repository created on first use (the monitor opens the database lazily)
 */
class CellSightingWriter(repository: () -> CellSightingRepository) {
    private val repository by lazy(repository)
    private val mutex = Mutex()
    private val epoch = AtomicInteger()

    /** Take at the time of the observation and pass to [write]. */
    fun ticket(): Int = epoch.get()

    /**
     * @param ephemeral read at write time: ephemeral mode may have been switched on since
     * @param storeLocation the user's "store location with detections" setting, read at write
     *   time. When false the sighting is stored without the user's position (cell, time and
     *   signal only), like a detection stored with that setting off.
     * @return false when nothing was written (history cleared since [ticket], or ephemeral mode)
     */
    suspend fun write(
        sighting: CellSighting,
        ticket: Int,
        ephemeral: () -> Boolean,
        storeLocation: () -> Boolean
    ): Boolean = mutex.withLock {
        if (ticket != epoch.get()) return@withLock false
        repository.record(if (storeLocation()) sighting else sighting.withoutLocation(), ephemeral())
    }

    suspend fun deleteAll() = mutex.withLock {
        epoch.incrementAndGet()
        repository.deleteAll()
    }
}
