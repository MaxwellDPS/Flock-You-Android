package com.flockyou.scanner.probes.execution

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Existing app-runnable inputs plus Tire Kicker. Input-starved catalog rows are deliberately absent. */
sealed interface ProbeInputs {
    val probeId: String
    val innerType: Int

    /** Legacy parameter bytes, not a complete frame. */
    fun legacyParameters(): ByteArray

    /** Exact schema-specific parameter body. Unsupported schema/type pairs are errors, never defaults. */
    fun correlatedParameters(schemaVersion: Int): ByteArray =
        if (schemaVersion == 1) legacyParameters() else
            throw IllegalArgumentException("$probeId has no allocated correlated schema $schemaVersion")

    companion object {
        const val CORRELATED_SCHEMA_1 = 1
        const val CORRELATED_SCHEMA_2 = 2
    }
}

enum class TpmsFrequency(val frequencyHz: Long, val maskBit: Int) {
    MHZ_315(315_000_000L, 0),
    MHZ_433_92(433_920_000L, 1);

    companion object {
        val WIRE_ORDER: List<TpmsFrequency> = listOf(MHZ_315, MHZ_433_92)
    }
}

/** PR2's implemented waveform only; no Schrader/BERU modulation compatibility is claimed. */
enum class TireWakeProfile(val wireValue: Int) {
    CONTINUOUS_UNMODULATED_125KHZ(0)
}

