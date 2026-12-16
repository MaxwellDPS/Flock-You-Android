package com.flockyou.ui.screens

import com.flockyou.scanner.flipper.FlipperProbeProtocol
import com.flockyou.scanner.flipper.FlipperProtocol
import com.flockyou.scanner.flipper.FlipperStatusResponse
import com.flockyou.scanner.probes.ActiveProbeSettings
import com.flockyou.scanner.probes.ProbeAllowedResult
import com.flockyou.scanner.probes.ProbeDefinition
import com.flockyou.scanner.probes.execution.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** One application-owned coordinator; ViewModel recreation does not recover/retransmit a second time. */
@Singleton
class ActiveProbesCoordinator @Inject constructor(
    store: ProbeRunStore,
    flipper: FlipperProbeExecutor
) {
    val coordinator = ProbeRunCoordinator(
        store,
        flipper,
        UnsupportedProbeExecutor(ProbeExecutorKind.DIRECT_ESP32),
        UnsupportedProbeExecutor(ProbeExecutorKind.PHONE)
    )
    private val recoveryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val recoveryJob = recoveryScope.launch { coordinator.recover(OWNER_KEY) }

    /** Every caller shares the coordinator's one recovery pass before creating live runs. */
    suspend fun awaitRecovery() {
        recoveryJob.join()
    }

    companion object { const val OWNER_KEY = "ui.flipper" }
}

/** Existing catalog defaults, plus real typed Tire inputs; no input-starved probe becomes runnable. */
internal fun defaultProbeInputs(probe: ProbeDefinition, settings: ActiveProbeSettings): Result<ProbeInputs> =
    runCatching {
        when (probe.id) {
            "tire_kicker" -> TireKickerInputs(durationMs = settings.maxLfDurationMs)
                .validateAgainst(settings.maxLfDurationMs)
            "opticom_verifier" -> OpticomVerifierInputs(durationMs = settings.maxIrStrobeDurationMs)
            "honey_potter" -> HoneyPotterInputs()
            "blueforce_handshake" -> BlueForceHandshakeInputs()
            "zigbee_knocker" -> ZigbeeKnockerInputs()
            "ghost_car" -> GhostCarInputs()
            else -> throw IllegalArgumentException("Probe input required; no runnable input in this release")
        }
    }

/** Null is direct legacy. Only a current Tire/version-2 tail allocates schema 2's eight-byte body. */
internal fun requestedProbeSchema(status: FlipperStatusResponse?, inputs: ProbeInputs): Int? = when {
    !supportsCorrelatedProbe(status, inputs.innerType) -> null
    inputs is TireKickerInputs && status?.probeSchemaVersion == FlipperProbeProtocol.SCHEMA_2 ->
        FlipperProbeProtocol.SCHEMA_2
    else -> FlipperProbeProtocol.SCHEMA
}

