package com.flockyou.data.cameras

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

class KnownCameraParserTest {

    private fun fixture(name: String): InputStream =
        checkNotNull(javaClass.classLoader?.getResourceAsStream("known_cameras/$name")) { "missing fixture $name" }

    private fun parse(input: InputStream, maxBytes: Long = KnownCameraParser.MAX_FILE_BYTES, maxPoints: Int = 1000):
        Pair<KnownCameraParseStats, List<KnownCamera>> {
        val cameras = ArrayList<KnownCamera>()
        val stats = input.use { KnownCameraParser.parse(it, maxBytes, maxPoints) { c -> cameras.add(c) } }
        return stats to cameras
    }

    private fun parseText(text: String, maxPoints: Int = 1000) =
        parse(ByteArrayInputStream(text.toByteArray()), maxPoints = maxPoints)

    private fun assertRejected(text: String, expectedInMessage: String) {
        try {
            parseText(text)
            fail("expected KnownCameraImportException")
        } catch (e: KnownCameraImportException) {
            assertTrue("message was: ${e.message}", e.message!!.contains(expectedInMessage, ignoreCase = true))
        }
    }

    // ==================== GeoJSON ====================

    @Test
    fun `geojson points are imported with tags`() {
        val (stats, cameras) = parse(fixture("cameras.geojson"))

        assertEquals("GeoJSON", stats.format)
        assertEquals(2, stats.accepted)
        // polygon, non-surveillance object, out-of-range coordinates, null geometry
        assertEquals(4, stats.skipped)

        val flock = cameras[0]
        assertEquals(37.2090, flock.latitude, 1e-9)
        assertEquals(-93.2923, flock.longitude, 1e-9)
        assertEquals(KnownCameraType.ALPR, flock.type)
        assertEquals("Flock Safety", flock.manufacturer)
        assertEquals("Springfield Police Department", flock.operator)
        assertEquals(90, flock.directionDeg)
        assertEquals("node/1001", flock.sourceId)

        // Tags nested under properties.tags (osmtogeojson), brand as manufacturer, cardinal direction
        val axis = cameras[1]
        assertEquals(KnownCameraType.SURVEILLANCE, axis.type)
        assertEquals("Axis", axis.manufacturer)
        assertEquals(315, axis.directionDeg)
        assertEquals("node/1002", axis.sourceId)
        assertEquals(37.2100, axis.latitude, 1e-9)
    }

    // ==================== Overpass JSON ====================

    @Test
    fun `overpass elements are imported and untagged nodes are not cameras`() {
        val (stats, cameras) = parse(fixture("overpass.json"))

        assertEquals("Overpass JSON", stats.format)
        assertEquals(3, stats.accepted)
        // untagged node, way without centre, 0/0 position
        assertEquals(3, stats.skipped)

        val flock = cameras[0]
        assertEquals("node/2001", flock.sourceId)
        assertEquals(KnownCameraType.ALPR, flock.type)
        assertEquals("Flock Safety", flock.manufacturer)
        assertEquals("Minneapolis PD", flock.operator)
        assertEquals(225, flock.directionDeg) // middle of 180-270

        assertEquals(KnownCameraType.SURVEILLANCE, cameras[1].type)
        assertNull(cameras[1].directionDeg)

        // Way with "out center"
        val way = cameras[2]
        assertEquals("way/3001", way.sourceId)
        assertEquals(44.99, way.latitude, 1e-9)
        assertEquals(-93.25, way.longitude, 1e-9)
        assertEquals("Motorola Solutions", way.manufacturer)
    }

    @Test
    fun `bare json array of elements is accepted`() {
        val (stats, cameras) = parseText(
            """[{"id": 7, "lat": 10.5, "lon": 20.5, "tags": {"surveillance:type": "ALPR"}}]"""
        )
        assertEquals("JSON list", stats.format)
        assertEquals(1, cameras.size)
        assertEquals("7", cameras[0].sourceId)
        assertEquals(KnownCameraType.ALPR, cameras[0].type)
    }

    // ==================== CSV ====================

    @Test
    fun `csv with bom, quoted fields and bad rows`() {
        val (stats, cameras) = parse(fixture("cameras.csv"))

        assertEquals("CSV", stats.format)
        assertEquals(3, stats.accepted)
        assertEquals(2, stats.skipped) // non-numeric latitude, latitude out of range

        val first = cameras[0]
        assertEquals("c-1", first.sourceId)
        assertEquals(40.7128, first.latitude, 1e-9)
        assertEquals(-74.0060, first.longitude, 1e-9)
        assertEquals(KnownCameraType.ALPR, first.type)
        assertEquals("Flock Safety", first.manufacturer)
        assertEquals("NYPD, 1st Precinct", first.operator) // comma inside quotes
        assertEquals(45, first.directionDeg)

        assertEquals(KnownCameraType.SURVEILLANCE, cameras[1].type)
        assertNull(cameras[1].manufacturer)

        assertEquals(KnownCameraType.ALPR, cameras[2].type) // "anpr"
        assertEquals(225, cameras[2].directionDeg) // SW
    }

    @Test
    fun `csv delimiter is detected`() {
        val (stats, cameras) = parse(fixture("semicolon.csv"))
        assertEquals(2, stats.accepted)
        assertEquals(51.5074, cameras[0].latitude, 1e-9)
        assertEquals(-0.1278, cameras[0].longitude, 1e-9)
        assertEquals(KnownCameraType.ALPR, cameras[0].type)
        assertEquals(KnownCameraType.SURVEILLANCE, cameras[1].type)
    }

