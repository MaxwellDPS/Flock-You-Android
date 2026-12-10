package com.flockyou.export

import com.flockyou.export.ExportEscaping.xml
import com.flockyou.export.sweep.RouteSweepReport

/**
 * GPX 1.1 writer (https://www.topografix.com/GPX/1/1/): one waypoint per located detection and
 * one track through the detection points in time order. Pure Kotlin.
 *
 * The track is the order in which detections were located, not a recorded GPS track; the
 * track description says so, because a GPX viewer shows it like any other track.
 */
object GpxWriter {

    fun write(report: RouteSweepReport, creator: String): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<gpx version=\"1.1\" creator=\"").append(xml(creator)).append("\" ")
        append("xmlns=\"http://www.topografix.com/GPX/1/1\" ")
        append("xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" ")
        append("xsi:schemaLocation=\"http://www.topografix.com/GPX/1/1 http://www.topografix.com/GPX/1/1/gpx.xsd\">\n")
        append("  <metadata>\n")
        append("    <name>").append(xml("Route sweep: ${report.window.label}")).append("</name>\n")
        append("    <desc>").append(xml(
            "Detections from ${ExportEscaping.isoUtc(report.window.startMs)} to ${ExportEscaping.isoUtc(report.window.endMs)}"
        )).append("</desc>\n")
        append("    <time>").append(ExportEscaping.isoUtc(report.generatedAtMs)).append("</time>\n")
        append("  </metadata>\n")

        // Element order inside <wpt> is fixed by the schema: time, name, desc, sym, type.
        report.entries.filter { it.hasPoint }.sortedBy { it.pointTimeMs }.forEach { e ->
            val d = e.detection
            append("  <wpt lat=\"").append(ExportEscaping.coordinate(d.latitude!!))
            append("\" lon=\"").append(ExportEscaping.coordinate(d.longitude!!)).append("\">\n")
            append("    <time>").append(ExportEscaping.isoUtc(e.pointTimeMs!!)).append("</time>\n")
            append("    <name>").append(xml(com.flockyou.export.sweep.RouteSweepGenerator.labelOf(d))).append("</name>\n")
            append("    <desc>").append(xml(buildString {
                append(d.deviceType.displayName).append("; ").append(d.protocol.displayName)
                append("; threat ").append(d.threatLevel.displayName).append(' ').append(d.threatScore)
                append("; ").append(d.rssi).append(" dBm; seen ").append(d.seenCount).append("x; ")
                append(e.novelty.displayName)
                // A row key that is not a hardware address is not called a MAC
                com.flockyou.data.model.DetectionAddress.deviceAddressOrNull(d.macAddress)?.let { append("; MAC ").append(it) }
                d.ssid?.let { append("; SSID ").append(it) }
            })).append("</desc>\n")
            append("    <sym>").append(xml(d.threatLevel.displayName)).append("</sym>\n")
            append("    <type>").append(xml(d.deviceType.name)).append("</type>\n")
            append("  </wpt>\n")
        }

        if (report.trace.isNotEmpty()) {
            append("  <trk>\n")
            append("    <name>").append(xml("Detection points: ${report.window.label}")).append("</name>\n")
            append("    <desc>Detection locations joined in time order. Not a recorded GPS track.</desc>\n")
            append("    <trkseg>\n")
            report.trace.forEach { p ->
                append("      <trkpt lat=\"").append(ExportEscaping.coordinate(p.latitude))
                append("\" lon=\"").append(ExportEscaping.coordinate(p.longitude)).append("\">")
                append("<time>").append(ExportEscaping.isoUtc(p.timeMs)).append("</time></trkpt>\n")
            }
            append("    </trkseg>\n  </trk>\n")
        }
        append("</gpx>\n")
    }
}
