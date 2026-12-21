package com.flockyou.export

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ExportEscapingTest {

    @Test
    fun `xml escapes markup and drops characters XML cannot carry`() {
        assertEquals("a&amp;b&lt;c&gt;d&quot;e&apos;f", ExportEscaping.xml("a&b<c>d\"e'f"))
        val control = "x" + 0x01.toChar() + "y" + 0x1B.toChar() + "z" + 0xFFFE.toChar()
        assertEquals("xyz", ExportEscaping.xml(control))
        assertEquals("tab\there", ExportEscaping.xml("tab\there"))
    }

    @Test
    fun `xml keeps paired surrogates and drops lone ones`() {
        val emoji = String(Character.toChars(0x1F600))
        assertEquals(emoji, ExportEscaping.xml(emoji))
        assertEquals("ab", ExportEscaping.xml("a" + emoji[0] + "b"))
    }

    @Test
    fun `html escaping makes an injected tag inert`() {
        val out = ExportEscaping.html("<img src=x onerror=alert(1)>")
        assertFalse(out.contains('<'))
        assertFalse(out.contains('>'))
        assertEquals("it&#39;s", ExportEscaping.html("it's"))
    }

    @Test
    fun `rfc4180 quotes only when needed and never alters the value`() {
        assertEquals("plain", ExportEscaping.csvRfc4180("plain"))
        assertEquals("\"a,b\"", ExportEscaping.csvRfc4180("a,b"))
        assertEquals("\"say \"\"hi\"\"\"", ExportEscaping.csvRfc4180("say \"hi\""))
        assertEquals("\"line1\nline2\"", ExportEscaping.csvRfc4180("line1\nline2"))
        assertEquals("\" padded\"", ExportEscaping.csvRfc4180(" padded"))
        assertEquals("=1+1", ExportEscaping.csvRfc4180("=1+1"))
    }

    @Test
    fun `quoted csv neutralises spreadsheet formulas`() {
        assertEquals("\"'=HYPERLINK(1)\"", ExportEscaping.csvQuoted("=HYPERLINK(1)"))
        assertEquals("\"'@cmd\"", ExportEscaping.csvQuoted("@cmd"))
        assertEquals("\"'-1\"", ExportEscaping.csvQuoted("-1"))
        assertEquals("\"safe\"", ExportEscaping.csvQuoted("safe"))
        assertEquals("\"\"", ExportEscaping.csvQuoted(""))
    }

    @Test
    fun `json string round-trips through a real parser`() {
        val nasty = "q\" b\\ n\n t\t </script> " + 0x01.toChar() + 0x2028.toChar() + String(Character.toChars(0x1F600))
        val literal = ExportEscaping.json(nasty)
        assertFalse(literal.contains("</script>"))
        assertEquals(nasty, JsonParser.parseString(literal).asString)
    }

    @Test
    fun `markdown escapes table and link syntax`() {
        assertEquals("a\\|b \\[x\\]\\(y\\) \\*z\\*", ExportEscaping.markdown("a|b [x](y) *z*"))
        assertEquals("one two", ExportEscaping.markdown("one\ntwo"))
    }

    @Test
    fun `timestamps are UTC and coordinates never use exponent notation`() {
        assertEquals("2024-05-01T12:00:00Z", ExportEscaping.isoUtc(T0))
        assertEquals("2024-05-01 12:00:00", ExportEscaping.sqlUtc(T0))
        assertEquals("0.0000100", ExportEscaping.coordinate(0.00001))
        assertEquals("-75.1234568", ExportEscaping.coordinate(-75.12345678))
    }

    @Test
    fun `redaction rounds or removes coordinates and can drop notes`() {
        val d = detection("01", lat = 40.123456, lon = -75.987654, note = "saw it")
        val approx = ExportRedaction(LocationPrecision.APPROXIMATE).apply(d)
        assertEquals(40.12, approx.latitude!!, 1e-9)
        assertEquals(-75.99, approx.longitude!!, 1e-9)
        val removed = ExportRedaction(LocationPrecision.REMOVED, includeUserNotes = false).apply(d)
        assertNull(removed.latitude)
        assertNull(removed.longitude)
        assertNull(removed.userNote)
        assertEquals(d, ExportRedaction().apply(d))
    }

    @Test
    fun `redaction treats the first-seen position like the last one`() {
        val d = detection("01", lat = 40.123456, lon = -75.987654, note = null)
            .copy(firstLatitude = 41.555555, firstLongitude = -74.444444)
        val approx = ExportRedaction(LocationPrecision.APPROXIMATE).apply(d)
        assertEquals(41.56, approx.firstLatitude!!, 1e-9)
        assertEquals(-74.44, approx.firstLongitude!!, 1e-9)
        val removed = ExportRedaction(LocationPrecision.REMOVED).apply(d)
        assertNull(removed.firstLatitude)
        assertNull(removed.firstLongitude)
    }

    @Test
    fun `redaction also removes positions held outside the coordinate fields`() {
        val snapshot = com.flockyou.detection.remoteid.RemoteIdSnapshot(
            droneLatitude = 40.123456, droneLongitude = -75.987654,
            operatorLatitude = 40.111111, operatorLongitude = -75.999999,
            distanceToDroneM = 120.0, distanceToOperatorM = 300.0, operatorId = "OP-1"
        )
        val drone = detection("02", lat = 40.12, lon = -75.98).copy(rawData = snapshot.toRawData())

        val removed = com.flockyou.detection.remoteid.RemoteIdSnapshot.fromRawData(
            ExportRedaction(LocationPrecision.REMOVED).apply(drone).rawData
        )!!
        assertNull(removed.droneLatitude)
        assertNull(removed.operatorLongitude)
        assertNull(removed.distanceToDroneM)
        assertNull(removed.distanceToOperatorM)
        assertEquals("OP-1", removed.operatorId)

        val approx = com.flockyou.detection.remoteid.RemoteIdSnapshot.fromRawData(
            ExportRedaction(LocationPrecision.APPROXIMATE).apply(drone).rawData
        )!!
        assertEquals(40.12, approx.droneLatitude!!, 1e-9)
        assertEquals(-76.0, approx.operatorLongitude!!, 1e-9)
        assertNull(approx.distanceToDroneM)

        assertEquals(drone, ExportRedaction().apply(drone))

        val advisory = detection("03", lat = 40.1, lon = -75.9).copy(
            detectionMethod = com.flockyou.data.model.DetectionMethod.KNOWN_CAMERA_LOCATION,
            manufacturer = "Flock Safety · ref node/123456"
        )
        assertEquals("Flock Safety", ExportRedaction(LocationPrecision.REMOVED).apply(advisory).manufacturer)
        assertNull(
            ExportRedaction(LocationPrecision.APPROXIMATE)
                .apply(advisory.copy(manufacturer = "ref node/123456")).manufacturer
        )

        val corroborated = detection("04", lat = 40.1, lon = -75.9).copy(
            matchedPatterns = "[\"SSID pattern\",\"Matches known camera location (imported dataset · 42 m away · node/123456 · Flock Safety)\"]"
        )
        val scrubbed = ExportRedaction(LocationPrecision.REMOVED).apply(corroborated).matchedPatterns!!
        assertEquals("[\"SSID pattern\",\"Matches known camera location (imported dataset)\"]", scrubbed)
    }

    @Test
    fun `location storage switched off forces removal`() {
        assertEquals(LocationPrecision.REMOVED, ExportRedaction.allowedLocation(LocationPrecision.EXACT, false))
        assertEquals(LocationPrecision.APPROXIMATE, ExportRedaction.allowedLocation(LocationPrecision.APPROXIMATE, true))
    }
}
