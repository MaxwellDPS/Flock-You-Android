package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.detection.tpms.TpmsFrameParser
import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.FlipperNrf24Device
import com.flockyou.scanner.flipper.Nrf24DeviceType
import com.flockyou.scanner.probes.passive.analyzers.AnalyzerTestMessages.decoded
import com.flockyou.scanner.probes.passive.analyzers.AnalyzerTestMessages.scanResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The analyzers against the text exactly as the firmware sends it.
 *
 * Flock Bridge's own decoders (`flipper_app/flock_bridge/scanners/subghz/protocols/`,
 * the `*_format` functions of the codecs) separate lines with LF and end without one. The
 * Flipper SDK's decoders (`get_string` of lib/subghz/protocols/ in the firmware sources)
 * separate with CR LF, start with "<name> <n>bit" and some put a space after the colon.
 * The protocol name travels in a 16-byte field, so it is cut to 15 characters.
 */
class FirmwareTextFormatTest {

    /** `protocol_name[16]` on the wire. */
    private fun wireName(name: String) = name.take(15)

    private fun own(text: String, frequency: Long, protocolId: Int = 0) =
        decoded(text, name = wireName(text.substringBefore('\n')), frequency = frequency, protocolId = protocolId)

    private fun sdk(name: String, text: String, frequency: Long = 433_920_000L) =
        decoded(text, name = wireName(name), frequency = frequency)

    // ---------------------------------------------------------------- own decoders

    @Test
    fun `pocsag text of pocsag_message_format`() {
        val hit = PagerSnoopsAnalyzer()
            .onMessage(own("POCSAG\nRIC:1234567\nFunc:3\nBaud:1200\nType:ALPHA\nMsg:TEST PAGE 1", 439_987_500L), 0)
            .single()
        assertEquals("RIC 1234567", hit.title)
        assertEquals("ALPHA · 1200 baud · function 3\nTEST PAGE 1", hit.detail)
        // a tone-only page has an empty Msg line
        val tone = PagerSnoopsAnalyzer()
            .onMessage(own("POCSAG\nRIC:8\nFunc:0\nBaud:512\nType:TONE\nMsg:", 439_987_500L), 0).single()
        assertTrue(tone.detail, tone.detail.endsWith("(no text)"))
    }

    @Test
    fun `ert scm text of ert_scm_message_format`() {
        val analyzer = PowerGridMapAnalyzer()
        val hit = analyzer.onMessage(own("ERT-SCM\nID:17581447\nType:7\nTamper:1/2\nConsumption:2954634", 912_600_000L), 0).single()
        assertEquals("Meter 17581447", hit.title)
        assertTrue(hit.detail, hit.detail.contains("type 7"))
        assertTrue(hit.detail, hit.detail.contains("consumption counter 2954634"))
        assertTrue(hit.detail, hit.detail.contains("tamper flags 1/2"))
    }

    @Test
    fun `weather text of weather_reading_format, with the name cut to 15 characters`() {
        val analyzer = ThermalMapAnalyzer()
        val lacrosse = analyzer.onMessage(own("LaCrosse-TX141THBv2\nId:A7\nCh:2\nTemp:21.5C\nHum:48%\nBatt:1", 433_920_000L), 0).single()
        // "LaCrosse-TX141T" on the wire: the full name comes from the text's first line
        assertEquals("LaCrosse-TX141THBv2 A7 ch 2", lacrosse.title)
        assertTrue(lacrosse.detail, lacrosse.detail.startsWith("21.5 °C"))
        assertTrue(lacrosse.detail, lacrosse.detail.contains("humidity 48 %"))
        assertTrue(lacrosse.detail, lacrosse.detail.contains("battery ok"))

        // no Hum line for a sensor without humidity; negative temperature; battery low
        val acurite = analyzer.onMessage(own("Acurite-606TX\nId:5C\nCh:0\nTemp:-3.2C\nBatt:0", 433_920_000L), 0).single()
        assertEquals("Acurite-606TX 5C ch 0", acurite.title)
        assertTrue(acurite.detail, acurite.detail.startsWith("-3.2 °C"))
        assertFalse(acurite.detail, acurite.detail.contains("humidity"))
        assertTrue(acurite.detail, acurite.detail.contains("battery low"))

        val tower = analyzer.onMessage(own("Acurite-592TXR\nId:1A3F\nCh:3\nTemp:36.0C\nHum:20%\nBatt:1", 433_920_000L), 0).single()
        assertEquals("Hot spot: Acurite-592TXR 1A3F ch 3", tower.title)
    }

