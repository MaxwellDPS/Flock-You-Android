package com.flockyou.scanner.probes.execution

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/** Explicit, bounded parameter JSON. Arbitrary UI state is never serialized by reflection. */
object ProbeInputJson {
    const val FORMAT_VERSION = 1
    private val json = Json { ignoreUnknownKeys = false }

    fun encode(inputs: ProbeInputs): String = bounded(buildJsonObject {
        put("formatVersion", FORMAT_VERSION)
        put("type", inputs.probeId)
        when (inputs) {
            is TireKickerInputs -> {
                put("durationMs", inputs.durationMs)
                put("preListenMsPerFrequency", inputs.preListenMsPerFrequency)
                put("postListenMsPerFrequency", inputs.postListenMsPerFrequency)
                put("frequencies", buildJsonArray {
                    inputs.frequenciesInWireOrder.forEach { add(JsonPrimitive(it.name)) }
                })
                put("wakeProfile", inputs.wakeProfile.name)
            }
            is OpticomVerifierInputs -> {
                put("frequencyHz", inputs.frequencyHz)
                put("durationMs", inputs.durationMs)
                put("dutyCycle", inputs.dutyCycle)
            }
            is HoneyPotterInputs -> put("targetSsid", inputs.targetSsid)
            is BlueForceHandshakeInputs -> put("activeMode", inputs.activeMode)
            is ZigbeeKnockerInputs -> put("channel", inputs.channel)
            is GhostCarInputs -> {
                put("frequencyHz", inputs.frequencyHz)
                put("durationMs", inputs.durationMs)
                put("pulseCount", inputs.pulseCount)
            }
        }
    }.toString())

    fun decode(encoded: String): ProbeInputs {
        requireUtf8BytesAtMost(encoded, ProbeRun.MAX_PARAMETERS_UTF8_BYTES, "parametersJson")
        val body = json.parseToJsonElement(encoded).objectField()
        requireVersion(body)
        return when (val type = body.requiredString("type")) {
            TireKickerInputs.PROBE_ID -> TireKickerInputs(
                durationMs = body.requiredInt("durationMs"),
                preListenMsPerFrequency = body.requiredInt("preListenMsPerFrequency"),
                postListenMsPerFrequency = body.requiredInt("postListenMsPerFrequency"),
                frequencies = body.required("frequencies").jsonArray.map {
                    enumValueOf<TpmsFrequency>(it.jsonPrimitive.content)
                }.toSet(),
                wakeProfile = enumValueOf(body.requiredString("wakeProfile"))
            )
            "opticom_verifier" -> OpticomVerifierInputs(
                frequencyHz = body.requiredInt("frequencyHz"),
                durationMs = body.requiredInt("durationMs"),
                dutyCycle = body.requiredInt("dutyCycle")
            )
            "honey_potter" -> HoneyPotterInputs(body.requiredString("targetSsid"))
            "blueforce_handshake" -> BlueForceHandshakeInputs(body.requiredBoolean("activeMode"))
            "zigbee_knocker" -> ZigbeeKnockerInputs(body.requiredInt("channel"))
            "ghost_car" -> GhostCarInputs(
                frequencyHz = body.requiredInt("frequencyHz"),
                durationMs = body.requiredInt("durationMs"),
                pulseCount = body.requiredInt("pulseCount")
            )
            else -> throw IllegalArgumentException("Unsupported typed probe input: $type")
        }
    }
}

/** Field-by-field typed observation payload codec with a format version on every body. */
object ProbeObservationJson {
    const val FORMAT_VERSION = 1
    private val json = Json { ignoreUnknownKeys = false }

