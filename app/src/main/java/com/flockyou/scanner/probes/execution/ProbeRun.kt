package com.flockyou.scanner.probes.execution

import java.util.UUID

/** Executor implementation families. DIRECT_ESP32 and PHONE are typed PR2 seams, not new UI promises. */
enum class ProbeExecutorKind {
    FLIPPER,
    DIRECT_ESP32,
    PHONE
}

/** A serial air/radio resource. The pair with executor kind, not this value alone, is the lock key. */
enum class ProbeRadioResource {
    FLIPPER_WORKER,
    FLIPPER_RFID_LF_AND_CC1101,
    DIRECT_ESP32_802154,
    PHONE_WIFI_MONITOR
}

enum class ProbeExecutionMode {
    LEGACY,
    CORRELATED
}

enum class ProbeRunLifecycle {
    PENDING,
    SENT,
    LISTENING,
    REFUSED,
    TIMED_OUT,
    CANCELLED,
    INTERRUPTED,
    COMPLETE;

    val isTerminal: Boolean
        get() = this == REFUSED || this == TIMED_OUT || this == CANCELLED ||
            this == INTERRUPTED || this == COMPLETE
}

enum class ProbeOperatorEffect {
    UNSET,
    CONFIRMED,
    REFUTED
}

/** Repository selection after applying the latest privacy and audit settings. */
enum class ProbeRunStorage {
    DURABLE_REQUIRED,
    MEMORY_ONLY
}

/**
 * Last actually reported execution environment. Null means unknown, never optimistic support.
 * These values are an immutable snapshot; they do not extend either authorization or an arm lease.
 */
data class ProbeExecutionEnvironment(
    val firmwareIdentity: String? = null,
    val probeSchemaVersion: Int? = null,
    val implementedProbesMask: Long? = null,
    val externalRadioProtocolVersion: Int? = null,
    val externalCapabilitiesMask: Long? = null,
    val armStateKnown: Boolean = false,
    val probesArmed: Boolean? = null,
    val armRemainingMs: Long? = null,
    val statusCapturedAtMs: Long? = null
) {
    init {
        requireUtf8BytesAtMost(firmwareIdentity, 128, "firmwareIdentity")
        require(probeSchemaVersion == null || probeSchemaVersion >= 0) { "probeSchemaVersion must be nonnegative" }
        require(externalRadioProtocolVersion == null || externalRadioProtocolVersion >= 0) {
            "externalRadioProtocolVersion must be nonnegative"
        }
        require(externalCapabilitiesMask == null || externalCapabilitiesMask in 0..0xffff_ffffL) {
            "externalCapabilitiesMask must be u32"
        }
        require(armRemainingMs == null || armRemainingMs >= 0) { "armRemainingMs must be nonnegative" }
        require(armStateKnown || probesArmed == null) { "Unknown arm state cannot report armed/disarmed" }
    }
}

/** Immutable data needed to create a PENDING run. No authorization-note plaintext is stored by default. */
data class ProbeRunCreation(
    val id: String = UUID.randomUUID().toString(),
    val probeId: String,
    val executorKind: ProbeExecutorKind,
    val radioResource: ProbeRadioResource,
    val ownerKey: String,
    val executionMode: ProbeExecutionMode,
    val schemaVersion: Int? = null,
    val wireOperationId: Long? = null,
    val transportGeneration: Long? = null,
    val parametersJson: String,
    val authorizationTimestampMs: Long,
    val authorizationExpiresAtMs: Long,
    val authorizationTokenHash: String? = null,
    val authorizationNote: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val environment: ProbeExecutionEnvironment = ProbeExecutionEnvironment()
) {
    init {
        require(probeId.isNotBlank()) { "probeId is required" }
        require(ownerKey.isNotBlank()) { "ownerKey is required" }
        requireParameters(parametersJson)
        requireAuthorization(authorizationTimestampMs, authorizationExpiresAtMs)
        requireUtf8BytesAtMost(authorizationNote, 512, "authorizationNote")
        when (executionMode) {
            ProbeExecutionMode.LEGACY -> {
                require(schemaVersion == null) { "Legacy runs have no correlated schema" }
                require(wireOperationId == null || wireOperationId == 0L) {
                    "Legacy operation ID is null or internal zero"
                }
            }
            ProbeExecutionMode.CORRELATED -> {
                require(schemaVersion == 1 || schemaVersion == 2) { "Correlated schema must be 1 or 2" }
                if (executorKind == ProbeExecutorKind.FLIPPER) {
                    require(wireOperationId != null && wireOperationId in 1..0xffff_ffffL) {
                        "Correlated Flipper operation ID must be nonzero u32"
                    }
                    require(transportGeneration != null) { "Correlated Flipper generation is required" }
                }
            }
        }
        require((latitude == null) == (longitude == null)) { "Location requires latitude and longitude" }
        latitude?.let { require(it.isFinite() && it in -90.0..90.0) { "Invalid latitude" } }
        longitude?.let { require(it.isFinite() && it in -180.0..180.0) { "Invalid longitude" } }
    }
}

