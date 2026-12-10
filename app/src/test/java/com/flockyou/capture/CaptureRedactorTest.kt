package com.flockyou.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureRedactorTest {

    private fun redactor(
        seed: Int = 1,
        location: CaptureLocationMode = CaptureLocationMode.NONE
    ) = CaptureRedactor(
        salt = ByteArray(CaptureRedactor.SALT_BYTES) { (it * seed).toByte() },
        locationMode = location,
        keepSsid = { it.startsWith("Flock") },
        keepBleName = { it.startsWith("Flipper") }
    )

    private val macRegex = Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$")

    // ==================== MAC addresses ====================

    @Test
    fun `globally administered MAC keeps its OUI and loses the device part`() {
        val out = redactor().redactMac("00:1A:2B:3C:4D:5E")
        assertTrue(macRegex.matches(out))
        assertTrue(out.startsWith("00:1A:2B:"))
        assertNotEquals("00:1A:2B:3C:4D:5E", out)
    }

    @Test
    fun `randomised MAC is hashed entirely but stays locally administered with its type bits`() {
        for (original in listOf("5A:11:22:33:44:55", "C2:AA:BB:CC:DD:EE", "7E:01:02:03:04:05")) {
            val out = redactor().redactMac(original)
            assertTrue(macRegex.matches(out))
            val first = out.substring(0, 2).toInt(16)
            val originalFirst = original.substring(0, 2).toInt(16)
            assertEquals("locally administered bit", 0x02, first and 0x02)
            assertEquals("unicast bit", 0, first and 0x01)
            assertEquals("address type bits", originalFirst and 0xC0, first and 0xC0)
            // none of the original octets 2..6 survive as a run
            assertNotEquals(original.substring(3), out.substring(3))
        }
    }

    @Test
    fun `same address maps to the same pseudonym within a capture and case does not matter`() {
        val r = redactor()
        assertEquals(r.redactMac("00:1A:2B:3C:4D:5E"), r.redactMac("00:1a:2b:3c:4d:5e"))
        assertNotEquals(r.redactMac("00:1A:2B:3C:4D:5E"), r.redactMac("00:1A:2B:3C:4D:5F"))
    }

    @Test
    fun `different salts give different pseudonyms`() {
        assertNotEquals(redactor(1).redactMac("5A:11:22:33:44:55"), redactor(3).redactMac("5A:11:22:33:44:55"))
        assertNotEquals(redactor(1).redactSsid("HomeNet"), redactor(3).redactSsid("HomeNet"))
    }

    @Test
    fun `unparseable address still becomes a well-formed pseudonym`() {
        val out = redactor().redactMac("not-a-mac")
        assertTrue(macRegex.matches(out))
        assertFalse(out.contains("not"))
    }

    // ==================== Names ====================

    @Test
    fun `pattern-relevant SSIDs and names are kept, others hashed, hidden stays hidden`() {
        val r = redactor()
        assertEquals("Flock-ABC123", r.redactSsid("Flock-ABC123"))
        assertEquals("", r.redactSsid(""))
        val home = r.redactSsid("The Smiths 5G")
        assertTrue(Regex("^net-[0-9a-f]{8}$").matches(home))
        assertEquals(home, r.redactSsid("The Smiths 5G"))

        assertEquals("Flipper Zero", r.redactBleName("Flipper Zero"))
        assertTrue(Regex("^dev-[0-9a-f]{8}$").matches(r.redactBleName("Max's AirPods")))
    }

    // ==================== Events ====================

    @Test
    fun `BLE event keeps what detection needs and drops raw bytes`() {
        val event = CaptureEvent.Ble(
            t = 5,
            address = "5A:11:22:33:44:55",
            rssi = -60,
            name = "Max's AirPods",
            serviceUuids = listOf("0000fd5a-0000-1000-8000-00805f9b34fb"),
            manufacturerData = mapOf(0x004C to "12190011223344556677", 0x0075 to "0102"),
            fastPairServiceData = "A1B2C3",
            rawHex = "0201061AFF4C00",
            connectable = true,
            txPower = 4
        )
        val out = redactor().redact(event) as CaptureEvent.Ble

        assertEquals(5L, out.t)
        assertEquals(-60, out.rssi)
        assertEquals(event.serviceUuids, out.serviceUuids)
        assertEquals(true, out.connectable)
        assertEquals(4, out.txPower)
        assertNull(out.rawHex)
        assertNotEquals(event.address, out.address)
        assertNotEquals(event.name, out.name)
        // company ids kept; payload keeps its 4-byte frame prefix and its length
        assertEquals(setOf(0x004C, 0x0075), out.manufacturerData.keys)
        val apple = out.manufacturerData.getValue(0x004C)
        assertEquals(event.manufacturerData.getValue(0x004C).length, apple.length)
        assertTrue(apple.startsWith("12190011"))
        assertFalse(apple.endsWith("223344556677"))
        assertTrue(apple.all { it in "0123456789ABCDEF" })
        // a payload no longer than the prefix carries no identifier and is kept
        assertEquals("0102", out.manufacturerData.getValue(0x0075))
        // a 3-byte Fast Pair model id names a product and is kept
        assertEquals("A1B2C3", out.fastPairServiceData)
    }

    @Test
    fun `identical payloads stay identical so rotation and spam logic still see repeats`() {
        val r = redactor()
        val a = r.redactPayload(0x004C, "0719010203040506070809")
        assertEquals(a, r.redactPayload(0x004C, "0719010203040506070809"))
        assertNotEquals(a, r.redactPayload(0x004C, "0719010203040506070810"))
    }

    @Test
    fun `long Fast Pair data keeps only its flags byte`() {
        val out = (redactor().redact(
            CaptureEvent.Ble(1, "5A:11:22:33:44:55", -60, fastPairServiceData = "00112233445566")
        ) as CaptureEvent.Ble).fastPairServiceData!!
        assertEquals(14, out.length)
        assertTrue(out.startsWith("00"))
        assertNotEquals("00112233445566", out)
    }

    @Test
    fun `WiFi scan is redacted per access point`() {
        val event = CaptureEvent.Wifi(
            9,
            listOf(
                CaptureWifiAp("Flock-ABC123", "00:1A:2B:3C:4D:5E", 2437, -60, "[ESS]", false),
                CaptureWifiAp("The Smiths 5G", "00:1A:2B:3C:4D:5F", 5180, -50, "[WPA2-PSK-CCMP]", false),
                CaptureWifiAp("", "5A:11:22:33:44:55", 2412, -80, "[ESS]", true)
            )
        )
        val out = redactor().redact(event) as CaptureEvent.Wifi

        assertEquals(3, out.accessPoints.size)
        assertEquals("Flock-ABC123", out.accessPoints[0].ssid)
        assertTrue(out.accessPoints[1].ssid.startsWith("net-"))
        assertEquals("", out.accessPoints[2].ssid)
        assertTrue(out.accessPoints[2].hidden)
        assertTrue(out.accessPoints.all { ap -> event.accessPoints.none { it.bssid == ap.bssid } })
        // two APs of one vendor are still two different devices of that vendor
        assertTrue(out.accessPoints[0].bssid.startsWith("00:1A:2B:"))
        assertNotEquals(out.accessPoints[0].bssid, out.accessPoints[1].bssid)
        assertEquals(event.accessPoints.map { it.level }, out.accessPoints.map { it.level })
        assertEquals(event.accessPoints.map { it.capabilities }, out.accessPoints.map { it.capabilities })
    }

    @Test
    fun `cell identifiers are hashed consistently and operator and signal are kept`() {
        val r = redactor()
        val a = r.redact(CaptureEvent.Cell(1, 21504012L, lac = 100, tac = 4321, mcc = "310", mnc = "260", signalDbm = -97, networkType = 13)) as CaptureEvent.Cell
        val b = r.redact(CaptureEvent.Cell(2, 21504012L, lac = 100, tac = 4321, mcc = "310", mnc = "260", signalDbm = -90, networkType = 13)) as CaptureEvent.Cell
        val other = r.redact(CaptureEvent.Cell(3, 21504013L, lac = 101, tac = 4322, mcc = "310", mnc = "260", signalDbm = -90, networkType = 13)) as CaptureEvent.Cell

        assertNotEquals(21504012L, a.cellId)
        assertEquals(a.cellId, b.cellId)
        assertEquals(a.tac, b.tac)
        assertEquals(a.lac, b.lac)
        assertNotEquals(a.cellId, other.cellId)
        assertTrue(a.cellId!! in 1..0x0FFFFFFFL)
        assertTrue(a.tac!! in 1..65533)
        assertEquals("310", a.mcc)
        assertEquals("260", a.mnc)
        assertEquals(-97, a.signalDbm)
        assertEquals(13, a.networkType)

        val unknown = r.redact(CaptureEvent.Cell(4, null, signalDbm = -100, networkType = 0)) as CaptureEvent.Cell
        assertNull(unknown.cellId)
        assertNull(unknown.tac)
    }

    @Test
    fun `location is dropped, coarsened or kept according to the mode`() {
        val fix = CaptureEvent.Location(7, 47.606209, -122.332069, 8f)

        assertNull(redactor(location = CaptureLocationMode.NONE).redact(fix))

        val coarse = redactor(location = CaptureLocationMode.COARSE).redact(fix) as CaptureEvent.Location
        assertEquals(47.61, coarse.latitude, 1e-9)
        assertEquals(-122.33, coarse.longitude, 1e-9)
        assertNull(coarse.accuracyM)

        assertEquals(fix, redactor(location = CaptureLocationMode.FULL).redact(fix))
    }

    @Test
    fun `diagnostic events carry no identifiers and pass through`() {
        val gnss = CaptureEvent.Gnss(1, 10, 5, 30.0)
        val ultra = CaptureEvent.Ultrasonic(2, -70.0, listOf(CaptureUltrasonicPeak(19000, -40.0)))
        assertEquals(gnss, redactor().redact(gnss))
        assertEquals(ultra, redactor().redact(ultra))
    }
}
