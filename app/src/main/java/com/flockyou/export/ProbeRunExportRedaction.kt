package com.flockyou.export

import com.flockyou.data.model.Detection
import com.flockyou.scanner.probes.execution.HoneyPotterInputs
import com.flockyou.scanner.probes.execution.ProbeInputJson
import com.flockyou.scanner.probes.execution.ProbeObservation
import com.flockyou.scanner.probes.execution.ProbeObservationJson
import com.flockyou.scanner.probes.execution.ProbeObservationPayload
import com.flockyou.scanner.probes.execution.ProbeRunSnapshot
import com.flockyou.scanner.probes.execution.TireKickerInputs
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.security.MessageDigest
import java.security.SecureRandom

/** Sensitive-safe defaults. Every opt-in deliberately allows more portable plaintext. */
data class ProbeRunExportRedaction(
    val location: LocationPrecision = LocationPrecision.REMOVED,
    val includeAuthorizationNote: Boolean = false,
    val includeUserNotes: Boolean = false,
    val includeIdentifiers: Boolean = false,
    val includeRawObservationText: Boolean = false
)

/** The fully transformed input to every run-export writer. No writer should see the original rows. */
data class RedactedProbeRun(
    val snapshot: ProbeRunSnapshot,
    val linkedDetections: List<Detection>,
    val omittedLinkedDetectionIds: List<String>,
    val redaction: ProbeRunExportRedaction,
    val pseudonymSaltHex: String
)

/** One scope is shared by all selected runs so equal source IDs have equal bundle pseudonyms. */
class ProbeRunPseudonymScope internal constructor(internal val salt: ByteArray) {
    private val values = mutableMapOf<Pair<String, String>, String>()

    internal fun id(domain: String, source: String?): String? {
        if (source == null) return null
        return values.getOrPut(domain to source) {
            val digest = MessageDigest.getInstance("SHA-256")
            val domainBytes = domain.toByteArray(Charsets.UTF_8)
            val sourceBytes = source.toByteArray(Charsets.UTF_8)
            digest.update(salt)
            digest.update(domainBytes.size.toByte())
            digest.update(domainBytes)
            digest.update(sourceBytes)
            digest.digest().copyOf(16).joinToString("") { "%02x".format(it) }
        }
    }

    internal val hex: String get() = salt.joinToString("") { "%02x".format(it) }
}

/** Pure redaction; a scope can be supplied for a multi-run bundle. */
fun ProbeRunExportRedaction.apply(
    runWithObservations: ProbeRunSnapshot,
    linkedDetections: List<Detection>,
    storeLocationWithDetections: Boolean = true,
    pseudonymScope: ProbeRunPseudonymScope = newProbeRunPseudonymScope()
): RedactedProbeRun {
    require(runWithObservations.observations.size <= 32) { "A run export has more than 32 observations" }
    val effectiveLocation = ExportRedaction.allowedLocation(location, storeLocationWithDetections)
    val effective = copy(location = effectiveLocation)

    fun identifier(domain: String, value: String?): String? = if (includeIdentifiers) {
        value
    } else {
        val pseudonym = pseudonymScope.id(domain, value)
        // EvidenceBundleContent deliberately prints macAddress only when it has six octets.
        // Keep that display contract while preserving a consistent pseudonym across run links.
        if (domain == "mac") pseudonym?.take(12)?.chunked(2)?.joinToString(":") else pseudonym
    }
    fun coordinate(value: Double?): Double? = when (effectiveLocation) {
        LocationPrecision.EXACT -> value
        LocationPrecision.APPROXIMATE -> value?.let(ExportRedaction::roundCoordinate)
        LocationPrecision.REMOVED -> null
    }

    val referencedDetectionIds = runWithObservations.observations.mapNotNull { it.detectionId }.toSet()
    val existing = linkedDetections
        .filter { it.id in referencedDetectionIds }
        .distinctBy { it.id }
        .map { original ->
            val identifiers = original.copy(
                id = identifier("detection", original.id)!!,
                deviceName = identifier("device-name", original.deviceName),
                macAddress = identifier("mac", original.macAddress),
                ssid = identifier("ssid", original.ssid),
                serviceUuids = identifier("service-uuids", original.serviceUuids),
                rawData = if (includeRawObservationText) original.rawData else null
            )
            ExportRedaction(location = effectiveLocation, includeUserNotes = includeUserNotes).apply(identifiers)
        }
    val stillExisting = linkedDetections.map { it.id }.toSet()
    val omitted = referencedDetectionIds.filter { it !in stillExisting }.sorted().map {
        identifier("detection", it)!!
    }

    val redactedRun = runWithObservations.run.copy(
        parametersJson = redactParameters(runWithObservations.run.parametersJson, ::identifier),
        authorizationNote = if (includeAuthorizationNote) runWithObservations.run.authorizationNote else null,
        latitude = coordinate(runWithObservations.run.latitude),
        longitude = coordinate(runWithObservations.run.longitude),
        // Peer and executor diagnostics are freeform text too; they can carry IDs or locations.
        terminalDetail = if (includeRawObservationText) runWithObservations.run.terminalDetail else null
    )
    val redactedObservations = runWithObservations.observations.map { observation ->
        redactObservation(observation, ::identifier, includeUserNotes, includeRawObservationText)
    }
    return RedactedProbeRun(
        snapshot = ProbeRunSnapshot(redactedRun, redactedObservations),
        linkedDetections = existing,
        omittedLinkedDetectionIds = omitted,
        redaction = effective,
        pseudonymSaltHex = pseudonymScope.hex
    )
}

