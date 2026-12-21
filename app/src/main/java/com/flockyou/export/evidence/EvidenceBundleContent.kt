package com.flockyou.export.evidence

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionAddress
import com.flockyou.data.model.storedAnalysisText
import com.flockyou.export.ExportEscaping
import com.flockyou.export.ExportEscaping.csvQuoted
import com.flockyou.export.LocationPrecision
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.stream.JsonWriter
import java.io.BufferedWriter
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.StringWriter
import java.io.Writer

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
 *
 * The members that grow with the selection (detections, timeline, report) are written row by
 * row into the stream they are given. Nothing here builds a member as one string or one JSON
 * tree: at about 1.7 KB a record that was a 75 MB allocation for 17,700 detections, on top of
 * the copies made of it afterwards.
 */
object EvidenceBundleContent {
    const val DETECTIONS = "detections.json"
    const val TIMELINE = "timeline.csv"
    const val REPORT = "report.html"
    const val METADATA = "metadata.json"
    const val README = "README.txt"

    private const val WRITE_BUFFER = 64 * 1024

    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create()

    /**
     * Write every member of a detections bundle, in the order the manifest lists them.
     * [writeReport] writes `report.html` to the text sink it is given.
     */
    fun writeMembers(
        bundle: EvidenceBundle.Writer,
        detections: List<Detection>,
        metadata: EvidenceMetadata,
        writeReport: (Appendable) -> Unit
    ) {
        bundle.member(README) { it.write(readme(metadata, detections.size).toByteArray(Charsets.UTF_8)) }
        bundle.member(METADATA) { it.write(metadataJson(metadata, detections.size).toByteArray(Charsets.UTF_8)) }
        bundle.member(DETECTIONS) { out -> text(out) { writeDetectionsJson(it, detections) } }
        bundle.member(TIMELINE) { out -> text(out) { writeTimelineCsv(it, detections) } }
        bundle.member(REPORT) { out -> text(out, writeReport) }
    }

    /** UTF-8 text into [out] through a buffer, flushed at the end; [out] stays open. */
    private fun text(out: OutputStream, write: (Writer) -> Unit) {
        val writer = BufferedWriter(OutputStreamWriter(out, Charsets.UTF_8), WRITE_BUFFER)
        write(writer)
        writer.flush()
    }

    /**
     * The fields of one detection record, in file order. This is the one place that decides
     * what `detections.json` (and a probe-run bundle's `linked-detections.json`) says about a
     * detection: a new column of [Detection] is added to the export by adding its line here.
     * A field is always written, as `null` when the row has no value.
     */
    private fun writeDetectionFields(json: JsonWriter, d: Detection) {
        json.field("id", d.id)
        json.field("firstSeenUtc", ExportEscaping.isoUtc(d.timestamp))
        json.field("firstSeenEpochMs", d.timestamp)
        json.field("lastSeenUtc", ExportEscaping.isoUtc(d.lastSeenTimestamp))
        json.field("lastSeenEpochMs", d.lastSeenTimestamp)
        json.field("seenCount", d.seenCount)
        json.field("protocol", d.protocol.name)
        json.field("detectionMethod", d.detectionMethod.name)
        json.field("detectionMethodDescription", d.detectionMethod.description)
        json.field("detectionSource", d.detectionSource.name)
        json.field("deviceType", d.deviceType.name)
        json.field("deviceTypeName", d.deviceType.displayName)
        json.field("deviceName", d.deviceName)
        // Only a hardware address; a row key of another kind (DetectionAddress) is left out
        json.field("macAddress", DetectionAddress.deviceAddressOrNull(d.macAddress))
        json.field("ssid", d.ssid)
        json.field("manufacturer", d.manufacturer)
        json.field("firmwareVersion", d.firmwareVersion)
        json.field("serviceUuids", d.serviceUuids)
        json.field("rssiDbm", d.rssi)
        json.field("signalStrength", d.signalStrength.name)
        json.field("latitude", d.latitude)
        json.field("longitude", d.longitude)
        json.field("threatLevel", d.threatLevel.name)
        json.field("threatScore", d.threatScore)
        json.field("matchedPatterns", d.matchedPatterns)
        json.field("rawData", d.rawData)
        json.field("isActive", d.isActive)
        json.field("falsePositiveScore", d.fpScore)
        json.field("falsePositiveReason", d.fpReason)
        json.field("falsePositiveCategory", d.fpCategory)
        json.field("analyzedAtEpochMs", d.analyzedAt)
        json.field("llmAnalyzed", d.llmAnalyzed)
        json.field("userNote", d.userNote)
        json.field("confirmedThreatByUser", d.confirmedThreat)
        // Added with schema 18. Null on rows stored before it.
        json.field("firstLatitude", d.firstLatitude)
        json.field("firstLongitude", d.firstLongitude)
        json.field("levelAssessedAtEpochMs", d.levelAssessedAt)
        json.field("analysisText", d.storedAnalysisText())
        json.field("deviceKey", d.deviceKey)
        json.field("previousAddresses", d.previousAddresses)
    }

