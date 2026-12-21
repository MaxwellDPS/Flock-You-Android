package com.flockyou.export.sweep

import com.flockyou.data.model.Detection
import com.flockyou.data.model.ThreatLevel
import com.flockyou.export.ExportEscaping
import com.flockyou.export.ExportEscaping.html
import com.flockyou.export.ExportEscaping.markdown
import java.util.Locale

/**
 * Renders a [RouteSweepReport] as a self-contained HTML page or as Markdown.
 *
 * The HTML has no scripts and loads nothing: styles are inline and the trace is an inline SVG,
 * so opening the file contacts no server. Every device-supplied string goes through
 * [ExportEscaping].
 *
 * The page has one table row and one trace point per detection, so [writeHtml] writes it
 * piece by piece into whatever it is given (megabytes for a long drive: 3.7 MB for 7,500
 * detections). [toHtml] is the same page as one string, for the places that want one.
 */
object SweepReportRenderer {

    private const val SVG_WIDTH = 640.0
    private const val SVG_HEIGHT = 360.0
    private const val SVG_PAD = 24.0

    fun threatColorHex(level: ThreatLevel): String = when (level) {
        ThreatLevel.CRITICAL -> "#c62828"
        ThreatLevel.HIGH -> "#ef6c00"
        ThreatLevel.MEDIUM -> "#f9a825"
        ThreatLevel.LOW -> "#2e7d32"
        ThreatLevel.INFO -> "#1565c0"
    }

    fun formatDistance(meters: Double): String =
        if (meters >= 1000) String.format(Locale.US, "%.1f km", meters / 1000) else String.format(Locale.US, "%.0f m", meters)

    // ------------------------------------------------------------------ HTML

    fun toHtml(report: RouteSweepReport, appName: String, appVersion: String): String =
        StringBuilder().also { writeHtml(it, report, appName, appVersion) }.toString()

    /** The HTML page, appended to [out] a piece at a time; nothing of it is kept here. */
    fun writeHtml(out: Appendable, report: RouteSweepReport, appName: String, appVersion: String) {
        out.htmlPage(report, appName, appVersion)
    }

