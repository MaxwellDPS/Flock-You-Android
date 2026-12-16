package com.flockyou.data.repository

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ProbeObservationDao {
    /** Returns -1 when either the observation UUID or (runId, dedupeKey) already exists. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(observation: ProbeObservationEntity): Long

    @Query("SELECT * FROM probe_observations WHERE runId = :runId ORDER BY receivedAtMs ASC, id ASC")
    suspend fun getForRun(runId: String): List<ProbeObservationEntity>

    @Query("SELECT * FROM probe_observations WHERE runId = :runId ORDER BY receivedAtMs ASC, id ASC")
    fun observeForRun(runId: String): Flow<List<ProbeObservationEntity>>

    @Query("SELECT * FROM probe_observations WHERE runId = :runId AND dedupeKey = :dedupeKey")
    suspend fun getByDedupeKey(runId: String, dedupeKey: String): ProbeObservationEntity?

    @Query("DELETE FROM probe_observations WHERE id = :id")
    suspend fun deleteById(id: String): Int

    @Query("SELECT COUNT(*) FROM probe_observations WHERE runId = :runId")
    suspend fun countForRun(runId: String): Int

    @Query("SELECT COALESCE(SUM(payloadBytes), 0) FROM probe_observations WHERE runId = :runId")
    suspend fun payloadBytesForRun(runId: String): Int
}
