package com.flockyou.export.evidence

import com.flockyou.export.ExportEscaping
import com.flockyou.export.RedactedProbeRun
import com.flockyou.scanner.probes.execution.ProbeRunJson
import com.flockyou.scanner.probes.execution.summarizeProbeObservations
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Field-by-field members for active-probe evidence. All input is already redacted. */
object ProbeRunEvidenceContent {
    const val README = "README.txt"
    const val METADATA = "metadata.json"
    const val RUNS = "probe-run.json"
    const val OBSERVATIONS = "probe-observations.json"
    const val LINKED_DETECTIONS = "linked-detections.json"
    const val REPORT = "report.html"
    const val REDACTION = "redaction.json"
    const val RUN_EXPORT_SCHEMA_VERSION = 1
    const val INTEGRITY_WORDING =
        "AES-GCM and member hashes provide integrity/authentication for the passphrase holder, not a digital signature."

    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create()

    fun assemble(runs: List<RedactedProbeRun>, metadata: EvidenceMetadata): Map<String, ByteArray> {
        require(runs.isNotEmpty()) { "Select at least one active-probe run" }
        return linkedMapOf(
            README to readme(runs, metadata).toByteArray(Charsets.UTF_8),
            METADATA to metadataJson(runs, metadata).toByteArray(Charsets.UTF_8),
            RUNS to runsJson(runs).toByteArray(Charsets.UTF_8),
            OBSERVATIONS to observationsJson(runs).toByteArray(Charsets.UTF_8),
            LINKED_DETECTIONS to EvidenceBundleContent.detectionsJson(
                runs.flatMap { it.linkedDetections }.distinctBy { it.id }
            ).toByteArray(Charsets.UTF_8),
            REPORT to reportHtml(runs, metadata).toByteArray(Charsets.UTF_8),
            REDACTION to redactionJson(runs).toByteArray(Charsets.UTF_8)
        )
    }

    fun runsJson(runs: List<RedactedProbeRun>): String = gson.toJson(JsonArray().apply {
        runs.forEach { add(JsonParser.parseString(ProbeRunJson.encode(it.snapshot.run))) }
    })

    fun observationsJson(runs: List<RedactedProbeRun>): String = gson.toJson(JsonArray().apply {
        runs.forEach { redacted ->
            redacted.snapshot.observations.forEach { observation ->
                add(JsonObject().apply {
                    addProperty("id", observation.id)
                    addProperty("runId", observation.runId)
                    addProperty("phase", observation.phase.name)
                    addProperty("kind", observation.kind.name)
                    addProperty("outcome", observation.outcome.name)
                    addProperty("correlation", observation.correlation.name)
                    addProperty("receivedAtMs", observation.receivedAtMs)
                    addProperty("firmwareUptimeMs", observation.firmwareUptimeMs)
                    addProperty("detectionId", observation.detectionId)
                    addProperty("captureId", observation.captureId)
                    add("payload", JsonParser.parseString(observation.payloadJson))
                    addProperty("sourcePayloadBytes", observation.payloadBytes)
                    addProperty("dedupeKey", observation.dedupeKey)
                })
            }
        }
    })

    fun metadataJson(runs: List<RedactedProbeRun>, metadata: EvidenceMetadata): String {
        val linkedCount = runs.flatMap { it.linkedDetections }.distinctBy { it.id }.size
        val root = JsonParser.parseString(EvidenceBundleContent.metadataJson(metadata, linkedCount)).asJsonObject
        root.addProperty("runExportSchemaVersion", RUN_EXPORT_SCHEMA_VERSION)
        root.addProperty("runCount", runs.size)
        root.addProperty("observationCount", runs.sumOf { it.snapshot.observations.size })
        root.add("runSelection", JsonArray().also { selected -> runs.forEach { selected.add(it.snapshot.run.id) } })
        root.addProperty("integrityWording", INTEGRITY_WORDING)
        root.addProperty("runFile", RUNS)
        root.addProperty("observationsFile", OBSERVATIONS)
        root.addProperty("causalityNote", "Transmission, completion, operation tagging and time-window correlation are independent; none proves wake causality.")
        return gson.toJson(root)
    }

    fun redactionJson(runs: List<RedactedProbeRun>): String = gson.toJson(JsonObject().apply {
        val redaction = runs.first().redaction
        require(runs.all { it.redaction == redaction }) { "All runs in a bundle need the same redaction options" }
        require(runs.map { it.pseudonymSaltHex }.toSet().size == 1) { "All runs need one pseudonym salt" }
        addProperty("location", redaction.location.name)
        addProperty("includeAuthorizationNote", redaction.includeAuthorizationNote)
        addProperty("includeUserNotes", redaction.includeUserNotes)
        addProperty("includeIdentifiers", redaction.includeIdentifiers)
        addProperty("includeRawObservationText", redaction.includeRawObservationText)
        addProperty("pseudonymSalt", runs.first().pseudonymSaltHex)
        addProperty("pseudonymRule", "First 16 bytes of SHA-256(salt, domain-length/domain/source), lowercase hex. Consistent within this bundle only.")
        addProperty("locationRule", "REMOVED nulls coordinates; APPROXIMATE uses the existing two-decimal rounding; location-storage off forces REMOVED.")
        add("omittedRawFields", JsonArray().also { fields ->
            if (!redaction.includeAuthorizationNote) fields.add("authorizationNote")
            if (!redaction.includeUserNotes) { fields.add("userNote"); fields.add("operator note") }
            if (!redaction.includeIdentifiers) fields.add("sensor/MAC/BSSID/device/capture/detection identifiers")
            if (!redaction.includeRawObservationText) {
                fields.add("decoder/run-log/terminal text")
                fields.add("unknown raw bytes and BLE manufacturer data")
                fields.add("linked-detection rawData")
            }
        })
        add("runs", JsonArray().also { array ->
            runs.forEach { run ->
                array.add(JsonObject().apply {
                    addProperty("runId", run.snapshot.run.id)
                    add("omittedLinkedDetectionIds", JsonArray().also { ids ->
                        run.omittedLinkedDetectionIds.forEach(ids::add)
                    })
                })
            }
        })
        addProperty("weakLinkNote", "Only detections still present at export are included. Missing weak links are documented, never recreated.")
    })

