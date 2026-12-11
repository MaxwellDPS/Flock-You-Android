package com.flockyou.export

import com.flockyou.data.model.DetectionProtocol
import com.flockyou.domain.usecase.DETECTIONS_CSV_HEADER
import com.flockyou.domain.usecase.ExportAddressColumns
import com.flockyou.domain.usecase.buildDetectionsCsv
import com.flockyou.domain.usecase.toExportDetectionRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** The macAddress column is split into MAC / source key / identifier in every export (DetectionAddress). */
class ExportAddressColumnsTest {

    private val uuid = "3f2b8c1e-7d4a-4e5f-9a0b-1c2d3e4f5a6b"

    private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    /** Minimal RFC 4180 line splitter. */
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

    private fun csvRow(mac: String?): Map<String, String> {
        val lines = buildDetectionsCsv(listOf(detection("r1", mac = mac)), dateFormat).lines()
        val header = fields(lines[0])
        val row = fields(lines[1])
        assertEquals(header.size, row.size)
        return header.zip(row).toMap()
    }

    @Test
    fun `device MAC goes to the MAC column`() {
        val row = csvRow("AA:BB:CC:11:22:33")
        assertEquals("AA:BB:CC:11:22:33", row["MAC Address"])
        assertEquals("", row["source_key"])
        assertEquals("", row["identifier"])
        assertEquals(ExportAddressColumns("AA:BB:CC:11:22:33", null, null), ExportAddressColumns.of("AA:BB:CC:11:22:33"))
    }

    @Test
    fun `raw-frame flood key goes to source_key with an empty MAC`() {
        val row = csvRow("rts-cts-flood:5180")
        assertEquals("", row["MAC Address"])
        assertEquals("rts-cts-flood:5180", row["source_key"])
        assertEquals("", row["identifier"])
    }

    @Test
    fun `sniffer-board key goes to source_key`() {
        val row = csvRow("esp-rf-433920000")
        assertEquals("", row["MAC Address"])
        assertEquals("esp-rf-433920000", row["source_key"])
    }

    @Test
    fun `uuid goes to identifier with an empty MAC`() {
        val row = csvRow(uuid)
        assertEquals("", row["MAC Address"])
        assertEquals("", row["source_key"])
        assertEquals(uuid, row["identifier"])
    }

    @Test
    fun `json export record splits the column the same way`() {
        val real = detection("j1", mac = "AA:BB:CC:11:22:33").toExportDetectionRecord()
        assertEquals("AA:BB:CC:11:22:33", real.macAddress)
        assertNull(real.sourceKey)
        assertNull(real.identifier)

        val flood = detection("j2", mac = "rts-cts-flood:5180").toExportDetectionRecord()
        assertNull(flood.macAddress)
        assertEquals("rts-cts-flood:5180", flood.sourceKey)

        val anomaly = detection("j3", mac = uuid).toExportDetectionRecord()
        assertNull(anomaly.macAddress)
        assertNull(anomaly.sourceKey)
        assertEquals(uuid, anomaly.identifier)
    }

    @Test
    fun `wigle skips the synthetic row and keeps the real one`() {
        val device = WigleCsvWriter.DeviceInfo("1", "m", "15", "d", "x", "b", "brand")
        val real = detection("w1", protocol = DetectionProtocol.WIFI, mac = "00:11:22:33:44:55", ssid = "net")
        val flood = detection("w2", protocol = DetectionProtocol.WIFI, mac = "rts-cts-flood:5180", ssid = null)
        val board = detection("w3", protocol = DetectionProtocol.WIFI, mac = "esp-rf-2400", ssid = null)
        val result = WigleCsvWriter.write(listOf(real, flood, board), emptyList(), device)
        assertEquals(1, result.wifiRows)
        assertEquals(2, result.skipped)
        assertTrue(result.csv.contains("00:11:22:33:44:55"))
        assertFalse(result.csv.contains("rts-cts-flood"))
        assertFalse(result.csv.contains("esp-rf-"))
    }

    @Test
    fun `csv header keeps the old columns in their old order`() {
        val old = listOf(
            "ID", "Timestamp", "Device Type", "Threat Level", "Protocol", "Detection Method",
            "RSSI", "Signal Strength", "MAC Address", "SSID", "Device Name", "Manufacturer",
            "Latitude", "Longitude", "Seen Count", "Is Active", "Last Seen"
        )
        val header = DETECTIONS_CSV_HEADER.split(",")
        assertEquals(old, header.take(old.size))
        assertEquals(listOf("source_key", "identifier"), header.drop(old.size))
        assertEquals(DETECTIONS_CSV_HEADER, buildDetectionsCsv(emptyList(), dateFormat).lines()[0])
    }
}
