package com.flockyou.scanner.flipper

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom

/** Wire result IDs for a correlated (outer VERSION=1, schema=1) active-probe run. */
enum class FlipperProbeResultCode(val wireValue: Int, val terminal: Boolean) {
    ACCEPTED(0, false),
    COMPLETED(1, true),
    REFUSED(2, true),
    CANCELLED(3, true),
    TIMEOUT(4, true),
    INTERRUPTED(5, true);

    companion object {
        fun fromWire(value: Int): FlipperProbeResultCode? = entries.firstOrNull { it.wireValue == value }
    }
}

data class FlipperProbeResult(
    val opId: Long,
    val schema: Int,
    val innerType: Int,
    val result: FlipperProbeResultCode,
    val errorCode: Int,
    val firmwareUptimeMs: Long,
    val detail: String
)

sealed class FlipperProbeObservationData {
    data class RunLogText(val text: String) : FlipperProbeObservationData()
    data class WifiManagement(
        val frameControl: Int,
        val rssi: Int,
        val channel: Int,
        val source: String,
        val destination: String,
        val bssid: String,
        val ssid: String
    ) : FlipperProbeObservationData()
    data class BleScanResponse(
        val address: String,
        val addressType: Int,
        val rssi: Int,
        val name: String,
        val manufacturerId: Int,
        val manufacturerData: ByteArray
    ) : FlipperProbeObservationData()
    data class SubGhzDecoderText(
        val frequency: Long,
        val rssi: Int,
        val protocolId: Int,
        val protocolName: String,
        val text: String
    ) : FlipperProbeObservationData()
    /** Firmware-reported LF output. Only START is evidence of TX; neither event proves a sensor woke. */
    data class RfOutput(
        val event: Int,
        val frequency: Long,
        val plannedDurationMs: Int,
        val stopReason: Int
    ) : FlipperProbeObservationData() {
        val isStart: Boolean get() = event == EVENT_START

        companion object {
            const val EVENT_START = 1
            const val EVENT_STOP = 2
        }
    }
    /** Completion/coverage of one bounded receiver window, not a decoded TPMS sensor by itself. */
    data class TpmsListenWindow(
        val phase: Int,
        val windowStatus: Int,
        val frequency: Long,
        val actualDurationMs: Int,
        val emittedDecoderFrames: Int,
        val presetMask: Int
    ) : FlipperProbeObservationData() {
        companion object {
            const val PHASE_PRE = 1
            const val PHASE_POST = 2
            const val COMPLETE = 1
            const val CANCELLED = 2
            const val RADIO_ERROR = 3
            const val NO_TPMS_DECODER = 4
            const val COVERAGE_UNKNOWN = 5
        }
    }
    data class Unknown(val type: Int, val bytes: ByteArray) : FlipperProbeObservationData()
}

data class FlipperProbeObservation(
    val opId: Long,
    val schema: Int,
    val innerType: Int,
    val observationType: Int,
    val flags: Int,
    val observedUptimeMs: Long,
    val dataLength: Int,
    val data: FlipperProbeObservationData,
    /** Original bounded body for dedupe; tests/older constructors may leave it empty. */
    val rawData: ByteArray = ByteArray(0)
) {
    val operationTagged: Boolean get() = flags and 1 != 0
    val timeWindowCorrelated: Boolean get() = flags and 2 != 0
}

/** Exact-length builders and parsers for the additive correlated probe protocol. */
object FlipperProbeProtocol {
    const val SCHEMA = 1
    const val SCHEMA_2 = 2
    const val MAX_PARAM_SIZE = 2048
    const val MAX_CHUNKS = 16
    const val REQUEST_FRAGMENT_SIZE = 490
    const val CHUNK_FRAGMENT_SIZE = 494
    const val MAX_RESULT_DETAIL_BYTES = 64
    const val MAX_OBSERVATION_DATA_BYTES = 256
    const val MAX_OBSERVATIONS = 32
    const val MAX_OBSERVATION_AGGREGATE_BYTES = 4096
    const val STATUS_PREFIX_SIZE = 23
    const val STATUS_WITH_PROBE_TAIL_SIZE = 42
    const val OPERATION_DEADLINE_MS = 16_000L

