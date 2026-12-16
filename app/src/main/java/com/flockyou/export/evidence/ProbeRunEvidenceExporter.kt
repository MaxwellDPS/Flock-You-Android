package com.flockyou.export.evidence

import android.content.Intent
import android.net.Uri
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.model.Detection
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.repository.EphemeralDetectionRepository
import com.flockyou.data.repository.ProbeRunRepository
import com.flockyou.export.ExportManager
import com.flockyou.export.ExportRedaction
import com.flockyou.export.ExportEscaping
import com.flockyou.export.ProbeRunExportRedaction
import com.flockyou.export.RedactedProbeRun
import com.flockyou.export.apply
import com.flockyou.export.newProbeRunPseudonymScope
import com.flockyou.scanner.probes.execution.ProbeRun
import com.flockyou.scanner.probes.execution.ProbeRunSnapshot
import com.flockyou.security.SecureMemory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

/** Creates encrypted run evidence from durable or this process's session repository snapshots. */
@Singleton
class ProbeRunEvidenceExporter @Inject constructor(
    private val probeRunRepository: ProbeRunRepository,
    private val detectionRepository: DetectionRepository,
    private val ephemeralDetectionRepository: EphemeralDetectionRepository,
    private val privacySettingsRepository: PrivacySettingsRepository,
    private val exportManager: ExportManager
) {
    companion object {
        const val MAX_SELECTED_RUNS = 64
        const val MAX_TOTAL_OBSERVATIONS = 2048
        const val MAX_PLAINTEXT_MEMBER_BYTES = 64L * 1024 * 1024
        const val MAX_LINKED_SOURCE_CHARS = 32L * 1024 * 1024

        /** Pure after repository/metadata resolution; useful for durable and in-memory snapshots alike. */
        fun createFromSnapshots(
            snapshots: List<ProbeRunSnapshot>,
            linkedDetections: List<Detection>,
            metadata: EvidenceMetadata,
            passphrase: CharArray,
            redaction: ProbeRunExportRedaction = ProbeRunExportRedaction(),
            storeLocationWithDetections: Boolean = true,
            iterations: Int = EvidenceContainer.DEFAULT_ITERATIONS,
            minIterations: Int = EvidenceContainer.MIN_ITERATIONS,
            random: SecureRandom = SecureRandom()
        ): ByteArray {
            require(snapshots.isNotEmpty() && snapshots.size <= MAX_SELECTED_RUNS) {
                "Select 1..$MAX_SELECTED_RUNS active-probe runs"
            }
            require(snapshots.map { it.run.id }.toSet().size == snapshots.size) { "Duplicate run selection" }
            require(snapshots.sumOf { it.observations.size } <= MAX_TOTAL_OBSERVATIONS) {
                "Too many selected observations"
            }
            snapshots.forEach { snapshot ->
                require(snapshot.observations.size <= ProbeRun.MAX_OBSERVATIONS) { "Observation bound exceeded" }
                require(snapshot.observations.all { it.runId == snapshot.run.id }) { "Observation belongs to another run" }
                require(snapshot.observations.sumOf { it.payloadBytes } <= ProbeRun.MAX_OBSERVATION_PAYLOAD_BYTES) {
                    "Observation source-byte bound exceeded"
                }
            }
            val linkedIds = snapshots.flatMap { run -> run.observations.mapNotNull { it.detectionId } }.toSet()
            val linked = linkedDetections.filter { it.id in linkedIds }.distinctBy { it.id }
            require(linked.sumOf { detectionSourceChars(it) } <= MAX_LINKED_SOURCE_CHARS) {
                "Linked detection source is too large"
            }
            val scope = newProbeRunPseudonymScope(random)
            val redacted: List<RedactedProbeRun> = snapshots.map { snapshot ->
                redaction.apply(snapshot, linked, storeLocationWithDetections, scope)
            }
            val effectiveMetadata = metadata.copy(
                locationPrecision = ExportRedaction.allowedLocation(redaction.location, storeLocationWithDetections),
                userNotesIncluded = redaction.includeUserNotes
            )
            val members = ProbeRunEvidenceContent.assemble(redacted, effectiveMetadata)
            var zip: ByteArray? = null
            try {
                val memberBytes = members.values.sumOf { it.size.toLong() }
                require(memberBytes <= MAX_PLAINTEXT_MEMBER_BYTES && memberBytes <= EvidenceBundle.MAX_TOTAL_BYTES) {
                    "Plaintext evidence exceeds its allocation bound"
                }
                zip = EvidenceBundle.build(members, ExportEscaping.isoUtc(metadata.createdAtMs))
                return EvidenceContainer.encrypt(zip, passphrase, iterations, random, minIterations)
            } finally {
                SecureMemory.clear(zip)
                members.values.forEach(SecureMemory::clear)
            }
        }

        private fun detectionSourceChars(detection: Detection): Long = listOf(
            detection.id, detection.deviceName, detection.macAddress, detection.ssid, detection.manufacturer,
            detection.firmwareVersion, detection.serviceUuids, detection.matchedPatterns, detection.rawData,
            detection.fpReason, detection.fpCategory, detection.userNote
        ).sumOf { (it?.length ?: 0).toLong() }
    }

    /** Load only selected runs and only weakly linked detections that still exist. */
    suspend fun create(
        runIds: List<String>,
        passphrase: CharArray,
        redaction: ProbeRunExportRedaction = ProbeRunExportRedaction(),
        nowMs: Long = System.currentTimeMillis(),
        iterations: Int = EvidenceContainer.DEFAULT_ITERATIONS,
        minIterations: Int = EvidenceContainer.MIN_ITERATIONS,
        random: SecureRandom = SecureRandom()
    ): ByteArray = withContext(Dispatchers.IO) {
        val selectedIds = runIds.distinct()
        require(selectedIds.isNotEmpty() && selectedIds.size <= MAX_SELECTED_RUNS) {
            "Select 1..$MAX_SELECTED_RUNS active-probe runs"
        }
        val snapshots = selectedIds.map { id ->
            probeRunRepository.getRunSnapshot(id)
                ?: throw IllegalArgumentException("The active-probe run no longer exists: $id")
        }
        val privacy = privacySettingsRepository.settings.first()
        val linkedIds = snapshots.flatMap { run -> run.observations.mapNotNull { it.detectionId } }.toSet()
        val linked = if (privacy.ephemeralModeEnabled) {
            linkedIds.mapNotNull { id -> ephemeralDetectionRepository.getDetectionById(id) }
        } else {
            linkedIds.mapNotNull { id -> detectionRepository.getDetectionById(id) }
        }
        val metadata = exportManager.evidenceMetadata(
            nowMs = nowMs,
            selectionDescription = "${snapshots.size} active-probe run(s)",
            redaction = ExportRedaction(
                location = redaction.location,
                includeUserNotes = redaction.includeUserNotes
            ),
            ephemeralMode = privacy.ephemeralModeEnabled,
            caseNote = null
        )
        createFromSnapshots(
            snapshots = snapshots,
            linkedDetections = linked,
            metadata = metadata,
            passphrase = passphrase,
            redaction = redaction,
            storeLocationWithDetections = privacy.storeLocationWithDetections,
            iterations = iterations,
            minIterations = minIterations,
            random = random
        )
    }

    /** Write ciphertext directly to the operator-selected document; no plaintext temp file. */
    suspend fun writeTo(uri: Uri, container: ByteArray) = exportManager.writeTo(uri, container)

    /** ExportManager owns wiping the ciphertext cache copy after its bounded sharing lifetime. */
    suspend fun shareIntent(fileName: String, container: ByteArray): Intent =
        exportManager.shareIntent(fileName, "application/octet-stream", container)
}
