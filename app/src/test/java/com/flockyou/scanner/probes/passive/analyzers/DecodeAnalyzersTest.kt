package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.detection.tpms.TpmsFrameParser
import com.flockyou.scanner.flipper.SubGhzProbeType
import com.flockyou.scanner.probes.passive.analyzers.AnalyzerTestMessages.activity
import com.flockyou.scanner.probes.passive.analyzers.AnalyzerTestMessages.decoded
import com.flockyou.scanner.probes.passive.analyzers.AnalyzerTestMessages.scanResult
import com.flockyou.scanner.probes.passive.analyzers.AnalyzerTestMessages.unrelated
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** tpms_listener, pager_snoops, power_grid_map and thermal_map. */
class DecodeAnalyzersTest {

    // ---------------------------------------------------------------- tpms_listener

    private fun tpms(text: String) = decoded(text, name = "Schrader", frequency = 315_000_000L, rssi = -72)

    @Test
    fun `tpms hit shows sensor id pressure and temperature`() {
        val hits = TpmsListenerAnalyzer().onMessage(tpms("Schrader\nId:0x1A2B3C4D\nPSI:33.0\nTemp:21 C"), 1_000)
        assertEquals(1, hits.size)
        val hit = hits[0]
        assertEquals("tpms_listener", hit.probeId)
        assertEquals("Tyre sensor 1A2B3C4D", hit.title)
        assertEquals("1A2B3C4D", hit.identifier)
        assertEquals(315_000_000L, hit.frequencyHz)
        assertEquals(-72, hit.rssi)
        assertEquals(1_000L, hit.timestampMs)
        assertTrue(hit.detail, hit.detail.contains("228 kPa (33.0 PSI)"))
        assertTrue(hit.detail, hit.detail.contains("21.0 °C"))
        assertFalse(hit.detail, hit.detail.contains("high pressure"))
    }

    @Test
    fun `tpms high pressure is a neutral note above 40 psi only`() {
        val analyzer = TpmsListenerAnalyzer()
        val at40 = analyzer.onMessage(tpms("Id:00000001\nPSI:40.0"), 0).single()
        assertFalse(at40.detail, at40.detail.contains("high pressure"))
        val above = analyzer.onMessage(tpms("Id:00000002\nPSI:40.5"), 0).single()
        assertTrue(above.detail, above.detail.contains("high pressure (above 40 PSI)"))
        for (word in listOf("police", "interceptor", "armored", "armoured", "vehicle")) {
            assertFalse(word, above.detail.contains(word, ignoreCase = true) || above.title.contains(word, ignoreCase = true))
        }
    }

    @Test
    fun `tpms frame without pressure says so and frames without id are dropped`() {
        val analyzer = TpmsListenerAnalyzer()
        val hit = analyzer.onMessage(tpms("Id:0x00ABCDEF"), 0).single()
        assertTrue(hit.detail, hit.detail.contains("no pressure in this frame"))
        assertTrue(analyzer.onMessage(tpms("PSI:33"), 0).isEmpty())
        assertTrue(analyzer.onMessage(tpms("Id:00000000\nPSI:33"), 0).isEmpty())
        assertTrue(analyzer.onMessage(tpms(""), 0).isEmpty())
    }

    @Test
    fun `tpms repeats of one reading are one hit until the interval passed or the reading changed`() {
        val analyzer = TpmsListenerAnalyzer()
        val frame = tpms("Id:1A2B3C4D\nkPa:230\nTemp:20 C")
        assertEquals(1, analyzer.onMessage(frame, 0).size)
        assertTrue(analyzer.onMessage(frame, 100).isEmpty())
        assertTrue(analyzer.onMessage(frame, TpmsListenerAnalyzer.REPEAT_INTERVAL_MS - 1).isEmpty())
        // small change: below the step
        assertTrue(analyzer.onMessage(tpms("Id:1A2B3C4D\nkPa:234\nTemp:21 C"), 200).isEmpty())
        // step reached
        val changed = analyzer.onMessage(tpms("Id:1A2B3C4D\nkPa:235\nTemp:20 C"), 300).single()
        assertTrue(changed.detail, changed.detail.contains("5 frames"))
        // interval passed
        assertEquals(1, analyzer.onMessage(tpms("Id:1A2B3C4D\nkPa:235\nTemp:20 C"), 300 + TpmsListenerAnalyzer.REPEAT_INTERVAL_MS).size)
        // another sensor is not rate limited by the first
        assertEquals(1, analyzer.onMessage(tpms("Id:0000BEEF\nkPa:230"), 301).size)
    }