/**
 * Durable/session run state. Use [created] to construct the initial PENDING state; only the store
 * accepts later mutations so milestones remain independently first-write-wins.
 */
data class ProbeRun(
    val id: String,
    val probeId: String,
    val executorKind: ProbeExecutorKind,
    val radioResource: ProbeRadioResource,
    val ownerKey: String,
    val executionMode: ProbeExecutionMode,
    val schemaVersion: Int?,
    val wireOperationId: Long?,
    val transportGeneration: Long?,
    val lifecycle: ProbeRunLifecycle,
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
    val operatorEffect: ProbeOperatorEffect,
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
) {
    val isTerminal: Boolean get() = lifecycle.isTerminal

    init {
        requireUtf8BytesAtMost(terminalDetail, 512, "terminalDetail")
        require(observationCount in 0..MAX_OBSERVATIONS) { "Invalid observation count" }
        require(observationPayloadBytes in 0..MAX_OBSERVATION_PAYLOAD_BYTES) { "Invalid observation byte count" }
        require(!lifecycle.isTerminal || endedAtMs != null) { "A terminal run needs its first terminal time" }
        require(lifecycle.isTerminal || endedAtMs == null) { "A nonterminal run cannot have ended" }
    }

    companion object {
        const val MAX_PARAMETERS_UTF8_BYTES = 4096
        const val MAX_OBSERVATIONS = 32
        const val MAX_OBSERVATION_PAYLOAD_BYTES = 4096

        /** A 512-byte operator note plus its verdict byte. */
        const val OPERATOR_RESERVED_PAYLOAD_BYTES = 513

        // One slot and one full-size note are held back from automated observations, so a busy
        // run can never crowd out the operator's verdict note.
        const val MAX_AUTOMATED_OBSERVATIONS = MAX_OBSERVATIONS - 1
        const val MAX_AUTOMATED_PAYLOAD_BYTES = MAX_OBSERVATION_PAYLOAD_BYTES - OPERATOR_RESERVED_PAYLOAD_BYTES

        /** Whether an automated observation of [addBytes] fits beside [count] rows of [bytes]. */
        fun automatedObservationFits(count: Int, bytes: Int, addBytes: Int): Boolean =
            count < MAX_AUTOMATED_OBSERVATIONS && bytes + addBytes <= MAX_AUTOMATED_PAYLOAD_BYTES

        /**
         * Earlier operator observations (oldest first) to drop so a new operator observation of
         * [addBytes] fits within the run's bounds. Empty when it fits as is; null when it cannot
         * fit even then, which the automated reserve rules out for a note of legal size.
         */
        fun <T> operatorObservationEvictions(
            current: List<T>,
            addBytes: Int,
            isOperator: (T) -> Boolean,
            payloadBytes: (T) -> Int
        ): List<T>? {
            var count = current.size
            var bytes = current.sumOf(payloadBytes)
            val evicted = mutableListOf<T>()
            val candidates = current.filter(isOperator).iterator()
            while (count >= MAX_OBSERVATIONS || bytes + addBytes > MAX_OBSERVATION_PAYLOAD_BYTES) {
                if (!candidates.hasNext()) return null
                val oldest = candidates.next()
                evicted += oldest
                count -= 1
                bytes -= payloadBytes(oldest)
            }
            return evicted
        }

        fun created(creation: ProbeRunCreation, atMs: Long): ProbeRun {
            val environment = creation.environment
            return ProbeRun(
                id = creation.id,
                probeId = creation.probeId,
                executorKind = creation.executorKind,
                radioResource = creation.radioResource,
                ownerKey = creation.ownerKey,
                executionMode = creation.executionMode,
                schemaVersion = creation.schemaVersion,
                wireOperationId = creation.wireOperationId,
                transportGeneration = creation.transportGeneration,
                lifecycle = ProbeRunLifecycle.PENDING,
                createdAtMs = atMs,
                updatedAtMs = atMs,
                endedAtMs = null,
                cancelRequestedAtMs = null,
                writeAcceptedAtMs = null,
                workerAcceptedAtMs = null,
                transmittedAtMs = null,
                completionAckAtMs = null,
                effectObservedAtMs = null,
                operatorConfirmedAtMs = null,
                operatorEffect = ProbeOperatorEffect.UNSET,
                parametersJson = creation.parametersJson,
                authorizationTimestampMs = creation.authorizationTimestampMs,
                authorizationExpiresAtMs = creation.authorizationExpiresAtMs,
                authorizationTokenHash = creation.authorizationTokenHash,
                authorizationNote = creation.authorizationNote,
                latitude = creation.latitude,
                longitude = creation.longitude,
                firmwareIdentity = environment.firmwareIdentity,
                probeSchemaVersion = environment.probeSchemaVersion,
                implementedProbesMask = environment.implementedProbesMask,
                externalRadioProtocolVersion = environment.externalRadioProtocolVersion,
                externalCapabilitiesMask = environment.externalCapabilitiesMask,
                armStateKnown = environment.armStateKnown,
                probesArmed = environment.probesArmed,
                armRemainingMs = environment.armRemainingMs,
                statusCapturedAtMs = environment.statusCapturedAtMs,
                terminalErrorCode = null,
                terminalDetail = null,
                observationCount = 0,
                observationPayloadBytes = 0,
                observationsDropped = false
            )
        }
    }
}