    private fun readme(runs: List<RedactedProbeRun>, metadata: EvidenceMetadata): String = buildString {
        append("${metadata.appName} active-probe evidence\r\n")
        append("${runs.size} run(s), ${runs.sumOf { it.snapshot.observations.size }} observation(s).\r\n\r\n")
        append("Files: probe-run.json has independent run milestones; probe-observations.json has bounded typed evidence;\r\n")
        append("linked-detections.json has only still-existing weak links; redaction.json records portable-privacy choices;\r\n")
        append("manifest.json lists member hashes. report.html loads no remote resource or script.\r\n\r\n")
        append("Milestones are independent. A successful request-frame socket write is not RF transmission.\r\n")
        append("Worker acceptance is not transmission. ProbeDone/COMPLETED is completion, not an observed effect.\r\n")
        append("NO_RESPONSE can be a COMPLETE result and means no decoded evidence in a covered window;\r\n")
        append("it does not prove sensor absence, RF silence, or whether LF wake worked. UNKNOWN is not failure.\r\n")
        append("OPERATION_TAGGED means capture membership, TIME_WINDOW is weaker, OPERATOR is a human verdict.\r\n")
        append("None proves wake causality. Firmware uptime is not wall time; wall timestamps use the unverified phone clock.\r\n\r\n")
        append(INTEGRITY_WORDING).append("\r\n")
        append("An intact bundle says nothing about RF causality, target identity, or legal authorization.\r\n")
    }

    private fun reportHtml(runs: List<RedactedProbeRun>, metadata: EvidenceMetadata): String {
        fun h(value: Any?): String = ExportEscaping.html(value?.toString() ?: "unknown")
        fun row(label: String, value: Any?): String = "<tr><th>${h(label)}</th><td>${h(value)}</td></tr>"
        return buildString {
            append("<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">")
            append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
            append("<title>Active-probe run evidence</title><style>")
            append("body{font-family:system-ui,sans-serif;max-width:70rem;margin:2rem auto;padding:0 1rem;background:#111;color:#eee}")
            append("table{border-collapse:collapse;width:100%;margin:1rem 0}th,td{border:1px solid #555;padding:.45rem;text-align:left;vertical-align:top;overflow-wrap:anywhere}")
            append("code{white-space:pre-wrap}.note{color:#ccc}</style></head><body>")
            append("<h1>Active-probe run evidence</h1><p class=\"note\">${h(INTEGRITY_WORDING)} None of the milestones proves wake causality.</p>")
            runs.forEach { redacted ->
                val run = redacted.snapshot.run
                append("<section><h2>").append(h(run.probeId)).append(" · ").append(h(run.id)).append("</h2><table>")
                append(row("Lifecycle", run.lifecycle.name))
                append(row("Created (phone UTC)", ExportEscaping.isoUtc(run.createdAtMs)))
                append(row("Execution mode", run.executionMode.name))
                append(row("Request write accepted", run.writeAcceptedAtMs))
                append(row("Worker accepted", run.workerAcceptedAtMs))
                append(row("Transmitted (explicit evidence only)", run.transmittedAtMs))
                append(row("Completion ACK", run.completionAckAtMs))
                append(row("Effect observed", run.effectObservedAtMs))
                append(row("Operator confirmed", run.operatorConfirmedAtMs))
                append(row("Operator verdict", run.operatorEffect.name))
                append(row("Terminal error", run.terminalErrorCode))
                append(row("Terminal detail", run.terminalDetail))
                append(row("Observation summary", summarizeProbeObservations(redacted.snapshot.observations, run).name))
                append(row("Observation count", redacted.snapshot.observations.size))
                append(row("Location precision", redacted.redaction.location.name))
                append("</table>")
                append("<h3>Observations (baseline/post labels are not causal proof)</h3><table><tr><th>Received</th><th>Phase</th><th>Kind</th><th>Outcome</th><th>Correlation</th><th>Payload</th><th>Weak links</th></tr>")
                redacted.snapshot.observations.forEach { observation ->
                    append("<tr><td>").append(h(observation.receivedAtMs)).append("</td><td>").append(h(observation.phase.name))
                    append("</td><td>").append(h(observation.kind.name)).append("</td><td>").append(h(observation.outcome.name))
                    append("</td><td>").append(h(observation.correlation.name)).append("</td><td><code>")
                    append(h(observation.payloadJson)).append("</code></td><td>")
                    append(h(listOfNotNull(observation.detectionId, observation.captureId).joinToString(", "))).append("</td></tr>")
                }
                append("</table><p class=\"note\">Missing linked detections: ")
                append(h(redacted.omittedLinkedDetectionIds.joinToString(", ").ifEmpty { "none" }))
                append(". Weak links do not recreate independent detection history.</p></section>")
            }
            append("</body></html>")
        }
    }
}