    private fun Appendable.htmlPage(report: RouteSweepReport, appName: String, appVersion: String) {
        val title = "Route sweep report: ${report.window.label}"
        append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n")
        // No network access of any kind from this page, even if markup slipped through.
        append("<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; style-src 'unsafe-inline'\">\n")
        append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n")
        append("<title>").append(html(title)).append("</title>\n<style>\n")
        append(
            """
            body{font-family:"IBM Plex Sans",system-ui,-apple-system,"Segoe UI",sans-serif;margin:24px auto;max-width:960px;padding:0 16px;color:#1b1b1f;background:#fff}
            h1{font-size:1.5em;margin-bottom:.2em}h2{font-size:1.15em;margin-top:1.8em;border-bottom:1px solid #ccc;padding-bottom:.2em}
            table{border-collapse:collapse;width:100%;font-size:.9em}th,td{border:1px solid #ccc;padding:4px 8px;text-align:left;vertical-align:top;word-break:break-word}
            th{background:#f1f1f4}.meta{color:#555;font-size:.9em}.pill{display:inline-block;padding:1px 8px;border-radius:10px;color:#fff;font-size:.85em}
            .stats{display:flex;flex-wrap:wrap;gap:12px}.stat{border:1px solid #ccc;border-radius:8px;padding:8px 14px}.stat b{display:block;font-size:1.4em}
            svg{border:1px solid #ccc;border-radius:8px;max-width:100%;height:auto;background:#fafafc}.caveats{color:#555;font-size:.9em}
            code{font-family:"IBM Plex Mono",ui-monospace,Menlo,Consolas,monospace;font-size:.92em}
            """.trimIndent()
        )
        append("\n</style>\n</head>\n<body>\n")
        append("<h1>").append(html(title)).append("</h1>\n")
        append("<p class=\"meta\">")
        append(html(ExportEscaping.isoUtc(report.window.startMs))).append(" to ")
        append(html(ExportEscaping.isoUtc(report.window.endMs))).append(" (UTC)<br>")
        append("Generated ").append(html(ExportEscaping.isoUtc(report.generatedAtMs)))
        append(" by ").append(html(appName)).append(' ').append(html(appVersion)).append(", on the device. Nothing in this report was uploaded.</p>\n")

        append("<h2>Summary</h2>\n<div class=\"stats\">")
        stat("Detections", report.totalCount.toString())
        stat("New", report.newCount.toString())
        stat("Previously seen", report.previouslySeenCount.toString())
        stat("Possible followers", report.followers.size.toString())
        stat("Located", report.locatedCount.toString())
        stat("Trace length", formatDistance(report.pathLengthMeters))
        append("</div>\n")

        append("<h2>By threat level</h2>\n<table><tr><th>Threat level</th><th>Count</th></tr>\n")
        report.countsByThreatLevel.forEach { (level, count) ->
            append("<tr><td>").append(pill(level)).append("</td><td>").append(count.toString()).append("</td></tr>\n")
        }
        append("</table>\n<h2>By protocol</h2>\n<table><tr><th>Protocol</th><th>Count</th></tr>\n")
        report.countsByProtocol.forEach { (protocol, count) ->
            append("<tr><td>").append(html(protocol.displayName)).append("</td><td>").append(count.toString()).append("</td></tr>\n")
        }
        append("</table>\n")

        append("<h2>Trace of detection points</h2>\n")
        if (report.trace.isEmpty()) {
            append("<p>No located detections in this window.</p>\n")
        } else {
            traceSvg(report)
            append('\n')
            append("<p class=\"meta\">North is up. Line: detection points joined in time order. Circles: detections, coloured by threat level. Squares: possible followers.</p>\n")
        }

        append("<h2>Possible followers</h2>\n")
        if (report.followers.isEmpty()) {
            append("<p>No device was seen at separated points or flagged as following in this window.</p>\n")
        } else {
            append("<table><tr><th>Device</th><th>Type</th><th>Threat</th><th>Evidence</th><th>Max separation</th><th>Sightings</th></tr>\n")
            report.followers.forEach { f ->
                append("<tr><td>").append(html(f.label)).append("<br><code>").append(html(f.identity)).append("</code></td>")
                append("<td>").append(html(f.deviceType.displayName)).append("<br>").append(html(f.protocol.displayName)).append("</td>")
                append("<td>").append(pill(f.threatLevel)).append("</td>")
                append("<td>").append(f.evidence.joinToString("<br>") { html(it.displayName) }).append("</td>")
                append("<td>").append(if (f.points.size >= 2) html(formatDistance(f.maxSeparationMeters)) else "n/a").append("</td><td>")
                append(
                    f.points.joinToString("<br>") { p ->
                        html(
                            "${ExportEscaping.isoUtc(p.timeMs)} ${ExportEscaping.coordinate(p.latitude)}, " +
                                ExportEscaping.coordinate(p.longitude) + if (p.estimated) " (estimated)" else ""
                        )
                    }.ifEmpty { "no located sighting" }
                )
                append("</td></tr>\n")
            }
            append("</table>\n")
        }

        append("<h2>Top threats</h2>\n")
        if (report.topThreats.isEmpty()) {
            append("<p>Nothing above informational level in this window.</p>\n")
        } else {
            append(detectionTableHeader())
            report.topThreats.forEach { append(detectionRow(it, null)) }
            append("</table>\n")
        }

        val explained = report.topThreats.filter { evidenceOf(it).isNotEmpty() }
        if (explained.isNotEmpty()) {
            append("<h2>Why the top threats were flagged</h2>\n")
            explained.forEach { d ->
                append("<h3>").append(html(evidenceTitle(d))).append("</h3>\n<ul>\n")
                evidenceOf(d).forEach { append("<li>").append(html(it)).append("</li>\n") }
                append("</ul>\n")
            }
        }

        append("<h2>All detections in this window</h2>\n")
        if (report.entries.isEmpty()) {
            append("<p>No detections in this window.</p>\n")
        } else {
            append(detectionTableHeader(withNovelty = true))
            report.entries.forEach { append(detectionRow(it.detection, it)) }
            append("</table>\n")
        }

        append("<h2>How to read this report</h2>\n<ul class=\"caveats\">\n")
        report.caveats.forEach { append("<li>").append(html(it)).append("</li>\n") }
        append("</ul>\n</body>\n</html>\n")
    }

