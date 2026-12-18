package com.flockyou.export

import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.export.sweep.RouteSweepGenerator
import com.flockyou.export.sweep.RouteSweepReport
import com.flockyou.export.sweep.SweepReportRenderer
import com.flockyou.export.sweep.SweepWindow
import com.flockyou.export.sweep.TraceProjection
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory

class ExportWritersTest {

    private val hostile = "<script>alert(1)</script> & \"q\" ]]> | *x*"

    private fun report(): RouteSweepReport {
        val window = SweepWindow(T0, T0 + 60 * MIN, "Trip <1>")
        val rows = listOf(
            detection("a1", firstSeen = T0 + 1 * MIN, lat = 40.00, lon = -75.0, name = hostile, threat = ThreatLevel.HIGH),
            detection("b1", firstSeen = T0 + 20 * MIN, lat = 40.02, lon = -75.01, ssid = hostile, protocol = DetectionProtocol.WIFI),
            detection("c1", firstSeen = T0 + 40 * MIN, lat = 40.04, lon = -75.02),
            detection("t1", firstSeen = T0 + 2 * MIN, lastSeen = T0 + 41 * MIN, lat = 40.04, lon = -75.02, name = "tag"),
            detection("u1", firstSeen = T0 + 7 * MIN, lat = null, lon = null)
        )
        return RouteSweepGenerator.generate(rows, window, T0 + 61 * MIN)
    }