fun newProbeRunPseudonymScope(random: SecureRandom = SecureRandom()): ProbeRunPseudonymScope =
    ProbeRunPseudonymScope(ByteArray(16).also(random::nextBytes))

private fun redactParameters(encoded: String, identifier: (String, String?) -> String?): String = try {
    when (val inputs = ProbeInputJson.decode(encoded)) {
        is HoneyPotterInputs -> ProbeInputJson.encode(inputs.copy(targetSsid = identifier("ssid", inputs.targetSsid)!!))
        is TireKickerInputs,
        is com.flockyou.scanner.probes.execution.OpticomVerifierInputs,
        is com.flockyou.scanner.probes.execution.BlueForceHandshakeInputs,
        is com.flockyou.scanner.probes.execution.ZigbeeKnockerInputs,
        is com.flockyou.scanner.probes.execution.GhostCarInputs -> encoded
    }
} catch (_: Exception) {
    // Forward-compatible fallback: keep only schema/type, never arbitrary unknown freeform fields.
    val original = runCatching { JsonParser.parseString(encoded).asJsonObject }.getOrNull()
    JsonObject().apply {
        original?.get("formatVersion")?.let { add("formatVersion", it) }
        original?.get("type")?.let { add("type", it) }
        addProperty("redactedUnknownFields", true)
    }.toString()
}

private fun redactObservation(
    observation: ProbeObservation,
    identifier: (String, String?) -> String?,
    includeUserNotes: Boolean,
    includeRawText: Boolean
): ProbeObservation {
    val redactedPayload = try {
        when (val payload = ProbeObservationJson.decode(observation.payloadJson)) {
            is ProbeObservationPayload.RunLog -> payload.copy(text = if (includeRawText) payload.text else "")
            is ProbeObservationPayload.RfOutput -> payload
            is ProbeObservationPayload.TpmsWindow -> payload
            is ProbeObservationPayload.SubGhzDecoder -> payload.copy(
                decoderText = if (includeRawText) payload.decoderText else ""
            )
            is ProbeObservationPayload.TpmsReading -> payload.copy(
                sensorId = identifier("tpms-sensor", payload.sensorId)!!,
                rawDecoderText = if (includeRawText) payload.rawDecoderText else ""
            )
            is ProbeObservationPayload.WifiManagement -> payload.copy(
                source = identifier("mac", payload.source)!!,
                destination = identifier("mac", payload.destination)!!,
                bssid = identifier("mac", payload.bssid)!!,
                ssid = identifier("ssid", payload.ssid)!!
            )
            is ProbeObservationPayload.BleScanResponse -> payload.copy(
                address = identifier("mac", payload.address)!!,
                name = identifier("device-name", payload.name)!!,
                manufacturerDataHex = if (includeRawText) payload.manufacturerDataHex else ""
            )
            is ProbeObservationPayload.OperatorEffect -> payload.copy(
                note = if (includeUserNotes) payload.note else null
            )
            is ProbeObservationPayload.UnknownRaw -> payload.copy(
                dataHex = if (includeRawText) payload.dataHex else ""
            )
        }
    } catch (_: Exception) {
        null
    }
    return observation.copy(
        detectionId = identifier("detection", observation.detectionId),
        captureId = identifier("capture", observation.captureId),
        payloadJson = redactedPayload?.let(ProbeObservationJson::encode) ?: "{}"
    )
}
