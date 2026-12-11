package com.flockyou.export.evidence

import com.flockyou.data.model.Detection
import com.flockyou.export.ExportEscaping
import com.flockyou.export.ExportEscaping.csvQuoted
import com.flockyou.export.LocationPrecision
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject

/** Facts about the app and phone that produced a bundle, so a reader can judge what it could see. */
data class EvidenceMetadata(
    val appName: String,
    val appVersion: String,
    val appVersionCode: Int,
    val buildMode: String,
    val privilegeMode: String,
    /** Capability name to whether this install has it (e.g. real MAC addresses, continuous BLE scan). */
    val capabilities: Map<String, Boolean>,
    val enabledFeatures: List<String>,
    val deviceManufacturer: String,
    val deviceModel: String,
    val androidRelease: String,
    val androidSdk: Int,
    val createdAtMs: Long,
    val selectionDescription: String,
    val locationPrecision: LocationPrecision,
    val userNotesIncluded: Boolean,
    val ephemeralMode: Boolean,
    val caseNote: String?
)

/**
 * Produces the members of an evidence bundle from already-redacted detections. Pure Kotlin.
 * JSON is built field by field rather than by reflection so the file format does not depend on
 * class or field names surviving R8.
 */
object EvidenceBundleContent {
    const val DETECTIONS = "detections.json"
    const val TIMELINE = "timeline.csv"
    const val REPORT = "report.html"
    const val METADATA = "metadata.json"
    const val README = "README.txt"

    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create()

    fun assemble(detections: List<Detection>, reportHtml: String, metadata: EvidenceMetadata): Map<String, ByteArray> =
        linkedMapOf(
            README to readme(metadata, detections.size).toByteArray(Charsets.UTF_8),
            METADATA to metadataJson(metadata, detections.size).toByteArray(Charsets.UTF_8),
            DETECTIONS to detectionsJson(detections).toByteArray(Charsets.UTF_8),
            TIMELINE to timelineCsv(detections).toByteArray(Charsets.UTF_8),
            REPORT to reportHtml.toByteArray(Charsets.UTF_8)
        )

    /** Every stored field of every selected row, raw data included. */
    fun detectionsJson(detections: List<Detection>): String {
        val array = JsonArray()
        detections.sortedBy { it.timestamp }.forEach { d ->
            array.add(JsonObject().apply {
                addProperty("id", d.id)
                addProperty("firstSeenUtc", ExportEscaping.isoUtc(d.timestamp))
                addProperty("firstSeenEpochMs", d.timestamp)
                addProperty("lastSeenUtc", ExportEscaping.isoUtc(d.lastSeenTimestamp))
                addProperty("lastSeenEpochMs", d.lastSeenTimestamp)
                addProperty("seenCount", d.seenCount)
                addProperty("protocol", d.protocol.name)
                addProperty("detectionMethod", d.detectionMethod.name)
                addProperty("detectionMethodDescription", d.detectionMethod.description)
                addProperty("detectionSource", d.detectionSource.name)
                addProperty("deviceType", d.deviceType.name)
                addProperty("deviceTypeName", d.deviceType.displayName)
                addProperty("deviceName", d.deviceName)
                // Only a hardware address; a row key of another kind (DetectionAddress) is left out
                addProperty("macAddress", com.flockyou.data.model.DetectionAddress.deviceAddressOrNull(d.macAddress))
                addProperty("ssid", d.ssid)
                addProperty("manufacturer", d.manufacturer)
                addProperty("firmwareVersion", d.firmwareVersion)
                addProperty("serviceUuids", d.serviceUuids)
                addProperty("rssiDbm", d.rssi)
                addProperty("signalStrength", d.signalStrength.name)
                addProperty("latitude", d.latitude)
                addProperty("longitude", d.longitude)
                addProperty("threatLevel", d.threatLevel.name)
                addProperty("threatScore", d.threatScore)
                addProperty("matchedPatterns", d.matchedPatterns)
                addProperty("rawData", d.rawData)
                addProperty("isActive", d.isActive)
                addProperty("falsePositiveScore", d.fpScore)
                addProperty("falsePositiveReason", d.fpReason)
                addProperty("falsePositiveCategory", d.fpCategory)
                addProperty("analyzedAtEpochMs", d.analyzedAt)
                addProperty("llmAnalyzed", d.llmAnalyzed)
                addProperty("userNote", d.userNote)
                addProperty("confirmedThreatByUser", d.confirmedThreat)
            })
        }
        return gson.toJson(array)
    }

