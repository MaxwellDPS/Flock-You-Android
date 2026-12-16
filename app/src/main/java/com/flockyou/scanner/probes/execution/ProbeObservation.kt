package com.flockyou.scanner.probes.execution

import java.security.MessageDigest
import java.util.UUID

enum class ProbeObservationPhase {
    BASELINE,
    TRANSMIT,
    FOLLOW_UP,
    EXECUTION,
    OPERATOR
}

enum class ProbeObservationKind {
    RUN_LOG,
    RF_OUTPUT,
    TPMS_WINDOW,
    SUBGHZ_DECODER,
    TPMS_READING,
    WIFI_MANAGEMENT,
    BLE_SCAN_RESPONSE,
    OPERATOR_EFFECT,
    UNKNOWN_RAW;

    /** Only substantive effects move effectObservedAtMs. Output and window records are diagnostics. */
    val isEffectObservation: Boolean
        get() = this == TPMS_READING || this == WIFI_MANAGEMENT || this == BLE_SCAN_RESPONSE
}

enum class ProbeObservationOutcome {
    OBSERVED,
    NO_RESPONSE,
    NOT_APPLICABLE,
    UNKNOWN
}

enum class ProbeObservationCorrelation {
    OPERATION_TAGGED,
    TIME_WINDOW,
    OPERATOR
}