/** Run UUID plus live transport correlation. It never substitutes probe type for run identity. */
data class ProbeLiveIdentity(
    val runId: String,
    val transportGeneration: Long? = null,
    val wireOperationId: Long? = null,
    val schemaVersion: Int? = null
) {
    companion object {
        fun from(run: ProbeRun) = ProbeLiveIdentity(
            runId = run.id,
            transportGeneration = run.transportGeneration,
            wireOperationId = run.wireOperationId,
            schemaVersion = run.schemaVersion
        )
    }
}

/** One run and its observations in repository insertion/receipt order. */
data class ProbeRunSnapshot(
    val run: ProbeRun,
    val observations: List<ProbeObservation>
)

internal fun requireUtf8BytesAtMost(value: String?, maxBytes: Int, field: String) {
    require(value == null || value.toByteArray(Charsets.UTF_8).size <= maxBytes) {
        "$field exceeds $maxBytes UTF-8 bytes"
    }
}

private fun requireParameters(json: String) {
    require(json.toByteArray(Charsets.UTF_8).size <= ProbeRun.MAX_PARAMETERS_UTF8_BYTES) {
        "parametersJson exceeds ${ProbeRun.MAX_PARAMETERS_UTF8_BYTES} UTF-8 bytes"
    }
}

private fun requireAuthorization(timestampMs: Long, expiresAtMs: Long) {
    require(timestampMs > 0) { "authorizationTimestampMs must be positive" }
    require(expiresAtMs >= timestampMs) { "Authorization expiry precedes its timestamp" }
}