    @Test
    fun `csv record reader handles escaped quotes and embedded newlines`() {
        val out = ArrayList<String>()
        val reader = java.io.StringReader("a,\"b \"\"q\"\"\nline2\",c\nd,e\n")
        assertTrue(KnownCameraParser.readCsvRecord(reader, ',', out))
        assertEquals(listOf("a", "b \"q\"\nline2", "c"), out)
        assertTrue(KnownCameraParser.readCsvRecord(reader, ',', out))
        assertEquals(listOf("d", "e"), out)
        assertTrue(!KnownCameraParser.readCsvRecord(reader, ',', out))
    }

    // ==================== Malformed input ====================

    @Test
    fun `empty and whitespace-only files are rejected`() {
        assertRejected("", "empty")
        assertRejected("  \n\t ", "empty")
    }

    @Test
    fun `truncated json is rejected`() {
        assertRejected("""{"elements": [{"type": "node", "id": 1, "lat": 1.0, "lon": 2.0, "tags": {"man_made":""", "could not be read")
    }

    @Test
    fun `json without features or elements is rejected`() {
        assertRejected("""{"hello": "world", "list": [1, 2, 3]}""", "not a recognised format")
    }

    @Test
    fun `json with wrong value types does not crash`() {
        // lat as an object, tags as a string, entries that are not objects
        val (stats, cameras) = parseText(
            """{"elements": [5, "x", null, {"lat": {"a": 1}, "lon": [1], "tags": "nope"},
               {"type": "node", "id": 9, "lat": "12.5", "lon": 13.5, "tags": {"man_made": "surveillance", "x": [1, {"y": 2}]}}]}"""
        )
        assertEquals(1, stats.accepted)
        assertEquals(4, stats.skipped)
        assertEquals(12.5, cameras[0].latitude, 1e-9)
    }

    @Test
    fun `deeply nested json is rejected before it can exhaust memory`() {
        assertRejected("[".repeat(10_000), "nested too deeply")
    }

    @Test
    fun `brackets inside strings do not count as nesting`() {
        val name = "[".repeat(200)
        val (stats, _) = parseText(
            """{"features": [{"properties": {"name": "$name", "surveillance:type": "ALPR"},
               "geometry": {"type": "Point", "coordinates": [1.5, 2.5]}}]}"""
        )
        assertEquals(1, stats.accepted)
    }

    @Test
    fun `text that is neither json nor csv with coordinates is rejected`() {
        assertRejected("hello world\nthis is not a dataset\n", "not a recognised format")
        assertRejected("name,city\nfoo,bar\n", "not a recognised format")
    }

    @Test
    fun `file with no usable points is rejected`() {
        assertRejected("lat,lon\nabc,def\n", "no camera locations")
        assertRejected("""{"type": "FeatureCollection", "features": []}""", "no camera locations")
    }

    @Test
    fun `point cap is enforced`() {
        val csv = buildString {
            append("lat,lon\n")
            repeat(11) { append("10.${it + 1},20.5\n") }
        }
        try {
            parseText(csv, maxPoints = 10)
            fail("expected cap")
        } catch (e: KnownCameraImportException) {
            assertTrue(e.message!!.contains("more than 10"))
        }
    }

    @Test
    fun `size cap is enforced`() {
        val csv = "lat,lon\n" + "10.5,20.5\n".repeat(500)
        try {
            parse(ByteArrayInputStream(csv.toByteArray()), maxBytes = 1024)
            fail("expected cap")
        } catch (e: KnownCameraImportException) {
            assertTrue(e.message!!.contains("larger than"))
        }
    }

    @Test
    fun `over-long values are truncated, not kept`() {
        val long = "x".repeat(5000)
        val (_, cameras) = parseText("lat,lon,operator\n10.5,20.5,$long\n")
        assertEquals(KnownCameraTags.MAX_TEXT_LENGTH, cameras[0].operator!!.length)
    }

    // ==================== Tag handling ====================

    @Test
    fun `direction values`() {
        assertEquals(0, KnownCameraTags.parseDirection("N"))
        assertEquals(0, KnownCameraTags.parseDirection("360"))
        assertEquals(68, KnownCameraTags.parseDirection("ene")) // 67.5 rounds up
        assertEquals(90, KnownCameraTags.parseDirection("90;270"))
        assertEquals(10, KnownCameraTags.parseDirection("350-30")) // range across north
        assertEquals(270, KnownCameraTags.parseDirection("-90"))
        assertEquals(46, KnownCameraTags.parseDirection("45.6°"))
        assertNull(KnownCameraTags.parseDirection("towards the road"))
        assertNull(KnownCameraTags.parseDirection(""))
        assertNull(KnownCameraTags.parseDirection("NaN"))
    }

    @Test
    fun `coordinates are validated`() {
        assertNull(KnownCameraTags.toCamera(91.0, 0.5, emptyMap(), null))
        assertNull(KnownCameraTags.toCamera(10.0, 180.5, emptyMap(), null))
        assertNull(KnownCameraTags.toCamera(Double.NaN, 10.0, emptyMap(), null))
        assertNull(KnownCameraTags.toCamera(0.0, 0.0, emptyMap(), null))
        assertEquals(KnownCameraType.SURVEILLANCE, KnownCameraTags.toCamera(10.0, 10.0, emptyMap(), null)!!.type)
        // Raw OSM element without any surveillance tag
        assertNull(KnownCameraTags.toCamera(10.0, 10.0, mapOf("name" to "x"), "node/1", requireSurveillanceTag = true))
    }

    @Test
    fun `control characters are stripped from text`() {
        assertEquals("Flock Safety", KnownCameraTags.clean(" Flock\u0000 Safety\n"))
        assertNull(KnownCameraTags.clean(" \t "))
    }
}