    @Test
    fun `tpms ignores non-tpms frames scan results and unrelated messages and forgets on reset`() {
        val analyzer = TpmsListenerAnalyzer()
        // an id but neither a tyre pressure nor a tpms decoder: a weather sensor
        assertTrue(analyzer.onMessage(decoded("Acurite\nId:0x00ABCDEF\nTemp:21.0C"), 0).isEmpty())
        assertTrue(analyzer.onMessage(scanResult("Schrader", protocolId = TpmsFrameParser.FLIPPER_PROTOCOL_ID_TPMS), 0).isEmpty())
        assertTrue(analyzer.onMessage(activity(SubGhzProbeType.TPMS, 315_000_000L, duty = 100, bursts = 3), 0).isEmpty())
        unrelated.forEach { assertTrue(analyzer.onMessage(it, 0).isEmpty()) }

        val frame = tpms("Id:1A2B3C4D\nkPa:230")
        assertEquals(1, analyzer.onMessage(frame, 0).size)
        analyzer.reset()
        val again = analyzer.onMessage(frame, 1).single()
        assertTrue(again.detail, again.detail.contains("first frame"))
    }

    // ---------------------------------------------------------------- pager_snoops

    private val page = "POCSAG\nRIC:1234567\nFunc:3\nBaud:1200\nType:ALPHA\nMsg:Table 12 is ready"

    @Test
    fun `pager hit shows ric and message`() {
        val hit = PagerSnoopsAnalyzer().onMessage(decoded(page, frequency = 439_987_500L, rssi = -80), 5).single()
        assertEquals("pager_snoops", hit.probeId)
        assertEquals("RIC 1234567", hit.title)
        assertEquals("1234567", hit.identifier)
        assertEquals("ALPHA · 1200 baud · function 3\nTable 12 is ready", hit.detail)
        assertEquals(439_987_500L, hit.frequencyHz)
        assertEquals(-80, hit.rssi)
    }

    @Test
    fun `pager parsing is lenient about case whitespace line ends and missing lines`() {
        val analyzer = PagerSnoopsAnalyzer()
        val messy = analyzer.onMessage(decoded("  pocsag \r\n ric : 42 \r\nMSG =  a:b = c  \r\ntype: num\r\n", name = ""), 0).single()
        assertEquals("RIC 42", messy.title)
        assertEquals("NUM\na:b = c", messy.detail)

        val toneOnly = analyzer.onMessage(decoded("POCSAG\nRIC:7\nType:TONE\nMsg:"), 0).single()
        assertEquals("TONE\n(no text)", toneOnly.detail)

        val ricOnly = analyzer.onMessage(decoded("POCSAG\nRIC:8"), 0).single()
        assertEquals("(no text)", ricOnly.detail)

        // name only in the decoder name, not in the text
        assertEquals(1, analyzer.onMessage(decoded("RIC:9\nMsg:x", name = "POCSAG"), 0).size)
    }