data class TireKickerInputs(
    val durationMs: Int = DEFAULT_DURATION_MS,
    val preListenMsPerFrequency: Int = DEFAULT_PRE_LISTEN_MS,
    val postListenMsPerFrequency: Int = DEFAULT_POST_LISTEN_MS,
    val frequencies: Set<TpmsFrequency> = setOf(TpmsFrequency.MHZ_315, TpmsFrequency.MHZ_433_92),
    val wakeProfile: TireWakeProfile = TireWakeProfile.CONTINUOUS_UNMODULATED_125KHZ
) : ProbeInputs {
    override val probeId: String get() = PROBE_ID
    override val innerType: Int get() = INNER_TYPE

    val totalScheduledMs: Int
        get() = durationMs + frequencies.size * (preListenMsPerFrequency + postListenMsPerFrequency)

    init {
        require(durationMs in MIN_LF_DURATION_MS..MAX_LF_DURATION_MS) {
            "LF duration must be $MIN_LF_DURATION_MS..$MAX_LF_DURATION_MS ms"
        }
        require(preListenMsPerFrequency in 0..MAX_PRE_LISTEN_MS) { "Invalid pre-listen window" }
        require(postListenMsPerFrequency in 0..MAX_POST_LISTEN_MS) { "Invalid post-listen window" }
        require(totalScheduledMs <= MAX_SCHEDULE_MS) {
            "LF plus listen schedule must be <= $MAX_SCHEDULE_MS ms"
        }
    }

    /** Invalid values are refused; the UI's maxLfDurationMs setting is not a silent coercion. */
    fun validateAgainst(maxLfDurationMs: Int): TireKickerInputs {
        require(maxLfDurationMs in MIN_LF_DURATION_MS..MAX_LF_DURATION_MS) { "Invalid configured LF maximum" }
        require(durationMs <= maxLfDurationMs) { "LF duration exceeds configured maximum" }
        return this
    }

    override fun legacyParameters(): ByteArray = ByteBuffer.allocate(LEGACY_PARAMETER_BYTES)
        .order(ByteOrder.LITTLE_ENDIAN).putShort(durationMs.toShort()).array()

    override fun correlatedParameters(schemaVersion: Int): ByteArray = when (schemaVersion) {
        ProbeInputs.CORRELATED_SCHEMA_1 -> legacyParameters()
        ProbeInputs.CORRELATED_SCHEMA_2 -> ByteBuffer.allocate(SCHEMA_2_PARAMETER_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putShort(durationMs.toShort())
            .putShort(preListenMsPerFrequency.toShort())
            .putShort(postListenMsPerFrequency.toShort())
            .put(frequencyMask.toByte())
            .put(wakeProfile.wireValue.toByte())
            .array()
        else -> throw IllegalArgumentException("Tire Kicker has no correlated schema $schemaVersion")
    }

    /** Stable mask order is 315 then 433.92; an empty mask explicitly means LF only/no TPMS listen. */
    val frequenciesInWireOrder: List<TpmsFrequency>
        get() = TpmsFrequency.WIRE_ORDER.filter(frequencies::contains)

    private val frequencyMask: Int
        get() = frequencies.fold(0) { mask, frequency -> mask or (1 shl frequency.maskBit) }

    companion object {
        const val PROBE_ID = "tire_kicker"
        const val INNER_TYPE = 0x0e
        const val MIN_LF_DURATION_MS = 100
        const val MAX_LF_DURATION_MS = 5000
        const val MAX_PRE_LISTEN_MS = 1000
        const val MAX_POST_LISTEN_MS = 2000
        const val MAX_SCHEDULE_MS = 8000
        const val LEGACY_PARAMETER_BYTES = 2
        const val SCHEMA_2_PARAMETER_BYTES = 8
        const val DEFAULT_DURATION_MS = 2500
        const val DEFAULT_PRE_LISTEN_MS = 500
        const val DEFAULT_POST_LISTEN_MS = 1000
    }
}

data class OpticomVerifierInputs(
    val frequencyHz: Int = 14,
    val durationMs: Int = 5000,
    val dutyCycle: Int = 50
) : ProbeInputs {
    override val probeId: String get() = "opticom_verifier"
    override val innerType: Int get() = 0x0f
    init {
        require(frequencyHz == 10 || frequencyHz == 14) { "Opticom mode must be 14 or 10 Hz" }
        require(durationMs in 100..5000) { "Invalid IR strobe duration" }
        require(dutyCycle in 1..100) { "Invalid IR duty cycle" }
    }
    override fun legacyParameters() = parameters(5) {
        putShort(frequencyHz.toShort()); put(dutyCycle.toByte()); putShort(durationMs.toShort())
    }
}

data class HoneyPotterInputs(val targetSsid: String = "NETMOTION") : ProbeInputs {
    override val probeId: String get() = "honey_potter"
    override val innerType: Int get() = 0x10
    init { require(targetSsid.toByteArray(Charsets.UTF_8).size <= 32) { "SSID exceeds 32 UTF-8 bytes" } }
    override fun legacyParameters(): ByteArray {
        val ssid = targetSsid.toByteArray(Charsets.UTF_8)
        return parameters(1 + ssid.size) { put(ssid.size.toByte()); put(ssid) }
    }
}

data class BlueForceHandshakeInputs(val activeMode: Boolean = true) : ProbeInputs {
    override val probeId: String get() = "blueforce_handshake"
    override val innerType: Int get() = 0x11
    override fun legacyParameters() = byteArrayOf(if (activeMode) 1 else 0)
}

data class ZigbeeKnockerInputs(val channel: Int = 0) : ProbeInputs {
    override val probeId: String get() = "zigbee_knocker"
    override val innerType: Int get() = 0x12
    init { require(channel == 0 || channel in 11..26) { "Zigbee channel must be 0 or 11..26" } }
    override fun legacyParameters() = byteArrayOf(channel.toByte())
}

data class GhostCarInputs(
    val frequencyHz: Int = 40_000,
    val durationMs: Int = 500,
    val pulseCount: Int = 0
) : ProbeInputs {
    override val probeId: String get() = "ghost_car"
    override val innerType: Int get() = 0x13
    init {
        require(frequencyHz in 1000..200_000) { "Invalid coil frequency" }
        require(durationMs in 50..5000) { "Invalid coil duration" }
        require(pulseCount in 0..20) { "Invalid pulse count" }
    }
    override fun legacyParameters() = parameters(8) {
        putInt(frequencyHz); putShort(durationMs.toShort()); putShort(pulseCount.toShort())
    }
}

private inline fun parameters(size: Int, build: ByteBuffer.() -> Unit): ByteArray =
    ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(build).array()
