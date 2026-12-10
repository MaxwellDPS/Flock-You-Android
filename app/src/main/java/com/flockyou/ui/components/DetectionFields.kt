package com.flockyou.ui.components

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.util.CopyText

// Which identity fields a detection has, and what they are called, depends on the protocol.
// The Detection row has one set of generic columns (macAddress, ssid, manufacturer,
// firmwareVersion, deviceName) and the non-WiFi/BLE producers reuse them:
//   - cellular: manufacturer = "Cell: <cell id>", macAddress = the anomaly's internal UUID
//   - satellite: ssid = network / connection type, manufacturer = provider
// So the labels are chosen here, values that say nothing ("Unknown", "?", blank) are left
// out, and an internal UUID is never shown as a MAC address.

/** One labelled value of a detection. [primary] fields identify the device and fit a compact card. */
data class DetectionField(
    val label: String,
    val value: String,
    val monospace: Boolean = false,
    val primary: Boolean = true
)

private val MAC_SHAPE = Regex("^([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}$")
private val UUID_SHAPE = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
private val CELL_ID_PREFIX = Regex("^Cell(?: ID)?:\\s*", RegexOption.IGNORE_CASE)

/** Protocols whose detections describe a radio device that has a hardware address. */
private fun DetectionProtocol.hasMacAddress(): Boolean =
    this != DetectionProtocol.CELLULAR && this != DetectionProtocol.SATELLITE &&
        this != DetectionProtocol.GNSS && this != DetectionProtocol.AUDIO

private fun String?.meaningful(): String? = this?.trim()?.takeUnless { CopyText.isPlaceholder(it) }

/** The cell identity of a cellular detection, wherever the producer put it; null when not known. */
fun Detection.cellId(): String? {
    if (protocol != DetectionProtocol.CELLULAR) return null
    val candidates = listOfNotNull(manufacturer, firmwareVersion)
    return candidates.firstOrNull { CELL_ID_PREFIX.containsMatchIn(it) }
        ?.replace(CELL_ID_PREFIX, "")
        .meaningful()
}

/**
 * The identity fields of [detection] with labels that fit its protocol, empty values left out.
 * Used by the expanded history card (primary fields) and the detail sheet (all fields).
 */
fun detectionIdentityFields(detection: Detection): List<DetectionField> = buildList {
    val protocol = detection.protocol
    val mac = detection.macAddress.meaningful()
    val ssid = detection.ssid.meaningful()
    val name = detection.deviceName.meaningful()
    val manufacturer = detection.manufacturer.meaningful()
    val firmware = detection.firmwareVersion.meaningful()

    when {
        mac == null || UUID_SHAPE.matches(mac) -> Unit // nothing, or an internal id
        MAC_SHAPE.matches(mac) && protocol.hasMacAddress() -> add(DetectionField("MAC address", mac, monospace = true))
        else -> add(DetectionField("Identifier", mac, monospace = true))
    }

    when (protocol) {
        DetectionProtocol.CELLULAR -> {
            detection.cellId()?.let { add(DetectionField("Cell ID", it, monospace = true)) }
            ssid?.let { add(DetectionField("Network", it)) }
            manufacturer?.takeUnless { CELL_ID_PREFIX.containsMatchIn(it) }
                ?.let { add(DetectionField("Reported by", it, primary = false)) }
            firmware?.takeUnless { CELL_ID_PREFIX.containsMatchIn(it) }
                ?.let { add(DetectionField("Cell info", it, primary = false)) }
            name?.let { add(DetectionField("Event", it, primary = false)) }
        }
        DetectionProtocol.SATELLITE -> {
            ssid?.let { add(DetectionField("Network", humanizeConstants(it))) }
            manufacturer?.let { add(DetectionField("Provider", it)) }
            name?.let { add(DetectionField("Event", it, primary = false)) }
        }
        DetectionProtocol.WIFI -> {
            ssid?.let { add(DetectionField("SSID", it, monospace = true)) }
            name?.takeUnless { it == ssid }?.let { add(DetectionField("Name", it, primary = false)) }
            manufacturer?.let { add(DetectionField("Manufacturer", it, primary = false)) }
            firmware?.let { add(DetectionField("Firmware", it, primary = false)) }
        }
        DetectionProtocol.BLUETOOTH_LE -> {
            (name ?: ssid)?.let { add(DetectionField("Name", it)) }
            manufacturer?.let { add(DetectionField("Manufacturer", it, primary = false)) }
            firmware?.let { add(DetectionField("Firmware", it, primary = false)) }
        }
        else -> {
            ssid?.let { add(DetectionField("Name", it)) }
            name?.takeUnless { it == ssid }?.let { add(DetectionField("Event", it, primary = false)) }
            manufacturer?.let { add(DetectionField("Manufacturer", it, primary = false)) }
            firmware?.let { add(DetectionField("Firmware", it, primary = false)) }
        }
    }
}

/**
 * The one-line identifier under a row's title. Always says something real: an address, a
 * name, a cell identity, or failing all of those how the detection was made. Never "?" or "Unknown".
 */
fun detectionIdentifierLine(detection: Detection): String {
    val mac = detection.macAddress.meaningful()?.takeUnless { UUID_SHAPE.matches(it) }
    val ssid = detection.ssid.meaningful()
    val name = detection.deviceName.meaningful()
    val manufacturer = detection.manufacturer.meaningful()
    val fallback = detection.detectionMethod.displayName
    return when (detection.protocol) {
        DetectionProtocol.CELLULAR ->
            detection.cellId()?.let { "Cell ID $it" }
                ?: manufacturer?.takeUnless { CELL_ID_PREFIX.containsMatchIn(it) }
                ?: fallback
        DetectionProtocol.SATELLITE -> ssid?.let(::humanizeConstants) ?: manufacturer ?: fallback
        DetectionProtocol.WIFI -> mac ?: ssid ?: fallback
        DetectionProtocol.BLUETOOTH_LE -> mac ?: name ?: fallback
        else -> mac ?: ssid ?: manufacturer ?: fallback
    }
}

/**
 * Where the scan data came from, or null when the detection does not say. The native BLE,
 * WiFi, cellular, GNSS and audio paths do not set `detectionSource`, so the column holds its
 * default (UNKNOWN) for them; a line reading "Unknown Source" on every row tells nobody anything.
 */
fun detectionSourceLabel(detection: Detection): String? =
    detection.detectionSource.takeUnless { it == DetectionSource.UNKNOWN }?.displayName
