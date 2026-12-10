package com.flockyou.capture

/**
 * Data model of a scan capture: a recording of raw scanner inputs, taken at the point where
 * the `:scanning` service hands them to the detection handlers, that can be replayed through
 * the same handlers later. Pure Kotlin (no Android types) so the codec, the redactor and the
 * JVM regression harness run in plain unit tests.
 *
 * On-disk format: see docs/SCAN_CAPTURE_FORMAT.md and [CaptureCodec].
 */
object CaptureFormat {
    /** Value of the header's `format` field. */
    const val FORMAT_ID = "flockyou-scan-capture"

    /** Version written by this build. Readers accept 1..[VERSION]. */
    const val VERSION = 1

    /** File name suffix of a gzip-compressed capture. */
    const val FILE_SUFFIX = ".fycap.jsonl.gz"

    /** File name suffix of an uncompressed capture (accepted on import / in test fixtures). */
    const val PLAIN_FILE_SUFFIX = ".fycap.jsonl"

    const val MIME_TYPE = "application/gzip"

    const val TYPE_HEADER = "header"
    const val TYPE_END = "end"
    const val TYPE_BLE = "ble"
    const val TYPE_WIFI = "wifi"
    const val TYPE_CELL = "cell"
    const val TYPE_LOCATION = "loc"
    const val TYPE_GNSS = "gnss"
    const val TYPE_ULTRASONIC = "ultra"

    /** Lines longer than this are skipped as malformed (a WiFi scan of 200 APs is ~30 kB). */
    const val MAX_LINE_CHARS = 512 * 1024
}

/** What happens to location fixes in a capture. */
enum class CaptureLocationMode(val wireName: String) {
    /** Fixes are not recorded. */
    NONE("none"),

    /** Fixes are rounded to two decimal places (about 1.1 km). */
    COARSE("coarse"),

    /** Fixes are recorded as received. */
    FULL("full");

    companion object {
        fun fromWire(value: String?): CaptureLocationMode =
            values().firstOrNull { it.wireName == value } ?: NONE
    }
}

/** User-chosen options of one recording. Stored in the header so a reader knows what it has. */
data class CaptureOptions(
    /** MAC addresses, SSIDs, device names, payload identifiers and cell ids are hashed. */
    val redacted: Boolean = true,
    val locationMode: CaptureLocationMode = CaptureLocationMode.NONE,
    /** Recording stops once this many (uncompressed) bytes have been written. */
    val maxBytes: Long = DEFAULT_MAX_BYTES,
    /** Recording stops after this long. */
    val maxDurationMs: Long = DEFAULT_MAX_DURATION_MS
) {
    companion object {
        const val DEFAULT_MAX_BYTES = 8L * 1024 * 1024
        const val DEFAULT_MAX_DURATION_MS = 10L * 60_000
        const val MIN_MAX_BYTES = 256L * 1024
        const val MAX_MAX_BYTES = 64L * 1024 * 1024
        const val MIN_MAX_DURATION_MS = 30_000L
        const val MAX_MAX_DURATION_MS = 60L * 60_000
    }

    /** The same options with the caps forced into the supported range. */
    fun clamped(): CaptureOptions = copy(
        maxBytes = maxBytes.coerceIn(MIN_MAX_BYTES, MAX_MAX_BYTES),
        maxDurationMs = maxDurationMs.coerceIn(MIN_MAX_DURATION_MS, MAX_MAX_DURATION_MS)
    )
}

/** First line of a capture. */
data class CaptureHeader(
    val version: Int = CaptureFormat.VERSION,
    /** Wall-clock time the recording started (ms since epoch). Event times are relative to it. */
    val createdAtMs: Long,
    val appVersion: String,
    val appVersionCode: Long,
    val deviceModel: String,
    val sdkInt: Int,
    /** "Sideload", "System" or "OEM". */
    val privilegeMode: String,
    val options: CaptureOptions,
    /** Event types this recording could contain (see [CaptureFormat]). */
    val sources: List<String> = emptyList()
)

/** One access point of a WiFi scan. */
data class CaptureWifiAp(
    val ssid: String,
    val bssid: String,
    val frequency: Int,
    val level: Int,
    val capabilities: String,
    val hidden: Boolean
)

/** One spectral peak of an ultrasonic analysis frame. */
data class CaptureUltrasonicPeak(val frequencyHz: Int, val amplitudeDb: Double)

/**
 * One recorded scanner input. [t] is milliseconds since the start of the recording.
 */
sealed class CaptureEvent {
    abstract val t: Long

    /** Wire name of the event type. */
    abstract val type: String

    /** One BLE advertisement. */
    data class Ble(
        override val t: Long,
        val address: String,
        val rssi: Int,
        val name: String? = null,
        val serviceUuids: List<String> = emptyList(),
        /** Bluetooth company id to payload as upper-case hex (without the id). */
        val manufacturerData: Map<Int, String> = emptyMap(),
        /** Google Fast Pair (0xFE2C) service data as hex, if advertised. */
        val fastPairServiceData: String? = null,
        /** Complete advertising payload as hex. Never present in a redacted capture. */
        val rawHex: String? = null,
        val connectable: Boolean? = null,
        val txPower: Int? = null
    ) : CaptureEvent() {
        override val type: String get() = CaptureFormat.TYPE_BLE
    }

    /** One WiFi scan (all access points delivered together). */
    data class Wifi(
        override val t: Long,
        val accessPoints: List<CaptureWifiAp>
    ) : CaptureEvent() {
        override val type: String get() = CaptureFormat.TYPE_WIFI
    }

    /** The serving cell, as extracted by CellularMonitor (CellSnapshot). */
    data class Cell(
        override val t: Long,
        val cellId: Long? = null,
        val lac: Int? = null,
        val tac: Int? = null,
        val mcc: String? = null,
        val mnc: String? = null,
        val signalDbm: Int,
        /** TelephonyManager.NETWORK_TYPE_* */
        val networkType: Int
    ) : CaptureEvent() {
        override val type: String get() = CaptureFormat.TYPE_CELL
    }

    /** A location fix. */
    data class Location(
        override val t: Long,
        val latitude: Double,
        val longitude: Double,
        val accuracyM: Float? = null
    ) : CaptureEvent() {
        override val type: String get() = CaptureFormat.TYPE_LOCATION
    }

    /** Summary of one GNSS status callback. Recorded for diagnosis; not replayed. */
    data class Gnss(
        override val t: Long,
        val satellites: Int,
        val usedInFix: Int,
        val cn0Mean: Double? = null,
        val cn0Min: Double? = null,
        val cn0Max: Double? = null,
        val cn0Variance: Double? = null,
        /** Constellation name to number of visible satellites. */
        val byConstellation: Map<String, Int> = emptyMap()
    ) : CaptureEvent() {
        override val type: String get() = CaptureFormat.TYPE_GNSS
    }

    /** Strongest peaks of one ultrasonic spectrum frame. Recorded for diagnosis; not replayed. */
    data class Ultrasonic(
        override val t: Long,
        val medianDb: Double? = null,
        val peaks: List<CaptureUltrasonicPeak> = emptyList()
    ) : CaptureEvent() {
        override val type: String get() = CaptureFormat.TYPE_ULTRASONIC
    }
}

/** Last line of a cleanly finished capture. A capture without it was cut short. */
data class CaptureEnd(
    val t: Long,
    val events: Long,
    /** "user", "size_cap", "duration_cap" or "service_stopped". */
    val reason: String
)

/** Thrown when a file is not a capture this build can read. */
class CaptureFormatException(message: String) : Exception(message)
