package com.flockyou.scanner.probes.passive

import com.flockyou.scanner.flipper.FlipperMessage

/** What a passive probe listens with. */
enum class PassiveProbeBackend {
    /** Flipper CC1101 through a Sub-GHz listener profile (config 0x20). */
    FLIPPER_SUBGHZ,

    /** Flipper IR receiver (config 0x21). */
    FLIPPER_IR,

    /** Flipper NFC, ISO 15693 UID reporting (config 0x27). */
    FLIPPER_NFC,

    /** Flipper GPIO loop frequency measurement (config 0x26). */
    FLIPPER_GPIO,

    /** nRF24 sniffer on the ESP32 board behind the Flipper (config 0x22). */
    EXT_NRF24,

    /** Detections the phone's own scanner already made; nothing is started. */
    PHONE_DETECTIONS,

    /** No hardware here can do it: the probe is permanently unavailable. */
    NONE;

    /** True when the probe needs a connected Flipper. */
    val needsFlipper: Boolean
        get() = this == FLIPPER_SUBGHZ || this == FLIPPER_IR || this == FLIPPER_NFC ||
            this == FLIPPER_GPIO || this == EXT_NRF24
}

/**
 * How one `ProbeType.PASSIVE` catalog row is really implemented.
 *
 * @param probeId id of the row in `ProbeCatalog`
 * @param subGhzProbeType [com.flockyou.scanner.flipper.SubGhzProbeType] value sent in the 0x20
 *   config; required for [PassiveProbeBackend.FLIPPER_SUBGHZ], null otherwise
 * @param limitation what the hardware cannot do of what the catalog row says. Shown in the
 *   probe's sheet whenever it is not null. Never leave out a real limitation.
 * @param unavailableReason not null = the probe cannot work on this hardware at all; it is
 *   shown as "Unavailable: reason" and never started
 * @param analyzerFactory creates the probe's analyzer; a new one for every start
 * @param subGhzFrequencyHz one frequency to listen on instead of the firmware profile's own
 *   list (0 = the profile's list)
 */
data class PassiveProbeSpec(
    val probeId: String,
    val backend: PassiveProbeBackend,
    val subGhzProbeType: Int? = null,
    val limitation: String? = null,
    val unavailableReason: String? = null,
    val analyzerFactory: () -> PassiveProbeAnalyzer,
    val subGhzFrequencyHz: Long = 0
)

/** One thing a passive probe heard. Kept in memory only (ring of 200 per probe). */
data class PassiveProbeHit(
    val probeId: String,
    val timestampMs: Long,
    val title: String,
    val detail: String,
    /** Stable id of the emitter when there is one (sensor id, address, UID). */
    val identifier: String? = null,
    val frequencyHz: Long? = null,
    val rssi: Int? = null,
    val latitude: Double? = null,
    val longitude: Double? = null
)

sealed interface PassiveProbeState {
    /** Not listening. */
    data object Idle : PassiveProbeState

    /** The config was sent; waiting for the Flipper to confirm. */
    data object Starting : PassiveProbeState

    /** Confirmed by the Flipper (or, for phone probes, the phone scanner is on). */
    data object Listening : PassiveProbeState

    /**
     * A phone-detection probe is open, but the phone scanner that makes its detections is
     * switched off; [reason] says what to switch on. Nothing is wrong and nothing is
     * missing: the probe turns to [Listening] by itself once that scanner runs, and shows
     * the detections already stored in the meantime. Never used for Flipper-backed probes.
     */
    data class ScannerOff(val reason: String) : PassiveProbeState

    /** Cannot work in this setup; [reason] says why. */
    data class Unavailable(val reason: String) : PassiveProbeState

    /** The attempt failed; [message] says how. Trying again may work. */
    data class Error(val message: String) : PassiveProbeState
}

/**
 * Turns Flipper messages into hits for one passive probe.
 *
 * Pure and unit-testable: no Android types, no I/O, no clock other than [timestampMs].
 * The engine calls [onMessage] with every message from the Flipper while the probe is
 * listening, from a single coroutine, so an analyzer needs no locking. It must ignore
 * messages that are not its own (e.g. activity windows of another probe type).
 */
interface PassiveProbeAnalyzer {
    /** @return the hits this message produced, usually none */
    fun onMessage(message: FlipperMessage, timestampMs: Long): List<PassiveProbeHit>

    /** Forget everything learned so far. Called before the probe starts listening. */
    fun reset()
}