    fun encode(payload: ProbeObservationPayload): String = bounded(buildJsonObject {
        put("formatVersion", FORMAT_VERSION)
        when (payload) {
            is ProbeObservationPayload.RunLog -> {
                put("type", "RUN_LOG"); put("text", payload.text)
            }
            is ProbeObservationPayload.RfOutput -> {
                put("type", "RF_OUTPUT")
                put("event", payload.event.name)
                put("frequencyHz", payload.frequencyHz)
                put("plannedDurationMs", payload.plannedDurationMs)
                put("stopReason", payload.stopReason.name)
            }
            is ProbeObservationPayload.TpmsWindow -> {
                put("type", "TPMS_WINDOW")
                put("listenPhase", payload.listenPhase.name)
                put("status", payload.status.name)
                putNullable("frequencyHz", payload.frequencyHz)
                put("actualDurationMs", payload.actualDurationMs)
                put("emittedDecoderFrames", payload.emittedDecoderFrames)
                put("presetMask", payload.presetMask)
            }
            is ProbeObservationPayload.SubGhzDecoder -> {
                put("type", "SUBGHZ_DECODER")
                put("frequencyHz", payload.frequencyHz)
                put("rssi", payload.rssi)
                put("protocolId", payload.protocolId)
                put("protocolName", payload.protocolName)
                put("decoderText", payload.decoderText)
            }
            is ProbeObservationPayload.TpmsReading -> {
                put("type", "TPMS_READING")
                put("sensorId", payload.sensorId)
                put("protocolName", payload.protocolName)
                putNullable("pressureKpa", payload.pressureKpa)
                putNullable("temperatureC", payload.temperatureC)
                put("frequencyHz", payload.frequencyHz)
                put("rssi", payload.rssi)
                put("rawDecoderText", payload.rawDecoderText)
                put("listenPhase", payload.listenPhase.name)
                putNullable("windowStartedAtMs", payload.windowStartedAtMs)
                putNullable("windowEndedAtMs", payload.windowEndedAtMs)
            }
            is ProbeObservationPayload.WifiManagement -> {
                put("type", "WIFI_MANAGEMENT")
                put("frameControl", payload.frameControl)
                put("rssi", payload.rssi)
                put("channel", payload.channel)
                put("source", payload.source)
                put("destination", payload.destination)
                put("bssid", payload.bssid)
                put("ssid", payload.ssid)
            }
            is ProbeObservationPayload.BleScanResponse -> {
                put("type", "BLE_SCAN_RESPONSE")
                put("address", payload.address)
                put("addressType", payload.addressType)
                put("rssi", payload.rssi)
                put("name", payload.name)
                put("manufacturerId", payload.manufacturerId)
                put("manufacturerDataHex", payload.manufacturerDataHex)
            }
            is ProbeObservationPayload.OperatorEffect -> {
                put("type", "OPERATOR_EFFECT")
                put("effect", payload.effect.name)
                putNullable("note", payload.note)
            }
            is ProbeObservationPayload.UnknownRaw -> {
                put("type", "UNKNOWN_RAW")
                putNullable("observationType", payload.observationType)
                put("dataHex", payload.dataHex)
            }
        }
    }.toString())

    fun decode(encoded: String): ProbeObservationPayload {
        requireUtf8BytesAtMost(encoded, ProbeObservation.MAX_PAYLOAD_JSON_UTF8_BYTES, "payloadJson")
        val body = json.parseToJsonElement(encoded).objectField()
        requireVersion(body)
        return when (body.requiredString("type")) {
            "RUN_LOG" -> ProbeObservationPayload.RunLog(body.requiredString("text"))
            "RF_OUTPUT" -> ProbeObservationPayload.RfOutput(
                event = enumValueOf(body.requiredString("event")),
                frequencyHz = body.requiredLong("frequencyHz"),
                plannedDurationMs = body.requiredInt("plannedDurationMs"),
                stopReason = enumValueOf(body.requiredString("stopReason"))
            )
            "TPMS_WINDOW" -> ProbeObservationPayload.TpmsWindow(
                listenPhase = enumValueOf(body.requiredString("listenPhase")),
                status = enumValueOf(body.requiredString("status")),
                frequencyHz = body.optionalLong("frequencyHz"),
                actualDurationMs = body.requiredInt("actualDurationMs"),
                emittedDecoderFrames = body.requiredInt("emittedDecoderFrames"),
                presetMask = body.requiredInt("presetMask")
            )
            "SUBGHZ_DECODER" -> ProbeObservationPayload.SubGhzDecoder(
                frequencyHz = body.requiredLong("frequencyHz"),
                rssi = body.requiredInt("rssi"),
                protocolId = body.requiredInt("protocolId"),
                protocolName = body.requiredString("protocolName"),
                decoderText = body.requiredString("decoderText")
            )
            "TPMS_READING" -> ProbeObservationPayload.TpmsReading(
                sensorId = body.requiredString("sensorId"),
                protocolName = body.requiredString("protocolName"),
                pressureKpa = body.optionalDouble("pressureKpa"),
                temperatureC = body.optionalDouble("temperatureC"),
                frequencyHz = body.requiredLong("frequencyHz"),
                rssi = body.requiredInt("rssi"),
                rawDecoderText = body.requiredString("rawDecoderText"),
                listenPhase = enumValueOf(body.requiredString("listenPhase")),
                windowStartedAtMs = body.optionalLong("windowStartedAtMs"),
                windowEndedAtMs = body.optionalLong("windowEndedAtMs")
            )
            "WIFI_MANAGEMENT" -> ProbeObservationPayload.WifiManagement(
                frameControl = body.requiredInt("frameControl"),
                rssi = body.requiredInt("rssi"),
                channel = body.requiredInt("channel"),
                source = body.requiredString("source"),
                destination = body.requiredString("destination"),
                bssid = body.requiredString("bssid"),
                ssid = body.requiredString("ssid")
            )
            "BLE_SCAN_RESPONSE" -> ProbeObservationPayload.BleScanResponse(
                address = body.requiredString("address"),
                addressType = body.requiredInt("addressType"),
                rssi = body.requiredInt("rssi"),
                name = body.requiredString("name"),
                manufacturerId = body.requiredInt("manufacturerId"),
                manufacturerDataHex = body.requiredString("manufacturerDataHex")
            )
            "OPERATOR_EFFECT" -> ProbeObservationPayload.OperatorEffect(
                effect = enumValueOf(body.requiredString("effect")),
                note = body.optionalString("note")
            )
            "UNKNOWN_RAW" -> ProbeObservationPayload.UnknownRaw(
                observationType = body.optionalInt("observationType"),
                dataHex = body.requiredString("dataHex")
            )
            else -> throw IllegalArgumentException("Unknown observation payload type")
        }
    }
}