    @Test
    fun `pager drops malformed frames and other protocols`() {
        val analyzer = PagerSnoopsAnalyzer()
        assertTrue(analyzer.onMessage(decoded("POCSAG\nMsg:no address"), 0).isEmpty())
        assertTrue(analyzer.onMessage(decoded("POCSAG\nRIC:12ab\nMsg:x"), 0).isEmpty())
        assertTrue(analyzer.onMessage(decoded("POCSAG\nRIC:\nMsg:x"), 0).isEmpty())
        assertTrue(analyzer.onMessage(decoded("POCSAG"), 0).isEmpty())
        assertTrue(analyzer.onMessage(decoded("ERT-SCM\nID:1\nRIC:5\nMsg:x"), 0).isEmpty())
        assertTrue(analyzer.onMessage(scanResult("POCSAG"), 0).isEmpty())
        assertTrue(analyzer.onMessage(activity(SubGhzProbeType.PAGER, 439_987_500L, bursts = 2), 0).isEmpty())
        unrelated.forEach { assertTrue(analyzer.onMessage(it, 0).isEmpty()) }
        // out-of-range optional fields are left out, the page is still shown
        val hit = analyzer.onMessage(decoded("POCSAG\nRIC:5\nFunc:9\nType:???\nMsg:x"), 0).single()
        assertEquals("x", hit.detail)
    }

    @Test
    fun `pager message is stripped of control characters and bounded`() {
        val long = "A".repeat(2_000)
        val hit = PagerSnoopsAnalyzer().onMessage(decoded("POCSAG\nRIC:1\nMsg:a\u0007b\u001B[31m$long"), 0).single()
        assertTrue(hit.detail.startsWith("ab[31mAAA"))
        assertEquals(PagerSnoopsAnalyzer.MAX_MESSAGE_LENGTH, hit.detail.length)
    }

    @Test
    fun `pager repeats of the same page are one hit within the window`() {
        val analyzer = PagerSnoopsAnalyzer()
        assertEquals(1, analyzer.onMessage(decoded(page), 0).size)
        assertTrue(analyzer.onMessage(decoded(page), 1_000).isEmpty())
        assertTrue(analyzer.onMessage(decoded(page), PagerSnoopsAnalyzer.DUPLICATE_WINDOW_MS - 1).isEmpty())
        // another text, another RIC or another function is another page
        assertEquals(1, analyzer.onMessage(decoded(page.replace("12 is", "13 is")), 1_000).size)
        assertEquals(1, analyzer.onMessage(decoded(page.replace("1234567", "1234568")), 1_000).size)
        assertEquals(1, analyzer.onMessage(decoded(page.replace("Func:3", "Func:0")), 1_000).size)
        // sent again after the window (measured from when it was last shown)
        assertEquals(1, analyzer.onMessage(decoded(page), PagerSnoopsAnalyzer.DUPLICATE_WINDOW_MS).size)
        analyzer.reset()
        assertEquals(1, analyzer.onMessage(decoded(page), PagerSnoopsAnalyzer.DUPLICATE_WINDOW_MS + 1).size)
    }

    // ---------------------------------------------------------------- power_grid_map

    private fun scm(id: Long = 12345678, consumption: Long? = 1000, tamper: String? = "0/0") = decoded(
        listOfNotNull("ERT-SCM", "ID:$id", "Type:7", tamper?.let { "Tamper:$it" }, consumption?.let { "Consumption:$it" })
            .joinToString("\n"),
        frequency = 912_600_000L, rssi = -75
    )

    @Test
    fun `meter is listed once and again only when something changed`() {
        val analyzer = PowerGridMapAnalyzer()
        val first = analyzer.onMessage(scm(), 0).single()
        assertEquals("power_grid_map", first.probeId)
        assertEquals("Meter 12345678", first.title)
        assertEquals("12345678", first.identifier)
        assertEquals(912_600_000L, first.frequencyHz)
        assertEquals(
            "ERT SCM · type 7 · consumption counter 1000 (meter's own unit) · tamper flags 0/0 (physical/encoder)",
            first.detail
        )
        assertTrue(analyzer.onMessage(scm(), 10).isEmpty())
        assertTrue(analyzer.onMessage(scm(), 3_600_000).isEmpty())
        // another meter is listed
        assertEquals("Meter 99", analyzer.onMessage(scm(id = 99), 20).single().title)
    }