    @Test
    fun `tpms text of tpms_reading_format`() {
        val ford = "TPMS-Ford\nId:1A2B3C4D\nkPa:228.0\nTemp:21C\nFlags:46"
        val reading = TpmsFrameParser.parse(TpmsFrameParser.FLIPPER_PROTOCOL_ID_TPMS, "TPMS-Ford", ford)
        assertNotNull(reading)
        assertEquals("1A2B3C4D", reading!!.sensorId)
        assertEquals(228.0, reading.pressureKpa!!, 0.001)
        assertEquals(21.0, reading.temperatureC!!, 0.001)

        // the decoder name alone is enough: no protocol id needed
        val hit = TpmsListenerAnalyzer().onMessage(own(ford, 315_000_000L), 0).single()
        assertEquals("Tyre sensor 1A2B3C4D", hit.title)
        assertTrue(hit.detail, hit.detail.contains("228 kPa"))
        assertTrue(hit.detail, hit.detail.contains("21.0 °C"))

        // without a Temp line, and a negative temperature
        val noTemp = TpmsFrameParser.parse(0, "TPMS-Ford", "TPMS-Ford\nId:00A1B2C3\nkPa:262.5\nFlags:00")!!
        assertEquals(262.5, noTemp.pressureKpa!!, 0.001)
        assertNull(noTemp.temperatureC)
        val cold = TpmsFrameParser.parse(0, "TPMS-Toyota", "TPMS-Toyota\nId:0D5AEE30\nkPa:241.3\nTemp:-7C\nFlags:80")!!
        assertEquals("0D5AEE30", cold.sensorId)
        assertEquals(-7.0, cold.temperatureC!!, 0.001)

        // a tyre sensor is not a thermometer of the thermal map
        assertTrue(ThermalMapAnalyzer().onMessage(own(ford, 433_920_000L, protocolId = 15), 0).isEmpty())
    }

    @Test
    fun `honeywell 5800 text of honeywell5800_frame_format`() {
        val analyzer = BlindSpotterAnalyzer()
        val open = "Honeywell-5800\nId:A1B2C\nCh:1\nEvent:80\nOpen:1\nTamper:0\nAlarm:0\nBatt:1\nHeartbeat:0"
        val hit = analyzer.onMessage(own(open, 345_000_000L), 0).single()
        assertEquals("Honeywell-5800 sensor Id A1B2C", hit.title)
        assertTrue(hit.detail, hit.detail.startsWith("first transmission heard"))
        assertTrue(hit.detail, hit.detail.endsWith("open"))

        val checkIn = "Honeywell-5800\nId:A1B2C\nCh:1\nEvent:4C\nOpen:0\nTamper:1\nAlarm:0\nBatt:0\nHeartbeat:1"
        val later = analyzer.onMessage(own(checkIn, 345_000_000L), 10 * BlindSpotterAnalyzer.TRIP_GAP_MS).single()
        assertEquals(hit.identifier, later.identifier)
        assertTrue(later.detail, later.detail.contains("tamper, low battery, supervision message"))
    }

    // ---------------------------------------------------------------- SDK decoders

    private fun blind(name: String, text: String, frequency: Long = 433_920_000L): String =
        BlindSpotterAnalyzer().onMessage(sdk(name, text, frequency), 0).single().title

    @Test
    fun `blind spotter reads the serial of the SDK decoders' text`() {
        assertEquals(
            "Princeton sensor Sn A1B2",
            blind("Princeton", "Princeton 24bit\r\nKey:0x000A1B24\r\nYek:0x0024D850\r\nSn:0x0A1B2 Btn:4\r\nTe:400us\r\n")
        )
        // Magellan prints the serial as two 3-digit decimal groups, joined
        assertEquals(
            "Magellan sensor Sn 123045",
            blind("Magellan", "Magellan 32bit\r\nKey:0x7B2D4521\r\nSn:123045, Event:0x21\r\nStat:Open\r\n")
        )
        assertEquals(
            "Holtek sensor Sn A1B2",
            blind("Holtek", "Holtek 40bit\r\nKey:0x5C0A1B24\r\nSn:0x0A1B2 Btn:4 ON\r\n")
        )
        assertEquals(
            "Honeywell sensor Sn A1B2",
            blind("Honeywell", "Honeywell 48bit\r\nKey:0x1234000A1B20\r\nSn:0x0A1B2\r\nDT:Doorbell  Al:0\r\n", 315_000_000L)
        )
        // "Key: " and "Serial: " with a space after the colon
        assertEquals(
            "GangQi sensor Serial A1B2",
            blind("GangQi", "GangQi 34bit\r\nKey: 0x20A1B2C4D\r\nSerial: 0x0A1B2\r\nBtn: 0x4 - Arm\r\n")
        )
        assertEquals(
            "Hollarm sensor Serial A1B2C",
            blind("Hollarm", "Hollarm 42bit\r\nKey: 0x120A1B2C4D\r\nSerial: 0x0A1B2C  Sum: 5E\r\nBtn: 0x4 - Arm\r\n")
        )
        // no serial in the text: the key identifies
        assertEquals(
            "SMC5326 sensor Key A1B2C4",
            blind("SMC5326", "SMC5326 25bit\r\nKey:0A1B2C4         Te:300us\r\n  +:   DIP   :\r\n")
        )
    }