internal suspend fun ActiveProbesViewModel.executeProbeThroughCoordinator(
    probe: ProbeDefinition,
    inputs: ProbeInputs
) {
    // Do not let startup recovery mistake this process's new PENDING row for a dead-process leftover.
    activeProbeCoordinator.awaitRecovery()
    val client = flipperScannerManager.client
    if (!isFlipperConnected || client == null) {
        toast.emit("Flipper Zero not connected")
        return
    }
    val status = client.status.value
    val availability = probeAvailability(probe, true, status)
    if (!availability.enabled) {
        toast.emit(availability.reason ?: "Probe unavailable")
        return
    }

    // Resolve multi-process settings again immediately before audit creation and every request write.
    val latestSettings = settingsRepository.settings.first()
    val privacy = privacySettingsRepository.settings.first()
    val location = if (latestSettings.hasAnyGeofenceData || privacy.storeLocationWithDetections) {
        currentLocation()
    } else null
    when (val decision = settingsRepository.isProbeAllowed(
        latestSettings, probe.id, currentLatitude = location?.latitude,
        currentLongitude = location?.longitude, locationTimestampMs = location?.timestampMs
    )) {
        is ProbeAllowedResult.Denied -> {
            toast.emit(decision.reason)
            return
        }
        ProbeAllowedResult.Allowed -> Unit
    }
    val typed = try {
        require(inputs.probeId == probe.id) { "Typed inputs do not match probe" }
        when (inputs) {
            is TireKickerInputs -> inputs.validateAgainst(latestSettings.maxLfDurationMs)
            is OpticomVerifierInputs -> inputs.also {
                require(it.durationMs <= latestSettings.maxIrStrobeDurationMs) {
                    "IR duration exceeds configured maximum"
                }
            }
            else -> inputs
        }
    } catch (failure: IllegalArgumentException) {
        toast.emit(failure.message ?: "Invalid probe inputs")
        return
    }

    val schema = requestedProbeSchema(status, typed)
    val mode = if (schema == null) ProbeExecutionMode.LEGACY else ProbeExecutionMode.CORRELATED
    val generation = client.transportGeneration.value
    val operationId = if (schema == null) null else flipperProbeExecutor.nextOperationId(client)
    val now = System.currentTimeMillis()
    val creation = ProbeRunCreation(
        probeId = probe.id,
        executorKind = ProbeExecutorKind.FLIPPER,
        radioResource = if (typed is TireKickerInputs) ProbeRadioResource.FLIPPER_RFID_LF_AND_CC1101
        else ProbeRadioResource.FLIPPER_WORKER,
        ownerKey = ActiveProbesCoordinator.OWNER_KEY,
        executionMode = mode,
        schemaVersion = schema,
        wireOperationId = operationId,
        transportGeneration = generation,
        parametersJson = ProbeInputJson.encode(typed),
        authorizationTimestampMs = latestSettings.authorizationTimestamp,
        authorizationExpiresAtMs = saturatedAdd(
            latestSettings.authorizationTimestamp, latestSettings.authorizationExpirationMs
        ),
        authorizationTokenHash = latestSettings.authorizationTokenHash.ifBlank { null },
        authorizationNote = null,
        latitude = location?.latitude.takeIf { privacy.storeLocationWithDetections },
        longitude = location?.longitude.takeIf { privacy.storeLocationWithDetections },
        environment = ProbeExecutionEnvironment(
            firmwareIdentity = null, // protocolVersion is not an invented semantic firmware version
            probeSchemaVersion = if (status?.hasProbeStatusTail == true) status.probeSchemaVersion else null,
            implementedProbesMask = if (status?.hasProbeStatusTail == true) status.implementedProbes.toLong() else null,
            externalRadioProtocolVersion = if (status?.hasProbeStatusTail == true) status.externalProtocolVersion else null,
            externalCapabilitiesMask = if (status?.hasProbeStatusTail == true) status.externalCapabilities.toLong() else null,
            armStateKnown = status?.hasProbeStatusTail == true,
            probesArmed = status?.probesArmed.takeIf { status?.hasProbeStatusTail == true },
            armRemainingMs = status?.armRemainingMs.takeIf { status?.hasProbeStatusTail == true },
            statusCapturedAtMs = status?.receivedAtMs
        )
    )
    val run = ProbeRun.created(creation, now)
    val launch = ProbeRunLaunch(run, typed)
    runIdsByProbe[probe.id] = run.id
    recordExecutionState(run.id, ProbeExecutionState.Executing(
        probe.id, probe.name, cancellable = schema != null, runId = run.id
    ))
    val storage = if (privacy.ephemeralModeEnabled || !latestSettings.logActiveProbeUsage) {
        ProbeRunStorage.MEMORY_ONLY
    } else ProbeRunStorage.DURABLE_REQUIRED

    val finalRun = try {
        activeProbeCoordinator.coordinator.execute(launch, storage, now)
    } catch (failure: ProbeRunAuditException) {
        recordExecutionState(run.id, ProbeExecutionState.Error(
            probe.id, "${probe.name}: audit unavailable; nothing sent", run.id
        ))
        runIdsByProbe.remove(probe.id, run.id)
        return
    } catch (failure: Exception) {
        recordExecutionState(run.id, ProbeExecutionState.Error(
            probe.id, failure.message ?: "Failed to execute ${probe.name}", run.id
        ))
        runIdsByProbe.remove(probe.id, run.id)
        return
    }
    val state = if (finalRun.lifecycle == ProbeRunLifecycle.COMPLETE) {
        ProbeExecutionState.Success(
            probe.id, probe.name, finalRun.observationCount, finalRun.observationsDropped, run.id,
            transmitted = finalRun.transmittedAtMs != null,
            completionAck = finalRun.completionAckAtMs != null,
            effectObserved = finalRun.effectObservedAtMs != null,
            operatorConfirmed = finalRun.operatorConfirmedAtMs != null
        )
    } else {
        ProbeExecutionState.Error(probe.id, terminalMessage(probe, finalRun), run.id)
    }
    recordExecutionState(run.id, state)
    runIdsByProbe.remove(probe.id, run.id)
}

private fun terminalMessage(probe: ProbeDefinition, run: ProbeRun): String {
    val detail = run.terminalDetail?.takeIf { it.isNotBlank() }
    return when (run.lifecycle) {
        ProbeRunLifecycle.REFUSED -> run.terminalErrorCode?.takeIf { it >= 0 }?.let {
            probeReplyErrorMessage(probe.name, it, detail ?: "error $it")
        } ?: "${probe.name} refused${detail?.let { ": $it" } ?: ""}"
        ProbeRunLifecycle.TIMED_OUT -> "${probe.name} timed out${detail?.let { ": $it" } ?: ""}"
        ProbeRunLifecycle.CANCELLED -> "${probe.name} cancelled; completion is not an observed effect."
        ProbeRunLifecycle.INTERRUPTED ->
            "${probe.name} interrupted; final peer state is unknown and it was not retransmitted."
        else -> "${probe.name}: ${run.lifecycle.name}${detail?.let { ": $it" } ?: ""}"
    }
}

private fun saturatedAdd(value: Long, increment: Long): Long =
    if (increment > 0 && value > Long.MAX_VALUE - increment) Long.MAX_VALUE else value + increment