data class ProbeObservation(
    val id: String,
    val runId: String,
    val phase: ProbeObservationPhase,
    val kind: ProbeObservationKind,
    val outcome: ProbeObservationOutcome,
    val correlation: ProbeObservationCorrelation,
    val receivedAtMs: Long,
    val firmwareUptimeMs: Long?,
    val detectionId: String?,
    val captureId: String?,
    val payloadJson: String,
    val payloadBytes: Int,
    val dedupeKey: String
) {
    init {
        require(id.isNotBlank() && runId.isNotBlank()) { "Observation and run identities are required" }
        requireUtf8BytesAtMost(payloadJson, MAX_PAYLOAD_JSON_UTF8_BYTES, "payloadJson")
        require(payloadBytes >= 0) { "payloadBytes must be nonnegative" }
        require(dedupeKey.matches(DEDUPE_KEY_PATTERN)) { "dedupeKey must be lowercase SHA-256 hex" }
    }

    val substantiveEffect: Boolean
        get() = outcome == ProbeObservationOutcome.OBSERVED && kind.isEffectObservation

    companion object {
        const val MAX_PAYLOAD_JSON_UTF8_BYTES = 4096
        const val MAX_FLIPPER_SOURCE_BYTES = 256
        private val DEDUPE_KEY_PATTERN = Regex("[0-9a-f]{64}")

        fun create(
            runId: String,
            phase: ProbeObservationPhase,
            kind: ProbeObservationKind,
            outcome: ProbeObservationOutcome,
            correlation: ProbeObservationCorrelation,
            receivedAtMs: Long,
            payload: ProbeObservationPayload,
            payloadBytes: Int,
            dedupeKey: String,
            id: String = UUID.randomUUID().toString(),
            firmwareUptimeMs: Long? = null,
            detectionId: String? = null,
            captureId: String? = null
        ): ProbeObservation = ProbeObservation(
            id = id,
            runId = runId,
            phase = phase,
            kind = kind,
            outcome = outcome,
            correlation = correlation,
            receivedAtMs = receivedAtMs,
            firmwareUptimeMs = firmwareUptimeMs,
            detectionId = detectionId,
            captureId = captureId,
            payloadJson = ProbeObservationJson.encode(payload),
            payloadBytes = payloadBytes,
            dedupeKey = dedupeKey
        )

        /** Hash unambiguous length-delimited source fields rather than concatenating human text. */
        fun dedupeKey(
            runId: String,
            sourceIdentity: String,
            phase: ProbeObservationPhase,
            generation: Long?,
            operationId: Long?,
            sourceTimestampMs: Long?,
            sourceType: Int,
            originalPayload: ByteArray
        ): String {
            val digest = MessageDigest.getInstance("SHA-256")
            fun field(value: String?) {
                val bytes = value?.toByteArray(Charsets.UTF_8)
                digest.update((bytes?.size ?: -1).toByte())
                digest.update(((bytes?.size ?: -1) ushr 8).toByte())
                digest.update(((bytes?.size ?: -1) ushr 16).toByte())
                digest.update(((bytes?.size ?: -1) ushr 24).toByte())
                if (bytes != null) digest.update(bytes)
            }
            field(runId)
            field(sourceIdentity)
            field(phase.name)
            field(generation?.toString())
            field(operationId?.toString())
            field(sourceTimestampMs?.toString())
            field(sourceType.toString())
            field(null) // Separates header fields from original bytes.
            digest.update(originalPayload)
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

/** Version 1 typed observation bodies; kind remains authoritative on the enclosing observation. */
sealed interface ProbeObservationPayload {
    data class RunLog(val text: String) : ProbeObservationPayload
    data class RfOutput(
        val event: ProbeRfOutputEvent,
        val frequencyHz: Long,
        val plannedDurationMs: Int,
        val stopReason: ProbeRfStopReason
    ) : ProbeObservationPayload

    data class TpmsWindow(
        val listenPhase: ProbeTpmsListenPhase,
        val status: ProbeTpmsWindowStatus,
        val frequencyHz: Long?,
        val actualDurationMs: Int,
        val emittedDecoderFrames: Int,
        val presetMask: Int
    ) : ProbeObservationPayload

    data class SubGhzDecoder(
        val frequencyHz: Long,
        val rssi: Int,
        val protocolId: Int,
        val protocolName: String,
        val decoderText: String
    ) : ProbeObservationPayload

    data class TpmsReading(
        val sensorId: String,
        val protocolName: String,
        val pressureKpa: Double?,
        val temperatureC: Double?,
        val frequencyHz: Long,
        val rssi: Int,
        val rawDecoderText: String,
        val listenPhase: ProbeTpmsListenPhase,
        val windowStartedAtMs: Long?,
        val windowEndedAtMs: Long?
    ) : ProbeObservationPayload

    data class WifiManagement(
        val frameControl: Int,
        val rssi: Int,
        val channel: Int,
        val source: String,
        val destination: String,
        val bssid: String,
        val ssid: String
    ) : ProbeObservationPayload

    data class BleScanResponse(
        val address: String,
        val addressType: Int,
        val rssi: Int,
        val name: String,
        val manufacturerId: Int,
        val manufacturerDataHex: String
    ) : ProbeObservationPayload

    data class OperatorEffect(val effect: ProbeOperatorEffect, val note: String?) : ProbeObservationPayload
    data class UnknownRaw(val observationType: Int?, val dataHex: String) : ProbeObservationPayload
}

enum class ProbeRfOutputEvent { START, STOP }
enum class ProbeRfStopReason { NORMAL, CANCELLED, DISARMED, DEADLINE, RADIO_HARDWARE_ERROR }
enum class ProbeTpmsListenPhase { PRE, POST }
enum class ProbeTpmsWindowStatus { COMPLETE, CANCELLED, RADIO_ERROR, NO_TPMS_DECODER, COVERAGE_UNKNOWN }

/**
 * Pure summary over relevant completed windows and substantive readings. Legacy/uncovered windows
 * remain UNKNOWN; no response is evidence about decoding, not sensor absence or wake causality.
 *
 * Supply the run's decoded Tire inputs whenever available. Stored windows alone cannot distinguish
 * a selected single frequency from a missing window on another selected frequency. Without inputs,
 * the function retains the stored-window-only summary for non-Tire and legacy callers.
 */
fun summarizeProbeObservations(
    observations: Iterable<ProbeObservation>,
    tireInputs: TireKickerInputs? = null
): ProbeObservationOutcome =
    summarizeProbeObservations(observations, tireInputs, tireInputs != null)

/** Decode the persisted run inputs at the repository/history boundary, never from the UI label. */
fun summarizeProbeObservations(
    observations: Iterable<ProbeObservation>,
    run: ProbeRun
): ProbeObservationOutcome {
    val decoded = runCatching { ProbeInputJson.decode(run.parametersJson) }.getOrNull()
    val tireInputs = decoded as? TireKickerInputs
    return summarizeProbeObservations(observations, tireInputs, tireInputs != null)
}

private fun summarizeProbeObservations(
    observations: Iterable<ProbeObservation>,
    tireInputs: TireKickerInputs?,
    hasExpectedWindowSet: Boolean
): ProbeObservationOutcome {
    val items = observations.toList()
    if (items.any { it.substantiveEffect }) return ProbeObservationOutcome.OBSERVED
    val windows = items.filter { it.kind == ProbeObservationKind.TPMS_WINDOW }
    val relevant = windows.filter { it.outcome != ProbeObservationOutcome.NOT_APPLICABLE }
    val decodedWindows = relevant.map { observation ->
        observation to (runCatching { ProbeObservationJson.decode(observation.payloadJson) }.getOrNull()
                as? ProbeObservationPayload.TpmsWindow)
    }
    val expectedWindows = tireInputs?.frequenciesInWireOrder.orEmpty().flatMap { frequency ->
        ProbeTpmsListenPhase.entries.map { phase ->
            ExpectedTpmsWindow(phase, frequency.frequencyHz)
        }
    }
    val everyExpectedWindowCovered = !hasExpectedWindowSet || (
        expectedWindows.isNotEmpty() && expectedWindows.all { expected ->
            decodedWindows.any { (observation, payload) ->
                observation.outcome == ProbeObservationOutcome.NO_RESPONSE &&
                    payload?.status == ProbeTpmsWindowStatus.COMPLETE &&
                    payload.listenPhase == expected.phase &&
                    payload.frequencyHz == expected.frequencyHz
            }
        }
        )
    return when {
        relevant.isEmpty() && windows.isNotEmpty() -> ProbeObservationOutcome.NOT_APPLICABLE
        relevant.isEmpty() -> ProbeObservationOutcome.UNKNOWN
        relevant.any { it.outcome == ProbeObservationOutcome.UNKNOWN } -> ProbeObservationOutcome.UNKNOWN
        decodedWindows.any { (_, payload) -> payload == null } -> ProbeObservationOutcome.UNKNOWN
        relevant.all { it.outcome == ProbeObservationOutcome.NO_RESPONSE } &&
            decodedWindows.all { (_, payload) -> payload?.status == ProbeTpmsWindowStatus.COMPLETE } &&
            everyExpectedWindowCovered -> ProbeObservationOutcome.NO_RESPONSE
        else -> ProbeObservationOutcome.UNKNOWN
    }
}

private data class ExpectedTpmsWindow(
    val phase: ProbeTpmsListenPhase,
    val frequencyHz: Long
)