    @Test
    fun `meter consumption delta and tamper change are reported`() {
        val analyzer = PowerGridMapAnalyzer()
        analyzer.onMessage(scm(), 0)
        val up = analyzer.onMessage(scm(consumption = 1012), 10).single()
        assertEquals("Meter 12345678 changed", up.title)
        assertTrue(up.detail, up.detail.contains("consumption counter +12 (was 1000)"))
        // the delta is against the previous reading, not the first
        val up2 = analyzer.onMessage(scm(consumption = 1015), 20).single()
        assertTrue(up2.detail, up2.detail.contains("consumption counter +3 (was 1012)"))
        val down = analyzer.onMessage(scm(consumption = 5), 30).single()
        assertTrue(down.detail, down.detail.contains("consumption counter went down by 1010 (was 1015)"))

        val tamper = analyzer.onMessage(scm(consumption = 5, tamper = "1/0"), 40).single()
        assertTrue(tamper.detail, tamper.detail.contains("tamper flags changed from 0/0 to 1/0"))
        assertFalse(tamper.detail, tamper.detail.contains("went down"))
        assertTrue(analyzer.onMessage(scm(consumption = 5, tamper = "1/0"), 50).isEmpty())
        // a frame that lacks a field does not count as a change, and does not forget it
        assertTrue(analyzer.onMessage(scm(consumption = null, tamper = null), 60).isEmpty())
        assertTrue(analyzer.onMessage(scm(consumption = 5, tamper = "1/0"), 70).isEmpty())
    }

    @Test
    fun `idm frames and lenient text are parsed and malformed frames dropped`() {
        val analyzer = PowerGridMapAnalyzer()
        val idm = analyzer.onMessage(decoded("ERT-IDM\nID:777\nType:23\nConsumption:4242"), 0).single()
        assertEquals("ERT IDM · type 23 · consumption counter 4242 (meter's own unit)", idm.detail)

        val messy = analyzer.onMessage(decoded(" ert scm \r\n id = 31 \r\n TAMPER : 2 / 3 \r\n", name = ""), 0).single()
        assertEquals("Meter 31", messy.title)
        assertEquals("ERT SCM · no consumption in this frame · tamper flags 2/3 (physical/encoder)", messy.detail)

        assertTrue(analyzer.onMessage(decoded("ERT-SCM\nType:7\nConsumption:5"), 0).isEmpty())
        assertTrue(analyzer.onMessage(decoded("ERT-SCM\nID:abc"), 0).isEmpty())
        assertTrue(analyzer.onMessage(decoded("ERT-SCM\nID:-4"), 0).isEmpty())
        assertTrue(analyzer.onMessage(decoded("ERT-SCM"), 0).isEmpty())
        assertTrue(analyzer.onMessage(decoded("POCSAG\nID:5\nConsumption:5"), 0).isEmpty())
        // a damaged consumption is not taken as a reading
        val damaged = analyzer.onMessage(decoded("ERT-SCM\nID:55\nConsumption:12x4"), 0).single()
        assertTrue(damaged.detail, damaged.detail.contains("no consumption in this frame"))
        unrelated.forEach { assertTrue(analyzer.onMessage(it, 0).isEmpty()) }
        assertTrue(analyzer.onMessage(scanResult("ERT-SCM"), 0).isEmpty())
    }

    @Test
    fun `undecoded activity is reported as a plain transmission rate limited per channel`() {
        val analyzer = PowerGridMapAnalyzer()
        fun window(frequency: Long = 915_000_000L, bursts: Int = 2, type: Int = SubGhzProbeType.POWER_GRID) =
            activity(type, frequency, duty = 10, bursts = bursts, rssiPeak = -66)

        val hit = analyzer.onMessage(window(), 0).single()
        assertEquals("Transmission at 915.0 MHz", hit.title)
        assertNull(hit.identifier)
        assertEquals(-66, hit.rssi)
        assertTrue(hit.detail, hit.detail.contains("2 bursts in 500 ms"))
        assertTrue(hit.detail, hit.detail.contains("Not decoded"))

        assertTrue(analyzer.onMessage(window(), PowerGridMapAnalyzer.ACTIVITY_INTERVAL_MS - 1).isEmpty())
        assertEquals(1, analyzer.onMessage(window(frequency = 915_400_000L), 1).size)
        assertEquals(1, analyzer.onMessage(window(), PowerGridMapAnalyzer.ACTIVITY_INTERVAL_MS).size)
        // nothing in the window, another probe's window, an empty window
        assertTrue(analyzer.onMessage(window(frequency = 916_000_000L, bursts = 0), 0).isEmpty())
        assertTrue(analyzer.onMessage(window(frequency = 916_000_000L, type = SubGhzProbeType.LORAWAN), 0).isEmpty())
        assertTrue(
            analyzer.onMessage(activity(SubGhzProbeType.POWER_GRID, 916_000_000L, bursts = 1, windowMs = 0), 0).isEmpty()
        )
    }