/** Complete run codec for evidence and tests. Enum names, never ordinals, cross the JSON boundary. */
object ProbeRunJson {
    const val FORMAT_VERSION = 1
    private val json = Json { ignoreUnknownKeys = false }

    fun encode(run: ProbeRun): String = buildJsonObject {
        put("formatVersion", FORMAT_VERSION)
        put("id", run.id); put("probeId", run.probeId)
        put("executorKind", run.executorKind.name); put("radioResource", run.radioResource.name)
        put("ownerKey", run.ownerKey); put("executionMode", run.executionMode.name)
        putNullable("schemaVersion", run.schemaVersion); putNullable("wireOperationId", run.wireOperationId)
        putNullable("transportGeneration", run.transportGeneration); put("lifecycle", run.lifecycle.name)
        put("createdAtMs", run.createdAtMs); put("updatedAtMs", run.updatedAtMs)
        putNullable("endedAtMs", run.endedAtMs); putNullable("cancelRequestedAtMs", run.cancelRequestedAtMs)
        putNullable("writeAcceptedAtMs", run.writeAcceptedAtMs)
        putNullable("workerAcceptedAtMs", run.workerAcceptedAtMs)
        putNullable("transmittedAtMs", run.transmittedAtMs); putNullable("completionAckAtMs", run.completionAckAtMs)
        putNullable("effectObservedAtMs", run.effectObservedAtMs)
        putNullable("operatorConfirmedAtMs", run.operatorConfirmedAtMs)
        put("operatorEffect", run.operatorEffect.name); put("parametersJson", run.parametersJson)
        put("authorizationTimestampMs", run.authorizationTimestampMs)
        put("authorizationExpiresAtMs", run.authorizationExpiresAtMs)
        putNullable("authorizationTokenHash", run.authorizationTokenHash)
        putNullable("authorizationNote", run.authorizationNote)
        putNullable("latitude", run.latitude); putNullable("longitude", run.longitude)
        putNullable("firmwareIdentity", run.firmwareIdentity)
        putNullable("probeSchemaVersion", run.probeSchemaVersion)
        putNullable("implementedProbesMask", run.implementedProbesMask)
        putNullable("externalRadioProtocolVersion", run.externalRadioProtocolVersion)
        putNullable("externalCapabilitiesMask", run.externalCapabilitiesMask)
        put("armStateKnown", run.armStateKnown); putNullable("probesArmed", run.probesArmed)
        putNullable("armRemainingMs", run.armRemainingMs); putNullable("statusCapturedAtMs", run.statusCapturedAtMs)
        putNullable("terminalErrorCode", run.terminalErrorCode); putNullable("terminalDetail", run.terminalDetail)
        put("observationCount", run.observationCount); put("observationPayloadBytes", run.observationPayloadBytes)
        put("observationsDropped", run.observationsDropped)
    }.toString()

