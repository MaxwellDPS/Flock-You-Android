package com.flockyou.ui.screens

import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.PrivacySettings
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.repository.ProbeRunRepository
import com.flockyou.export.LocationPrecision
import com.flockyou.export.ProbeRunExportRedaction
import com.flockyou.export.evidence.EvidenceContainer
import com.flockyou.export.evidence.ProbeRunEvidenceExporter
import com.flockyou.scanner.probes.execution.ProbeObservation
import com.flockyou.scanner.probes.execution.ProbeObservationCorrelation
import com.flockyou.scanner.probes.execution.ProbeObservationKind
import com.flockyou.scanner.probes.execution.ProbeObservationOutcome
import com.flockyou.scanner.probes.execution.ProbeObservationPayload
import com.flockyou.scanner.probes.execution.ProbeObservationPhase
import com.flockyou.scanner.probes.execution.ProbeOperatorEffect
import com.flockyou.scanner.probes.execution.ProbeRunLifecycle
import com.flockyou.scanner.probes.execution.ProbeRunSnapshot
import com.flockyou.scanner.probes.execution.ProbeTpmsListenPhase
import com.flockyou.scanner.probes.execution.summarizeProbeObservations
import com.flockyou.security.SecureMemory
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

private const val ACTIVE_PROBE_HISTORY_LIMIT = 256
private const val OPERATOR_NOTE_MAX_UTF8_BYTES = 512
private const val TAG = "ActiveProbeHistoryVM"

data class ActiveProbeHistoryUiState(
    val loading: Boolean = true,
    val runs: List<ProbeRunSnapshot> = emptyList()
)

data class ActiveProbeRunDetailUiState(
    val runId: String? = null,
    val loading: Boolean = false,
    val snapshot: ProbeRunSnapshot? = null,
    val operatorBusy: Boolean = false,
    val exportBusy: Boolean = false
)

/** Independent milestones; a null value is deliberately different from a zero or inferred timestamp. */
data class ActiveProbeMilestonePresentation(
    val label: String,
    val timestampMs: Long?,
    val explanation: String,
    val verdict: ProbeOperatorEffect? = null
)

fun activeProbeMilestones(snapshot: ProbeRunSnapshot): List<ActiveProbeMilestonePresentation> {
    val run = snapshot.run
    val effect = snapshot.observations.firstOrNull { it.substantiveEffect }
    return listOf(
        ActiveProbeMilestonePresentation(
            "Request written",
            run.writeAcceptedAtMs,
            "First successful local request-frame write. A socket/write acceptance is not RF transmission."
        ),
        ActiveProbeMilestonePresentation(
            "Worker accepted",
            run.workerAcceptedAtMs,
            if (run.workerAcceptedAtMs == null) {
                "No correlated worker ACCEPTED was recorded. Legacy execution normally leaves this unknown."
            } else {
                "The firmware reassembled and accepted the request. This alone is not transmission."
            }
        ),
        ActiveProbeMilestonePresentation(
            "Transmitted",
            run.transmittedAtMs,
            if (run.transmittedAtMs == null) {
                "No explicit executor/hardware TX-start event was recorded; TX remains unknown, not necessarily false."
            } else {
                "An executor-specific positive TX-start event was recorded. It does not prove a target responded."
            }
        ),
        ActiveProbeMilestonePresentation(
            "Completion ACK",
            run.completionAckAtMs,
            "Only a positive COMPLETED result or legacy ProbeDone sets this. Completion is not an observed target effect."
        ),
        ActiveProbeMilestonePresentation(
            "Effect observed",
            run.effectObservedAtMs,
            effect?.let {
                "${it.kind.name} in ${it.phase.name}; correlation ${it.correlation.name}. " +
                    "Operation tagging or a time window is not wake causality."
            } ?: "No substantive decoded effect was recorded. RF output and listen-window diagnostics alone do not set this."
        ),
        ActiveProbeMilestonePresentation(
            "Operator ${run.operatorEffect.name}",
            run.operatorConfirmedAtMs,
            "Current operator verdict. Confirmation/refutation is independent of TX, completion and automated observations.",
            verdict = run.operatorEffect
        )
    )
}

