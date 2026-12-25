package com.flockyou.service

/**
 * Data models previously nested inside ScanningService.
 *
 * Extracted for:
 * - Reduced coupling: UI/IPC code can import models without importing the full service
 * - Testability: Models can be constructed in unit tests without a service context
 * - File size: Keeps ScanningService.kt focused on lifecycle and scan orchestration
 *
 * Related files:
 * - ScanningServiceState.kt: Companion object state flows and utility methods
 * - ScanningService.kt: Service lifecycle, scan loop, detection processing
 * - ScanningServiceIpc.kt: IPC serialization/deserialization of these models
 */

// Default scan timing values
private const val DEFAULT_WIFI_SCAN_INTERVAL = 25000L
private const val DEFAULT_BLE_SCAN_DURATION = 25000L
private const val DEFAULT_BLE_COOLDOWN = 4000L
private const val DEFAULT_INACTIVE_TIMEOUT = 60000L
private const val DEFAULT_SEEN_DEVICE_TIMEOUT = 300000L

/** Runtime scan configuration */
data class ScanConfig(
    val wifiScanInterval: Long = DEFAULT_WIFI_SCAN_INTERVAL,
    val bleScanDuration: Long = DEFAULT_BLE_SCAN_DURATION,
    val bleCooldown: Long = DEFAULT_BLE_COOLDOWN,
    val inactiveTimeout: Long = DEFAULT_INACTIVE_TIMEOUT,
    val seenDeviceTimeout: Long = DEFAULT_SEEN_DEVICE_TIMEOUT,
    val enableBle: Boolean = true,
    val enableWifi: Boolean = true,
    val enableCellular: Boolean = true,
    val trackSeenDevices: Boolean = true,
    val aggressiveBleMode: Boolean = true
)

/** Seen device that didn't match surveillance patterns */
data class SeenDevice(
    val id: String,
    val name: String?,
    val type: String,
    val rssi: Int,
    val firstSeen: Long = System.currentTimeMillis(),
    val lastSeen: Long = System.currentTimeMillis(),
    val seenCount: Int = 1,
    val manufacturer: String? = null,
    val serviceUuids: List<String> = emptyList(),
    val manufacturerData: Map<Int, String> = emptyMap(),
    val advertisingRate: Float = 0f,
    // Raw fields for advanced mode (Nearby). All nullable and defaulted so older JSON
    // payloads (and Gson, which bypasses Kotlin defaults) still parse: missing = null.
    /** BLE advertised TX power in dBm; null when the advertisement carries none. */
    val txPowerLevel: Int? = null,
    /** BLE: whether the advertisement is connectable. */
    val isConnectable: Boolean? = null,
    /**
     * BLE address type: "public", "random static", "random resolvable", "random non-resolvable",
     * "random" (random, subtype unknown) or "public or random" (cannot tell, see [bleAddressTypeOf]).
     */
    val addressType: String? = null,
    /** Wi-Fi: primary channel centre frequency in MHz. */
    val frequencyMhz: Int? = null,
    /** Wi-Fi: capabilities string as reported by the system, e.g. "[WPA2-PSK-CCMP][ESS]". */
    val capabilities: String? = null,
    /** Wi-Fi: channel width in MHz (20/40/80/160/320; 80+80 is reported as 160). */
    val channelWidth: Int? = null,
    /** What heard it, first source first ([SEEN_BY_PHONE] etc.); null in payloads from older builds. */
    val seenBy: List<String>? = null,
    /** BLE service data by 16-bit UUID as hex; null when none was heard (or an older build's payload). */
    val serviceData16: Map<Int, String>? = null,
    /** BLE advertise flags (AD type 0x01); null when the advert has none. */
    val advertiseFlags: Int? = null
)

/** [SeenDevice.seenBy] values. */
const val SEEN_BY_PHONE = "This phone"
const val SEEN_BY_PHONE_MONITOR = "This phone, monitor mode"
const val SEEN_BY_ESP = "USB sniffer board"

/** [sources] with [source] added (once, order kept). */
internal fun seenByWith(sources: List<String>?, source: String): List<String> =
    if (sources == null) listOf(source) else if (source in sources) sources else sources + source

// ==================== Raw seen-device field helpers (pure, unit-tested) ====================

const val BLE_ADDRESS_PUBLIC = "public"
const val BLE_ADDRESS_RANDOM_STATIC = "random static"
const val BLE_ADDRESS_RANDOM_RESOLVABLE = "random resolvable"
const val BLE_ADDRESS_RANDOM_NON_RESOLVABLE = "random non-resolvable"
const val BLE_ADDRESS_RANDOM = "random"
const val BLE_ADDRESS_PUBLIC_OR_RANDOM = "public or random"

