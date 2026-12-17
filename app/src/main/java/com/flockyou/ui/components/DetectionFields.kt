package com.flockyou.ui.components

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionAddress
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
// The macAddress column is labelled by what it holds (see DetectionAddress): a hardware
// address is a "MAC address", a raw-frame / sniffer-board row key is a "Source key", an
// internal UUID is an "Internal id" (advanced mode only), anything else an "Identifier".

/** One labelled value of a detection. [primary] fields identify the device and fit a compact card. */
data class DetectionField(
    val label: String,
    val value: String,
    val monospace: Boolean = false,
    val primary: Boolean = true
)

private val UUID_SHAPE = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
private val CELL_ID_PREFIX = Regex("^Cell(?: ID)?:\\s*", RegexOption.IGNORE_CASE)

/** Label of the macAddress column for a hardware address. DetectionDetailRoute finds the OUI target by it. */
const val LABEL_MAC_ADDRESS = "MAC address"

/** Label of the macAddress column for a raw-frame / sniffer-board row key (DetectionAddress.isSyntheticKey). */
const val LABEL_SOURCE_KEY = "Source key"

/** Label of the macAddress column for a surveillance-aircraft row (DetectionAddress.AIRCRAFT_ROW_PREFIX). */
const val LABEL_AIRCRAFT_ADDRESS = "Aircraft address (ICAO)"

/** Label of the macAddress column for an internal UUID (cellular anomaly id); advanced mode only. */
const val LABEL_INTERNAL_ID = "Internal id"

/** Label of the macAddress column for any other value (Remote ID peer token, ...). */
const val LABEL_IDENTIFIER = "Identifier"

/** True when [value] is an internal UUID (the cellular anomaly id), not an address. */
fun isInternalId(value: String?): Boolean = value != null && UUID_SHAPE.matches(value.trim())

/**
 * The label for a value of the macAddress column, regardless of protocol: [LABEL_MAC_ADDRESS],
 * [LABEL_SOURCE_KEY], [LABEL_INTERNAL_ID] or [LABEL_IDENTIFIER]. Null for a blank / placeholder value.
 * Callers that hide internal ids in simple mode check for [LABEL_INTERNAL_ID].
 */
fun detectionAddressLabel(value: String?): String? {
    val v = value.meaningful() ?: return null
    return when {
        DetectionAddress.aircraftIcaoOrNull(v) != null -> LABEL_AIRCRAFT_ADDRESS
        DetectionAddress.isSyntheticKey(v) -> LABEL_SOURCE_KEY
        isInternalId(v) -> LABEL_INTERNAL_ID
        DetectionAddress.isDeviceAddress(v) -> LABEL_MAC_ADDRESS
        else -> LABEL_IDENTIFIER
    }
}

/**
 * A macAddress value as one line of text that carries its label when it is not a hardware address:
 * the address itself, "Source key <key>", "Identifier <value>", or "Internal id <uuid>" when
 * [includeInternal] (advanced mode); null for a blank value or a hidden internal id.
 */
fun detectionAddressText(value: String?, includeInternal: Boolean = false): String? {
    val v = value.meaningful() ?: return null
    return when (detectionAddressLabel(v)) {
        LABEL_MAC_ADDRESS -> v
        LABEL_INTERNAL_ID -> if (includeInternal) "$LABEL_INTERNAL_ID $v" else null
        else -> "${detectionAddressLabel(v)} $v"
    }
}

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
 *
 * @param includeInternal also list an internal UUID in the macAddress column as "Internal id"
 *   (non-primary); advanced-mode callers pass true. Off by default: the UUID means nothing to a user.
 */
fun detectionIdentityFields(detection: Detection, includeInternal: Boolean = false): List<DetectionField> = buildList {
    val protocol = detection.protocol
    val mac = detection.macAddress.meaningful()
    val ssid = detection.ssid.meaningful()
    val name = detection.deviceName.meaningful()
    val manufacturer = detection.manufacturer.meaningful()
    val firmware = detection.firmwareVersion.meaningful()

    when {
        mac == null -> Unit
        UUID_SHAPE.matches(mac) ->
            if (includeInternal) add(DetectionField(LABEL_INTERNAL_ID, mac, monospace = true, primary = false))
        // Aircraft row key: the aircraft's own address, shown without the prefix
        DetectionAddress.aircraftIcaoOrNull(mac) != null ->
            add(DetectionField(LABEL_AIRCRAFT_ADDRESS, DetectionAddress.aircraftIcaoOrNull(mac)!!, monospace = true))
        // Raw-frame / sniffer-board row key: never an address, so never offered to the OUI lookup
        DetectionAddress.isSyntheticKey(mac) -> add(DetectionField(LABEL_SOURCE_KEY, mac, monospace = true))
        DetectionAddress.isDeviceAddress(mac) && protocol.hasMacAddress() ->
            add(DetectionField(LABEL_MAC_ADDRESS, mac, monospace = true))
        else -> add(DetectionField(LABEL_IDENTIFIER, mac, monospace = true))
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
            // Newer rows keep the network name in the raw record, not the SSID column
            (ssid ?: com.flockyou.detection.handler.SatelliteDetectionHandler.storedNetworkName(detection).meaningful())
                ?.let { add(DetectionField("Network", humanizeConstants(it))) }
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
 * A raw-frame / sniffer-board row key reads "Source key <key>" so it is never taken for a MAC.
 */
fun detectionIdentifierLine(detection: Detection): String {
    val mac = detection.macAddress.meaningful()?.takeUnless { UUID_SHAPE.matches(it) }
        ?.let { if (DetectionAddress.isSyntheticKey(it)) "$LABEL_SOURCE_KEY $it" else it }
    val ssid = detection.ssid.meaningful()
    val name = detection.deviceName.meaningful()
    val manufacturer = detection.manufacturer.meaningful()
    val fallback = detection.detectionMethod.displayName
    return when (detection.protocol) {
        DetectionProtocol.CELLULAR ->
            detection.cellId()?.let { "Cell ID $it" }
                ?: manufacturer?.takeUnless { CELL_ID_PREFIX.containsMatchIn(it) }
                ?: fallback
        DetectionProtocol.SATELLITE ->
            (ssid ?: com.flockyou.detection.handler.SatelliteDetectionHandler.storedNetworkName(detection).meaningful())
                ?.let(::humanizeConstants) ?: manufacturer ?: fallback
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