    private fun JsonWriter.field(key: String, text: String?) {
        name(key)
        value(text)
    }

    private fun JsonWriter.field(key: String, flag: Boolean) {
        name(key)
        value(flag)
    }

    /** A number as Kotlin prints it; NaN and the infinities, which JSON cannot carry, as null. */
    private fun JsonWriter.field(key: String, number: Number?) {
        name(key)
        val finite = when (number) {
            is Double -> number.isFinite()
            is Float -> number.isFinite()
            else -> true
        }
        if (number == null || !finite) nullValue() else value(number)
    }

    /**
     * Every stored field of every selected row, raw data included, oldest first, one record
     * after the other straight into [out]. [indent] is for the small files people read
     * (empty: one compact line).
     */
    fun writeDetectionsJson(out: Writer, detections: List<Detection>, indent: String = "") {
        val json = JsonWriter(out)
        json.setIndent(indent)
        json.isHtmlSafe = false
        json.serializeNulls = true
        json.beginArray()
        detections.sortedBy { it.timestamp }.forEach { d ->
            json.beginObject()
            writeDetectionFields(json, d)
            json.endObject()
        }
        json.endArray()
        json.flush()
    }

    /** [writeDetectionsJson] as an indented string, for a handful of records. */
    fun detectionsJson(detections: List<Detection>): String =
        StringWriter().also { writeDetectionsJson(it, detections, indent = "  ") }.toString()

    /** First-seen and last-seen events of every row in one time-ordered list, a line at a time. */
    fun writeTimelineCsv(out: Appendable, detections: List<Detection>) {
        class Event(val timeMs: Long, val kind: String, val d: Detection)

        val events = ArrayList<Event>(detections.size * 2)
        detections.forEach { d ->
            if (d.lastSeenTimestamp > d.timestamp) {
                events += Event(d.timestamp, "FIRST_SEEN", d)
                events += Event(d.lastSeenTimestamp, "LAST_SEEN", d)
            } else {
                events += Event(d.timestamp, "SEEN_ONCE", d)
            }
        }
        events.sortWith(compareBy<Event> { it.timeMs }.thenBy { it.d.id })

        out.append("TimeUtc,Event,DetectionId,Device,DeviceType,Protocol,DetectionMethod,ThreatLevel,ThreatScore,")
        out.append("RssiDbm,Latitude,Longitude,MacAddress,Ssid,SeenCount\r\n")
        events.forEach { e ->
            val d = e.d
            // RSSI and position are those of the last sighting; a FIRST_SEEN line leaves them blank.
            val atLast = e.kind != "FIRST_SEEN"
            out.append(ExportEscaping.isoUtc(e.timeMs)).append(',')
            out.append(e.kind).append(',')
            out.append(csvQuoted(d.id)).append(',')
            out.append(csvQuoted(d.deviceName.orEmpty())).append(',')
            out.append(d.deviceType.name).append(',')
            out.append(d.protocol.name).append(',')
            out.append(d.detectionMethod.name).append(',')
            out.append(d.threatLevel.name).append(',')
            out.append(d.threatScore.toString()).append(',')
            out.append(if (atLast) d.rssi.toString() else "").append(',')
            out.append(if (atLast) d.latitude?.let(ExportEscaping::coordinate).orEmpty() else "").append(',')
            out.append(if (atLast) d.longitude?.let(ExportEscaping::coordinate).orEmpty() else "").append(',')
            out.append(csvQuoted(DetectionAddress.deviceAddressOrNull(d.macAddress).orEmpty())).append(',')
            out.append(csvQuoted(d.ssid.orEmpty())).append(',')
            out.append(d.seenCount.toString()).append("\r\n")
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