/** History and detail share exactly the domain summary; UNKNOWN and NO_RESPONSE are not generic failures. */
fun activeProbeObservationSummary(snapshot: ProbeRunSnapshot): String {
    val outcome = summarizeProbeObservations(snapshot.observations, snapshot.run)
    val base = when (outcome) {
        ProbeObservationOutcome.OBSERVED ->
            "OBSERVED: substantive decoded evidence; correlation does not prove wake causality"
        ProbeObservationOutcome.NO_RESPONSE ->
            "NO_RESPONSE: covered windows yielded no decoded response evidence; this can be COMPLETE"
        ProbeObservationOutcome.NOT_APPLICABLE ->
            "NOT_APPLICABLE: selected mode has no relevant TPMS listen path"
        ProbeObservationOutcome.UNKNOWN ->
            "UNKNOWN: no conclusion, or decoder/window coverage was unavailable or inconclusive"
    }
    return base + if (snapshot.run.observationsDropped) "; some bounded observations were dropped" else ""
}

/** Post-only evidence is explicitly weaker than causality, including when the same ID was in baseline. */
fun tpmsReadingQualification(
    observation: ProbeObservation,
    allObservations: List<ProbeObservation>
): String? {
    if (observation.kind != ProbeObservationKind.TPMS_READING ||
        observation.outcome != ProbeObservationOutcome.OBSERVED
    ) return null
    val reading = decodePayload(observation) as? ProbeObservationPayload.TpmsReading ?: return null
    val sameBaselineId = allObservations.any { candidate ->
        candidate.kind == ProbeObservationKind.TPMS_READING &&
            candidate.phase == ProbeObservationPhase.BASELINE &&
            candidate.outcome == ProbeObservationOutcome.OBSERVED &&
            (decodePayload(candidate) as? ProbeObservationPayload.TpmsReading)?.sensorId == reading.sensorId
    }
    return when (reading.listenPhase) {
        ProbeTpmsListenPhase.PRE -> "Decoded in the pre-LF baseline; not caused by the later LF output."
        ProbeTpmsListenPhase.POST -> if (sameBaselineId) {
            "Decoded before and after LF; correlation is not proof that LF woke the sensor."
        } else {
            "Decoded after LF; baseline not observed. Post-only evidence is not proof that LF woke the sensor."
        }
    }
}

/** Bounded, intentional operator text. Blank means no note; non-ASCII input counts as UTF-8 bytes. */
fun normalizeOperatorNote(note: String): Result<String?> = runCatching {
    val trimmed = note.trim()
    val normalized = trimmed.takeIf { it.isNotEmpty() }
    require((normalized?.toByteArray(Charsets.UTF_8)?.size ?: 0) <= OPERATOR_NOTE_MAX_UTF8_BYTES) {
        "Operator note is limited to $OPERATOR_NOTE_MAX_UTF8_BYTES UTF-8 bytes"
    }
    normalized
}

fun activeProbeOperatorNoteError(note: String): String? =
    normalizeOperatorNote(note).exceptionOrNull()?.message

