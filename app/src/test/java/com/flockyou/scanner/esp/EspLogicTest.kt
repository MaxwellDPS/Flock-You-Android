package com.flockyou.scanner.esp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EspLogicTest {

    private fun board(vararg caps: String, bands: Set<String> = setOf("2g")) =
        EspBoardInfo(1, "1.0.0", "esp32", bands, caps.toSet(), transmits = false)

    // ---- roles ----

    @Test
    fun `one board shares wifi and ble and leaves 802154 off`() {
        val c = EspBoardRoles.assign(mapOf("a" to board("wifi", "ble", "ble_ext", "ieee154")), EspSnifferWants()).getValue("a")
        assertTrue(c.wifi && c.ble)
        assertFalse(c.ieee154)
        assertEquals(EspBoardRoles.SHARED_BLE_WINDOW_PERCENT, c.bleWindowPercent)
        assertTrue("a 2.4 GHz board hops over everything", c.frequenciesMhz.isEmpty())
    }

    @Test
    fun `opted in, one board does wifi ble and 802154 together`() {
        val c5 = board("wifi", "ble", "ble_ext", "ieee154", bands = setOf("2g", "5g"))
        val c = EspBoardRoles.assign(mapOf("a" to c5), EspSnifferWants(ieee154OnSharedBoard = true)).getValue("a")
        assertTrue(c.wifi && c.ble && c.ieee154)
        assertEquals(EspBoardRoles.SHARED_BLE_WINDOW_PERCENT, c.bleWindowPercent)
        assertEquals(EspBoardRoles.SHARED_DUAL_BAND_CHANNELS_MHZ, c.frequenciesMhz)
        // The opt-in needs 802.15.4 itself switched on
        val off = EspBoardRoles.assign(mapOf("a" to c5), EspSnifferWants(ieee154 = false, ieee154OnSharedBoard = true))
        assertFalse(off.getValue("a").ieee154)
    }

    @Test
    fun `opted in, a second capable board still takes 802154 off the wifi board`() {
        val boards = linkedMapOf(
            "w" to board("wifi", "ieee154", bands = setOf("2g", "5g")),
            "b" to board("ble", "ble_ext", "ieee154")
        )
        val all = EspBoardRoles.assign(boards, EspSnifferWants(ieee154OnSharedBoard = true))
        assertFalse(all.getValue("w").ieee154)
        assertTrue(all.getValue("b").ieee154)
    }

    @Test
    fun `a single dual band board gets a short channel list without radar channels`() {
        val c = EspBoardRoles.assign(
            mapOf("a" to board("wifi", "ble", "ble_ext", bands = setOf("2g", "5g"))), EspSnifferWants()
        ).getValue("a")
        assertEquals(EspBoardRoles.SHARED_DUAL_BAND_CHANNELS_MHZ, c.frequenciesMhz)
        assertTrue(c.frequenciesMhz.none { it in 5250..5730 })
    }

    @Test
    fun `ble sharing a board with 802154 leaves it airtime`() {
        val configs = EspBoardRoles.assign(
            linkedMapOf("w" to board("wifi", bands = setOf("2g", "5g")), "b" to board("wifi", "ble", "ble_ext", "ieee154")),
            EspSnifferWants()
        )
        val b = configs.getValue("b")
        assertTrue(b.ble && b.ieee154 && !b.wifi)
        assertEquals(EspBoardRoles.BLE_WITH_IEEE154_WINDOW_PERCENT, b.bleWindowPercent)
        assertTrue(String(b.toPayload()).contains("dwell_ms="))
        val w = configs.getValue("w")
        assertTrue(w.frequenciesMhz.isEmpty()); assertEquals(EspBoardRoles.WIFI_ONLY_DWELL_MS, w.dwellMs)
    }

    @Test
    fun `two boards split wifi from ble, the dual band one takes wifi`() {
        val configs = EspBoardRoles.assign(
            linkedMapOf(
                "s3" to board("wifi", "ble", "ble_ext"),
                "c5" to board("wifi", "ble", "ble_ext", "ieee154", bands = setOf("2g", "5g"))
            ),
            EspSnifferWants()
        )
        assertTrue(configs.getValue("c5").wifi); assertFalse(configs.getValue("c5").ble)
        assertFalse(configs.getValue("s3").wifi); assertTrue(configs.getValue("s3").ble)
        assertNull(configs.getValue("s3").bleWindowPercent)
        // The only 802.15.4 radio is on the WiFi board: left off rather than starving WiFi
        assertFalse(configs.values.any { it.ieee154 })
    }

    @Test
    fun `add-on radios run where they are, and switches are respected`() {
        val boards = linkedMapOf("a" to board("wifi", "ble", "subghz"), "b" to board("wifi", "ble", "ieee154", "nrf24"))
        val all = EspBoardRoles.assign(boards, EspSnifferWants())
        assertEquals(EspBoardRoles.SUBGHZ_FREQUENCIES_HZ, all.getValue("a").subGhzHz)
        assertTrue(all.getValue("b").nrf24)
        assertTrue(all.getValue("b").ieee154 || all.getValue("a").wifi.not())
        val none = EspBoardRoles.assign(boards, EspSnifferWants(wifi = false, ble = false, ieee154 = false, subGhz = false, nrf24 = false))
        assertTrue(none.values.none { it.capturesAnything })
        assertTrue(EspBoardRoles.assign(emptyMap<String, EspBoardInfo>(), EspSnifferWants()).isEmpty())
    }

    @Test
    fun `wifi off leaves a single board all to ble`() {
        val c = EspBoardRoles.assign(mapOf("a" to board("wifi", "ble")), EspSnifferWants(wifi = false)).getValue("a")
        assertFalse(c.wifi); assertTrue(c.ble); assertNull(c.bleWindowPercent)
    }

    // ---- RF energy ----

    private fun level(avg: Int, t: Long, f: Long = 433_920_000L) = EspSubGhzLevel(t, f, avg + 5, avg, 100)

    private fun learn(d: EspRfEnergyDetector, f: Long = 433_920_000L): Long {
        var t = 0L
        repeat(EspRfEnergyDetector.BASELINE_SAMPLES) { assertNull(d.onSubGhzLevel(level(-95, t, f), t)); t += 500 }
        return t
    }

    @Test
    fun `a held carrier is reported once after the sustain time`() {
        val d = EspRfEnergyDetector()
        var t = learn(d)
        var hits = 0
        var first: EspRfInterference? = null
        repeat(60) { d.onSubGhzLevel(level(-50, t), t)?.let { hits++; first = first ?: it }; t += 500 }
        assertEquals(1, hits)
        assertEquals(-95, first!!.baselineDbm)
        assertTrue(first!!.sustainedMs >= EspRfEnergyDetector.SUSTAIN_MS)
        // Back to normal, then a second event is reported again
        repeat(4) { assertNull(d.onSubGhzLevel(level(-95, t), t)); t += 500 }
        var again = 0
        repeat(40) { d.onSubGhzLevel(level(-50, t), t)?.let { again++ }; t += 500 }
        assertEquals(1, again)
    }

    @Test
    fun `bursts, weak rises and interrupted signals are not reported`() {
        val d = EspRfEnergyDetector()
        var t = learn(d)
        // Key-fob style: strong for one dwell in ten
        repeat(200) { i -> assertNull(d.onSubGhzLevel(level(if (i % 10 == 0) -40 else -95, t), t)); t += 500 }
        // Raised but below the absolute floor
        repeat(60) { assertNull(d.onSubGhzLevel(level(-70, t), t)); t += 500 }
        // Strong, but the readings stop for longer than the allowed gap before the time is up
        repeat(10) { assertNull(d.onSubGhzLevel(level(-50, t), t)); t += 500 }
        t += EspRfEnergyDetector.MAX_GAP_MS + 1
        repeat(10) { assertNull(d.onSubGhzLevel(level(-50, t), t)); t += 500 }
    }

    @Test
    fun `a jammer already on at plug-in is not learned as normal`() {
        val d = EspRfEnergyDetector()
        var t = 0L
        var early = 0
        var first: EspRfInterference? = null
        repeat(200) { d.onSubGhzLevel(level(-45, t), t)?.let { early++; first = first ?: it }; t += 500 }
        // Reported from the absolute level alone, once, with the normal level unknown
        assertEquals(1, early)
        assertNull(first!!.baselineDbm)
        assertFalse("one frequency is medium", first!!.high)
        // Quiet readings teach the baseline; the carrier coming back is then reported
        repeat(EspRfEnergyDetector.BASELINE_SAMPLES) { d.onSubGhzLevel(level(-96, t), t); t += 500 }
        var hits = 0
        var later: EspRfInterference? = null
        repeat(40) { d.onSubGhzLevel(level(-45, t), t)?.let { hits++; later = it }; t += 500 }
        assertEquals(1, hits)
        assertEquals(-96, later!!.baselineDbm)
    }

    @Test
    fun `a moderate signal there from the start is reported too`() {
        val d = EspRfEnergyDetector()
        var t = 0L
        var hits = 0
        repeat(60) { d.onSubGhzLevel(level(-60, t), t)?.let { hits++ }; t += 500 }
        assertEquals(1, hits)
    }

    @Test
    fun `the normal level follows slowly while readings are quiet`() {
        val d = EspRfEnergyDetector()
        var t = learn(d) // -95
        // The user moves somewhere noisier but still quiet by the absolute floor
        repeat(2000) { assertNull(d.onSubGhzLevel(level(-80, t), t)); t += 500 }
        var seen: EspRfInterference? = null
        repeat(40) { d.onSubGhzLevel(level(-55, t), t)?.let { seen = it }; t += 500 }
        assertTrue("baseline moved towards -80, was ${seen!!.baselineDbm}", seen!!.baselineDbm!! in -82..-79)
    }

    @Test
    fun `several frequencies held at once is high, the band sweep is high`() {
        val d = EspRfEnergyDetector()
        val f1 = 433_920_000L; val f2 = 915_000_000L
        var t = 0L
        repeat(EspRfEnergyDetector.BASELINE_SAMPLES) {
            d.onSubGhzLevel(level(-95, t, f1), t); d.onSubGhzLevel(level(-95, t, f2), t); t += 500
        }
        val reports = ArrayList<EspRfInterference>()
        repeat(60) {
            d.onSubGhzLevel(level(-45, t, f1), t)?.let { reports += it }
            d.onSubGhzLevel(level(-45, t, f2), t)?.let { reports += it }
            t += 500
        }
        assertEquals(2, reports.size)
        assertTrue(reports.all { it.frequenciesHeld == 2 && it.high })
        assertTrue(EspRfInterference(null, null, null, 90, 10_000).high)
    }

    @Test
    fun `only espressif devices or ones the user chose are asked`() {
        assertTrue(EspUsbTransport.mayProbe(0x303A, "303a:1001", emptySet()))
        // CP2102 bridge: Silicon Labs 10c4:ea60, found in countless unrelated products
        assertFalse(EspUsbTransport.mayProbe(0x10C4, "10c4:ea60", emptySet()))
        assertTrue(EspUsbTransport.mayProbe(0x10C4, "10c4:ea60", setOf("10c4:ea60")))
        assertFalse(EspUsbTransport.mayProbe(0x1A86, "1a86:7523", setOf("10c4:ea60")))
    }

    @Test
    fun `2_4 GHz needs nearly every channel occupied, for long enough`() {
        val d = EspRfEnergyDetector()
        var t = 0L
        fun sweep(occupied: Int) = EspNrf24Energy(t, 0, 10, IntArray(126) { if (it < occupied) 9 else 0 })
        // Three busy 20 MHz WiFi channels plus Bluetooth: about half the band
        repeat(100) { assertNull(d.onNrf24Energy(sweep(65), t)); t += 500 }
        var hits = 0
        var event: EspRfInterference? = null
        repeat(40) { d.onNrf24Energy(sweep(120), t)?.let { hits++; event = it }; t += 500 }
        assertEquals(1, hits)
        assertNull(event!!.frequencyHz)
        assertEquals(95, event!!.occupiedPercent)
        assertNull(d.onNrf24Energy(EspNrf24Energy(t, 0, 0, IntArray(0)), t))
    }

    // ---- arbitration, rate, census ----

    @Test
    fun `what the phone heard recently is left to the phone`() {
        val seen = EspRecentlySeen(windowMs = 10_000, capacity = 3)
        seen.mark("aa:bb:cc:00:00:01", 1_000)
        assertTrue(seen.seenRecently("AA:BB:CC:00:00:01", 5_000))
        assertFalse(seen.seenRecently("AA:BB:CC:00:00:01", 11_001))
        assertFalse(seen.seenRecently("AA:BB:CC:00:00:02", 5_000))
        for (i in 2..5) seen.mark("AA:BB:CC:00:00:0$i", 2_000)
        assertFalse("oldest entry evicted", seen.seenRecently("AA:BB:CC:00:00:01", 2_000))
    }

    @Test
    fun `advertising rate counts held back adverts and survives a board restart`() {
        val r = EspAdvertRate()
        assertEquals(0f, r.onAdvert("A", 0, 0))
        // One forwarded advert every 500 ms, each standing for 10 on air: 20 per second
        var rate = 0f
        for (t in 500L..3000L step 500) rate = r.onAdvert("A", t, 9)
        assertEquals(20f, rate, 2f)
        // Clock went back: the window starts again instead of producing nonsense
        assertEquals(0f, r.onAdvert("A", 10, 0))
        assertEquals(0f, r.onAdvert("B", 5_000, 0))
    }

    @Test
    fun `802154 source address is read for short and long addressing`() {
        // FCF 0x8841: data, PAN compression, short dest, short src. seq, dest PAN 0x1234, dest FFFF, src 0xABCD
        val short = byteArrayOf(0x41, 0x88.toByte(), 1, 0x34, 0x12, 0xFF.toByte(), 0xFF.toByte(), 0xCD.toByte(), 0xAB.toByte())
        assertEquals("1234/ABCD", EspIeee154Census.sourceKey(short))
        // FCF 0xC801: no compression, short dest, long src: own PAN 0x5678
        val long = byteArrayOf(0x01, 0xC8.toByte(), 2, 0x34, 0x12, 0x01, 0x00, 0x78, 0x56, 1, 2, 3, 4, 5, 6, 7, 8)
        assertEquals("5678/0807060504030201", EspIeee154Census.sourceKey(long))
        // An ACK has no addresses; a cut frame gives nothing
        assertNull(EspIeee154Census.sourceKey(byteArrayOf(0x02, 0x00, 7)))
        assertNull(EspIeee154Census.sourceKey(short.copyOf(6)))
        val census = EspIeee154Census(capacity = 1)
        census.onFrame(short); census.onFrame(short); census.onFrame(long)
        assertEquals(1, census.deviceCount)
        assertNotNull(census)
    }
}