    @Test
    fun `power grid reset forgets meters`() {
        val analyzer = PowerGridMapAnalyzer()
        analyzer.onMessage(scm(), 0)
        analyzer.reset()
        assertEquals("Meter 12345678", analyzer.onMessage(scm(consumption = 2000), 1).single().title)
    }

    // ---------------------------------------------------------------- thermal_map

    private fun weather(temp: String, id: String = "3F", ch: Int = 1, extra: String = "") =
        decoded("Acurite-609TXC\nId:$id\nCh:$ch\nTemp:$temp\n$extra", frequency = 433_920_000L, rssi = -65)

    @Test
    fun `sensor hit shows reading humidity battery and session range`() {
        val analyzer = ThermalMapAnalyzer()
        val hit = analyzer.onMessage(weather("21.4C", extra = "Hum:40%\nBatt:1"), 0).single()
        assertEquals("thermal_map", hit.probeId)
        assertEquals("Acurite-609TXC 3F ch 1", hit.title)
        assertEquals("Acurite-609TXC/3F/1", hit.identifier)
        assertEquals(
            "21.4 °C (lowest 21.4, highest 21.4 this session) · humidity 40 % · battery ok · first frame",
            hit.detail
        )
        val low = analyzer.onMessage(weather("-5.0C", extra = "Batt:0"), 1).single()
        assertEquals("-5.0 °C (lowest -5.0, highest 21.4 this session) · battery low · 2 frames", low.detail)
    }

    @Test
    fun `sensor is listed again on a step or after the refresh interval only`() {
        val analyzer = ThermalMapAnalyzer()
        assertEquals(1, analyzer.onMessage(weather("20.0C"), 0).size)
        assertTrue(analyzer.onMessage(weather("20.0C"), 30_000).isEmpty())
        assertTrue(analyzer.onMessage(weather("20.4C"), 60_000).isEmpty())
        assertTrue(analyzer.onMessage(weather("19.6C"), 90_000).isEmpty())
        // the unreported readings still count for min / max
        val step = analyzer.onMessage(weather("20.5C"), 120_000).single()
        assertTrue(step.detail, step.detail.contains("lowest 19.6, highest 20.5"))
        // the step is measured from the last reported reading
        assertTrue(analyzer.onMessage(weather("20.9C"), 150_000).isEmpty())
        assertEquals(1, analyzer.onMessage(weather("20.9C"), 120_000 + ThermalMapAnalyzer.REFRESH_INTERVAL_MS).size)
        // sensors are separate by id and by channel
        assertEquals(1, analyzer.onMessage(weather("20.0C", id = "40"), 1).size)
        assertEquals(1, analyzer.onMessage(weather("20.0C", ch = 2), 1).size)
    }

    @Test
    fun `hot spot is flagged at the threshold and cleared with hysteresis`() {
        val analyzer = ThermalMapAnalyzer()
        val below = analyzer.onMessage(weather("34.9C"), 0).single()
        assertFalse(below.title, below.title.startsWith("Hot spot"))

        // 0.1 °C is below the reporting step: the hit is caused by crossing the mark
        val hot = analyzer.onMessage(weather("35.0C"), 1).single()
        assertEquals("Hot spot: Acurite-609TXC 3F ch 1", hot.title)
        assertTrue(hot.detail, hot.detail.contains("at or above the 35.0 °C hot-spot mark"))

        // just under the mark but inside the hysteresis: still hot, and no new hit
        assertTrue(analyzer.onMessage(weather("34.8C"), 2).isEmpty())
        assertTrue(analyzer.onMessage(weather("34.0C"), 3).single().title.startsWith("Hot spot"))
        val cooled = analyzer.onMessage(weather("33.9C"), 4).single()
        assertFalse(cooled.title, cooled.title.startsWith("Hot spot"))
        assertTrue(cooled.detail, cooled.detail.contains("back below the hot-spot mark"))
        // it has to reach the mark again to be hot again
        assertTrue(analyzer.onMessage(weather("34.3C"), 5).isEmpty())
    }

