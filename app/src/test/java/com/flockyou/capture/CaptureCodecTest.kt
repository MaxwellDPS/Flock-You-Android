package com.flockyou.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

class CaptureCodecTest {

    private val header = CaptureHeader(
        createdAtMs = 1_765_324_800_000L,
        appVersion = "1.2.3",
        appVersionCode = 42,
        deviceModel = "Google Pixel 8",
        sdkInt = 34,
        privilegeMode = "Sideload",
        options = CaptureOptions(
            redacted = true,
            locationMode = CaptureLocationMode.COARSE,
            maxBytes = 1_000_000,
            maxDurationMs = 120_000
        ),
        sources = listOf("ble", "wifi", "cell")
    )

    private val ble = CaptureEvent.Ble(
        t = 10,
        address = "AA:BB:CC:DD:EE:FF",
        rssi = -63,
        name = "Quote \" and \\ backslash é\n",
        serviceUuids = listOf("0000fd5a-0000-1000-8000-00805f9b34fb"),
        manufacturerData = mapOf(0x004C to "1219AABBCC", 0x0075 to "0102"),
        fastPairServiceData = "A1B2C3",
        rawHex = "0201061AFF4C00",
        connectable = false,
        txPower = -8
    )
    private val wifi = CaptureEvent.Wifi(
        t = 20,
        accessPoints = listOf(
            CaptureWifiAp("Flock-1234", "00:11:22:33:44:55", 2437, -60, "[WPA2-PSK-CCMP][ESS]", false),
            CaptureWifiAp("", "00:11:22:33:44:56", 5180, -75, "[ESS]", true)
        )
    )
    private val cell = CaptureEvent.Cell(30, cellId = 68_719_476_735L, lac = null, tac = 4321, mcc = "310", mnc = "260", signalDbm = -101, networkType = 20)
    private val location = CaptureEvent.Location(40, 47.6062, -122.3321, 12.5f)
    private val gnss = CaptureEvent.Gnss(50, 20, 12, 30.5, 15.0, 45.25, 60.1, mapOf("GPS" to 10, "GALILEO" to 7))
    private val ultrasonic = CaptureEvent.Ultrasonic(60, -70.5, listOf(CaptureUltrasonicPeak(18500, -41.25)))
    private val allEvents = listOf(ble, wifi, cell, location, gnss, ultrasonic)

    private fun file(vararg lines: String): ByteArray = lines.joinToString("\n", postfix = "\n").toByteArray()

    private fun gzip(bytes: ByteArray): ByteArray =
        ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()

    private fun read(bytes: ByteArray, maxEvents: Int = CaptureCodec.DEFAULT_MAX_EVENTS) =
        CaptureCodec.read(ByteArrayInputStream(bytes), maxEvents)

    // ==================== Round trip ====================

    @Test
    fun `every event type survives an encode-decode round trip`() {
        for (event in allEvents) {
            val decoded = CaptureCodec.decodeLine(CaptureCodec.encodeEvent(event))
            assertEquals(CaptureCodec.Line.Event(event), decoded)
        }
    }

    @Test
    fun `each event is exactly one line`() {
        for (event in allEvents) {
            assertFalse(CaptureCodec.encodeEvent(event).contains('\n'))
        }
        assertFalse(CaptureCodec.encodeHeader(header).contains('\n'))
    }

    @Test
    fun `header and end round trip`() {
        assertEquals(CaptureCodec.Line.Header(header), CaptureCodec.decodeLine(CaptureCodec.encodeHeader(header)))
        val end = CaptureEnd(5200, 6, "size_cap")
        assertEquals(CaptureCodec.Line.End(end), CaptureCodec.decodeLine(CaptureCodec.encodeEnd(end)))
    }

    @Test
    fun `optional BLE fields are omitted and come back as absent`() {
        val minimal = CaptureEvent.Ble(t = 1, address = "AA:BB:CC:DD:EE:FF", rssi = -80)
        val line = CaptureCodec.encodeEvent(minimal)
        assertFalse(line.contains("\"name\""))
        assertFalse(line.contains("\"raw\""))
        assertFalse(line.contains("\"mfr\""))
        assertEquals(CaptureCodec.Line.Event(minimal), CaptureCodec.decodeLine(line))
    }

    @Test
    fun `whole file round trips plain and gzip`() {
        val bytes = file(
            CaptureCodec.encodeHeader(header),
            *allEvents.map { CaptureCodec.encodeEvent(it) }.toTypedArray(),
            CaptureCodec.encodeEnd(CaptureEnd(60, 6, "user"))
        )
        for (input in listOf(bytes, gzip(bytes))) {
            val capture = read(input)
            assertEquals(header, capture.header)
            assertEquals(allEvents, capture.events)
            assertEquals(CaptureEnd(60, 6, "user"), capture.end)
            assertEquals(0, capture.malformedLines)
            assertEquals(0, capture.unknownTypeLines)
            assertFalse(capture.truncated)
            assertEquals(60L, capture.durationMs)
        }
    }