    private val random = SecureRandom()

    fun nextOperationId(excluding: Long? = null): Long {
        while (true) {
            val candidate = random.nextInt().toLong() and 0xFFFF_FFFFL
            if (candidate != 0L && candidate != excluding) return candidate
        }
    }

    /** Full frames for one request, including any chunks. No per-frame allocation is unbounded. */
    fun createRequestFrames(
        opId: Long,
        innerType: Int,
        params: ByteArray,
        schema: Int = SCHEMA
    ): List<ByteArray> {
        require(opId in 1..0xFFFF_FFFFL) { "Probe operation ID must be nonzero u32" }
        require(innerType in FlipperProtocol.MSG_LF_PROBE_TX..FlipperProtocol.MSG_NRF24_INJECT_TX) {
            "Inner type is not a legacy probe"
        }
        require(schema == SCHEMA || schema == SCHEMA_2) { "Unsupported probe schema $schema" }
        if (innerType == FlipperProtocol.MSG_LF_PROBE_TX) {
            val exactSize = if (schema == SCHEMA) 2 else 8
            require(params.size == exactSize) { "LF schema $schema requires exactly $exactSize parameter bytes" }
            if (schema == SCHEMA_2) validateTireParameters(params)
        } else {
            require(schema == SCHEMA) { "Schema 2 is allocated only for Tire Kicker LF" }
        }
        require(params.size <= MAX_PARAM_SIZE) { "Probe parameters exceed $MAX_PARAM_SIZE bytes" }
        val chunkCount = if (params.size <= REQUEST_FRAGMENT_SIZE) 1 else
            1 + (params.size - REQUEST_FRAGMENT_SIZE + CHUNK_FRAGMENT_SIZE - 1) / CHUNK_FRAGMENT_SIZE
        require(chunkCount in 1..MAX_CHUNKS) { "Too many probe chunks" }
        val firstSize = minOf(params.size, REQUEST_FRAGMENT_SIZE)
        val request = ByteBuffer.allocate(10 + firstSize).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(opId.toInt()).put(schema.toByte()).put(innerType.toByte())
            .putShort(params.size.toShort()).putShort(chunkCount.toShort())
            .put(params, 0, firstSize).array()
        val frames = mutableListOf(frame(FlipperProtocol.MSG_PROBE_REQUEST, request))
        var offset = firstSize
        var index = 1
        while (offset < params.size) {
            val size = minOf(CHUNK_FRAGMENT_SIZE, params.size - offset)
            val chunk = ByteBuffer.allocate(6 + size).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(opId.toInt()).putShort(index.toShort()).put(params, offset, size).array()
            frames += frame(FlipperProtocol.MSG_PROBE_CHUNK, chunk)
            offset += size
            index++
        }
        return frames
    }

    /** Wrap the payload of a legacy command, never its four-byte outer header. */
    fun createRequestFrames(opId: Long, legacyFrame: ByteArray, schema: Int = SCHEMA): List<ByteArray> {
        require(legacyFrame.size >= 4) { "Legacy frame is truncated" }
        val header = ByteBuffer.wrap(legacyFrame).order(ByteOrder.LITTLE_ENDIAN)
        require((header.get().toInt() and 0xff) == FlipperProtocol.VERSION) { "Wrong outer version" }
        val type = header.get().toInt() and 0xff
        val payloadLength = header.short.toInt() and 0xffff
        require(legacyFrame.size == 4 + payloadLength) { "Legacy frame has trailing or missing bytes" }
        return createRequestFrames(opId, type, legacyFrame.copyOfRange(4, legacyFrame.size), schema)
    }