    @Test
    fun `hot spot threshold is configurable`() {
        val analyzer = ThermalMapAnalyzer(hotSpotC = 27.0)
        assertTrue(analyzer.onMessage(weather("27.0C"), 0).single().title.startsWith("Hot spot"))
        assertTrue(analyzer.onMessage(weather("26.6C"), 1).isEmpty())
        assertFalse(analyzer.onMessage(weather("25.9C"), 2).single().title.startsWith("Hot spot"))
    }

    @Test
    fun `thermal parsing is lenient and drops frames without a usable temperature`() {
        val analyzer = ThermalMapAnalyzer()
        val messy = analyzer.onMessage(decoded("LaCrosse-TX\r\n id : 0x0a1 \r\n TEMP = 70 F \r\n", name = "LaCrosse-TX"), 0).single()
        assertEquals("LaCrosse-TX 0A1", messy.title)
        assertTrue(messy.detail, messy.detail.startsWith("21.1 °C"))

        // no id: keyed by protocol and channel
        val noId = analyzer.onMessage(decoded("Oregon\nCh:3\nTemp:18.0C"), 0).single()
        assertEquals("Oregon ch 3", noId.title)
        assertEquals("Oregon/?/3", noId.identifier)

        assertTrue(analyzer.onMessage(decoded("Acurite\nId:3F\nCh:1"), 0).isEmpty())
        assertTrue(analyzer.onMessage(decoded("Acurite\nId:3F\nTemp:warm"), 0).isEmpty())
        assertTrue(analyzer.onMessage(decoded("Acurite\nId:3F\nTemp:"), 0).isEmpty())
        assertTrue(analyzer.onMessage(decoded("Acurite\nId:3F\nTemp:300.0C"), 0).isEmpty())
        assertTrue(analyzer.onMessage(decoded("Acurite\nId:3F\nTemp:21.0C junk"), 0).isEmpty())
        // out-of-range humidity is left out, the reading is kept
        val odd = analyzer.onMessage(decoded("Acurite\nId:77\nTemp:21.0C\nHum:140%\nBatt:x"), 0).single()
        assertFalse(odd.detail, odd.detail.contains("humidity"))
        assertFalse(odd.detail, odd.detail.contains("battery"))
    }

    @Test
    fun `thermal ignores tyre sensors scan results and unrelated messages and forgets on reset`() {
        val analyzer = ThermalMapAnalyzer()
        val tyre = decoded("Schrader\nId:1A2B3C4D\nTemp:21.0C", protocolId = TpmsFrameParser.FLIPPER_PROTOCOL_ID_TPMS)
        assertTrue(analyzer.onMessage(tyre, 0).isEmpty())
        assertTrue(analyzer.onMessage(scanResult("Acurite"), 0).isEmpty())
        assertTrue(analyzer.onMessage(activity(SubGhzProbeType.THERMAL, 433_920_000L, bursts = 1), 0).isEmpty())
        unrelated.forEach { assertTrue(analyzer.onMessage(it, 0).isEmpty()) }

        analyzer.onMessage(weather("10.0C"), 0)
        analyzer.onMessage(weather("30.0C"), 1)
        analyzer.reset()
        val fresh = analyzer.onMessage(weather("20.0C"), 2).single()
        assertTrue(fresh.detail, fresh.detail.contains("lowest 20.0, highest 20.0"))
        assertTrue(fresh.detail, fresh.detail.contains("first frame"))
    }
}
