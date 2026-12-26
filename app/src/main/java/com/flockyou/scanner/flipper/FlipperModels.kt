package com.flockyou.scanner.flipper

/**
 * Data models for Flipper Zero communication protocol.
 * These represent the structured data exchanged between the Flipper Zero
 * and the Android app over Bluetooth LE Serial or USB CDC.
 */

// ============================================================================
// WiFi Scan Results
// ============================================================================

data class FlipperWifiScanResult(
    val timestamp: Long,
    val networks: List<FlipperWifiNetwork>
)

data class FlipperWifiNetwork(
    val ssid: String,
    val bssid: String,
    val rssi: Int,
    val channel: Int,
    val security: WifiSecurityType,
    val hidden: Boolean
)

enum class WifiSecurityType {
    OPEN, WEP, WPA, WPA2, WPA3, UNKNOWN;

    companion object {
        fun fromByte(b: Byte): WifiSecurityType = when (b.toInt() and 0xFF) {
            0 -> OPEN
            1 -> WEP
            2 -> WPA
            3 -> WPA2
            4 -> WPA3
            5 -> WPA2  // WPA2-Enterprise (WifiSecurityWPA2Enterprise in flock_protocol.h)
            6 -> WPA3  // WPA3-Enterprise (WifiSecurityWPA3Enterprise in flock_protocol.h)
            else -> UNKNOWN
        }
    }
}

// ============================================================================
// Sub-GHz / RF Scan Results
// ============================================================================

data class FlipperSubGhzScanResult(
    val timestamp: Long,
    val frequencyStart: Long,
    val frequencyEnd: Long,
    val detections: List<FlipperSubGhzDetection>
)

data class FlipperSubGhzDetection(
    val frequency: Long,
    val rssi: Int,
    /** Modulation of the receiver preset the frame was decoded with; UNKNOWN for a bare carrier. */
    val modulation: SubGhzModulation,
    /** Measured only for a jamming report (how long the carrier was held); 0 = not measured. */
    val durationMs: Int,
    /** Never measured by the Flock Bridge firmware (always 0). */
    val bandwidth: Long,
    val protocolId: Int,
    val protocolName: String,
    /**
     * The firmware's own classification of the record (jamming, replay, remote, sensor, pager).
     * UNKNOWN when the firmware predates the signal-type tail of the scan result message.
     */
    val signalType: SubGhzSignalType = SubGhzSignalType.UNKNOWN,
    /**
     * Stable identity of the decoded transmitter, computed on the Flipper. Null when nothing
     * was decoded, the frame has no stable part, or the firmware predates the identity tail.
     */
    val identity: SubGhzIdentity? = null,
    /**
     * The firmware's rolling-code flag (SUBGHZ_IDENTITY_FLAG_ROLLING of the identity tail),
     * sent also for a rolling-code frame that has no stable part to hash. False when the tail
     * is absent (older firmware, or a code the firmware does not know to roll).
     */
    val firmwareRollingCode: Boolean = false
)

/**
 * Identity of a decoded sub-GHz transmitter (firmware `subghz_identity.c`): a 64-bit FNV-1a
 * hash of the decoder name and the part of the frame that does not change from one
 * transmission to the next (serial number / ID, or the fixed part of a rolling code, or the
 * whole key of a static-code protocol). The code itself never reaches the phone.
 */
data class SubGhzIdentity(val hash: Long, val flags: Int) {
    /** 16 lower-case hex digits. */
    val hex: String get() = "%016x".format(hash)

    /** From a value under 0x10000, however it was printed (e.g. an 8-bit weather sensor ID): shared by many devices. */
    val isWeak: Boolean get() = flags and FLAG_WEAK != 0
    val isRollingCode: Boolean get() = flags and FLAG_ROLLING != 0

    /** What the identity was taken from, for the detail text. */
    val basis: String
        get() = when {
            flags and FLAG_SERIAL != 0 -> "serial number / ID field"
            flags and FLAG_FIX != 0 -> "fixed part of the rolling code"
            flags and FLAG_KEY != 0 -> "static key"
            else -> "decoded frame"
        }

    companion object {
        // SUBGHZ_IDENTITY_FLAG_* of the firmware (scanners/subghz/subghz_identity.h)
        const val FLAG_PRESENT = 0x01
        const val FLAG_SERIAL = 0x02
        const val FLAG_FIX = 0x04
        const val FLAG_KEY = 0x08
        const val FLAG_WEAK = 0x10
        const val FLAG_ROLLING = 0x20
    }
}

