package com.flockyou.scanner.probes.passive

import com.flockyou.data.BlePattern
import com.flockyou.data.WifiPattern
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionAddress
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.MatchedPatterns
import com.flockyou.data.model.SignalStrength
import com.flockyou.detection.remoteid.DroneFlightPattern
import com.flockyou.detection.remoteid.RemoteIdSnapshot

/**
 * The pure half of the phone-detection probes (`blue_canary`, `mdt_profiler`, `drone_id`):
 * which stored detections belong to a probe, how one is shown as a hit, and what the probe's
 * state is for a given set of switches. No Android, no database; see
 * `PhoneDetectionMappingTest`. [DetectionRepositoryHitSource] feeds it.
 */
object PhoneDetectionMapping {

    const val BLUE_CANARY = "blue_canary"
    const val MDT_PROFILER = "mdt_profiler"
    const val DRONE_ID = "drone_id"

    /**
     * Device types of the body-camera / holster Bluetooth signatures: body cameras by name
     * (`BleNamePatterns`: Axon Body / Flex, WatchGuard, Motorola V-series, Digital Ally),
     * Axon devices (cameras, Signal holster and vehicle units, Fleet), and Motorola Solutions
     * devices matched by company ID, which may be a camera or a radio (`VendorBleSignatures`).
     */
    val BODY_CAMERA_TYPES: Set<DeviceType> = setOf(
        DeviceType.BODY_CAMERA, DeviceType.AXON_POLICE_TECH, DeviceType.MOTOROLA_POLICE_TECH
    )

    /** The one method `WifiRawFrameReports.probeDetection` stores probe-request matches under. */
    val PROBE_MATCH_METHODS: Set<DetectionMethod> = setOf(DetectionMethod.WIFI_PROBE_REQUEST_MATCH)

    /** Every method a Remote ID drone's row can carry (plain broadcast and flight patterns). */
    val REMOTE_ID_METHODS: Set<DetectionMethod> =
        DetectionMethod.values().filter { DroneFlightPattern.isRemoteIdMethod(it) }.toSet()

    // ---- which detections ----

    /** True when [d] is one of [probeId]'s detections. */
    fun matches(probeId: String, d: Detection): Boolean = when (probeId) {
        BLUE_CANARY -> d.protocol == DetectionProtocol.BLUETOOTH_LE && d.deviceType in BODY_CAMERA_TYPES &&
            d.detectionMethod !in REMOTE_ID_METHODS
        MDT_PROFILER -> d.detectionMethod in PROBE_MATCH_METHODS
        DRONE_ID -> d.detectionMethod in REMOTE_ID_METHODS
        else -> false
    }

    /** [probeId]'s detections among [detections] as hits, newest first, at most [limit]. */
    fun toHits(probeId: String, detections: List<Detection>, limit: Int): List<PassiveProbeHit> =
        detections.asSequence()
            .filter { matches(probeId, it) }
            .sortedByDescending { lastSeen(it) }
            .take(limit)
            .map { toHit(probeId, it) }
            .toList()

    // ---- how a detection is shown ----

    fun toHit(probeId: String, d: Detection): PassiveProbeHit {
        val test = if (d.matchedPatterns?.contains(TEST_MARKER) == true) "[Test data] " else ""
        val (title, detail, identifier) = when (probeId) {
            MDT_PROFILER -> probeMatchText(d)
            DRONE_ID -> droneText(d)
            else -> bodyCameraText(d)
        }
        return PassiveProbeHit(
            probeId = probeId,
            timestampMs = lastSeen(d),
            title = test + title,
            detail = detail,
            identifier = identifier,
            // 0 and the Remote ID floor value are "no measurement"; UNKNOWN is the marker
            rssi = d.rssi.takeIf { d.signalStrength != SignalStrength.UNKNOWN && it != 0 },
            latitude = d.latitude,
            longitude = d.longitude
        )
    }

