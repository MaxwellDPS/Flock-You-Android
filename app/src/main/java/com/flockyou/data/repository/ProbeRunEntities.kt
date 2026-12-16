package com.flockyou.data.repository

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Durable projection of a probe run. Enum values are stored as names by the mapper, never as
 * ordinals. The local UUID is the sole durable identity; a wire operation ID is only a weak,
 * generation-scoped execution correlation value.
 */
@Entity(
    tableName = "probe_runs",
    indices = [
        Index("createdAtMs"),
        Index("probeId", "createdAtMs"),
        Index("ownerKey", "lifecycle")
    ]
)
data class ProbeRunEntity(
    @PrimaryKey val id: String,
    val probeId: String,
    val executorKind: String,
    val radioResource: String,
    val ownerKey: String,
    val executionMode: String,
    val schemaVersion: Int?,
    val wireOperationId: Long?,
    val transportGeneration: Long?,
    val lifecycle: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val endedAtMs: Long?,
    val cancelRequestedAtMs: Long?,
    val writeAcceptedAtMs: Long?,
    val workerAcceptedAtMs: Long?,
    val transmittedAtMs: Long?,
    val completionAckAtMs: Long?,
    val effectObservedAtMs: Long?,
    val operatorConfirmedAtMs: Long?,
    val operatorEffect: String,
    val parametersJson: String,
    val authorizationTimestampMs: Long,
    val authorizationExpiresAtMs: Long,
    val authorizationTokenHash: String?,
    val authorizationNote: String?,
    val latitude: Double?,
    val longitude: Double?,
    val firmwareIdentity: String?,
    val probeSchemaVersion: Int?,
    val implementedProbesMask: Long?,
    val externalRadioProtocolVersion: Int?,
    val externalCapabilitiesMask: Long?,
    val armStateKnown: Boolean,
    val probesArmed: Boolean?,
    val armRemainingMs: Long?,
    val statusCapturedAtMs: Long?,
    val terminalErrorCode: Int?,
    val terminalDetail: String?,
    val observationCount: Int,
    val observationPayloadBytes: Int,
    val observationsDropped: Boolean
)

/**
 * Bounded evidence attached to a run. Detection and capture references deliberately have no
 * foreign keys: independently retained/deleted ordinary records must not invalidate evidence.
 */
@Entity(
    tableName = "probe_observations",
    foreignKeys = [
        ForeignKey(
            entity = ProbeRunEntity::class,
            parentColumns = ["id"],
            childColumns = ["runId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["runId", "dedupeKey"], unique = true),
        Index("detectionId"),
        Index("captureId")
    ]
)
data class ProbeObservationEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(index = false) val runId: String,
    val phase: String,
    val kind: String,
    val outcome: String,
    val correlation: String,
    val receivedAtMs: Long,
    val firmwareUptimeMs: Long?,
    val detectionId: String?,
    val captureId: String?,
    val payloadJson: String,
    val payloadBytes: Int,
    val dedupeKey: String
)
