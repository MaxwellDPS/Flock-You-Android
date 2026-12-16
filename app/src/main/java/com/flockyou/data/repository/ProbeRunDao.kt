package com.flockyou.data.repository

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ProbeRunDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPending(run: ProbeRunEntity)

    @Query("SELECT * FROM probe_runs ORDER BY createdAtMs DESC, id DESC")
    fun observeHistory(): Flow<List<ProbeRunEntity>>

    @Query("SELECT * FROM probe_runs WHERE id = :runId")
    fun observeRun(runId: String): Flow<ProbeRunEntity?>

    @Query("SELECT * FROM probe_runs WHERE id = :runId")
    suspend fun getRun(runId: String): ProbeRunEntity?

    @Query("SELECT * FROM probe_runs ORDER BY createdAtMs DESC, id DESC")
    suspend fun getHistorySnapshot(): List<ProbeRunEntity>

    @Query("SELECT * FROM probe_runs WHERE ownerKey = :ownerKey AND lifecycle IN ('PENDING', 'SENT', 'LISTENING')")
    suspend fun getNonterminalRunsForOwner(ownerKey: String): List<ProbeRunEntity>

    @Query(
        """UPDATE probe_runs SET
            lifecycle = CASE WHEN lifecycle = 'PENDING' THEN 'SENT' ELSE lifecycle END,
            writeAcceptedAtMs = COALESCE(writeAcceptedAtMs, :atMs),
            updatedAtMs = CASE WHEN writeAcceptedAtMs IS NULL THEN :atMs ELSE updatedAtMs END
        WHERE id = :runId
          AND (:generation IS NULL OR transportGeneration = :generation)
          AND (:operationId IS NULL OR wireOperationId = :operationId)
          AND (:schemaVersion IS NULL OR schemaVersion = :schemaVersion)"""
    )
    suspend fun markWriteAccepted(runId: String, generation: Long?, operationId: Long?, schemaVersion: Int?, atMs: Long): Int

    @Query(
        """UPDATE probe_runs SET
            workerAcceptedAtMs = COALESCE(workerAcceptedAtMs, :atMs),
            updatedAtMs = CASE WHEN workerAcceptedAtMs IS NULL THEN :atMs ELSE updatedAtMs END
        WHERE id = :runId
          AND (:generation IS NULL OR transportGeneration = :generation)
          AND (:operationId IS NULL OR wireOperationId = :operationId)
          AND (:schemaVersion IS NULL OR schemaVersion = :schemaVersion)"""
    )
    suspend fun markWorkerAccepted(runId: String, generation: Long?, operationId: Long?, schemaVersion: Int?, atMs: Long): Int

    @Query(
        """UPDATE probe_runs SET
            transmittedAtMs = COALESCE(transmittedAtMs, :atMs),
            updatedAtMs = CASE WHEN transmittedAtMs IS NULL THEN :atMs ELSE updatedAtMs END
        WHERE id = :runId
          AND (:generation IS NULL OR transportGeneration = :generation)
          AND (:operationId IS NULL OR wireOperationId = :operationId)
          AND (:schemaVersion IS NULL OR schemaVersion = :schemaVersion)"""
    )
    suspend fun markTransmitted(runId: String, generation: Long?, operationId: Long?, schemaVersion: Int?, atMs: Long): Int

    @Query(
        """UPDATE probe_runs SET
            completionAckAtMs = COALESCE(completionAckAtMs, :atMs),
            updatedAtMs = CASE WHEN completionAckAtMs IS NULL THEN :atMs ELSE updatedAtMs END
        WHERE id = :runId
          AND (:generation IS NULL OR transportGeneration = :generation)
          AND (:operationId IS NULL OR wireOperationId = :operationId)
          AND (:schemaVersion IS NULL OR schemaVersion = :schemaVersion)"""
    )
    suspend fun markCompletionAck(runId: String, generation: Long?, operationId: Long?, schemaVersion: Int?, atMs: Long): Int

    @Query(
        """UPDATE probe_runs SET
            lifecycle = CASE WHEN lifecycle IN ('PENDING', 'SENT', 'LISTENING') THEN 'LISTENING' ELSE lifecycle END,
            updatedAtMs = :atMs
        WHERE id = :runId
          AND (:generation IS NULL OR transportGeneration = :generation)
          AND (:operationId IS NULL OR wireOperationId = :operationId)
          AND (:schemaVersion IS NULL OR schemaVersion = :schemaVersion)"""
    )
    suspend fun markListening(runId: String, generation: Long?, operationId: Long?, schemaVersion: Int?, atMs: Long): Int

    @Query(
        """UPDATE probe_runs SET
            cancelRequestedAtMs = COALESCE(cancelRequestedAtMs, :atMs),
            updatedAtMs = CASE WHEN cancelRequestedAtMs IS NULL THEN :atMs ELSE updatedAtMs END
        WHERE id = :runId AND lifecycle IN ('PENDING', 'SENT', 'LISTENING')
          AND (:generation IS NULL OR transportGeneration = :generation)
          AND (:operationId IS NULL OR wireOperationId = :operationId)
          AND (:schemaVersion IS NULL OR schemaVersion = :schemaVersion)"""
    )
    suspend fun markCancelRequested(runId: String, generation: Long?, operationId: Long?, schemaVersion: Int?, atMs: Long): Int

    @Query(
        """UPDATE probe_runs SET lifecycle = :terminal, terminalErrorCode = :errorCode,
            terminalDetail = :detail, endedAtMs = :atMs, updatedAtMs = :atMs
        WHERE id = :runId AND lifecycle IN ('PENDING', 'SENT', 'LISTENING')
          AND (:generation IS NULL OR transportGeneration = :generation)
          AND (:operationId IS NULL OR wireOperationId = :operationId)
          AND (:schemaVersion IS NULL OR schemaVersion = :schemaVersion)"""
    )
    suspend fun finish(
        runId: String,
        generation: Long?,
        operationId: Long?,
        schemaVersion: Int?,
        terminal: String,
        errorCode: Int?,
        detail: String?,
        atMs: Long
    ): Int

    @Query(
        """UPDATE probe_runs SET observationCount = :count,
            observationPayloadBytes = :payloadBytes, observationsDropped = :dropped,
            effectObservedAtMs = :effectObservedAtMs, updatedAtMs = :updatedAtMs
        WHERE id = :runId"""
    )
    suspend fun updateObservationAccounting(
        runId: String,
        count: Int,
        payloadBytes: Int,
        dropped: Boolean,
        effectObservedAtMs: Long?,
        updatedAtMs: Long
    ): Int

    @Query(
        """UPDATE probe_runs SET operatorEffect = :effect,
            operatorConfirmedAtMs = CASE WHEN :effect = 'UNSET' THEN operatorConfirmedAtMs
                ELSE COALESCE(operatorConfirmedAtMs, :atMs) END,
            effectObservedAtMs = CASE WHEN :effect = 'CONFIRMED'
                THEN COALESCE(effectObservedAtMs, :atMs) ELSE effectObservedAtMs END,
            updatedAtMs = :atMs
        WHERE id = :runId"""
    )
    suspend fun updateOperatorEffect(runId: String, effect: String, atMs: Long): Int

    @Query(
        """UPDATE probe_runs SET lifecycle = 'INTERRUPTED', terminalDetail = :detail,
            endedAtMs = :atMs, updatedAtMs = :atMs
        WHERE ownerKey = :ownerKey AND lifecycle IN ('PENDING', 'SENT', 'LISTENING')"""
    )
    suspend fun recoverInterrupted(ownerKey: String, atMs: Long, detail: String): Int

    @Query("DELETE FROM probe_runs WHERE createdAtMs < :cutoffMs")
    suspend fun deleteOlderThan(cutoffMs: Long): Int

    @Query("DELETE FROM probe_runs")
    suspend fun deleteAll(): Int
}
