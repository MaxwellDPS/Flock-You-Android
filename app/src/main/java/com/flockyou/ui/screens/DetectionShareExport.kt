package com.flockyou.ui.screens

import android.content.Context
import com.flockyou.data.model.Detection
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.detectionIdentityFields
import com.flockyou.ui.components.signalReading
import com.google.gson.GsonBuilder
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import java.util.Locale

/** Human-readable timestamp used in the share text. */
internal const val SHARE_TIME_PATTERN = "MMM dd, yyyy HH:mm:ss"

/** ISO-8601 timestamp (with numeric zone offset) used in the JSON export. */
internal const val EXPORT_TIME_PATTERN = "yyyy-MM-dd'T'HH:mm:ss.SSSZ"

private fun shareTime(millis: Long): String = UiTimeFormat.format(millis, SHARE_TIME_PATTERN)

private fun exportTime(millis: Long): String = UiTimeFormat.format(millis, EXPORT_TIME_PATTERN, Locale.US)

/**
 * Build a shareable text summary of a detection: device, threat, signal, times, identity fields, location,
 * the user's note and whether the user confirmed it as a threat.
 */
internal fun buildDetectionShareText(detection: Detection, context: Context): String = buildString {
    appendLine(context.getString(com.flockyou.R.string.share_detection_alert_title))
    appendLine("=".repeat(30))
    appendLine()
    appendLine("Device: ${detection.deviceType.displayName}")
    appendLine("Threat Level: ${detection.threatLevel.displayName}")
    appendLine("Protocol: ${detection.protocol.displayName}")
    appendLine("Detection Method: ${detection.detectionMethod.displayName}")
    appendLine()
    appendLine("Signal: ${detection.signalReading().label}")
    appendLine("First Seen: ${shareTime(detection.timestamp)}")
    if (detection.seenCount > 1) {
        appendLine("Times Seen: ${detection.seenCount}")
        appendLine("Last Seen: ${shareTime(detection.lastSeenTimestamp)}")
    }
    appendLine()
    detectionIdentityFields(detection).forEach { field -> appendLine("${field.label}: ${field.value}") }
    if (detection.latitude != null && detection.longitude != null) {
        appendLine()
        appendLine("Location: ${detection.latitude}, ${detection.longitude}")
    }
    appendLine()
    appendLine("Confirmed threat: ${if (detection.confirmedThreat) "Yes (confirmed by user)" else "No"}")
    detection.userNote?.let {
        appendLine()
        appendLine("Note: $it")
    }
    appendLine()
    appendLine(context.getString(com.flockyou.R.string.share_detection_signature))
}

/** Adds [value] under [key]: strings, numbers and booleans as JSON primitives, null as JSON `null`. */
private fun JsonObject.putValue(key: String, value: Any?) {
    when (value) {
        null -> add(key, JsonNull.INSTANCE)
        is String -> addProperty(key, value)
        is Number -> addProperty(key, value)
        is Boolean -> addProperty(key, value)
        else -> addProperty(key, value.toString())
    }
}

/**
 * Build a JSON export of a detection that contains every [Detection] column (manifest 3h).
 *
 * - Every column is written under its own property name, null columns as JSON `null` (never dropped).
 * - Timestamps are written as ISO-8601 strings under the column name, plus the raw epoch milliseconds under
 *   `<column>Millis`.
 * - Non-finite floating point values are written as `null`.
 * - Built with Gson's tree model, so attacker-controlled strings (SSID, BLE name) are escaped properly.
 */
internal fun buildDetectionExportJson(detection: Detection): String {
    val json = JsonObject()
    fun put(key: String, value: Any?) = json.putValue(key, value)

    put("id", detection.id)
    put("timestamp", exportTime(detection.timestamp))
    put("timestampMillis", detection.timestamp)
    put("lastSeenTimestamp", exportTime(detection.lastSeenTimestamp))
    put("lastSeenTimestampMillis", detection.lastSeenTimestamp)
    put("protocol", detection.protocol.name)
    put("detectionMethod", detection.detectionMethod.name)
    put("deviceType", detection.deviceType.name)
    put("deviceTypeDisplayName", detection.deviceType.displayName)
    put("deviceName", detection.deviceName)
    // The macAddress column is not always an address (DetectionAddress): a hardware address is
    // written as macAddress, a raw-frame / sniffer-board row key as sourceKey, anything else
    // (anomaly UUID, peer token) as identifier. All three are always present, null when unused.
    val address = com.flockyou.export.ExportAddressColumns.of(detection.macAddress)
    put("macAddress", address.mac)
    put("sourceKey", address.sourceKey)
    put("identifier", address.identifier)
    put("ssid", detection.ssid)
    put("rssi", detection.rssi)
    put("signalStrength", detection.signalStrength.name)
    put("latitude", detection.latitude?.takeIf { it.isFinite() })
    put("longitude", detection.longitude?.takeIf { it.isFinite() })
    put("threatLevel", detection.threatLevel.name)
    put("threatScore", detection.threatScore)
    put("manufacturer", detection.manufacturer)
    put("firmwareVersion", detection.firmwareVersion)
    put("serviceUuids", detection.serviceUuids)
    put("matchedPatterns", detection.matchedPatterns)
    put("rawData", detection.rawData)
    put("isActive", detection.isActive)
    put("seenCount", detection.seenCount)
    put("detectionSource", detection.detectionSource.name)
    put("fpScore", detection.fpScore?.takeIf { it.isFinite() }?.toDouble())
    put("fpReason", detection.fpReason)
    put("fpCategory", detection.fpCategory)
    put("analyzedAt", detection.analyzedAt?.let(::exportTime))
    put("analyzedAtMillis", detection.analyzedAt)
    put("llmAnalyzed", detection.llmAnalyzed)
    put("userNote", detection.userNote)
    put("confirmedThreat", detection.confirmedThreat)
    // Added with schema 18; null on rows stored before it
    put("levelAssessedAt", detection.levelAssessedAt?.let(::exportTime))
    put("levelAssessedAtMillis", detection.levelAssessedAt)
    put("firstLatitude", detection.firstLatitude?.takeIf { it.isFinite() })
    put("firstLongitude", detection.firstLongitude?.takeIf { it.isFinite() })
    put("analysisText", detection.analysisText)
    put("fpBasisRssi", detection.fpBasisRssi)
    put("deviceKey", detection.deviceKey)
    put("previousAddresses", detection.previousAddresses)
    put("exportedAt", exportTime(System.currentTimeMillis()))

    return GsonBuilder()
        .setPrettyPrinting()
        .serializeNulls()
        .disableHtmlEscaping()
        .create()
        .toJson(json)
}
