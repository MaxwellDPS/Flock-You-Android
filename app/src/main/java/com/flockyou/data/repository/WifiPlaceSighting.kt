package com.flockyou.data.repository

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One place at which the phone heard one WiFi access point: the long-lived evidence behind
 * "this network is following you" (`service/WifiPlaceMemory.kt`). The in-memory sighting list
 * of the rogue-WiFi monitor covers one hour and is lost with the process; this table lets a
 * network seen at home one day and at work the next be recognised.
 *
 * One row per access point and place (places are at least `WifiPlaceMemory.PLACE_RADIUS_M`
 * apart), not per sighting. The position is the user's position, never the access point's.
 *
 * Sensitive (where the user was): the rows exist only in the encrypted database, are not
 * written in ephemeral mode or when "store location with detections" is off, are not part of
 * any export, and are deleted with the detection history (clear, retention, quick wipe,
 * screen-lock purge, nuke).
 */
@Entity(
    tableName = "wifi_place_sightings",
    indices = [Index(value = ["bssid"]), Index(value = ["lastSeen"])]
)
data class WifiPlaceSightingEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val bssid: String,
    val latitude: Double,
    val longitude: Double,
    /** Wall-clock time of the first sighting at this place. */
    val firstSeen: Long,
    /** Wall-clock time of the latest sighting at this place. */
    val lastSeen: Long,
    val sightingCount: Int,
    val lastRssi: Int,
    /**
     * Best position uncertainty of the sightings at this place, metres (0 = exact or not
     * reported). NULL = unknown: a row stored before schema 18, which counts as evidence only
     * with two or more sightings (WifiFollowingScorer.isTrustedPlace).
     */
    @ColumnInfo(defaultValue = "NULL")
    val accuracyM: Double? = null
)

@Dao
interface WifiPlaceSightingDao {
    @Query("SELECT * FROM wifi_place_sightings WHERE bssid IN (:bssids)")
    suspend fun forBssids(bssids: List<String>): List<WifiPlaceSightingEntity>

    @Insert
    suspend fun insertAll(rows: List<WifiPlaceSightingEntity>): List<Long>

    /** @return rows changed: 0 when the row is gone (history cleared by the other process) */
    @Query("UPDATE wifi_place_sightings SET lastSeen = :lastSeen, sightingCount = :sightingCount, lastRssi = :lastRssi, accuracyM = :accuracyM WHERE id = :id")
    suspend fun touch(id: Long, lastSeen: Long, sightingCount: Int, lastRssi: Int, accuracyM: Double?): Int

    @Query("SELECT COUNT(*) FROM wifi_place_sightings")
    suspend fun count(): Int

    /** Keep the [keep] most recently seen places. */
    @Query(
        "DELETE FROM wifi_place_sightings WHERE id NOT IN " +
            "(SELECT id FROM wifi_place_sightings ORDER BY lastSeen DESC, id DESC LIMIT :keep)"
    )
    suspend fun trimTo(keep: Int)

    @Query("DELETE FROM wifi_place_sightings WHERE lastSeen < :before")
    suspend fun deleteOlderThan(before: Long)

    @Query("DELETE FROM wifi_place_sightings")
    suspend fun deleteAll()
}

/**
 * Stored WiFi place sightings. Written and read by the scanning service only
 * (`service/WifiPlacePersistence.kt`); deleted by both processes with the detection history
 * ([DetectionRepository.deleteAllDetections], [DetectionRepository.deleteOldDetections]).
 */
@Singleton
class WifiPlaceSightingRepository @Inject constructor(private val dao: WifiPlaceSightingDao) {

    suspend fun forBssids(bssids: List<String>): List<WifiPlaceSightingEntity> =
        // SQLite caps the number of bound variables per statement
        bssids.chunked(QUERY_CHUNK).flatMap { dao.forBssids(it) }

    /** @return the row ids, in the order of [rows] */
    suspend fun insert(rows: List<WifiPlaceSightingEntity>): List<Long> =
        rows.chunked(INSERT_CHUNK).flatMap { dao.insertAll(it) }

    /** @return false when the row no longer exists */
    suspend fun touch(id: Long, lastSeen: Long, sightingCount: Int, lastRssi: Int, accuracyM: Double? = null): Boolean =
        dao.touch(id, lastSeen, sightingCount, lastRssi, accuracyM) > 0

    /** Drop the least recently seen places above [maxTotal], and everything older than [oldest]. */
    suspend fun enforceLimits(oldest: Long, maxTotal: Int = MAX_TOTAL) {
        dao.deleteOlderThan(oldest)
        if (dao.count() > maxTotal) dao.trimTo(maxTotal - maxTotal / 10)
    }

    suspend fun deleteOlderThan(before: Long) = dao.deleteOlderThan(before)

    suspend fun deleteAll() = dao.deleteAll()

    companion object {
        const val QUERY_CHUNK = 500
        const val INSERT_CHUNK = 500

        /**
         * Places kept overall. Rows older than the user's retention period are removed as
         * well (DataRetentionWorker through DetectionRepository, and [enforceLimits]).
         */
        const val MAX_TOTAL = 30_000

        /** Places are never kept longer than this, whatever the retention period is. */
        const val MAX_AGE_MS = 30L * 24 * 60 * 60_000L
    }
}

/**
 * Schema 15 -> 16: the `wifi_place_sightings` table. Additive only. Kept in its own object so the version
 * numbers can be reconciled with other schema changes made in parallel: change [FROM] / [TO]
 * and `FlockYouDatabase.SCHEMA_VERSION` together.
 */
object WifiPlaceSightingMigration {
    const val FROM = 15
    const val TO = 16

    val STATEMENTS: List<String> = listOf(
        """
            CREATE TABLE IF NOT EXISTS wifi_place_sightings (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                bssid TEXT NOT NULL,
                latitude REAL NOT NULL,
                longitude REAL NOT NULL,
                firstSeen INTEGER NOT NULL,
                lastSeen INTEGER NOT NULL,
                sightingCount INTEGER NOT NULL,
                lastRssi INTEGER NOT NULL
            )
        """,
        "CREATE INDEX IF NOT EXISTS index_wifi_place_sightings_bssid ON wifi_place_sightings(bssid)",
        "CREATE INDEX IF NOT EXISTS index_wifi_place_sightings_lastSeen ON wifi_place_sightings(lastSeen)"
    )

    val MIGRATION: Migration = object : Migration(FROM, TO) {
        override fun migrate(db: SupportSQLiteDatabase) {
            STATEMENTS.forEach { db.execSQL(it) }
        }
    }
}