/**
 * Noise floor of one finished visit to a hop frequency (floor tail of the scan status):
 * the lowest RSSI the Flipper sampled while it sat on [frequency] with [preset].
 */
data class SubGhzFloorReading(
    val frequency: Long,
    val floorDbm: Int,
    /** RSSI samples behind the minimum (about 20 per second of dwell; saturates at 255). */
    val samples: Int,
    /** Frames decoded during the visit. */
    val decodes: Int,
    val preset: Int
)

/**
 * `SubGhzSignalType` of the Flock Bridge firmware (`scanners/subghz/subghz_scanner.h`), sent as
 * one trailing byte per record after the records of a Sub-GHz scan result. The numbers are the
 * firmware's enum values and are checked against that header by `SubGhzFirmwareParityTest`.
 */
enum class SubGhzSignalType(val wireValue: Int) {
    UNKNOWN(0),
    /** Remote control (car / garage / gate) protocol. */
    REMOTE(1),
    /** Periodic sensor: weather station, tyre pressure, utility meter, alarm sensor. */
    SENSOR(2),
    PAGER(3),
    /** The same decoded code arrived in three or more separate transmissions within a minute. */
    REPLAY(4),
    /** A strong carrier held for over a second with no decodable frame in that time. */
    JAMMING(5);

    companion object {
        fun fromWire(value: Int): SubGhzSignalType = values().firstOrNull { it.wireValue == value } ?: UNKNOWN
    }
}

/**
 * A decoded Sub-GHz frame with the text the Flipper's protocol decoder printed for it
 * (firmware message `FlockMsgTypeSubGhzDecoded`). The text is the decoder's own output
 * (key / ID / sensor values) and is parsed on the phone, e.g. by
 * [com.flockyou.detection.tpms.TpmsFrameParser].
 */
data class FlipperSubGhzDecodedFrame(
    val timestamp: Long,          // Flipper uptime in milliseconds
    val frequency: Long,
    val rssi: Int,
    val protocolId: Int,          // Firmware SubGhzProtocolId (0 = not in its name table)
    val protocolName: String,
    val text: String
)

/** One real decoder frame after its ordinary TPMS detection path has completed. */
data class FlipperProbeDecodedFrame(
    val frame: FlipperSubGhzDecodedFrame,
    val receivedAtMs: Long,
    val sourceObservation: FlipperProbeObservation? = null,
    /** Weak links to rows actually stored by the ordinary detection path, never invented run IDs. */
    val storedDetectionIds: List<String> = emptyList()
)

/**
 * Real-time Sub-GHz scanner status/metadata.
 * Sent periodically and on frequency hops to provide visibility into scanner state.
 */
data class FlipperSubGhzScanStatus(
    val timestamp: Long,          // Uptime in milliseconds
    val currentFrequency: Long,   // Current frequency in Hz
    val currentPreset: Int,       // Modulation preset (0=OOK650, 1=OOK270, 2=2FSK238, 3=2FSK476)
    val frequencyIndex: Int,      // Index in frequency hop list (0-9)
    val totalFrequencies: Int,    // Total frequencies in hop list
    val scanActive: Boolean,      // Scanner is actively running
    val decodeInProgress: Boolean,// Actively decoding a signal
    val jammingDetected: Boolean, // Jamming detected at current frequency
    val currentRssi: Int,         // Current RSSI reading (dBm)
    val hopCount: Long,           // Total frequency hops since start
    val detectionCount: Long,     // Total protocol detections since start
    val dwellTimeMs: Long,        // Dwell time per frequency (ms)
    /** Noise floor of the visit that just ended; null on a heartbeat and from older firmware. */
    val floor: SubGhzFloorReading? = null
) {
    val presetName: String
        get() = when (currentPreset) {
            0 -> "OOK 650kHz"
            1 -> "OOK 270kHz"
            2 -> "2-FSK 2.38kHz"
            3 -> "2-FSK 4.76kHz"
            else -> "Unknown"
        }

    val frequencyMhz: Double
        get() = currentFrequency / 1_000_000.0
}

enum class SubGhzModulation {
    AM, FM, ASK, FSK, PSK, OOK, GFSK, UNKNOWN;

    companion object {
        fun fromByte(b: Byte): SubGhzModulation = when (b.toInt() and 0xFF) {
            0 -> AM
            1 -> FM
            2 -> ASK
            3 -> FSK
            4 -> PSK
            5 -> OOK
            6 -> GFSK
            else -> UNKNOWN
        }
    }
}