    private fun Appendable.stat(name: String, value: String) {
        append("<div class=\"stat\"><b>").append(html(value)).append("</b>").append(html(name)).append("</div>")
    }

    private fun pill(level: ThreatLevel): String =
        "<span class=\"pill\" style=\"background:${threatColorHex(level)}\">${html(level.displayName)}</span>"

    private fun detectionTableHeader(withNovelty: Boolean = false): String =
        "<table><tr><th>Device</th><th>Type</th><th>Threat</th><th>Identifier</th><th>First seen (UTC)</th>" +
            "<th>Last seen (UTC)</th><th>Seen</th><th>Location</th>" + (if (withNovelty) "<th>Status</th>" else "") + "</tr>\n"

    private fun detectionRow(d: Detection, entry: SweepEntry?): String = buildString {
        append("<tr><td>").append(html(RouteSweepGenerator.labelOf(d))).append("</td>")
        append("<td>").append(html(d.deviceType.displayName)).append("<br>").append(html(d.protocol.displayName)).append("</td>")
        append("<td>").append(pill(d.threatLevel)).append(' ').append(d.threatScore).append("</td>")
        append("<td><code>").append(html(com.flockyou.data.model.DetectionAddress.deviceAddressOrNull(d.macAddress) ?: d.ssid ?: "")).append("</code></td>")
        append("<td>").append(html(ExportEscaping.isoUtc(d.timestamp))).append("</td>")
        append("<td>").append(html(ExportEscaping.isoUtc(d.lastSeenTimestamp))).append("</td>")
        append("<td>").append(d.seenCount).append("</td><td>")
        val lat = d.latitude
        val lon = d.longitude
        if (lat != null && lon != null && (entry == null || entry.hasPoint)) {
            append(html("${ExportEscaping.coordinate(lat)}, ${ExportEscaping.coordinate(lon)}"))
        } else {
            append("not located")
        }
        append("</td>")
        if (entry != null) append("<td>").append(html(entry.novelty.displayName)).append("</td>")
        append("</tr>\n")
    }