@HiltViewModel
class ActiveProbeHistoryViewModel @Inject constructor(
    private val repository: ProbeRunRepository,
    private val privacySettingsRepository: PrivacySettingsRepository,
    private val evidenceExporter: ProbeRunEvidenceExporter
) : ViewModel() {

    @OptIn(ExperimentalCoroutinesApi::class)
    val history: StateFlow<ActiveProbeHistoryUiState> = repository.observeHistory(ACTIVE_PROBE_HISTORY_LIMIT)
        .flatMapLatest { runs ->
            if (runs.isEmpty()) {
                flowOf(emptyList())
            } else {
                // The run flow gives counts/lifecycle; these snapshot flows add weakly linked observations
                // without pretending an absent memory-only run in another process is globally visible.
                combine(runs.map { run -> repository.observeRun(run.id) }) { snapshots ->
                    snapshots.filterNotNull()
                }
            }
        }
        .map { ActiveProbeHistoryUiState(loading = false, runs = it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ActiveProbeHistoryUiState())

    val privacySettings: StateFlow<PrivacySettings> = privacySettingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), PrivacySettings())

    /** Non-sensitive per-run Room warning while the process-local live mirror remains available. */
    val persistenceWarnings: StateFlow<Map<String, String>> = repository.persistenceWarnings

    private val _detail = MutableStateFlow(ActiveProbeRunDetailUiState())
    val detail: StateFlow<ActiveProbeRunDetailUiState> = _detail.asStateFlow()
    private var detailJob: Job? = null

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()
    private val _shareIntents = Channel<Intent>(Channel.BUFFERED)
    val shareIntents = _shareIntents.receiveAsFlow()

    private var pendingPassphrase: CharArray? = null
    private var pendingRedaction = ProbeRunExportRedaction()

    fun showRun(runId: String) {
        if (_detail.value.runId == runId && detailJob?.isActive == true) return
        detailJob?.cancel()
        SecureMemory.clear(pendingPassphrase)
        pendingPassphrase = null
        _detail.value = ActiveProbeRunDetailUiState(runId = runId, loading = true)
        detailJob = viewModelScope.launch {
            repository.observeRun(runId).collect { snapshot ->
                _detail.update { state ->
                    if (state.runId == runId) state.copy(snapshot = snapshot, loading = false) else state
                }
            }
        }
    }

    /** Operator changes are valid after terminal and never rewrite automated TX/completion milestones. */
    fun setOperatorEffect(effect: ProbeOperatorEffect, note: String) {
        val state = _detail.value
        val run = state.snapshot?.run ?: return
        val normalized = normalizeOperatorNote(note).getOrElse { error ->
            _messages.trySend(error.message ?: "Invalid operator note")
            return
        }
        if (state.operatorBusy) return
        _detail.update { it.copy(operatorBusy = true) }
        viewModelScope.launch {
            try {
                val now = System.currentTimeMillis()
                val observationId = UUID.randomUUID().toString()
                val payload = ProbeObservationPayload.OperatorEffect(effect = effect, note = normalized)
                val observation = ProbeObservation.create(
                    id = observationId,
                    runId = run.id,
                    phase = ProbeObservationPhase.OPERATOR,
                    kind = ProbeObservationKind.OPERATOR_EFFECT,
                    outcome = if (effect == ProbeOperatorEffect.UNSET) {
                        ProbeObservationOutcome.UNKNOWN
                    } else {
                        ProbeObservationOutcome.OBSERVED
                    },
                    correlation = ProbeObservationCorrelation.OPERATOR,
                    receivedAtMs = now,
                    payload = payload,
                    payloadBytes = (normalized?.toByteArray(Charsets.UTF_8)?.size ?: 0) + 1,
                    dedupeKey = ProbeObservation.dedupeKey(
                        runId = run.id,
                        sourceIdentity = "operator:$observationId",
                        phase = ProbeObservationPhase.OPERATOR,
                        generation = run.transportGeneration,
                        operationId = run.wireOperationId,
                        sourceTimestampMs = now,
                        sourceType = ProbeObservationKind.OPERATOR_EFFECT.ordinal,
                        originalPayload = effect.name.toByteArray(Charsets.UTF_8)
                    )
                )
                // The note lives only in the operator observation, which shares the run's bounded
                // observation budget; say so when the verdict was saved but the note was not.
                val (accepted, noteStored) = withContext(Dispatchers.IO) {
                    val saved = repository.confirmOperatorEffect(run.id, effect, normalized, observation, now)
                    saved to (saved && repository.getRunSnapshot(run.id)?.observations
                        ?.any { it.id == observationId } == true)
                }
                _messages.send(
                    when {
                        !accepted -> "Run changed or no longer exists; verdict not saved"
                        normalized != null && !noteStored ->
                            "Verdict saved, but the note was NOT stored: this run's observation limit is full"
                        else -> "Operator verdict saved"
                    }
                )
            } catch (e: Exception) {
                Log.w(TAG, "Operator verdict failed", e)
                _messages.send("Could not save operator verdict: ${e.message ?: "unknown error"}")
            } finally {
                _detail.update { it.copy(operatorBusy = false) }
            }
        }
    }

    /** The dialog transfers ownership of [passphrase] to this ViewModel until export or cancellation. */
    fun beginRunExport(redaction: ProbeRunExportRedaction, passphrase: CharArray) {
        require(passphrase.size >= EvidenceContainer.MIN_PASSPHRASE_LENGTH) { "Passphrase is too short" }
        SecureMemory.clear(pendingPassphrase)
        pendingPassphrase = passphrase
        pendingRedaction = redaction.copy(
            location = if (privacySettings.value.storeLocationWithDetections) {
                redaction.location
            } else {
                LocationPrecision.REMOVED
            }
        )
    }

    fun cancelRunExport() {
        SecureMemory.clear(pendingPassphrase)
        pendingPassphrase = null
    }

    /** [target] null shares ciphertext through ExportManager; plaintext exists only in memory. */
    fun finishRunExport(target: Uri?) {
        val runId = _detail.value.runId
        val passphrase = pendingPassphrase
        pendingPassphrase = null
        if (runId == null || passphrase == null) {
            SecureMemory.clear(passphrase)
            _messages.trySend("Enter the export passphrase again")
            return
        }
        if (_detail.value.exportBusy) {
            SecureMemory.clear(passphrase)
            return
        }
        val redaction = pendingRedaction
        _detail.update { it.copy(exportBusy = true) }
        viewModelScope.launch {
            try {
                val container = evidenceExporter.create(listOf(runId), passphrase, redaction)
                try {
                    if (target != null) {
                        evidenceExporter.writeTo(target, container)
                        _messages.send("Encrypted run evidence saved")
                    } else {
                        _shareIntents.send(evidenceExporter.shareIntent(suggestedRunExportFileName(runId), container))
                    }
                } finally {
                    SecureMemory.clear(container)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Run export failed", e)
                _messages.send("Could not export run: ${e.message ?: "unknown error"}")
            } finally {
                SecureMemory.clear(passphrase)
                _detail.update { it.copy(exportBusy = false) }
            }
        }
    }

    override fun onCleared() {
        detailJob?.cancel()
        SecureMemory.clear(pendingPassphrase)
        pendingPassphrase = null
    }
}