// ============================================================================
// BLE Scan Results
// ============================================================================

data class FlipperBleScanResult(
    val timestamp: Long,
    val devices: List<FlipperBleDevice>
)

data class FlipperBleDevice(
    val macAddress: String,
    val name: String,
    val rssi: Int,
    val addressType: BleAddressType,
    val isConnectable: Boolean,
    val serviceUuids: List<String>,
    val manufacturerId: Int,
    val manufacturerData: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as FlipperBleDevice
        return macAddress == other.macAddress
    }

    override fun hashCode(): Int = macAddress.hashCode()
}

enum class BleAddressType {
    PUBLIC, RANDOM;

    companion object {
        fun fromByte(b: Byte): BleAddressType = when (b.toInt() and 0xFF) {
            0 -> PUBLIC
            else -> RANDOM
        }
    }
}

// ============================================================================
// IR Scan Results
// ============================================================================

data class FlipperIrScanResult(
    val timestamp: Long,
    val detections: List<FlipperIrDetection>
)

data class FlipperIrDetection(
    val timestamp: Long,
    val protocolId: Int,
    val protocolName: String,
    val address: Long,
    val command: Long,
    val isRepeat: Boolean,
    val signalStrength: Int
)

object IrProtocols {
    const val UNKNOWN = 0
    const val NEC = 1
    const val SAMSUNG32 = 5
    const val RC5 = 6
    const val RC6 = 8
    const val SIRC = 9

    fun getName(protocolId: Int): String = when (protocolId) {
        NEC -> "NEC"
        SAMSUNG32 -> "Samsung32"
        RC5 -> "RC5"
        RC6 -> "RC6"
        SIRC -> "SIRC"
        else -> "Unknown"
    }
}

// ============================================================================
// NFC Scan Results
// ============================================================================

data class FlipperNfcScanResult(
    val timestamp: Long,
    val detections: List<FlipperNfcDetection>
)

data class FlipperNfcDetection(
    val uid: ByteArray,
    val uidLength: Int,
    val nfcType: NfcType,
    val sak: Int,
    val atqa: ByteArray,
    val typeName: String
) {
    val uidString: String
        get() = uid.take(uidLength).joinToString(":") { "%02X".format(it) }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as FlipperNfcDetection
        return uid.contentEquals(other.uid) && uidLength == other.uidLength
    }

    override fun hashCode(): Int = uid.contentHashCode()
}

enum class NfcType {
    TYPE_A, TYPE_B, TYPE_F, TYPE_V, UNKNOWN;

    companion object {
        fun fromByte(b: Byte): NfcType = when (b.toInt() and 0xFF) {
            0 -> TYPE_A
            1 -> TYPE_B
            2 -> TYPE_F
            3 -> TYPE_V
            else -> UNKNOWN
        }
    }
}

// ============================================================================
// WIPS Alert
// ============================================================================

data class FlipperWipsAlert(
    val timestamp: Long,
    val alertType: WipsAlertType,
    val severity: WipsSeverity,
    val ssid: String,
    val bssids: List<String>,
    val description: String
)

enum class WipsAlertType {
    EVIL_TWIN,
    DEAUTH_ATTACK,
    KARMA_ATTACK,
    HIDDEN_NETWORK_STRONG,
    SUSPICIOUS_OPEN_NETWORK,
    WEAK_ENCRYPTION,
    CHANNEL_INTERFERENCE,
    MAC_SPOOFING,
    ROGUE_AP,
    SIGNAL_ANOMALY,
    BEACON_FLOOD,
    UNKNOWN;

    companion object {
        fun fromByte(b: Byte): WipsAlertType = when (b.toInt() and 0xFF) {
            0 -> EVIL_TWIN
            1 -> DEAUTH_ATTACK
            2 -> KARMA_ATTACK
            3 -> HIDDEN_NETWORK_STRONG
            4 -> SUSPICIOUS_OPEN_NETWORK
            5 -> WEAK_ENCRYPTION
            6 -> CHANNEL_INTERFERENCE
            7 -> MAC_SPOOFING
            8 -> ROGUE_AP
            9 -> SIGNAL_ANOMALY
            10 -> BEACON_FLOOD
            else -> UNKNOWN
        }
    }
}

enum class WipsSeverity {
    CRITICAL, HIGH, MEDIUM, LOW, INFO;