    // ==================== Version handling ====================

    @Test
    fun `newer format version is rejected`() {
        val newer = CaptureCodec.encodeHeader(header).replace("\"version\":1", "\"version\":2")
        try {
            read(file(newer, CaptureCodec.encodeEvent(ble)))
            fail("expected CaptureFormatException")
        } catch (e: CaptureFormatException) {
            assertTrue(e.message!!.contains("version 2"))
        }
    }

    @Test
    fun `version zero and missing version are rejected`() {
        for (bad in listOf(
            CaptureCodec.encodeHeader(header).replace("\"version\":1", "\"version\":0"),
            CaptureCodec.encodeHeader(header).replace("\"version\":1,", ""),
            CaptureCodec.encodeHeader(header).replace("\"version\":1", "\"version\":\"one\"")
        )) {
            try {
                read(file(bad))
                fail("expected CaptureFormatException for $bad")
            } catch (e: CaptureFormatException) {
                // expected
            }
        }
    }

    @Test
    fun `foreign format is rejected`() {
        val foreign = CaptureCodec.encodeHeader(header).replace(CaptureFormat.FORMAT_ID, "something-else")
        try {
            read(file(foreign))
            fail("expected CaptureFormatException")
        } catch (e: CaptureFormatException) {
            assertTrue(e.message!!.contains("something-else"))
        }
    }

    @Test
    fun `file without a header is rejected`() {
        for (bytes in listOf(file(CaptureCodec.encodeEvent(ble)), file("not json"), ByteArray(0), file("", ""))) {
            try {
                read(bytes)
                fail("expected CaptureFormatException")
            } catch (e: CaptureFormatException) {
                // expected
            }
        }
    }

    @Test
    fun `unknown header fields and unknown event fields are ignored`() {
        val h = CaptureCodec.encodeHeader(header).dropLast(1) + ",\"futureField\":{\"a\":1}}"
        val e = CaptureCodec.encodeEvent(cell).dropLast(1) + ",\"futureField\":[1,2,3]}"
        val capture = read(file(h, e))
        assertEquals(header, capture.header)
        assertEquals(listOf<CaptureEvent>(cell), capture.events)
    }

    @Test
    fun `unknown event type is counted and skipped`() {
        val capture = read(file(CaptureCodec.encodeHeader(header), "{\"t\":5,\"type\":\"lidar\",\"x\":1}", CaptureCodec.encodeEvent(ble)))
        assertEquals(1, capture.unknownTypeLines)
        assertEquals(0, capture.malformedLines)
        assertEquals(listOf<CaptureEvent>(ble), capture.events)
    }

    // ==================== Malformed input ====================

    @Test
    fun `malformed lines are skipped and the rest is read`() {
        val bad = listOf(
            "garbage",
            "{\"t\":1,\"type\":\"ble\"", // truncated JSON
            "[1,2,3]", // not an object
            "{\"t\":1}", // no type
            "{\"t\":\"soon\",\"type\":\"ble\",\"addr\":\"AA:BB:CC:DD:EE:FF\",\"rssi\":-50}", // wrong type for t
            "{\"t\":1,\"type\":\"ble\",\"rssi\":-50}", // no address
            "{\"t\":1,\"type\":\"ble\",\"addr\":\"AA:BB:CC:DD:EE:FF\",\"rssi\":\"loud\"}",
            "{\"t\":1,\"type\":\"ble\",\"addr\":\"AA:BB:CC:DD:EE:FF\",\"rssi\":-50,\"mfr\":{\"zz\":\"00\"}}",
            "{\"t\":1,\"type\":\"ble\",\"addr\":\"AA:BB:CC:DD:EE:FF\",\"rssi\":-50,\"mfr\":{\"004C\":\"xyz\"}}",
            "{\"t\":1,\"type\":\"ble\",\"addr\":\"AA:BB:CC:DD:EE:FF\",\"rssi\":-50,\"raw\":\"ABC\"}", // odd hex
            "{\"t\":1,\"type\":\"wifi\"}", // no aps
            "{\"t\":1,\"type\":\"wifi\",\"aps\":[42]}",
            "{\"t\":1,\"type\":\"wifi\",\"aps\":[{\"ssid\":\"x\",\"level\":-50}]}", // no bssid
            "{\"t\":1,\"type\":\"cell\",\"cid\":5}", // no signal
            "{\"t\":1,\"type\":\"loc\",\"lat\":123.0,\"lon\":10.0}", // latitude out of range
            "{\"t\":1,\"type\":\"loc\",\"lat\":10.0}",
            "{\"t\":1,\"type\":\"ultra\",\"peaks\":[\"x\"]}",
            "{\"t\":1,\"type\":\"gnss\"}"
        )
        for (line in bad) {
            assertEquals("should be malformed: $line", CaptureCodec.Line.Malformed, CaptureCodec.decodeLine(line))
        }
        val capture = read(file(CaptureCodec.encodeHeader(header), *bad.toTypedArray(), CaptureCodec.encodeEvent(wifi)))
        assertEquals(bad.size, capture.malformedLines)
        assertEquals(listOf<CaptureEvent>(wifi), capture.events)
    }