    private fun parseXml(text: String): Element {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8))).documentElement
    }

    // ------------------------------------------------------------------- GPX

    @Test
    fun `gpx is well formed with a waypoint per located detection and one ordered track`() {
        val root = parseXml(GpxWriter.write(report(), "Flock-You 1.0 & co"))
        assertEquals("gpx", root.localName)
        assertEquals("http://www.topografix.com/GPX/1/1", root.namespaceURI)
        assertEquals("1.1", root.getAttribute("version"))
        assertEquals("Flock-You 1.0 & co", root.getAttribute("creator"))

        val waypoints = root.getElementsByTagNameNS("*", "wpt")
        assertEquals(4, waypoints.length)
        val first = waypoints.item(0) as Element
        assertEquals("40.0000000", first.getAttribute("lat"))
        assertEquals("-75.0000000", first.getAttribute("lon"))
        assertEquals(hostile, first.getElementsByTagNameNS("*", "name").item(0).textContent)
        assertEquals("2024-05-01T12:01:00Z", first.getElementsByTagNameNS("*", "time").item(0).textContent)
        // Schema order inside wpt: time, name, desc, sym, type
        val order = (0 until first.childNodes.length).map { first.childNodes.item(it) }
            .filterIsInstance<Element>().map { it.localName }
        assertEquals(listOf("time", "name", "desc", "sym", "type"), order)

        assertEquals(1, root.getElementsByTagNameNS("*", "trk").length)
        val trackPoints = root.getElementsByTagNameNS("*", "trkpt")
        assertEquals(4, trackPoints.length)
        val times = (0 until trackPoints.length).map {
            (trackPoints.item(it) as Element).getElementsByTagNameNS("*", "time").item(0).textContent
        }
        assertEquals(times.sorted(), times)
    }

    @Test
    fun `gpx with no located detections has no waypoints and no track`() {
        val empty = RouteSweepGenerator.generate(
            listOf(detection("u1", lat = null, lon = null)), SweepWindow(T0, T0 + MIN, "w"), T0 + MIN
        )
        val root = parseXml(GpxWriter.write(empty, "x"))
        assertEquals(0, root.getElementsByTagNameNS("*", "wpt").length)
        assertEquals(0, root.getElementsByTagNameNS("*", "trk").length)
    }

    // --------------------------------------------------------------- GeoJSON

    @Test
    fun `geojson is a valid feature collection with lon-lat order`() {
        val root = JsonParser.parseString(GeoJsonWriter.write(report())).asJsonObject
        assertEquals("FeatureCollection", root.get("type").asString)
        val features = root.getAsJsonArray("features").map { it.asJsonObject }

        val points = features.filter { it.getAsJsonObject("geometry").get("type").asString == "Point" }
        assertEquals(4, points.size)
        val a1 = points.first { it.getAsJsonObject("properties").get("id").asString == "a1" }
        val coordinates = a1.getAsJsonObject("geometry").getAsJsonArray("coordinates")
        assertEquals(-75.0, coordinates[0].asDouble, 1e-9)
        assertEquals(40.0, coordinates[1].asDouble, 1e-9)
        assertEquals(hostile, a1.getAsJsonObject("properties").get("name").asString)
        assertEquals("HIGH", a1.getAsJsonObject("properties").get("threatLevel").asString)
        assertTrue(a1.getAsJsonObject("properties").get("ssid").isJsonNull)

        val line = features.single { it.getAsJsonObject("geometry").get("type").asString == "LineString" }
        assertEquals(4, line.getAsJsonObject("geometry").getAsJsonArray("coordinates").size())

        val follower = features.single { it.getAsJsonObject("geometry").get("type").asString == "MultiPoint" }
        assertEquals("tag", follower.getAsJsonObject("properties").get("name").asString)
        val t1 = points.first { it.getAsJsonObject("properties").get("id").asString == "t1" }
        assertTrue(t1.getAsJsonObject("properties").get("possibleFollower").asBoolean)
        assertFalse(a1.getAsJsonObject("properties").get("possibleFollower").asBoolean)
    }

    @Test
    fun `geojson for an empty report is still valid`() {
        val empty = RouteSweepGenerator.generate(emptyList(), SweepWindow(T0, T0 + MIN, "w"), T0 + MIN)
        val root = JsonParser.parseString(GeoJsonWriter.write(empty)).asJsonObject
        assertEquals(0, root.getAsJsonArray("features").size())
    }

    // ---------------------------------------------------------- HTML/Markdown

    @Test
    fun `html report is self contained and escapes device text`() {
        val html = SweepReportRenderer.toHtml(report(), "Flock-You", "1.0.0")
        assertFalse(html.contains("<script"))
        assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))
        // Nothing is fetched: no external references of any kind.
        assertFalse(Regex("(src|href)\\s*=", RegexOption.IGNORE_CASE).containsMatchIn(html))
        // The only URL is the SVG namespace identifier, which is never fetched.
        assertEquals(1, Regex("http://").findAll(html).count())
        assertFalse(html.contains("https://"))
        assertTrue(html.contains("default-src 'none'"))
        assertTrue(html.contains("<svg"))
        assertTrue(html.contains("Possible followers"))
        assertTrue(html.contains("(estimated)"))
        assertTrue(html.contains("Trip &lt;1&gt;"))
    }

    @Test
    fun `html report for an empty window says so`() {
        val empty = RouteSweepGenerator.generate(emptyList(), SweepWindow(T0, T0 + MIN, "w"), T0 + MIN)
        val html = SweepReportRenderer.toHtml(empty, "Flock-You", "1.0.0")
        assertTrue(html.contains("No detections in this window."))
        assertFalse(html.contains("<svg"))
    }

    @Test
    fun `reports list the stored reasons of the top threats, escaped`() {
        val window = SweepWindow(T0, T0 + 60 * MIN, "w")
        val flagged = detection("a1", firstSeen = T0 + MIN, lat = 40.0, lon = -75.0, threat = ThreatLevel.HIGH)
            .copy(matchedPatterns = "[\"Detected at 2 distinct locations\",\"<b>Present</b> for 20 minutes\"]")
        val report = RouteSweepGenerator.generate(listOf(flagged), window, T0 + 61 * MIN)
        assertEquals(
            listOf("Detected at 2 distinct locations", "<b>Present</b> for 20 minutes"),
            SweepReportRenderer.evidenceOf(flagged)
        )
        val md = SweepReportRenderer.toMarkdown(report, "Flock-You", "1.0.0")
        assertTrue(md.contains("## Why the top threats were flagged"))
        assertTrue(md.contains("- Detected at 2 distinct locations"))
        val html = SweepReportRenderer.toHtml(report, "Flock-You", "1.0.0")
        assertTrue(html.contains("<li>Detected at 2 distinct locations</li>"))
        assertFalse(html.contains("<b>Present</b>"))
        // plain comma list (older rows) and nothing stored
        assertEquals(listOf("a", "b"), SweepReportRenderer.evidenceOf(flagged.copy(matchedPatterns = "a, b")))
        assertTrue(SweepReportRenderer.evidenceOf(flagged.copy(matchedPatterns = null)).isEmpty())
    }

    @Test
    fun `markdown report keeps hostile text out of table syntax`() {
        val md = SweepReportRenderer.toMarkdown(report(), "Flock-You", "1.0.0")
        assertTrue(md.startsWith("# Route sweep report: Trip \\<1\\>"))
        assertFalse(md.contains("<script>"))
        // Every table row of the detection table has the same number of unescaped pipes.
        val section = md.substringAfter("## All detections in this window").substringBefore("## How to read")
        val rows = section.lines().filter { it.startsWith("|") }
        val pipes = rows.map { Regex("(?<!\\\\)\\|").findAll(it).count() }.toSet()
        assertEquals(1, pipes.size)
        assertTrue(md.contains("## Possible followers"))
    }

    @Test
    fun `projection keeps north up and survives a single point`() {
        val p = TraceProjection.fit(listOf(40.0 to -75.0, 41.0 to -74.0), 200.0, 100.0, 10.0)
        val (x1, y1) = p.project(40.0, -75.0)
        val (x2, y2) = p.project(41.0, -74.0)
        assertTrue("north is up", y2 < y1)
        assertTrue("east is right", x2 > x1)
        listOf(x1, x2).forEach { assertTrue(it in 10.0..190.0) }
        listOf(y1, y2).forEach { assertTrue(it in 10.0..90.0) }

        val single = TraceProjection.fit(listOf(40.0 to -75.0), 200.0, 100.0, 10.0)
        val (x, y) = single.project(40.0, -75.0)
        assertEquals(100.0, x, 1e-6)
        assertEquals(50.0, y, 1e-6)
    }
}