    fun decode(encoded: String): ProbeRun {
        val b = json.parseToJsonElement(encoded).objectField()
        requireVersion(b)
        return ProbeRun(
            id = b.requiredString("id"), probeId = b.requiredString("probeId"),
            executorKind = enumValueOf(b.requiredString("executorKind")),
            radioResource = enumValueOf(b.requiredString("radioResource")),
            ownerKey = b.requiredString("ownerKey"), executionMode = enumValueOf(b.requiredString("executionMode")),
            schemaVersion = b.optionalInt("schemaVersion"), wireOperationId = b.optionalLong("wireOperationId"),
            transportGeneration = b.optionalLong("transportGeneration"),
            lifecycle = enumValueOf(b.requiredString("lifecycle")), createdAtMs = b.requiredLong("createdAtMs"),
            updatedAtMs = b.requiredLong("updatedAtMs"), endedAtMs = b.optionalLong("endedAtMs"),
            cancelRequestedAtMs = b.optionalLong("cancelRequestedAtMs"),
            writeAcceptedAtMs = b.optionalLong("writeAcceptedAtMs"),
            workerAcceptedAtMs = b.optionalLong("workerAcceptedAtMs"),
            transmittedAtMs = b.optionalLong("transmittedAtMs"), completionAckAtMs = b.optionalLong("completionAckAtMs"),
            effectObservedAtMs = b.optionalLong("effectObservedAtMs"),
            operatorConfirmedAtMs = b.optionalLong("operatorConfirmedAtMs"),
            operatorEffect = enumValueOf(b.requiredString("operatorEffect")),
            parametersJson = b.requiredString("parametersJson"),
            authorizationTimestampMs = b.requiredLong("authorizationTimestampMs"),
            authorizationExpiresAtMs = b.requiredLong("authorizationExpiresAtMs"),
            authorizationTokenHash = b.optionalString("authorizationTokenHash"),
            authorizationNote = b.optionalString("authorizationNote"), latitude = b.optionalDouble("latitude"),
            longitude = b.optionalDouble("longitude"), firmwareIdentity = b.optionalString("firmwareIdentity"),
            probeSchemaVersion = b.optionalInt("probeSchemaVersion"),
            implementedProbesMask = b.optionalLong("implementedProbesMask"),
            externalRadioProtocolVersion = b.optionalInt("externalRadioProtocolVersion"),
            externalCapabilitiesMask = b.optionalLong("externalCapabilitiesMask"),
            armStateKnown = b.requiredBoolean("armStateKnown"), probesArmed = b.optionalBoolean("probesArmed"),
            armRemainingMs = b.optionalLong("armRemainingMs"), statusCapturedAtMs = b.optionalLong("statusCapturedAtMs"),
            terminalErrorCode = b.optionalInt("terminalErrorCode"), terminalDetail = b.optionalString("terminalDetail"),
            observationCount = b.requiredInt("observationCount"),
            observationPayloadBytes = b.requiredInt("observationPayloadBytes"),
            observationsDropped = b.requiredBoolean("observationsDropped")
        )
    }
}

private const val MAX_JSON_BODY_BYTES = 4096

private fun bounded(encoded: String): String {
    require(encoded.toByteArray(Charsets.UTF_8).size <= MAX_JSON_BODY_BYTES) { "Typed JSON exceeds 4096 UTF-8 bytes" }
    return encoded
}

private fun requireVersion(body: JsonObject) {
    require(body.requiredInt("formatVersion") == ProbeInputJson.FORMAT_VERSION) { "Unsupported typed JSON version" }
}

private fun JsonElement.objectField(): JsonObject =
    (this as? JsonObject) ?: throw IllegalArgumentException("Expected JSON object")

private fun JsonObject.required(name: String): JsonElement = this[name]
    ?: throw IllegalArgumentException("Missing JSON field $name")

private fun JsonObject.requiredString(name: String): String = required(name).jsonPrimitive.content
private fun JsonObject.optionalString(name: String): String? = this[name].stringOrNull()
private fun JsonObject.requiredInt(name: String): Int = required(name).jsonPrimitive.int
private fun JsonObject.optionalInt(name: String): Int? = this[name]?.takeUnless { it is JsonNull }?.jsonPrimitive?.int
private fun JsonObject.requiredLong(name: String): Long = required(name).jsonPrimitive.long
private fun JsonObject.optionalLong(name: String): Long? = this[name]?.takeUnless { it is JsonNull }?.jsonPrimitive?.long
private fun JsonObject.requiredBoolean(name: String): Boolean = required(name).jsonPrimitive.boolean
private fun JsonObject.optionalBoolean(name: String): Boolean? = this[name]
    ?.takeUnless { it is JsonNull }?.jsonPrimitive?.boolean
private fun JsonObject.optionalDouble(name: String): Double? = this[name]
    ?.takeUnless { it is JsonNull }?.jsonPrimitive?.double?.also { require(it.isFinite()) { "$name must be finite" } }
private fun JsonElement?.stringOrNull(): String? = this?.takeUnless { it is JsonNull }?.jsonPrimitive?.content

private fun JsonObjectBuilder.putNullable(name: String, value: String?) { put(name, value?.let(::JsonPrimitive) ?: JsonNull) }
private fun JsonObjectBuilder.putNullable(name: String, value: Int?) { put(name, value?.let(::JsonPrimitive) ?: JsonNull) }
private fun JsonObjectBuilder.putNullable(name: String, value: Long?) { put(name, value?.let(::JsonPrimitive) ?: JsonNull) }
private fun JsonObjectBuilder.putNullable(name: String, value: Boolean?) { put(name, value?.let(::JsonPrimitive) ?: JsonNull) }
private fun JsonObjectBuilder.putNullable(name: String, value: Double?) {
    if (value != null) require(value.isFinite()) { "$name must be finite" }
    put(name, value?.let(::JsonPrimitive) ?: JsonNull)
}