    @Test
    fun `blank lines and CRLF line endings are tolerated`() {
        val text = CaptureCodec.encodeHeader(header) + "\r\n\r\n" + CaptureCodec.encodeEvent(cell) + "\r\n   \r\n"
        val capture = read(text.toByteArray())
        assertEquals(listOf<CaptureEvent>(cell), capture.events)
        assertEquals(0, capture.malformedLines)
    }

    @Test
    fun `a second header line is not accepted as data`() {
        val capture = read(file(CaptureCodec.encodeHeader(header), CaptureCodec.encodeHeader(header), CaptureCodec.encodeEvent(cell)))
        assertEquals(1, capture.malformedLines)
        assertEquals(1, capture.events.size)
    }

    @Test
    fun `oversized line is skipped without being buffered`() {
        val huge = "{\"t\":1,\"type\":\"ble\",\"addr\":\"AA:BB:CC:DD:EE:FF\",\"rssi\":-50,\"name\":\"" +
            "x".repeat(CaptureFormat.MAX_LINE_CHARS + 10) + "\"}"
        val capture = read(file(CaptureCodec.encodeHeader(header), huge, CaptureCodec.encodeEvent(cell)))
        assertEquals(1, capture.malformedLines)
        assertEquals(listOf<CaptureEvent>(cell), capture.events)
    }

    @Test
    fun `event times are forced to be non-negative and non-decreasing`() {
        val capture = read(
            file(
                CaptureCodec.encodeHeader(header),
                CaptureCodec.encodeEvent(cell.copy(t = -500)),
                CaptureCodec.encodeEvent(cell.copy(t = 1000)),
                CaptureCodec.encodeEvent(cell.copy(t = 200)),
                CaptureCodec.encodeEvent(cell.copy(t = 1500))
            )
        )
        assertEquals(listOf(0L, 1000L, 1000L, 1500L), capture.events.map { it.t })
    }

    @Test
    fun `event limit truncates instead of failing`() {
        val capture = read(
            file(CaptureCodec.encodeHeader(header), *(1..10).map { CaptureCodec.encodeEvent(cell.copy(t = it.toLong())) }.toTypedArray()),
            maxEvents = 3
        )
        assertEquals(3, capture.events.size)
        assertTrue(capture.truncated)
    }

    @Test
    fun `gzip cut off mid-stream keeps what was read`() {
        // Random-looking names so the stream does not compress into a single block prefix
        val lines = (1..400).map { CaptureCodec.encodeEvent(ble.copy(t = it.toLong(), name = "dev-${it * 7919 % 10007}")) }
        val whole = gzip(file(CaptureCodec.encodeHeader(header), *lines.toTypedArray()))
        val capture = read(whole.copyOf(whole.size * 2 / 3))
        assertTrue(capture.truncated)
        assertNull(capture.end)
        assertEquals(header, capture.header)
        assertTrue(capture.events.size < 400)
    }

    @Test
    fun `garbage after gzip magic is a format error not a crash`() {
        try {
            read(byteArrayOf(0x1F, 0x8B.toByte(), 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12))
            fail("expected CaptureFormatException")
        } catch (e: CaptureFormatException) {
            assertNotNull(e.message)
        }
    }

    @Test
    fun `manufacturer ids are written as four hex digits and hex is normalised to upper case`() {
        val line = CaptureCodec.encodeEvent(CaptureEvent.Ble(1, "AA:BB:CC:DD:EE:FF", -50, manufacturerData = mapOf(0x004C to "12ab")))
        assertTrue(line.contains("\"004C\":\"12ab\""))
        val decoded = (CaptureCodec.decodeLine(line) as CaptureCodec.Line.Event).event as CaptureEvent.Ble
        assertEquals(mapOf(0x004C to "12AB"), decoded.manufacturerData)
    }
}