    @Test
    fun `blind spotter ignores the firmware's own non-alarm decoders`() {
        val analyzer = BlindSpotterAnalyzer()
        val frames = listOf(
            "LaCrosse-TX141THBv2\nId:A7\nCh:2\nTemp:21.5C\nHum:48%\nBatt:1",
            "Acurite-606TX\nId:5C\nCh:0\nTemp:-3.2C\nBatt:0",
            "TPMS-Ford\nId:1A2B3C4D\nkPa:228.0\nTemp:21C\nFlags:46",
            "TPMS-Toyota\nId:0D5AEE30\nkPa:241.3\nTemp:-7C\nFlags:80"
        )
        var t = 0L
        for (text in frames) {
            // the scan result of the frame comes first, with the cut name, then its text
            assertTrue(analyzer.onMessage(scanResult(wireName(text.substringBefore('\n'))), t++).isEmpty())
            assertTrue(text, analyzer.onMessage(own(text, 433_920_000L), t++).isEmpty())
        }
        // ...and nothing was held back to be counted later
        val next = analyzer.onMessage(sdk("Princeton", "Princeton 24bit\r\nKey:0x000A1B24\r\nSn:0x0A1B2 Btn:4\r\n"), t)
        assertEquals(listOf("Princeton sensor Sn A1B2"), next.map { it.title })
    }

    @Test
    fun `display name is completed from the text only for a cut single-word name`() {
        fun name(protocolName: String, text: String) = DecoderText.displayName(decoded(text, name = protocolName).frame)
        assertEquals("LaCrosse-TX141THBv2", name("LaCrosse-TX141T", "LaCrosse-TX141THBv2\nId:A7"))
        // 14 characters: not cut
        assertEquals("Acurite-592TXR", name("Acurite-592TXR", "Acurite-592TXR\nId:1"))
        assertEquals("Honeywell-5800", name("Honeywell-5800", "Honeywell-5800\nId:A1B2C"))
        // an SDK first line carries the bit count: never taken for the name
        assertEquals("KingGates Stylo", name("KingGates Stylo", "KingGates Stylo4k 89bit\r\nKey:0x1"))
        assertEquals("Intertechno_V3", name("Intertechno_V3", "Intertechno_V3 32bit\r\nKey:0x1"))
        // the text does not continue the name: left alone
        assertEquals("LaCrosse-TX141T", name("LaCrosse-TX141T", "Something else\nId:A7"))
        assertEquals("Princeton", name("", "Princeton\nKey:1"))
    }

    // ---------------------------------------------------------------- other probes

    @Test
    fun `swept carrier hits name the slice, not a channel`() {
        assertEquals("853.9-854.5 MHz", sweepSliceText(854_200_000L))
        val note = sweepSliceNote(854_200_000L)
        assertTrue(note, note.contains("600 kHz slices"))
        assertTrue(note, note.contains("somewhere in 853.9-854.5 MHz"))
        assertTrue(note, note.contains("854.2 MHz is only the centre"))
    }

    @Test
    fun `nrf24 address is shown as heard on air and in register order`() {
        val onAir = byteArrayOf(0xA1.toByte(), 0xB2.toByte(), 0xC3.toByte(), 0xD4.toByte(), 0xE5.toByte())
        val device = FlipperNrf24Device(onAir, 5, 5, 3, Nrf24DeviceType.UNKNOWN, 0)
        assertEquals("E5:D4:C3:B2:A1", Nrf24DeviceAnalyzer.registerOrder(device))
        val hit = Nrf24DeviceAnalyzer().onMessage(FlipperMessage.Nrf24Device(device), 0).single()
        assertEquals("A1:B2:C3:D4:E5", hit.identifier)
        assertTrue(hit.title, hit.title.endsWith("A1:B2:C3:D4:E5"))
        assertTrue(hit.detail, hit.detail.contains("Address as heard on air"))
        assertTrue(hit.detail, hit.detail.contains("register order (as the injection probe takes it) it is E5:D4:C3:B2:A1"))
        // a 3-byte address: only the bytes that are there
        val short = FlipperNrf24Device(onAir.copyOf(3), 3, 5, 3, Nrf24DeviceType.UNKNOWN, 0)
        assertEquals("C3:B2:A1", Nrf24DeviceAnalyzer.registerOrder(short))
    }
}
