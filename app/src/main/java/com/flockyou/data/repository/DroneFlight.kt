package com.flockyou.data.repository

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import com.flockyou.detection.config.DetectionConstants.RemoteIdFlight
import com.flockyou.detection.remoteid.DroneFlightRecord
import com.flockyou.detection.remoteid.RemoteIdTrackCodec
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A recorded drone flight (Remote ID positions received while the drone was in range), kept
 * for the replay on the Drones map.
 *
 * [track] is [RemoteIdTrackCodec] text of the drone's own positions; the phone's position is
 * not stored here. Stored in the encrypted database, never leaves the device. Deleted with
 * the detection history (clear, retention, wipe) and not written in ephemeral mode.
 */
@Entity(
    tableName = "drone_flights",
    indices = [Index(value = ["endedAt"]), Index(value = ["droneKey"])]
)
data class DroneFlightEntity(
    @PrimaryKey
    val id: String,
    val droneKey: String,
    val uasId: String?,
    val startedAt: Long,
    val endedAt: Long,
    val pointCount: Int,
    val track: String,
    val operatorLatitude: Double?,
    val operatorLongitude: Double?,
    /** Greatest height of the flight, or greatest altitude when [verticalIsAltitude]. */
    val maxHeightM: Double?,
    val pathLengthM: Double,
    /** The drone sent no height, only an altitude: the track's vertical values are altitudes. */
    val verticalIsAltitude: Boolean = false
) {
    fun toRecord(): DroneFlightRecord = DroneFlightRecord(
        id = id,
        droneKey = droneKey,
        uasId = uasId,
        startedAt = startedAt,
        endedAt = endedAt,
        // The codec has one vertical value per point and reads it back as a height
        points = RemoteIdTrackCodec.decode(track).let { decoded ->
            if (verticalIsAltitude) decoded.map { it.copy(altitudeM = it.heightM, heightM = null) } else decoded
        },
        operatorLatitude = operatorLatitude,
        operatorLongitude = operatorLongitude
    )

    companion object {
        /** Null when the flight has no positions to store. */
        fun from(record: DroneFlightRecord): DroneFlightEntity? {
            // One kind of vertical value per flight: height, or altitude when no height was sent.
            // The codec writes `heightM ?: altitudeM`, so the other one is removed first.
            val altitude = record.verticalIsAltitude
            val points = record.points.map {
                if (altitude) it.copy(heightM = null) else it.copy(altitudeM = null)
            }
            val track = RemoteIdTrackCodec.encode(points, maxPoints = RemoteIdFlight.FLIGHT_MAX_POINTS + 1)
                ?: return null
            return DroneFlightEntity(
                id = record.id,
                droneKey = record.droneKey,
                uasId = record.uasId,
                startedAt = record.startedAt,
                endedAt = record.endedAt,
                pointCount = record.points.size,
                track = track,
                operatorLatitude = record.operatorLatitude,
                operatorLongitude = record.operatorLongitude,
                maxHeightM = record.maxHeightM,
                pathLengthM = record.pathLengthM,
                verticalIsAltitude = altitude
            )
        }
    }
}

/** A flight without its track: what the flight list shows. */
data class DroneFlightSummary(
    val id: String,
    val droneKey: String,
    val uasId: String?,
    val startedAt: Long,
    val endedAt: Long,
    val pointCount: Int,
    val maxHeightM: Double?,
    val pathLengthM: Double,
    val verticalIsAltitude: Boolean
) {
    val durationMs: Long get() = (endedAt - startedAt).coerceAtLeast(0)
}

@Dao
interface DroneFlightDao {
    @Query(
        "SELECT id, droneKey, uasId, startedAt, endedAt, pointCount, maxHeightM, pathLengthM, verticalIsAltitude " +
            "FROM drone_flights ORDER BY endedAt DESC LIMIT :limit"
    )
    fun observeSummaries(limit: Int): Flow<List<DroneFlightSummary>>

    @Query("SELECT * FROM drone_flights WHERE id = :id")
    suspend fun getById(id: String): DroneFlightEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(flight: DroneFlightEntity)

    @Query("DELETE FROM drone_flights WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM drone_flights WHERE endedAt < :before")
    suspend fun deleteOlderThan(before: Long)

    /** Keep the [keep] most recent flights. */
    @Query(
        "DELETE FROM drone_flights WHERE id NOT IN " +
            "(SELECT id FROM drone_flights ORDER BY endedAt DESC LIMIT :keep)"
    )
    suspend fun trimTo(keep: Int)

    @Query("DELETE FROM drone_flights")
    suspend fun deleteAll()

    @Query("SELECT COUNT(*) FROM drone_flights WHERE id = :id")
    suspend fun exists(id: String): Int
}

/** Recorded drone flights. Both processes use it: the scanning service writes, the UI reads. */
@Singleton
class DroneFlightRepository @Inject constructor(private val dao: DroneFlightDao) {

    /** Most recent first. */
    fun observeSummaries(limit: Int = RemoteIdFlight.FLIGHT_MAX_STORED): Flow<List<DroneFlightSummary>> =
        dao.observeSummaries(limit)

    suspend fun get(id: String): DroneFlightRecord? = dao.getById(id)?.toRecord()

    /**
     * Insert the flight, or replace the stored state of the same flight.
     *
     * @param firstWrite false when this flight was written before. If its row is no longer
     *   there, the history was cleared since: nothing is written.
     * @return false when the flight was not written for that reason
     */
    suspend fun save(record: DroneFlightRecord, firstWrite: Boolean): Boolean {
        val entity = DroneFlightEntity.from(record) ?: return true
        if (!firstWrite && dao.exists(record.id) == 0) return false
        dao.upsert(entity)
        return true
    }

    /** Drop the oldest flights beyond [RemoteIdFlight.FLIGHT_MAX_STORED]. */
    suspend fun trim() = dao.trimTo(RemoteIdFlight.FLIGHT_MAX_STORED)

    suspend fun delete(id: String) = dao.deleteById(id)

    suspend fun deleteOlderThan(before: Long) = dao.deleteOlderThan(before)

    suspend fun deleteAll() = dao.deleteAll()
}