    /** Exact eight-byte PR2 Tire body. Validation refuses input; it never silently clamps it. */
    fun createTireKickerParameters(
        durationMs: Int,
        preListenMsPerFrequency: Int,
        postListenMsPerFrequency: Int,
        frequencyMask: Int,
        wakeProfile: Int = 0
    ): ByteArray {
        require(durationMs in 100..5000) { "LF duration must be 100..5000 ms" }
        require(preListenMsPerFrequency in 0..1000) { "Pre-listen must be 0..1000 ms" }
        require(postListenMsPerFrequency in 0..2000) { "Post-listen must be 0..2000 ms" }
        require(frequencyMask in 0..3) { "Only 315/433.92 frequency bits are defined" }
        require(wakeProfile == 0) { "Only continuous unmodulated 125 kHz is defined" }
        val count = Integer.bitCount(frequencyMask)
        require(durationMs + count * (preListenMsPerFrequency + postListenMsPerFrequency) <= 8000) {
            "Tire schedule exceeds the 8000 ms worker budget"
        }
        return ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(durationMs.toShort()).putShort(preListenMsPerFrequency.toShort())
            .putShort(postListenMsPerFrequency.toShort()).put(frequencyMask.toByte())
            .put(wakeProfile.toByte()).array()
    }

    private fun validateTireParameters(params: ByteArray) {
        val b = ByteBuffer.wrap(params).order(ByteOrder.LITTLE_ENDIAN)
        val duration = b.u16()
        val pre = b.u16()
        val post = b.u16()
        val mask = b.u8()
        val profile = b.u8()
        // Reuse all scalar/budget validation and produce exactly the same canonical body.
        val canonical = createTireKickerParameters(duration, pre, post, mask, profile)
        require(canonical.contentEquals(params)) { "Noncanonical Tire Kicker parameters" }
    }

    /** Direct two-byte/other legacy request; old peers receive no correlated envelope. */
    fun createLegacyRequest(innerType: Int, params: ByteArray): ByteArray {
        require(innerType in FlipperProtocol.MSG_LF_PROBE_TX..FlipperProtocol.MSG_NRF24_INJECT_TX)
        return frame(innerType, params)
    }

    fun createCancel(opId: Long): ByteArray {
        require(opId in 1..0xFFFF_FFFFL) { "Probe operation ID must be nonzero u32" }
        val payload = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(opId.toInt()).array()
        return frame(FlipperProtocol.MSG_PROBE_CANCEL, payload)
    }

    private fun frame(type: Int, payload: ByteArray): ByteArray {
        require(payload.size <= FlipperProtocol.MAX_PAYLOAD_SIZE)
        return byteArrayOf(1, type.toByte(), (payload.size and 0xff).toByte(), (payload.size ushr 8).toByte()) + payload
    }

    fun parseResult(payload: ByteBuffer): FlipperMessage {
        if (payload.remaining() < 13) return localError("Probe result too short")
        val opId = payload.u32()
        val schema = payload.u8()
        val inner = payload.u8()
        val codeId = payload.u8()
        val error = payload.u8()
        val uptime = payload.u32()
        val detailLength = payload.u8()
        val code = FlipperProbeResultCode.fromWire(codeId)
            ?: return localError("Unknown probe result $codeId")
        if ((schema != SCHEMA && schema != SCHEMA_2) || opId == 0L || inner !in 0x0e..0x18 ||
            detailLength > MAX_RESULT_DETAIL_BYTES || payload.remaining() != detailLength
        ) return localError("Malformed probe result")
        val detail = payload.readString(detailLength)
        return FlipperMessage.ProbeResult(
            FlipperProbeResult(opId, schema, inner, code, error, uptime, detail)
        )
    }

    fun parseObservation(payload: ByteBuffer): FlipperMessage {
        if (payload.remaining() < 14) return localError("Probe observation too short")
        val opId = payload.u32()
        val schema = payload.u8()
        val inner = payload.u8()
        val type = payload.u8()
        val flags = payload.u8()
        val uptime = payload.u32()
        val dataLength = payload.u16()
        if ((schema != SCHEMA && schema != SCHEMA_2) || opId == 0L || inner !in 0x0e..0x18 ||
            dataLength > MAX_OBSERVATION_DATA_BYTES || payload.remaining() != dataLength
        ) return localError("Malformed probe observation")
        val data = payload.readBytes(dataLength)
        val decoded = when (type) {
            0 -> if (data.size <= 255) FlipperProbeObservationData.RunLogText(data.toString(Charsets.UTF_8)) else null
            1 -> parseWifiManagement(data)
            2 -> parseBleResponse(data)
            3 -> parseSubGhzDecoder(data)
            4 -> parseRfOutput(data)
            5 -> parseTpmsListenWindow(data)
            else -> FlipperProbeObservationData.Unknown(type, data)
        } ?: return localError("Malformed probe observation body $type")
        return FlipperMessage.ProbeObservation(
            FlipperProbeObservation(opId, schema, inner, type, flags, uptime, dataLength, decoded, data)
        )
    }