    /** First-seen and last-seen events of every row in one time-ordered list. */
    fun timelineCsv(detections: List<Detection>): String {
        data class Event(val timeMs: Long, val kind: String, val d: Detection)

        val events = detections.flatMap { d ->
            if (d.lastSeenTimestamp > d.timestamp) {
                listOf(Event(d.timestamp, "FIRST_SEEN", d), Event(d.lastSeenTimestamp, "LAST_SEEN", d))
            } else {
                listOf(Event(d.timestamp, "SEEN_ONCE", d))
            }
        }.sortedWith(compareBy<Event> { it.timeMs }.thenBy { it.d.id })

        return buildString {
            append("TimeUtc,Event,DetectionId,Device,DeviceType,Protocol,DetectionMethod,ThreatLevel,ThreatScore,")
            append("RssiDbm,Latitude,Longitude,MacAddress,Ssid,SeenCount\r\n")
            events.forEach { e ->
                val d = e.d
                // RSSI and position are those of the last sighting; a FIRST_SEEN line leaves them blank.
                val atLast = e.kind != "FIRST_SEEN"
                append(
                    listOf(
                        ExportEscaping.isoUtc(e.timeMs),
                        e.kind,
                        csvQuoted(d.id),
                        csvQuoted(d.deviceName.orEmpty()),
                        d.deviceType.name,
                        d.protocol.name,
                        d.detectionMethod.name,
                        d.threatLevel.name,
                        d.threatScore.toString(),
                        if (atLast) d.rssi.toString() else "",
                        if (atLast) d.latitude?.let(ExportEscaping::coordinate).orEmpty() else "",
                        if (atLast) d.longitude?.let(ExportEscaping::coordinate).orEmpty() else "",
                        csvQuoted(com.flockyou.data.model.DetectionAddress.deviceAddressOrNull(d.macAddress).orEmpty()),
                        csvQuoted(d.ssid.orEmpty()),
                        d.seenCount.toString()
                    ).joinToString(",")
                ).append("\r\n")
            }
        }
    }

    fun metadataJson(m: EvidenceMetadata, detectionCount: Int): String = gson.toJson(JsonObject().apply {
        addProperty("createdUtc", ExportEscaping.isoUtc(m.createdAtMs))
        addProperty("detectionCount", detectionCount)
        addProperty("selection", m.selectionDescription)
        addProperty("caseNote", m.caseNote)
        add("app", JsonObject().apply {
            addProperty("name", m.appName)
            addProperty("version", m.appVersion)
            addProperty("versionCode", m.appVersionCode)
            addProperty("buildMode", m.buildMode)
            addProperty("privilegeMode", m.privilegeMode)
            add("enabledFeatures", JsonArray().also { a -> m.enabledFeatures.forEach { a.add(it) } })
        })
        add("deviceCapabilities", JsonObject().apply {
            m.capabilities.forEach { (name, value) -> addProperty(name, value) }
        })
        add("device", JsonObject().apply {
            addProperty("manufacturer", m.deviceManufacturer)
            addProperty("model", m.deviceModel)
            addProperty("androidRelease", m.androidRelease)
            addProperty("androidSdk", m.androidSdk)
        })
        add("privacy", JsonObject().apply {
            addProperty("locationPrecision", m.locationPrecision.name)
            addProperty("userNotesIncluded", m.userNotesIncluded)
            addProperty("ephemeralMode", m.ephemeralMode)
        })
        addProperty(
            "clockNote",
            "All times come from the phone's clock and are written in UTC. The app did not verify the clock."
        )
    })

    fun readme(m: EvidenceMetadata, detectionCount: Int): String = buildString {
        append("${m.appName} evidence bundle\r\n")
        append("Created ${ExportEscaping.isoUtc(m.createdAtMs)} (UTC) with ${m.appName} ${m.appVersion}\r\n")
        append("$detectionCount detection record(s). Selection: ${m.selectionDescription}\r\n\r\n")
        append("Files\r\n")
        append("  $DETECTIONS  every stored field of each selected record, including raw advertisement/frame data\r\n")
        append("  $TIMELINE   first-seen and last-seen events in time order\r\n")
        append("  $REPORT    readable summary (open in any browser; it loads nothing from the network)\r\n")
        append("  $METADATA  app version, build type, phone model and what this install was able to observe\r\n")
        append("  ${EvidenceBundle.MANIFEST_NAME}  size and SHA-256 of each file above, recorded when the bundle was made\r\n\r\n")
        append("Checking integrity\r\n")
        append("  The encrypted file is authenticated: it only decrypts if it is byte-for-byte what was exported.\r\n")
        append("  After unpacking, compare each file with the manifest, e.g.  shasum -a 256 $DETECTIONS\r\n\r\n")
        append("What the records are\r\n")
        append("  Each record is one device or anomaly the app detected: when it was first and last seen, how\r\n")
        append("  often, the signal strength and position of the most recent sighting, and why it was flagged.\r\n")
        append("  Records are produced by automated pattern matching on the phone and can be wrong. They show\r\n")
        append("  that a radio signal matching a pattern was received, not who operated the device.\r\n")
        append("  Location precision in this bundle: ${m.locationPrecision.displayName}.\r\n")
        append("  Times are from the phone's clock, in UTC.\r\n")
    }
}
