package com.flockyou.export

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionAddress
import java.text.SimpleDateFormat
import java.util.Date

/**
 * Splits the `macAddress` column of a detection for export (see [DetectionAddress]): a hardware
 * address goes to [mac], a raw-frame / sniffer-board row key to [sourceKey], and anything else
 * (cellular anomaly UUID, WiFi Aware peer token) to [identifier]. Exactly one is set for a
 * non-blank value, so nothing is dropped and nothing that is not an address is called a MAC.
 */
internal data class ExportAddressColumns(val mac: String?, val sourceKey: String?, val identifier: String?) {
    companion object {
        fun of(value: String?): ExportAddressColumns {
            val v = value?.takeIf { it.isNotBlank() } ?: return ExportAddressColumns(null, null, null)
            DetectionAddress.deviceAddressOrNull(v)?.let { return ExportAddressColumns(it, null, null) }
            return if (DetectionAddress.isSyntheticKey(v)) ExportAddressColumns(null, v, null)
            else ExportAddressColumns(null, null, v)
        }
    }
}

/** Flat record of one detection; the macAddress column is split by [ExportAddressColumns]. */
internal data class ExportDetectionRecord(
    val id: String,
    val timestamp: Long,
    val lastSeenTimestamp: Long,
    val deviceType: String,
    val threatLevel: String,
    val protocol: String,
    val detectionMethod: String,
    val rssi: Int,
    val signalStrength: String,
    /** Only a hardware address (see [ExportAddressColumns]). */
    val macAddress: String?,
    val ssid: String?,
    val deviceName: String?,
    val manufacturer: String?,
    val latitude: Double?,
    val longitude: Double?,
    val seenCount: Int,
    val isActive: Boolean,
    /** Row key of a raw-frame / sniffer-board finding (DetectionAddress.isSyntheticKey). */
    val sourceKey: String? = null,
    /** Any other non-address value of the macAddress column (anomaly UUID, peer token). */
    val identifier: String? = null
)

internal fun Detection.toExportDetectionRecord(): ExportDetectionRecord {
    val address = ExportAddressColumns.of(macAddress)
    return ExportDetectionRecord(
        id = id,
        timestamp = timestamp,
        lastSeenTimestamp = lastSeenTimestamp,
        deviceType = deviceType.name,
        threatLevel = threatLevel.name,
        protocol = protocol.name,
        detectionMethod = detectionMethod.name,
        rssi = rssi,
        signalStrength = signalStrength.name,
        macAddress = address.mac,
        ssid = ssid,
        deviceName = deviceName,
        manufacturer = manufacturer,
        latitude = latitude,
        longitude = longitude,
        seenCount = seenCount,
        isActive = isActive,
        sourceKey = address.sourceKey,
        identifier = address.identifier
    )
}

/** CSV header. New columns are appended at the end so existing consumers keep their column order. */
internal const val DETECTIONS_CSV_HEADER = "ID,Timestamp,Device Type,Threat Level,Protocol,Detection Method," +
    "RSSI,Signal Strength,MAC Address,SSID,Device Name,Manufacturer," +
    "Latitude,Longitude,Seen Count,Is Active,Last Seen,source_key,identifier"

/**
 * CSV of detections, one line each. "MAC Address" holds only hardware addresses; a synthetic row
 * key goes to `source_key` and any other identifier to `identifier`. Pure.
 */
internal fun buildDetectionsCsv(detections: List<Detection>, dateFormat: SimpleDateFormat): String {
    // Always quoted, spreadsheet formulas neutralised (shared with the other export writers)
    fun esc(value: String?): String = ExportEscaping.csvQuoted(value ?: "")
    val sb = StringBuilder()
    sb.appendLine(DETECTIONS_CSV_HEADER)
    detections.forEach { d ->
        val address = ExportAddressColumns.of(d.macAddress)
        sb.appendLine(listOf(
            d.id,
            dateFormat.format(Date(d.timestamp)),
            d.deviceType.name,
            d.threatLevel.name,
            d.protocol.name,
            d.detectionMethod.name,
            d.rssi,
            d.signalStrength.name,
            esc(address.mac),
            esc(d.ssid),
            esc(d.deviceName),
            esc(d.manufacturer),
            d.latitude?.toString() ?: "",
            d.longitude?.toString() ?: "",
            d.seenCount,
            d.isActive,
            dateFormat.format(Date(d.lastSeenTimestamp)),
            esc(address.sourceKey),
            esc(address.identifier)
        ).joinToString(","))
    }
    return sb.toString()
}
