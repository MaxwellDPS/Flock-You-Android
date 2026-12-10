package com.flockyou.export

import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WigleCsvWriterTest {

    private val device = WigleCsvWriter.DeviceInfo(
        appRelease = "1.0.0", model = "Pixel 9", release = "15", device = "tokay",
        display = "AP3A.1", board = "tokay", brand = "Moog, LLC"
    )

    private fun cell(type: String? = "LTE (4G)", mcc: String? = "310", mnc: String? = "410", area: Int? = 56967,
                     cellId: String? = "4118917", lat: Double? = 37.72, lon: Double? = -122.44) =
        WigleCsvWriter.CellObservation(mcc, mnc, area, cellId, type, "AT&T Mobility", T0, -81, lat, lon)

    /** Minimal RFC 4180 line splitter for checking what a WiGLE parser would see. */
    private fun fields(line: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                quoted && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> { sb.append('"'); i++ }
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> { out += sb.toString(); sb.setLength(0) }
                else -> sb.append(c)
            }
            i++
        }
        out += sb.toString()
        return out
    }

    @Test
    fun `pre-header and header match the published 1_6 layout`() {
        val lines = WigleCsvWriter.write(emptyList(), emptyList(), device).csv.lines()
        // Layout from https://api.wigle.net/csvFormat.html (v1.6); brand with a comma is quoted as in its example.
        assertEquals(
            "WigleWifi-1.6,appRelease=1.0.0,model=Pixel 9,release=15,device=tokay,display=AP3A.1,board=tokay," +
                "\"brand=Moog, LLC\",star=Sol,body=3,subBody=0",
            lines[0]
        )
        assertEquals(
            "MAC,SSID,AuthMode,FirstSeen,Channel,Frequency,RSSI,CurrentLatitude,CurrentLongitude," +
                "AltitudeMeters,AccuracyMeters,RCOIs,MfgrId,Type",
            lines[1]
        )
        assertEquals(14, lines[1].split(",").size)
    }

    @Test
    fun `wifi row uses the last sighting and escapes the ssid without changing it`() {
        val d = detection(
            "w1", firstSeen = T0, lastSeen = T0 + 5 * MIN, lat = 37.76578028, lon = -123.45919439,
            protocol = DetectionProtocol.WIFI, mac = "1A:9F:EE:5C:71:C6", ssid = "=Scam, \"poodle\""
        )
        val result = WigleCsvWriter.write(listOf(d), emptyList(), device)
        assertEquals(1, result.wifiRows)
        val row = fields(result.csv.lines()[2])
        assertEquals(14, row.size)
        assertEquals("1a:9f:ee:5c:71:c6", row[0])
        assertEquals("=Scam, \"poodle\"", row[1])
        assertEquals("", row[2])
        assertEquals("2024-05-01 12:05:00", row[3])
        assertEquals("", row[4])
        assertEquals("", row[5])
        assertEquals("-60", row[6])
        assertEquals("37.7657803", row[7])
        assertEquals("-123.4591944", row[8])
        assertEquals("WIFI", row[13])
    }

    @Test
    fun `flipper wifi raw data supplies channel frequency and capabilities`() {
        val d = detection(
            "w2", protocol = DetectionProtocol.WIFI, mac = "00:11:22:33:44:55", ssid = "x",
            rawData = "channel:161,security:WPA2,hidden:false"
        )
        val row = fields(WigleCsvWriter.write(listOf(d), emptyList(), device).csv.lines()[2])
        assertEquals("[WPA2]", row[2])
        assertEquals("161", row[4])
        assertEquals("5805", row[5])
        assertEquals(2437, WigleCsvWriter.wifiChannelToFrequencyMhz(6))
        assertEquals(2484, WigleCsvWriter.wifiChannelToFrequencyMhz(14))
        assertNull(WigleCsvWriter.wifiChannelToFrequencyMhz(200))
    }

    @Test
    fun `ble row has channel 0 and the decimal manufacturer id from the raw advertisement`() {
        val raw = "=== BLE Raw Data ===\nMAC: 63:56:AC:C4:D4:30\n\nManufacturer Data (1):\n  0x0048: 0102\n"
        val d = detection("b1", mac = "63:56:AC:C4:D4:30", name = null, rawData = raw)
        val result = WigleCsvWriter.write(listOf(d), emptyList(), device)
        assertEquals(1, result.bleRows)
        val row = fields(result.csv.lines()[2])
        assertEquals("63:56:ac:c4:d4:30", row[0])
        assertEquals("", row[1])
        assertEquals("[LE]", row[2])
        assertEquals("0", row[4])
        assertEquals("", row[5])
        assertEquals("72", row[12])
        assertEquals("BLE", row[13])
    }

    @Test
    fun `cell row follows the operator_lac_cellid key`() {
        val result = WigleCsvWriter.write(emptyList(), listOf(cell(type = "HSPA+ (3G)")), device)
        assertEquals(1, result.cellRows)
        val row = fields(result.csv.lines()[2])
        assertEquals("310410_56967_4118917", row[0])
        assertEquals("AT&T Mobility", row[1])
        assertEquals("WCDMA;310410", row[2])
        assertEquals("2024-05-01 12:00:00", row[3])
        assertEquals("", row[4])
        assertEquals("-81", row[6])
        assertEquals("WCDMA", row[13])
    }

    @Test
    fun `network types map to wigle cell types and cdma is skipped`() {
        assertEquals("GSM", WigleCsvWriter.wigleCellType("EDGE (2G)"))
        assertEquals("LTE", WigleCsvWriter.wigleCellType("LTE (4G)"))
        assertEquals("NR", WigleCsvWriter.wigleCellType("NR (5G)"))
        assertNull(WigleCsvWriter.wigleCellType("CDMA (2G)"))
        assertNull(WigleCsvWriter.wigleCellType("Unknown"))
        assertNull(WigleCsvWriter.wigleCellType(null))
    }

    @Test
    fun `rows that wigle could not place or key are skipped and counted`() {
        val noLocation = detection("n1", lat = null, lon = null)
        val noMac = detection("n2", mac = null)
        val badMac = detection("n3", mac = "not-a-mac")
        val notRadio = detection("n4", protocol = DetectionProtocol.AUDIO, method = DetectionMethod.ULTRASONIC_UNKNOWN)
        val cells = listOf(cell(mcc = null), cell(cellId = "abc"), cell(lat = null), cell(type = "CDMA (2G)"), cell(mnc = "1"))
        val result = WigleCsvWriter.write(listOf(noLocation, noMac, badMac, notRadio), cells, device)
        assertEquals(0, result.rowCount)
        assertEquals(8, result.skipped)
        assertEquals(3, result.csv.lines().size) // pre-header, header, trailing empty
    }

    @Test
    fun `a name with a line break cannot split a row`() {
        val d = detection("b2", name = "evil\n00:00:00:00:00:00,injected")
        val lines = WigleCsvWriter.write(listOf(d), emptyList(), device).csv.trimEnd().lines()
        assertEquals(3, lines.size)
        assertTrue(fields(lines[2])[1].startsWith("evil 00:00"))
    }
}