fun suggestedRunExportFileName(runId: String): String =
    "flockyou-probe-run-${runId.filter { it.isLetterOrDigit() || it == '-' }.take(36)}.fyeb"

/** Defensive payload decoding for presentation only; malformed/unknown payloads remain bounded raw JSON in detail. */
private fun decodePayload(observation: ProbeObservation): ProbeObservationPayload? = runCatching {
    com.flockyou.scanner.probes.execution.ProbeObservationJson.decode(observation.payloadJson)
}.getOrNull()

/** Terminal presentation never maps COMPLETE to woke and never maps TIMED_OUT to NO_RESPONSE. */
fun activeProbeTerminalExplanation(lifecycle: ProbeRunLifecycle): String = when (lifecycle) {
    ProbeRunLifecycle.PENDING -> "Pending: stored before request execution; no later milestone is implied."
    ProbeRunLifecycle.SENT -> "Request transport progressed; RF TX and completion remain independent."
    ProbeRunLifecycle.LISTENING -> "Listening in a bounded baseline/post/execution window."
    ProbeRunLifecycle.REFUSED -> "Refused locally or by the peer. Output may already have occurred."
    ProbeRunLifecycle.TIMED_OUT -> "A bounded execution deadline expired; this is not automatically a target NO_RESPONSE."
    ProbeRunLifecycle.CANCELLED -> "Cancellation acknowledged or completed pre-write; this says nothing by itself about earlier TX."
    ProbeRunLifecycle.INTERRUPTED -> "Transport/process recovery left final peer state unknown; never automatically retransmitted."
    ProbeRunLifecycle.COMPLETE -> "Executor completed its positive path and bounded listen cleanup. COMPLETE is not target woke."
}