    companion object {
        fun fromByte(b: Byte): WipsSeverity = when (b.toInt() and 0xFF) {
            0 -> CRITICAL
            1 -> HIGH
            2 -> MEDIUM
            3 -> LOW
            4 -> INFO
            else -> INFO
        }
    }
}

// ============================================================================
// Status Response
// ============================================================================

data class FlipperStatusResponse(
    val protocolVersion: Int,
    val wifiBoardConnected: Boolean,
    val subGhzReady: Boolean,
    val bleReady: Boolean,
    val irReady: Boolean,
    val nfcReady: Boolean,
    val batteryPercent: Int,
    val uptimeSeconds: Long,
    val wifiScanCount: Int,
    val subGhzDetectionCount: Int,
    val bleScanCount: Int,
    val irDetectionCount: Int,
    val nfcDetectionCount: Int,
    val wipsAlertCount: Int,
    // Appended PR1 probe status tail. A missing tail is unknown, not unsupported.
    val probeSchemaVersion: Int = 0,
    val implementedProbes: ULong = 0u,
    val externalProtocolVersion: Int = 0,
    val externalCapabilities: UInt = 0u,
    val probesArmed: Boolean = false,
    val armRemainingMs: Long = 0,
    val hasProbeStatusTail: Boolean = false,
    /** Phone wall-clock receipt/snapshot time; not firmware uptime. */
    val receivedAtMs: Long? = null
) {
    companion object {
        /** External radio protocol this app expects: external_radio.h EXT_RADIO_PROTOCOL_VERSION_EXPECTED. */
        const val EXTERNAL_PROTOCOL_VERSION_EXPECTED = 1
    }
}

/**
 * The ESP32 board on the Flipper runs firmware older than expected. False while that is unknown:
 * an older Flock Bridge does not report it, and version and capabilities are both 0 until the
 * board has described itself (old board firmware reports version 0 with its capabilities).
 */
val FlipperStatusResponse.externalRadioFirmwareOutdated: Boolean
    get() = hasProbeStatusTail && wifiBoardConnected && externalCapabilities != 0u &&
        externalProtocolVersion < FlipperStatusResponse.EXTERNAL_PROTOCOL_VERSION_EXPECTED

// ============================================================================
// Connection State
// ============================================================================

enum class FlipperConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    DISCOVERING_SERVICES,
    LAUNCHING_FAP,  // FAP not running, sending CLI command to launch it
    READY,
    ERROR
}

// ============================================================================
// Protocol Messages
// ============================================================================

sealed class FlipperMessage {
    data object Heartbeat : FlipperMessage()
    data class WifiScanResult(val result: FlipperWifiScanResult) : FlipperMessage()
    data class SubGhzScanResult(val result: FlipperSubGhzScanResult) : FlipperMessage()
    data class SubGhzScanStatus(val status: FlipperSubGhzScanStatus) : FlipperMessage()
    data class SubGhzDecoded(val frame: FlipperSubGhzDecodedFrame) : FlipperMessage()
    data class BleScanResult(val result: FlipperBleScanResult) : FlipperMessage()
    data class IrScanResult(val result: FlipperIrScanResult) : FlipperMessage()
    data class NfcScanResult(val result: FlipperNfcScanResult) : FlipperMessage()
    data class WipsAlert(val alert: FlipperWipsAlert) : FlipperMessage()
    data class StatusResponse(val status: FlipperStatusResponse) : FlipperMessage()
    /**
     * The Flipper finished the active probe whose command had message type [probeType].
     * This is the only positive confirmation of a probe; a heartbeat says nothing.
     */
    data class ProbeDone(val probeType: Int) : FlipperMessage()
    data class ProbeResult(val result: FlipperProbeResult) : FlipperMessage()
    data class ProbeObservation(val observation: FlipperProbeObservation) : FlipperMessage()
    /** One activity window of a running Sub-GHz listener profile (0x47). */
    data class SubGhzActivity(val activity: FlipperSubGhzActivity) : FlipperMessage()
    /** A device seen by the nRF24 sniffer (0x48). */
    data class Nrf24Device(val device: FlipperNrf24Device) : FlipperMessage()
    /** One inductive-loop measurement window (0x45). */
    data class LoopMeasurement(val measurement: FlipperLoopMeasurement) : FlipperMessage()
    /** The Flipper's reply to a passive config message (0x46). */
    data class PassiveStatus(val status: FlipperPassiveStatus) : FlipperMessage()
    data class Error(val code: Int, val message: String) : FlipperMessage()
}

// ============================================================================
// Sub-GHz Frequency Reference
// ============================================================================