/**
 * BLE address subtype from the top two bits of the first (most significant) octet, per the
 * Bluetooth Core spec Vol 6 Part B 1.3: 11 = random static, 01 = random resolvable (RPA),
 * 00 = random non-resolvable. 10 is reserved, and an unparseable address gives
 * "public or random".
 *
 * Caveat: the bits only mean this IF the address is random. Whether an address is public or
 * random travels in the TxAdd header bit, which Android exposes only on API 35+
 * (BluetoothDevice.getAddressType(), see [bleAddressTypeFromApi]). Below API 35 a public
 * address is indistinguishable and will be labelled by its bit pattern. Most phones,
 * wearables and trackers advertise with random addresses, so this is usually right.
 */
fun bleAddressTypeOf(mac: String): String {
    val firstOctet = mac.trim().split(':', '-').firstOrNull()
        ?.takeIf { it.length == 2 }
        ?.toIntOrNull(16)
        ?: return BLE_ADDRESS_PUBLIC_OR_RANDOM
    return when (firstOctet shr 6) {
        0b11 -> BLE_ADDRESS_RANDOM_STATIC
        0b01 -> BLE_ADDRESS_RANDOM_RESOLVABLE
        0b00 -> BLE_ADDRESS_RANDOM_NON_RESOLVABLE
        else -> BLE_ADDRESS_PUBLIC_OR_RANDOM
    }
}

/**
 * Address type from BluetoothDevice.getAddressType() (API 35: ADDRESS_TYPE_PUBLIC = 0,
 * ADDRESS_TYPE_RANDOM = 1; anonymous 0xFF / unknown 0xFFFF). A random address gets its
 * subtype from the address bits; the reserved pattern gives plain "random". Returns null for
 * an unknown/anonymous type so the caller can fall back to [bleAddressTypeOf].
 */
fun bleAddressTypeFromApi(apiType: Int, mac: String): String? = when (apiType) {
    0 -> BLE_ADDRESS_PUBLIC
    1 -> bleAddressTypeOf(mac).let { if (it == BLE_ADDRESS_PUBLIC_OR_RANDOM) BLE_ADDRESS_RANDOM else it }
    else -> null
}

/** BLE TX power from the scan record / ScanResult; 127 and Int.MIN_VALUE mean "not present". */
fun bleTxPowerOrNull(value: Int?): Int? = value?.takeIf { it != 127 && it != Int.MIN_VALUE }

/** ScanResult.channelWidth constant (CHANNEL_WIDTH_20MHZ = 0 ... 320MHZ = 5) to MHz. */
fun wifiChannelWidthMhz(constant: Int): Int? = when (constant) {
    0 -> 20
    1 -> 40
    2 -> 80
    3, 4 -> 160 // 4 = 80+80 MHz
    5 -> 320
    else -> null
}

/** Learned device signature (user-confirmed suspicious device) */
data class LearnedSignature(
    val id: String,
    val name: String?,
    val macPrefix: String,
    val serviceUuids: List<String>,
    val manufacturerIds: List<Int>,
    val learnedAt: Long = System.currentTimeMillis(),
    val notes: String? = null
)

/** Scan statistics */
data class ScanStatistics(
    val totalBleScans: Int = 0,
    val totalWifiScans: Int = 0,
    val successfulWifiScans: Int = 0,
    val throttledWifiScans: Int = 0,
    val bleDevicesSeen: Int = 0,
    val wifiNetworksSeen: Int = 0,
    val detectionsCreated: Int = 0,
    val lastBleSuccessTime: Long? = null,
    val lastWifiSuccessTime: Long? = null,
    /** WiFi scans that failed while the system scan throttle was off (not a throttle hit). */
    val failedWifiScans: Int = 0,
    /** System WiFi scan throttle (4 scans / 2 min): true = on, false = off, null = unknown. */
    val wifiScanThrottleEnabled: Boolean? = null,
    /** True when this app switched the throttle off itself (privileged builds). */
    val wifiThrottleBypassActive: Boolean = false,
    /** Interval the service is currently pacing WiFi scan requests at. */
    val wifiScanIntervalMs: Long = 0L,
    /** Wall-clock time the device entered deep doze (device idle), null when not idle. */
    val wifiDeviceIdleSinceMs: Long? = null,
    /**
     * True while idle scans go through the privileged WifiScanner path; false while idle means
     * the system has paused WiFi scanning (WifiManager.startScan() is refused in device idle).
     */
    val wifiIdlePrivilegedScan: Boolean = false,
    /** Scan requests not made, or refused, because the device was idle. Not errors. */
    val wifiIdleSkippedScans: Int = 0,
    /** End of the most recent finished idle period (wall clock), null if none this session. */
    val wifiLastIdleEndMs: Long? = null,
    /** Length of that idle period. */
    val wifiLastIdleDurationMs: Long = 0L,
    /** Whether WiFi scanning was paused during it (false: the privileged path kept scanning). */
    val wifiLastIdlePaused: Boolean = false
)

