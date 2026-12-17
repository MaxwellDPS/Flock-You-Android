package com.flockyou.data.repository

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.room.migration.Migration
import com.flockyou.detection.framework.TrackerFollowingLedger
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger

/**
 * One sighting of a consumer Bluetooth tracker (AirTag, Tile, SmartTag ...) as the BLE handler
 * recorded it in the [TrackerFollowingLedger]: the tracker's address, when it was heard, how
 * strongly, and where the phone was.
 *
 * Why it is stored: following detection ("the same tracker at three places") is built from
 * these sightings, and they used to live only in the memory of the `:scanning` process. Android
 * restarting that process, an app update or a reboot reset every place count and presence
 * duration, so a tracker carried for a day could look new each time. On start the service
 * replays the stored rows into the ledger ([TrackerFollowingLedger.restore]); links between
 * rotating addresses are derived again by that replay and are not stored.
 *
 * The rows say where the user was and when, like `cell_sightings`. They exist only in the
 * encrypted database, are never exported, and:
 *  - are not written in ephemeral mode, nor while a capture is replayed;
 *  - carry no position when "store location with detections" is off (the address, time and
 *    signal are kept, so presence duration and address hand-overs still survive a restart;
 *    places cannot);
 *  - are deleted with the detection history: clear, the retention period, switching ephemeral
 *    mode on, quick wipe, screen-lock purge and the nuke (DetectionRepository and
 *    service/BleTrackerPersistence.kt);
 *  - are never older than the ledger's own 24-hour window ([MAX_AGE_MS]), whatever the
 *    retention period: the ledger would ignore older rows anyway.
 */
@Entity(
    tableName = "tracker_sightings",
    indices = [Index(value = ["timestamp"])]
)
data class TrackerSightingEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val mac: String,
    /** DeviceType name the handler classified the tracker as. */
    val deviceType: String,
    /** Advert format family (BleTrackerAnalysis.trackerAdvertFamily): format, not identity. */
    val family: String,
    /** Wall-clock time of the sighting. */
    val timestamp: Long,
    val rssi: Int,
    val latitude: Double?,
    val longitude: Double?,
    val accuracyM: Float?,
    /** DeviceMotionMonitor.lastMotionAtOrNull() at the sighting; null without the sensor. */
    val lastMotionAt: Long?
) {
    fun toRecord(): TrackerFollowingLedger.SightingRecord = TrackerFollowingLedger.SightingRecord(
        mac = mac,
        type = deviceType,
        family = family,
        rssi = rssi,
        latitude = latitude,
        longitude = longitude,
        timestamp = timestamp,
        accuracyMeters = accuracyM,
        lastMotionAt = lastMotionAt
    )

    companion object {
        fun from(record: TrackerFollowingLedger.SightingRecord): TrackerSightingEntity = TrackerSightingEntity(
            mac = record.mac,
            deviceType = record.type,
            family = record.family,
            timestamp = record.timestamp,
            rssi = record.rssi,
            latitude = record.latitude,
            longitude = record.longitude,
            accuracyM = record.accuracyMeters,
            lastMotionAt = record.lastMotionAt
        )
    }
}

@Dao
interface TrackerSightingDao {
    /** Oldest first, the order the ledger replays them in. */
    @Query("SELECT * FROM tracker_sightings WHERE timestamp >= :since ORDER BY timestamp ASC, id ASC LIMIT :limit")
    suspend fun loadSince(since: Long, limit: Int): List<TrackerSightingEntity>

    @Insert
    suspend fun insert(sighting: TrackerSightingEntity): Long

    @Query("SELECT COUNT(*) FROM tracker_sightings")
    suspend fun count(): Int

    /** Keep the [keep] most recent sightings. */
    @Query(
        "DELETE FROM tracker_sightings WHERE id NOT IN " +
            "(SELECT id FROM tracker_sightings ORDER BY timestamp DESC, id DESC LIMIT :keep)"
    )
    suspend fun trimTo(keep: Int)

    @Query("DELETE FROM tracker_sightings WHERE timestamp < :before")
    suspend fun deleteOlderThan(before: Long)

    @Query("DELETE FROM tracker_sightings")
    suspend fun deleteAll()
}