object SubGhzFrequencies {
    const val FREQ_315_MHZ = 315_000_000L
    const val FREQ_433_MHZ = 433_920_000L
    const val FREQ_868_MHZ = 868_350_000L
    const val FREQ_915_MHZ = 915_000_000L
    const val FREQUENCY_TOLERANCE = 5_000_000L

    fun isSubGhzRange(frequency: Long): Boolean =
        frequency in 300_000_000L..928_000_000L

    fun formatFrequency(hz: Long): String = when {
        hz >= 1_000_000_000 -> String.format("%.3f GHz", hz / 1_000_000_000.0)
        hz >= 1_000_000 -> String.format("%.3f MHz", hz / 1_000_000.0)
        else -> "$hz Hz"
    }
}

/**
 * `SubGhzProtocolId` of the Flock Bridge firmware (`scanners/subghz/subghz_scanner.h`), which
 * is the source of truth: the firmware sends these numbers as `protocol_id` and never
 * renumbers them. `SubGhzFirmwareParityTest` reads that header and fails when this table
 * differs. A decoder the firmware has no number for arrives as [UNKNOWN] with its name.
 */
object SubGhzProtocols {
    const val UNKNOWN = 0
    const val KEELOQ = 1
    const val PRINCETON = 2
    const val NICE_FLO = 3
    const val NICE_FLOR_S = 4
    const val CAME = 5
    const val CAME_TWEE = 6
    const val FAAC_SLH = 7
    const val GATE_TX = 8
    const val HORMANN = 9
    const val LINEAR = 10
    const val MEGACODE = 11
    const val SECURITY_PLUS = 12
    const val HOLTEK = 13
    const val CHAMBERLAIN = 14
    const val TPMS = 15
    /** Reserved by the firmware: no decoder reports it. */
    const val OREGON = 16
    const val ACURITE = 17
    const val LACROSSE = 18

    /** Firmware enumerator name (without the `SubGhzProto` prefix) to number, in firmware order. */
    val FIRMWARE_IDS: Map<String, Int> = linkedMapOf(
        "Unknown" to UNKNOWN,
        "Keeloq" to KEELOQ,
        "Princeton" to PRINCETON,
        "NiceFlo" to NICE_FLO,
        "NiceFlorS" to NICE_FLOR_S,
        "Came" to CAME,
        "CameTwee" to CAME_TWEE,
        "FaacSlh" to FAAC_SLH,
        "GateTx" to GATE_TX,
        "Hormann" to HORMANN,
        "Linear" to LINEAR,
        "Megacode" to MEGACODE,
        "SecuritPlus" to SECURITY_PLUS,
        "Holtek" to HOLTEK,
        "Chamberlain" to CHAMBERLAIN,
        "TPMS" to TPMS,
        "Oregon" to OREGON,
        "Acurite" to ACURITE,
        "LaCrosse" to LACROSSE
    )

    /**
     * Rolling-code remote protocols: every transmission carries a new counter, so the same
     * decoded frame arriving in separate transmissions is not what the remote itself sends.
     * The numbered ones of the firmware's list (identity_code_kind in subghz_decoder.c,
     * checked by SubGhzFirmwareParityTest). Unnumbered dynamic decoders (StarLine, Somfy, ...)
     * are known to roll only from the firmware's flag ([FlipperSubGhzDetection.firmwareRollingCode]).
     */
    val ROLLING_CODE: Set<Int> = setOf(KEELOQ, NICE_FLOR_S, FAAC_SLH, SECURITY_PLUS, CAME_TWEE)

    /** Display name, as in the firmware's PROTOCOL_NAMES table (subghz_decoder.c). */
    fun getName(protocolId: Int): String = when (protocolId) {
        KEELOQ -> "KeeLoq"
        PRINCETON -> "Princeton"
        NICE_FLO -> "Nice Flo"
        NICE_FLOR_S -> "Nice FlorS"
        CAME -> "CAME"
        CAME_TWEE -> "CAME Twee"
        FAAC_SLH -> "FAAC SLH"
        GATE_TX -> "GateTX"
        HORMANN -> "Hormann"
        LINEAR -> "Linear"
        MEGACODE -> "Megacode"
        SECURITY_PLUS -> "Security+"
        HOLTEK -> "Holtek"
        CHAMBERLAIN -> "Chamberlain"
        TPMS -> "TPMS"
        ACURITE -> "Acurite"
        LACROSSE -> "LaCrosse"
        else -> "Unknown"
    }
}