    private fun bodyCameraText(d: Detection): Triple<String, String, String?> {
        val name = clean(d.deviceName)
        val maker = clean(d.manufacturer)
        val detail = buildString {
            append(d.deviceType.displayName)
            if (maker != null) append(" ($maker)")
            append(". Identified by: ${d.detectionMethod.displayName}. ")
            append(seen(d))
            append(" Threat level ${d.threatLevel.name} (score ${d.threatScore}).")
            if (d.deviceType == DeviceType.MOTOROLA_POLICE_TECH) {
                append(" A Motorola Solutions device may be a radio rather than a camera.")
            }
        }
        return Triple(name ?: d.deviceType.displayName, detail, DetectionAddress.deviceAddressOrNull(d.macAddress))
    }

    private fun probeMatchText(d: Detection): Triple<String, String, String?> {
        val lines = MatchedPatterns.parse(d.matchedPatterns)
            .filter { line -> PROBE_DETAIL_PREFIXES.any { line.startsWith(it) } }
            .mapNotNull { clean(it, MAX_LINE_CHARS) }
        val detail = (lines + seen(d) + "The address of the asking device is not stored.")
            .joinToString("\n")
        // The row key is "probe-for:<kind>", never a device address: no identifier
        return Triple(clean(d.deviceName) ?: "Device looking for a surveillance network", detail, null)
    }

    private fun droneText(d: Detection): Triple<String, String, String?> {
        val snapshot = RemoteIdSnapshot.fromRawData(d.rawData)
        val lines = buildList {
            if (d.detectionMethod != DetectionMethod.DRONE_REMOTE_ID) add(d.detectionMethod.displayName)
            if (snapshot != null) {
                // The first line names the source, which the sheet already says
                addAll(snapshot.describeLines { clean(it).orEmpty() }.drop(1))
            } else {
                addAll(MatchedPatterns.parse(d.matchedPatterns).mapNotNull { clean(it, MAX_LINE_CHARS) })
            }
            add(seen(d))
        }
        val identifier = clean(snapshot?.uasId) ?: DetectionAddress.deviceAddressOrNull(d.macAddress)
        return Triple(clean(d.deviceName) ?: "Drone (Remote ID)", lines.joinToString("\n"), identifier)
    }

    private fun seen(d: Detection): String = if (d.seenCount == 1) "Seen once." else "Seen ${d.seenCount} times."

    private fun lastSeen(d: Detection): Long = maxOf(d.lastSeenTimestamp, d.timestamp)

    /**
     * Names, IDs and descriptions are whatever a transmitter chose to send: control and format
     * characters out, length capped. Null when nothing is left.
     */
    fun clean(text: String?, maxChars: Int = MAX_NAME_CHARS): String? =
        text?.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
            ?.trim()?.take(maxChars)?.takeIf { it.isNotEmpty() }

    // ---- state ----

    /** The switches and capabilities a phone probe's state depends on, as the UI process sees them. */
    data class ScannerInputs(
        /** The scanning service reports it is scanning. */
        val scanning: Boolean,
        val bleEnabled: Boolean,
        val wifiEnabled: Boolean,
        val enabledBlePatterns: Set<BlePattern>,
        val enabledWifiPatterns: Set<WifiPattern>,
        /** This build and system image have monitor-mode capture (`WifiMonitorCapability`). */
        val monitorModeAvailable: Boolean,
        /** The user's "raw frame capture" switch. */
        val monitorModeSwitchedOn: Boolean,
        /** This build supports ESP32 USB sniffer boards at all. */
        val snifferBoardSupported: Boolean,
        /** The sniffer board switch and its WiFi switch are both on (not: a board is plugged in). */
        val snifferBoardWifiSwitchedOn: Boolean,
        val sdkInt: Int
    )

