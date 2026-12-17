package com.flockyou.data.model

/**
 * What the `macAddress` column of a detection holds. It is the row's identity, and for a
 * radio device that is its hardware address, but several producers have no device address
 * and store a key of their own there so re-sightings find the row:
 *
 *  - raw-frame findings (service/WifiRawFrameReports.kt): [FLOOD_ROW_PREFIX] + frequency,
 *    [PROBE_ROW_PREFIX] + signature;
 *  - RF interference measured by a USB sniffer board (service/EspSnifferSubsystem.kt):
 *    [BOARD_RF_ROW_PREFIX] + frequency;
 *  - cellular anomalies: the anomaly's internal UUID;
 *  - ultrasonic findings (service/UltrasonicDetectorAnalysis.kt): [ULTRASONIC_ROW_PREFIX] + the
 *    fingerprint of a coded signal, a carrier's frequency bucket, or the jammer finding;
 *  - satellite findings (detection/handler/SatelliteDetectionHandler.kt): [SATELLITE_ROW_PREFIX] +
 *    anomaly type + connection episode;
 *  - WiFi Aware Remote ID: a per-session peer token;
 *  - surveillance aircraft (adsb/detect/): [AIRCRAFT_ROW_PREFIX] + the six-hex-digit ICAO address.
 *
 * Anything that presents the column as an address (an export column, the automation
 * broadcast, an OUI lookup, own-device matching, a "MAC address" label or copy action) asks
 * here first.
 */
object DetectionAddress {

    /** RTS/CTS flood on one channel: the frames' own addresses are forged. */
    const val FLOOD_ROW_PREFIX = "rts-cts-flood:"

    /** Devices asking for networks of one surveillance signature: the asking device's address is not stored. */
    const val PROBE_ROW_PREFIX = "probe-for:"

    /** Held carrier or band-wide interference measured by a sniffer board: there is no device address. */
    const val BOARD_RF_ROW_PREFIX = "esp-rf-"

    /** Ultrasonic findings: a sound has no device address. */
    const val ULTRASONIC_ROW_PREFIX = "ultrasonic:"

    /** Satellite findings: one row per anomaly type per satellite connection, no device address. */
    const val SATELLITE_ROW_PREFIX = "satellite:"

    /** Surveillance aircraft: one row per aircraft, keyed by its 24-bit ICAO address. */
    const val AIRCRAFT_ROW_PREFIX = "aircraft:"

    /** The aircraft address of an aircraft row key, upper case; null for any other value. */
    fun aircraftIcaoOrNull(value: String?): String? =
        value?.takeIf { it.startsWith(AIRCRAFT_ROW_PREFIX, ignoreCase = true) }
            ?.substring(AIRCRAFT_ROW_PREFIX.length)?.uppercase()

    private val MAC_SHAPE = Regex("^[0-9A-Fa-f]{2}([:-][0-9A-Fa-f]{2}){5}$")

    /** True when [value] has the form of a hardware address (six octets, ":" or "-" separated). */
    fun isDeviceAddress(value: String?): Boolean = value != null && MAC_SHAPE.matches(value.trim())

    /** [value] when it is a hardware address, else null. */
    fun deviceAddressOrNull(value: String?): String? = value?.trim()?.takeIf { MAC_SHAPE.matches(it) }

    /** True for the row keys of the raw-frame and sniffer-board findings, in any letter case. */
    fun isSyntheticKey(value: String?): Boolean =
        value != null && (value.startsWith(FLOOD_ROW_PREFIX, ignoreCase = true) ||
            value.startsWith(PROBE_ROW_PREFIX, ignoreCase = true) ||
            value.startsWith(BOARD_RF_ROW_PREFIX, ignoreCase = true) ||
            value.startsWith(ULTRASONIC_ROW_PREFIX, ignoreCase = true) ||
            value.startsWith(SATELLITE_ROW_PREFIX, ignoreCase = true) ||
            value.startsWith(AIRCRAFT_ROW_PREFIX, ignoreCase = true))
}
