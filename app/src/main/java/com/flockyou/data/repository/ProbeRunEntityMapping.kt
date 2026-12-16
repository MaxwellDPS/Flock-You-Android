package com.flockyou.data.repository

import com.flockyou.scanner.probes.execution.ProbeExecutionMode
import com.flockyou.scanner.probes.execution.ProbeExecutorKind
import com.flockyou.scanner.probes.execution.ProbeObservation
import com.flockyou.scanner.probes.execution.ProbeObservationCorrelation
import com.flockyou.scanner.probes.execution.ProbeObservationKind
import com.flockyou.scanner.probes.execution.ProbeObservationOutcome
import com.flockyou.scanner.probes.execution.ProbeObservationPhase
import com.flockyou.scanner.probes.execution.ProbeOperatorEffect
import com.flockyou.scanner.probes.execution.ProbeRadioResource
import com.flockyou.scanner.probes.execution.ProbeRun
import com.flockyou.scanner.probes.execution.ProbeRunLifecycle

internal fun ProbeRun.toEntity() = ProbeRunEntity(
    id = id,
    probeId = probeId,
    executorKind = executorKind.name,
    radioResource = radioResource.name,
    ownerKey = ownerKey,
    executionMode = executionMode.name,
    schemaVersion = schemaVersion,
    wireOperationId = wireOperationId,
    transportGeneration = transportGeneration,
    lifecycle = lifecycle.name,
    createdAtMs = createdAtMs,
    updatedAtMs = updatedAtMs,
    endedAtMs = endedAtMs,
    cancelRequestedAtMs = cancelRequestedAtMs,
    writeAcceptedAtMs = writeAcceptedAtMs,
    workerAcceptedAtMs = workerAcceptedAtMs,
    transmittedAtMs = transmittedAtMs,
    completionAckAtMs = completionAckAtMs,
    effectObservedAtMs = effectObservedAtMs,
    operatorConfirmedAtMs = operatorConfirmedAtMs,
    operatorEffect = operatorEffect.name,
    parametersJson = parametersJson,
    authorizationTimestampMs = authorizationTimestampMs,
    authorizationExpiresAtMs = authorizationExpiresAtMs,
    authorizationTokenHash = authorizationTokenHash,
    authorizationNote = authorizationNote,
    latitude = latitude,
    longitude = longitude,
    firmwareIdentity = firmwareIdentity,
    probeSchemaVersion = probeSchemaVersion,
    implementedProbesMask = implementedProbesMask,
    externalRadioProtocolVersion = externalRadioProtocolVersion,
    externalCapabilitiesMask = externalCapabilitiesMask,
    armStateKnown = armStateKnown,
    probesArmed = probesArmed,
    armRemainingMs = armRemainingMs,
    statusCapturedAtMs = statusCapturedAtMs,
    terminalErrorCode = terminalErrorCode,
    terminalDetail = terminalDetail,
    observationCount = observationCount,
    observationPayloadBytes = observationPayloadBytes,
    observationsDropped = observationsDropped
)

internal fun ProbeRunEntity.toDomain() = ProbeRun(
    id = id,
    probeId = probeId,
    executorKind = ProbeExecutorKind.valueOf(executorKind),
    radioResource = ProbeRadioResource.valueOf(radioResource),
    ownerKey = ownerKey,
    executionMode = ProbeExecutionMode.valueOf(executionMode),
    schemaVersion = schemaVersion,
    wireOperationId = wireOperationId,
    transportGeneration = transportGeneration,
    lifecycle = ProbeRunLifecycle.valueOf(lifecycle),
    createdAtMs = createdAtMs,
    updatedAtMs = updatedAtMs,
    endedAtMs = endedAtMs,
    cancelRequestedAtMs = cancelRequestedAtMs,
    writeAcceptedAtMs = writeAcceptedAtMs,
    workerAcceptedAtMs = workerAcceptedAtMs,
    transmittedAtMs = transmittedAtMs,
    completionAckAtMs = completionAckAtMs,
    effectObservedAtMs = effectObservedAtMs,
    operatorConfirmedAtMs = operatorConfirmedAtMs,
    operatorEffect = ProbeOperatorEffect.valueOf(operatorEffect),
    parametersJson = parametersJson,
    authorizationTimestampMs = authorizationTimestampMs,
    authorizationExpiresAtMs = authorizationExpiresAtMs,
    authorizationTokenHash = authorizationTokenHash,
    authorizationNote = authorizationNote,
    latitude = latitude,
    longitude = longitude,
    firmwareIdentity = firmwareIdentity,
    probeSchemaVersion = probeSchemaVersion,
    implementedProbesMask = implementedProbesMask,
    externalRadioProtocolVersion = externalRadioProtocolVersion,
    externalCapabilitiesMask = externalCapabilitiesMask,
    armStateKnown = armStateKnown,
    probesArmed = probesArmed,
    armRemainingMs = armRemainingMs,
    statusCapturedAtMs = statusCapturedAtMs,
    terminalErrorCode = terminalErrorCode,
    terminalDetail = terminalDetail,
    observationCount = observationCount,
    observationPayloadBytes = observationPayloadBytes,
    observationsDropped = observationsDropped
)

internal fun ProbeObservation.toEntity() = ProbeObservationEntity(
    id = id,
    runId = runId,
    phase = phase.name,
    kind = kind.name,
    outcome = outcome.name,
    correlation = correlation.name,
    receivedAtMs = receivedAtMs,
    firmwareUptimeMs = firmwareUptimeMs,
    detectionId = detectionId,
    captureId = captureId,
    payloadJson = payloadJson,
    payloadBytes = payloadBytes,
    dedupeKey = dedupeKey
)

internal fun ProbeObservationEntity.toDomain() = ProbeObservation(
    id = id,
    runId = runId,
    phase = ProbeObservationPhase.valueOf(phase),
    kind = ProbeObservationKind.valueOf(kind),
    outcome = ProbeObservationOutcome.valueOf(outcome),
    correlation = ProbeObservationCorrelation.valueOf(correlation),
    receivedAtMs = receivedAtMs,
    firmwareUptimeMs = firmwareUptimeMs,
    detectionId = detectionId,
    captureId = captureId,
    payloadJson = payloadJson,
    payloadBytes = payloadBytes,
    dedupeKey = dedupeKey
)