/** Overall scanning status */
sealed class ScanStatus {
    object Idle : ScanStatus()
    object Starting : ScanStatus()
    object Active : ScanStatus()
    object Stopping : ScanStatus()
    data class Error(val message: String, val recoverable: Boolean = true) : ScanStatus()

    fun toIpcString(): String = when (this) {
        is Idle -> "Idle"
        is Starting -> "Starting"
        is Active -> "Active"
        is Stopping -> "Stopping"
        is Error -> "Error:${this.message}"
    }

    companion object {
        fun fromIpcString(str: String): ScanStatus = when {
            str == "Idle" -> Idle
            str == "Starting" -> Starting
            str == "Active" -> Active
            str == "Stopping" -> Stopping
            str.startsWith("Error:") -> Error(str.removePrefix("Error:"))
            else -> Idle
        }
    }
}

/** Individual subsystem status */
sealed class SubsystemStatus {
    object Idle : SubsystemStatus()
    object Active : SubsystemStatus()
    object Disabled : SubsystemStatus()
    data class Error(val code: Int, val message: String) : SubsystemStatus()
    data class PermissionDenied(val permission: String) : SubsystemStatus()
    /** Working as designed but held back by the system (e.g. WiFi scans in device idle). */
    data class Paused(val reason: String) : SubsystemStatus()

    fun toIpcString(): String = when (this) {
        is Idle -> "Idle"
        is Active -> "Active"
        is Disabled -> "Disabled"
        is Error -> "Error:${this.code}:${this.message}"
        is PermissionDenied -> "PermissionDenied:${this.permission}"
        is Paused -> "Paused:${this.reason}"
    }

    companion object {
        fun fromIpcString(str: String): SubsystemStatus = when {
            str == "Idle" -> Idle
            str == "Active" -> Active
            str == "Disabled" -> Disabled
            str.startsWith("Error:") -> {
                val parts = str.removePrefix("Error:").split(":", limit = 2)
                Error(parts.getOrNull(0)?.toIntOrNull() ?: -1, parts.getOrElse(1) { "Unknown" })
            }
            str.startsWith("PermissionDenied:") -> PermissionDenied(str.removePrefix("PermissionDenied:"))
            str.startsWith("Paused:") -> Paused(str.removePrefix("Paused:"))
            else -> Idle
        }
    }
}

/** Error log entry */
data class ScanError(
    val timestamp: Long = System.currentTimeMillis(),
    val subsystem: String,
    val code: Int,
    val message: String,
    val recoverable: Boolean = true
)

/**
 * The error log without the entries of [subsystem] with one of [codes]: used when the
 * condition they reported is over (a scan succeeded again), so a transient failure does not
 * stay on the Home screen as an issue. Entries of other subsystems and codes are kept.
 */
internal fun List<ScanError>.withoutResolved(subsystem: String, codes: Set<Int>): List<ScanError> =
    filterNot { it.subsystem == subsystem && it.code in codes }

/** Detector health status for monitoring individual detector subsystems */
data class DetectorHealthStatus(
    val name: String,
    val isRunning: Boolean = false,
    val lastSuccessfulScan: Long? = null,
    val consecutiveFailures: Int = 0,
    val lastError: String? = null,
    val lastErrorTime: Long? = null,
    val restartCount: Int = 0,
    val isHealthy: Boolean = true,
    /** When the watchdog last restarted this detector (see DetectorRestartPolicy). */
    val lastRestartTime: Long? = null,
    /** The restart budget ran out and that was already logged (logged once per exhaustion). */
    val restartBudgetExhaustedReported: Boolean = false
) {
    /**
     * [lastError] still stands: no successful scan since it (a success clears the failure
     * streak), or the detector is unhealthy. [lastError] itself is kept after recovery as
     * history for the diagnostics rows; it is not a current error then.
     */
    val hasStandingError: Boolean
        get() = lastError != null && (consecutiveFailures > 0 || !isHealthy)

    companion object {
        const val DETECTOR_ULTRASONIC = "Ultrasonic"
        const val DETECTOR_ROGUE_WIFI = "RogueWiFi"
        const val DETECTOR_RF_SIGNAL = "RfSignal"
        const val DETECTOR_CELLULAR = "Cellular"
        const val DETECTOR_GNSS = "GNSS"
        const val DETECTOR_SATELLITE = "Satellite"
        const val DETECTOR_BLE = "BLE"
        const val DETECTOR_WIFI = "WiFi"
    }
}

/** Callback interface for detectors to report errors and health status */
interface DetectorCallback {
    fun onError(detectorName: String, error: String, recoverable: Boolean = true)
    fun onScanSuccess(detectorName: String)
    fun onDetectorStarted(detectorName: String)
    fun onDetectorStopped(detectorName: String)
}
