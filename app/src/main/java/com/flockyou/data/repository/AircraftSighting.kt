package com.flockyou.data.repository

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.flockyou.adsb.history.AircraftSightingRecord
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * An aircraft the receiver heard, for the list of aircraft heard before
 * ([AircraftSightingRecord]). One row per aircraft and stretch of reception.
 *
 * No position is stored, neither the aircraft's nor the phone's. The rows exist only in the
 * encrypted database, are not written in ephemeral mode, are not part of any export, and are
 * deleted with the detection history (clear, retention, quick wipe, screen-lock purge, nuke).
 */
@Entity(
    tableName = "aircraft_sightings",
    indices = [Index(value = ["lastSeenAt"]), Index(value = ["icaoHex"])]
)
data class AircraftSightingEntity(
    @PrimaryKey
    val id: String,
    val icaoHex: String,
    val callsign: String?,
    val registration: String?,
    val category: String?,
    val aircraftType: String?,
    val registrant: String?,
    val basis: String?,
    val registrantSource: String?,
    val firstSeenAt: Long,
    val lastSeenAt: Long,
    val messageCount: Int,
    val minAltitudeFt: Int?,
    val maxAltitudeFt: Int?,
    val hadPosition: Boolean,
    val squawk: String?,
    val detectionId: String?,
    val detectionLevel: String?,
) {
    fun toRecord() = AircraftSightingRecord(
        id, icaoHex, callsign, registration, category, aircraftType, registrant, basis, registrantSource,
        firstSeenAt, lastSeenAt, messageCount, minAltitudeFt, maxAltitudeFt, hadPosition, squawk, detectionId, detectionLevel
    )

    companion object {
        fun from(r: AircraftSightingRecord) = AircraftSightingEntity(
            r.id, r.icaoHex, r.callsign, r.registration, r.category, r.aircraftType, r.registrant, r.basis, r.registrantSource,
            r.firstSeenAt, r.lastSeenAt, r.messageCount, r.minAltitudeFt, r.maxAltitudeFt, r.hadPosition, r.squawk,
            r.detectionId, r.detectionLevel
        )
    }
}

@Dao
interface AircraftSightingDao {
    @Query("SELECT * FROM aircraft_sightings ORDER BY lastSeenAt DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<AircraftSightingEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(sighting: AircraftSightingEntity)

    @Query("SELECT COUNT(*) FROM aircraft_sightings WHERE id = :id")
    suspend fun exists(id: String): Int

    @Query("SELECT COUNT(*) FROM aircraft_sightings")
    suspend fun count(): Int

    @Query(
        "DELETE FROM aircraft_sightings WHERE id NOT IN " +
            "(SELECT id FROM aircraft_sightings ORDER BY lastSeenAt DESC LIMIT :keep)"
    )
    suspend fun trimTo(keep: Int)

    @Query("DELETE FROM aircraft_sightings WHERE lastSeenAt < :before")
    suspend fun deleteOlderThan(before: Long)

    @Query("DELETE FROM aircraft_sightings")
    suspend fun deleteAll()
}

/** Stored aircraft sightings. The scanning service writes, the UI reads; both delete with the history. */
@Singleton
class AircraftSightingRepository @Inject constructor(private val dao: AircraftSightingDao) {

    /** Most recently heard first. */
    fun observeRecent(limit: Int = MAX_STORED): Flow<List<AircraftSightingEntity>> = dao.observeRecent(limit)

    /**
     * Insert the sighting or replace its stored state.
     * @return false when it was written before and its row is gone (history cleared since): not written
     */
    suspend fun save(record: AircraftSightingRecord, firstWrite: Boolean): Boolean {
        if (!firstWrite && dao.exists(record.id) == 0) return false
        dao.upsert(AircraftSightingEntity.from(record))
        return true
    }

    /** Drop the oldest sightings beyond [MAX_STORED] (with some slack, so it is not done on every write). */
    suspend fun trim() {
        if (dao.count() > MAX_STORED + MAX_STORED / 10) dao.trimTo(MAX_STORED)
    }

    suspend fun deleteAll() = dao.deleteAll()

    companion object {
        /** A busy sky is a few hundred aircraft an hour; older rows also go with the retention period. */
        const val MAX_STORED = 5_000
    }
}

/**
 * Schema 16 -> 17: the `aircraft_sightings` table. Additive only. In its own object so the
 * version numbers can be reconciled with schema changes made in parallel: change [FROM] / [TO]
 * and `FlockYouDatabase.SCHEMA_VERSION` together.
 */
object AircraftSightingMigration {
    const val FROM = 16
    const val TO = 17

    val STATEMENTS: List<String> = listOf(
        """
            CREATE TABLE IF NOT EXISTS aircraft_sightings (
                id TEXT NOT NULL PRIMARY KEY,
                icaoHex TEXT NOT NULL,
                callsign TEXT,
                registration TEXT,
                category TEXT,
                aircraftType TEXT,
                registrant TEXT,
                basis TEXT,
                registrantSource TEXT,
                firstSeenAt INTEGER NOT NULL,
                lastSeenAt INTEGER NOT NULL,
                messageCount INTEGER NOT NULL,
                minAltitudeFt INTEGER,
                maxAltitudeFt INTEGER,
                hadPosition INTEGER NOT NULL,
                squawk TEXT,
                detectionId TEXT,
                detectionLevel TEXT
            )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS index_aircraft_sightings_lastSeenAt ON aircraft_sightings(lastSeenAt)",
        "CREATE INDEX IF NOT EXISTS index_aircraft_sightings_icaoHex ON aircraft_sightings(icaoHex)",
    )

    val MIGRATION: Migration = object : Migration(FROM, TO) {
        override fun migrate(db: SupportSQLiteDatabase) {
            STATEMENTS.forEach { db.execSQL(it) }
        }
    }
}