    /** Equirectangular projection around the mean latitude: accurate enough at trip scale. */
    private fun Appendable.traceSvg(report: RouteSweepReport) {
        val projection = TraceProjection.fit(
            report.trace.map { it.latitude to it.longitude } +
                report.followers.flatMap { f -> f.points.map { it.latitude to it.longitude } },
            SVG_WIDTH, SVG_HEIGHT, SVG_PAD
        )
        append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 ${SVG_WIDTH.toInt()} ${SVG_HEIGHT.toInt()}\" ")
        append("width=\"${SVG_WIDTH.toInt()}\" height=\"${SVG_HEIGHT.toInt()}\" role=\"img\" aria-label=\"Trace of detection points\">\n")
        if (report.trace.size >= 2) {
            append("<polyline fill=\"none\" stroke=\"#5c6bc0\" stroke-width=\"2\" stroke-linejoin=\"round\" points=\"")
            report.trace.forEachIndexed { index, p ->
                val (x, y) = projection.project(p.latitude, p.longitude)
                if (index > 0) append(' ')
                append(fmt(x)).append(',').append(fmt(y))
            }
            append("\"/>\n")
        }
        report.followers.forEach { f ->
            f.points.forEach { p ->
                val (x, y) = projection.project(p.latitude, p.longitude)
                append("<rect x=\"${fmt(x - 6)}\" y=\"${fmt(y - 6)}\" width=\"12\" height=\"12\" fill=\"none\" stroke=\"#000\" stroke-width=\"1.5\">")
                append("<title>").append(html("Possible follower: ${f.label}")).append("</title></rect>\n")
            }
        }
        report.trace.forEach { p ->
            val (x, y) = projection.project(p.latitude, p.longitude)
            append("<circle cx=\"${fmt(x)}\" cy=\"${fmt(y)}\" r=\"4\" fill=\"${threatColorHex(p.threatLevel)}\" stroke=\"#fff\" stroke-width=\"1\">")
            append("<title>").append(html("${p.label} (${ExportEscaping.isoUtc(p.timeMs)})")).append("</title></circle>\n")
        }
        append("</svg>")
    }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.1f", v)

    // -------------------------------------------------------------- Markdown

    fun toMarkdown(report: RouteSweepReport, appName: String, appVersion: String): String = buildString {
        append("# Route sweep report: ").append(markdown(report.window.label)).append("\n\n")
        append(ExportEscaping.isoUtc(report.window.startMs)).append(" to ").append(ExportEscaping.isoUtc(report.window.endMs)).append(" (UTC)  \n")
        append("Generated ").append(ExportEscaping.isoUtc(report.generatedAtMs)).append(" by ")
        append(markdown(appName)).append(' ').append(markdown(appVersion)).append(", on the device.\n\n")

        append("## Summary\n\n")
        append("| Detections | New | Previously seen | Possible followers | Located | Trace length |\n|---|---|---|---|---|---|\n")
        append("| ${report.totalCount} | ${report.newCount} | ${report.previouslySeenCount} | ${report.followers.size} | ")
        append("${report.locatedCount} | ${formatDistance(report.pathLengthMeters)} |\n\n")

        append("## By threat level\n\n| Threat level | Count |\n|---|---|\n")
        report.countsByThreatLevel.forEach { (level, count) -> append("| ${level.displayName} | $count |\n") }
        append("\n## By protocol\n\n| Protocol | Count |\n|---|---|\n")
        report.countsByProtocol.forEach { (protocol, count) -> append("| ${markdown(protocol.displayName)} | $count |\n") }

        append("\n## Possible followers\n\n")
        if (report.followers.isEmpty()) {
            append("No device was seen at separated points or flagged as following in this window.\n")
        } else {
            append("| Device | Type | Threat | Evidence | Max separation | Sightings |\n|---|---|---|---|---|---|\n")
            report.followers.forEach { f ->
                append("| ").append(markdown(f.label)).append(" (").append(markdown(f.identity)).append(") | ")
                append(markdown(f.deviceType.displayName)).append(" | ").append(f.threatLevel.displayName).append(" | ")
                append(f.evidence.joinToString("; ") { markdown(it.displayName) }).append(" | ")
                append(if (f.points.size >= 2) formatDistance(f.maxSeparationMeters) else "n/a").append(" | ")
                append(
                    f.points.joinToString("; ") { p ->
                        "${ExportEscaping.isoUtc(p.timeMs)} ${ExportEscaping.coordinate(p.latitude)}, " +
                            ExportEscaping.coordinate(p.longitude) + if (p.estimated) " (estimated)" else ""
                    }.ifEmpty { "no located sighting" }
                )
                append(" |\n")
            }
        }

        append("\n## Top threats\n\n")
        if (report.topThreats.isEmpty()) {
            append("Nothing above informational level in this window.\n")
        } else {
            append(markdownDetectionHeader(false))
            report.topThreats.forEach { append(markdownDetectionRow(it, null)) }
        }

        val explained = report.topThreats.filter { evidenceOf(it).isNotEmpty() }
        if (explained.isNotEmpty()) {
            append("\n## Why the top threats were flagged\n")
            explained.forEach { d ->
                append("\n### ").append(markdown(evidenceTitle(d))).append("\n\n")
                evidenceOf(d).forEach { append("- ").append(markdown(it)).append('\n') }
            }
        }

        append("\n## All detections in this window\n\n")
        if (report.entries.isEmpty()) {
            append("No detections in this window.\n")
        } else {
            append(markdownDetectionHeader(true))
            report.entries.forEach { append(markdownDetectionRow(it.detection, it)) }
        }

        append("\n## How to read this report\n\n")
        report.caveats.forEach { append("- ").append(markdown(it)).append('\n') }
    }

    /** "Tile Tracker (D7:F6:71:A5:37:0A), Critical 90, GNSS Jamming method" heading of one evidence list. */
    private fun evidenceTitle(d: Detection): String = buildString {
        append(RouteSweepGenerator.labelOf(d))
        d.macAddress?.takeIf { it.isNotBlank() && it != RouteSweepGenerator.labelOf(d) }?.let { append(" (").append(it).append(")") }
        append(", ").append(d.threatLevel.displayName).append(' ').append(d.threatScore)
        append(", ").append(d.detectionMethod.displayName)
    }

    /**
     * What the detector stored as its reasons for [d] (the matched patterns of the row), so a
     * report can be judged without opening every detection in the app. Empty when none.
     */
    internal fun evidenceOf(d: Detection): List<String> {
        val text = d.matchedPatterns?.trim().orEmpty()
        if (text.isEmpty()) return emptyList()
        if (text.startsWith("[")) {
            try {
                return com.google.gson.Gson().fromJson(text, Array<String>::class.java).filter { !it.isNullOrBlank() }
            } catch (e: Exception) {
                // not JSON after all: fall through to the plain list
            }
        }
        return text.split(", ").filter { it.isNotBlank() }
    }

    private fun markdownDetectionHeader(withNovelty: Boolean): String {
        val columns = listOf("Device", "Type", "Threat", "Identifier", "First seen (UTC)", "Last seen (UTC)", "Seen", "Location") +
            if (withNovelty) listOf("Status") else emptyList()
        return "| ${columns.joinToString(" | ")} |\n|${columns.joinToString("|") { "---" }}|\n"
    }

    private fun markdownDetectionRow(d: Detection, entry: SweepEntry?): String = buildString {
        val lat = d.latitude
        val lon = d.longitude
        val location = if (lat != null && lon != null && (entry == null || entry.hasPoint)) {
            "${ExportEscaping.coordinate(lat)}, ${ExportEscaping.coordinate(lon)}"
        } else {
            "not located"
        }
        append("| ").append(markdown(RouteSweepGenerator.labelOf(d)))
        append(" | ").append(markdown(d.deviceType.displayName))
        append(" | ").append(d.threatLevel.displayName).append(' ').append(d.threatScore)
        append(" | ").append(markdown(com.flockyou.data.model.DetectionAddress.deviceAddressOrNull(d.macAddress) ?: d.ssid ?: ""))
        append(" | ").append(ExportEscaping.isoUtc(d.timestamp))
        append(" | ").append(ExportEscaping.isoUtc(d.lastSeenTimestamp))
        append(" | ").append(d.seenCount)
        append(" | ").append(location)
        if (entry != null) append(" | ").append(entry.novelty.displayName)
        append(" |\n")
    }
}