/** v15: the `tracker_sightings` table. Additive; no existing table is touched. */
object TrackerSightingMigration {
    const val CREATE_TABLE = """
        CREATE TABLE IF NOT EXISTS tracker_sightings (
            id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            mac TEXT NOT NULL,
            deviceType TEXT NOT NULL,
            family TEXT NOT NULL,
            timestamp INTEGER NOT NULL,
            rssi INTEGER NOT NULL,
            latitude REAL,
            longitude REAL,
            accuracyM REAL,
            lastMotionAt INTEGER
        )
    """
    const val CREATE_INDEX =
        "CREATE INDEX IF NOT EXISTS index_tracker_sightings_timestamp ON tracker_sightings(timestamp)"

    fun create(db: SupportSQLiteDatabase) {
        db.execSQL(CREATE_TABLE)
        db.execSQL(CREATE_INDEX)
    }

    /** Version numbers are the ones this branch was written against; see FlockYouDatabase. */
    val MIGRATION_14_15: Migration = object : Migration(14, 15) {
        override fun migrate(db: SupportSQLiteDatabase) = create(db)
    }
}

/**
 * Stored tracker sightings. Only the scanning service writes and reads them (through
 * [TrackerSightingWriter]); both processes may delete them (DetectionRepository).
 */
class TrackerSightingRepository(private val dao: () -> TrackerSightingDao) {

    private val writesSinceTrim = AtomicInteger()

    /** Rows of the ledger's window, oldest first. */
    suspend fun load(now: Long): List<TrackerFollowingLedger.SightingRecord> =
        dao().loadSince(now - MAX_AGE_MS, MAX_TOTAL).map { it.toRecord() }

    /**
     * Store [record]. Every [TRIM_EVERY] writes the rows that left the ledger's window, and
     * anything over the row cap, are deleted.
     */
    suspend fun record(record: TrackerFollowingLedger.SightingRecord) {
        val dao = dao()
        dao.insert(TrackerSightingEntity.from(record))
        if (writesSinceTrim.incrementAndGet() >= TRIM_EVERY) {
            writesSinceTrim.set(0)
            dao.deleteOlderThan(record.timestamp - MAX_AGE_MS)
            if (dao.count() > MAX_TOTAL) dao.trimTo(MAX_TOTAL)
        }
    }

    suspend fun deleteOlderThan(before: Long) = dao().deleteOlderThan(before)

    suspend fun deleteAll() = dao().deleteAll()

    companion object {
        /** Same as TrackerFollowingLedger.DEFAULT_MAX_AGE_MS: older rows are never replayed. */
        const val MAX_AGE_MS = TrackerFollowingLedger.DEFAULT_MAX_AGE_MS

        /**
         * Rows kept overall. A tracker is recorded about every 30 s while in range (the
         * handler's per-address rate limit), so this is roughly 25 trackers heard without a
         * break for a whole day; the oldest rows go first.
         */
        const val MAX_TOTAL = 60_000

        const val TRIM_EVERY = 200
    }
}

/** The sighting without the user's position. */
fun TrackerFollowingLedger.SightingRecord.withoutLocation(): TrackerFollowingLedger.SightingRecord =
    copy(latitude = null, longitude = null, accuracyMeters = null)

/**
 * Serialises the scanning service's sighting writes with "delete everything", as
 * [CellSightingWriter] does: a write queued just before the history is cleared carries the
 * [ticket] taken when the sighting was made and is dropped if a delete came in between.
 */
class TrackerSightingWriter(private val repository: TrackerSightingRepository) {
    private val mutex = Mutex()
    private val epoch = AtomicInteger()

    /** Take at the time of the sighting and pass to [write]. */
    fun ticket(): Int = epoch.get()

    /**
     * @param mayStore read at write time: false in ephemeral mode, while the storage setting is
     *   not known yet, during a capture replay or once the database is being shut down
     * @param storeLocation the user's "store location with detections" setting at write time
     * @return false when nothing was written
     */
    suspend fun write(
        record: TrackerFollowingLedger.SightingRecord,
        ticket: Int,
        mayStore: () -> Boolean,
        storeLocation: () -> Boolean
    ): Boolean = mutex.withLock {
        if (ticket != epoch.get() || !mayStore()) return@withLock false
        repository.record(if (storeLocation()) record else record.withoutLocation())
        true
    }

    suspend fun load(now: Long): List<TrackerFollowingLedger.SightingRecord> = mutex.withLock { repository.load(now) }

    /** Invalidates every ticket taken so far, then deletes the rows. */
    suspend fun deleteAll() {
        epoch.incrementAndGet()
        mutex.withLock { repository.deleteAll() }
    }

    /** Invalidates queued writes without touching the table (it is deleted elsewhere). */
    fun invalidatePending() {
        epoch.incrementAndGet()
    }
}
