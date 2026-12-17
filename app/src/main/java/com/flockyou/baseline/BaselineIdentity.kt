package com.flockyou.baseline

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.repository.DetectionUpsertPolicy
import com.flockyou.data.repository.OwnDeviceMatcher
import java.security.MessageDigest
import kotlin.math.roundToInt

/**
 * Stable identity of the device behind a detection, for place baselines. Pure.
 *
 * The rules are deliberately narrower than detection deduplication: an identity that many
 * devices share ("an AirTag", "a device with this SSID") would let a stranger's device inherit
 * the baseline of a neighbour's, so such detections get no identity and are never baseline.
 *
 *  - WiFi: the BSSID. Never the SSID alone (the transmitter chooses it).
 *  - Bluetooth LE: the MAC when it is a real (not locally administered) address. For rotating
 *    addresses, the name-based id from [OwnDeviceMatcher.bleStableId], which exists only when
 *    the device advertises a name. Tracker types never get the name-based id: a tracker's
 *    name is chosen by whoever planted it.
 *  - Ultrasonic: the detection method and the carrier frequency rounded to 100 Hz.
 *  - Cellular, GNSS, satellite, RF anomalies: no identity (their detections are keyed on a
 *    one-off anomaly id). Cell towers are learned separately from the serving cell, for
 *    display only.
 *
 * Keys are SHA-256 prefixes, so the baseline store holds no raw MAC addresses.
 */
object BaselineIdentity {

    data class Identity(
        val kind: IdentityKind,
        val keys: List<String>,
        val label: String
    )

    private val MAC_REGEX = Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$")
    private val FREQUENCY_REGEX = Regex("^(\\d{4,6})\\s*Hz$", RegexOption.IGNORE_CASE)

    val trackerTypes: Set<DeviceType> = setOf(
        DeviceType.AIRTAG,
        DeviceType.APPLE_FIND_MY_DEVICE,
        DeviceType.TILE_TRACKER,
        DeviceType.SAMSUNG_SMARTTAG,
        DeviceType.GENERIC_BLE_TRACKER,
        DeviceType.TRACKING_DEVICE
    )

    fun isTracker(detection: Detection): Boolean = detection.deviceType in trackerTypes

    /** A real MAC address, normalised; null for anomaly ids and other values kept in that column. */
    fun validMac(mac: String?): String? =
        OwnDeviceMatcher.normalizeMac(mac)?.takeIf { MAC_REGEX.matches(it) }

    fun of(detection: Detection): Identity? {
        if (DetectionUpsertPolicy.isTestMode(detection)) return null
        val mac = validMac(detection.macAddress)
        return when (detection.protocol) {
            DetectionProtocol.WIFI -> mac?.let {
                Identity(IdentityKind.WIFI, listOf(key("W", it)), labelOf(detection))
            }
            DetectionProtocol.BLUETOOTH_LE -> {
                val keys = buildList {
                    val randomized = mac != null && OwnDeviceMatcher.isRandomizedMac(mac)
                    if (mac != null && !randomized) add(key("B", mac))
                    if ((mac == null || randomized) && !isTracker(detection)) {
                        OwnDeviceMatcher.bleStableId(detection)?.let { add(key("S", it)) }
                    }
                }
                if (keys.isEmpty()) null else Identity(IdentityKind.BLE, keys, labelOf(detection))
            }
            DetectionProtocol.AUDIO -> {
                val hz = detection.ssid?.trim()?.let { FREQUENCY_REGEX.find(it) }
                    ?.groupValues?.get(1)?.toIntOrNull() ?: return null
                val bucket = (hz / 100.0).roundToInt() * 100
                Identity(
                    IdentityKind.ULTRASONIC,
                    listOf(key("U", "${detection.detectionMethod.name}|$bucket")),
                    "Ultrasonic ${"%.1f".format(java.util.Locale.US, bucket / 1000.0)} kHz " +
                        "(${detection.detectionMethod.displayName})"
                )
            }
            else -> null
        }
    }

    /** Identity of a serving cell, or null when the cell is not fully identified. */
    fun ofCell(mcc: String?, mnc: String?, area: Int?, cellId: String?, description: String?): Identity? {
        if (mcc.isNullOrBlank() || mnc.isNullOrBlank() || cellId.isNullOrBlank()) return null
        if (cellId == "0" || cellId.equals("unknown", ignoreCase = true)) return null
        val label = buildString {
            append("Cell ").append(cellId)
            if (!description.isNullOrBlank()) append(" (").append(description.trim()).append(')')
        }
        return Identity(IdentityKind.CELL, listOf(key("C", "$mcc|$mnc|${area ?: -1}|$cellId")), label)
    }

    private fun labelOf(detection: Detection): String =
        detection.ssid?.takeIf { it.isNotBlank() }
            ?: detection.deviceName?.takeIf { it.isNotBlank() }
            ?: detection.deviceType.displayName

    internal fun key(prefix: String, raw: String): String = "$prefix:${hash(raw)}"

    /** First 8 bytes of SHA-256, hex. */
    internal fun hash(raw: String): String =
        MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            .take(8).joinToString("") { "%02x".format(it) }
}