/**
 * Maps latitude/longitude to a drawing area, north up, preserving aspect ratio. Shared by the
 * HTML report's SVG and the in-app trace so both show the same picture.
 */
class TraceProjection private constructor(
    private val minLon: Double,
    private val maxLat: Double,
    private val scale: Double,
    private val lonFactor: Double,
    private val offsetX: Double,
    private val offsetY: Double
) {
    fun project(latitude: Double, longitude: Double): Pair<Double, Double> =
        (offsetX + (longitude - minLon) * lonFactor * scale) to (offsetY + (maxLat - latitude) * scale)

    companion object {
        fun fit(points: List<Pair<Double, Double>>, width: Double, height: Double, padding: Double): TraceProjection {
            if (points.isEmpty()) return TraceProjection(0.0, 0.0, 1.0, 1.0, width / 2, height / 2)
            val minLat = points.minOf { it.first }
            val maxLat = points.maxOf { it.first }
            val minLon = points.minOf { it.second }
            val maxLon = points.maxOf { it.second }
            val lonFactor = Math.cos(Math.toRadians((minLat + maxLat) / 2)).coerceAtLeast(0.01)
            val spanX = (maxLon - minLon) * lonFactor
            val spanY = maxLat - minLat
            val usableW = (width - 2 * padding).coerceAtLeast(1.0)
            val usableH = (height - 2 * padding).coerceAtLeast(1.0)
            // A single point (or points in a line) has no span on one axis: avoid dividing by zero.
            val scale = minOf(
                if (spanX > 0) usableW / spanX else Double.MAX_VALUE,
                if (spanY > 0) usableH / spanY else Double.MAX_VALUE
            ).let { if (it == Double.MAX_VALUE) 1.0 else it }
            val offsetX = padding + (usableW - spanX * scale) / 2
            val offsetY = padding + (usableH - spanY * scale) / 2
            return TraceProjection(minLon, maxLat, scale, lonFactor, offsetX, offsetY)
        }
    }
}