    fun status(probeId: String, s: ScannerInputs): PhoneSourceStatus = when (probeId) {
        BLUE_CANARY -> when {
            !s.scanning -> PhoneSourceStatus.ScannerOff(SCANNING_OFF)
            !s.bleEnabled -> PhoneSourceStatus.ScannerOff(BLE_OFF)
            else -> PhoneSourceStatus.ScannerOn
        }
        MDT_PROFILER -> probeMatchStatus(s)
        DRONE_ID -> {
            val overBle = s.bleEnabled && BlePattern.DRONE_REMOTE_ID in s.enabledBlePatterns
            // Beacon elements are readable from Android 11 (RemoteIdScanHooks.processRemoteIdWifi)
            val overWifi = s.wifiEnabled && (
                (s.sdkInt >= WIFI_BEACON_MIN_SDK && WifiPattern.DRONE_REMOTE_ID in s.enabledWifiPatterns) ||
                    WifiPattern.DRONE_REMOTE_ID_NAN in s.enabledWifiPatterns
                )
            when {
                !s.scanning -> PhoneSourceStatus.ScannerOff(SCANNING_OFF)
                !overBle && !overWifi -> PhoneSourceStatus.ScannerOff(REMOTE_ID_OFF)
                else -> PhoneSourceStatus.ScannerOn
            }
        }
        else -> PhoneSourceStatus.Unavailable(UNKNOWN_PROBE)
    }

    private fun probeMatchStatus(s: ScannerInputs): PhoneSourceStatus {
        val monitorOn = s.monitorModeAvailable && s.monitorModeSwitchedOn
        val boardOn = s.snifferBoardSupported && s.snifferBoardWifiSwitchedOn
        return when {
            // Nothing in this build can ever deliver a probe request
            !s.monitorModeAvailable && !s.snifferBoardSupported -> PhoneSourceStatus.Unavailable(NO_RAW_FRAMES_IN_BUILD)
            !s.scanning -> PhoneSourceStatus.ScannerOff(SCANNING_OFF)
            !s.wifiEnabled -> PhoneSourceStatus.ScannerOff(WIFI_OFF)
            WifiPattern.PROBE_REQUEST_MATCH !in s.enabledWifiPatterns -> PhoneSourceStatus.ScannerOff(PROBE_PATTERN_OFF)
            monitorOn || boardOn -> PhoneSourceStatus.ScannerOn
            s.monitorModeAvailable -> PhoneSourceStatus.ScannerOff(RAW_CAPTURE_OFF)
            else -> PhoneSourceStatus.ScannerOff(NEEDS_SNIFFER_BOARD)
        }
    }

    const val WIFI_BEACON_MIN_SDK = 30

    const val SCANNING_OFF = "The phone's scanner is off. Start scanning on the main screen."
    const val BLE_OFF = "Bluetooth scanning is switched off in the scan settings."
    const val WIFI_OFF = "WiFi scanning is switched off in the scan settings."
    const val REMOTE_ID_OFF = "Remote ID reception is off: Bluetooth or WiFi scanning and its " +
        "\"Drone Remote ID\" detection must be switched on."
    const val PROBE_PATTERN_OFF = "The WiFi detection \"Devices Looking for Surveillance Networks\" is switched off."
    const val NO_RAW_FRAMES_IN_BUILD = "This build cannot capture WiFi probe requests: it has neither " +
        "monitor-mode capture nor USB sniffer board support."
    const val RAW_CAPTURE_OFF = "Raw frame capture is switched off. Switch on monitor-mode capture in the " +
        "WiFi detection settings, or enable a USB sniffer board."
    const val NEEDS_SNIFFER_BOARD = "This phone cannot capture probe requests by itself (no monitor-mode " +
        "capture on this system image). Plug in an ESP32 USB sniffer board and switch it on, with WiFi, " +
        "in the sniffer settings."
    const val UNKNOWN_PROBE = "Not a phone-detection probe."

    const val MAX_NAME_CHARS = 64
    const val MAX_LINE_CHARS = 200

    /** Written into `matchedPatterns` by test mode and capture replay. */
    private const val TEST_MARKER = "[TEST_MODE"

    /** The lines of `WifiRawFrameReports.probeDetection` worth showing in a hit. */
    private val PROBE_DETAIL_PREFIXES = listOf("Network names asked for:", "Signature:", "Devices asking")
}