    private fun parseWifiManagement(data: ByteArray): FlipperProbeObservationData.WifiManagement? {
        if (data.size < 23) return null
        val b = data.le()
        val frameControl = b.u16()
        val rssi = b.get().toInt()
        val channel = b.u8()
        val source = b.mac()
        val destination = b.mac()
        val bssid = b.mac()
        val ssidLength = b.u8()
        if (ssidLength > 32 || b.remaining() != ssidLength) return null
        return FlipperProbeObservationData.WifiManagement(
            frameControl, rssi, channel, source, destination, bssid, b.readString(ssidLength)
        )
    }

    private fun parseBleResponse(data: ByteArray): FlipperProbeObservationData.BleScanResponse? {
        if (data.size < 12) return null
        val b = data.le()
        val address = b.mac()
        val addressType = b.u8()
        val rssi = b.get().toInt()
        val nameLength = b.u8()
        if (nameLength > 32 || b.remaining() < nameLength + 3) return null
        val name = b.readString(nameLength)
        val manufacturerId = b.u16()
        val manufacturerLength = b.u8()
        if (manufacturerLength > 32 || b.remaining() != manufacturerLength) return null
        return FlipperProbeObservationData.BleScanResponse(
            address, addressType, rssi, name, manufacturerId, b.readBytes(manufacturerLength)
        )
    }

    private fun parseSubGhzDecoder(data: ByteArray): FlipperProbeObservationData.SubGhzDecoderText? {
        if (data.size < 23) return null
        val b = data.le()
        val frequency = b.u32()
        val rssi = b.get().toInt()
        val protocolId = b.u8()
        val textLength = b.u8()
        val name = b.readString(16).substringBefore('\u0000')
        if (textLength > 160 || b.remaining() != textLength) return null
        return FlipperProbeObservationData.SubGhzDecoderText(
            frequency, rssi, protocolId, name, b.readString(textLength)
        )
    }

    private fun parseRfOutput(data: ByteArray): FlipperProbeObservationData.RfOutput? {
        if (data.size != 8) return null
        val b = data.le()
        val event = b.u8()
        val frequency = b.u32()
        val duration = b.u16()
        val reason = b.u8()
        if (event !in 1..2 || reason !in 0..4 || event == 1 && reason != 0) return null
        return FlipperProbeObservationData.RfOutput(event, frequency, duration, reason)
    }

    private fun parseTpmsListenWindow(data: ByteArray): FlipperProbeObservationData.TpmsListenWindow? {
        if (data.size != 11) return null
        val b = data.le()
        val phase = b.u8()
        val status = b.u8()
        val frequency = b.u32()
        val duration = b.u16()
        val frames = b.u8()
        val presetMask = b.u16()
        if (phase !in 1..2 || status !in 1..5 || presetMask and 0x0f.inv() != 0) return null
        return FlipperProbeObservationData.TpmsListenWindow(
            phase, status, frequency, duration, frames, presetMask
        )
    }

    private fun localError(message: String) = FlipperMessage.Error(-20, message)
}

internal fun ByteBuffer.u8(): Int = get().toInt() and 0xff
internal fun ByteBuffer.u16(): Int = short.toInt() and 0xffff
internal fun ByteBuffer.u32(): Long = int.toLong() and 0xffff_ffffL
internal fun ByteBuffer.readBytes(size: Int): ByteArray = ByteArray(size).also { get(it) }
internal fun ByteBuffer.readString(size: Int): String = readBytes(size).toString(Charsets.UTF_8)
internal fun ByteBuffer.mac(): String = readBytes(6).joinToString(":") { "%02X".format(it) }
private fun ByteArray.le(): ByteBuffer = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
