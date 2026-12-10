package com.flockyou.detection.remoteid

import com.flockyou.detection.remoteid.RemoteIdTestVectors as V
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteIdParserTest {

    private inline fun <reified T : RemoteIdMessage> single(bytes: ByteArray): T {
        val message = RemoteIdParser.parseSingle(bytes)
        assertTrue("expected ${T::class.simpleName}, got $message", message is T)
        return message as T
    }

    // ==================== Basic ID ====================

    @Test
    fun `basic id with serial number`() {
        val m = single<RemoteIdMessage.BasicId>(V.sampleBasicId())
        assertEquals(V.VERSION, m.protocolVersion)
        assertEquals(RemoteIdIdType.SERIAL_NUMBER, m.idType)
        assertEquals(RemoteIdUaType.HELICOPTER_OR_MULTIROTOR, m.uaType)
        assertEquals(V.SERIAL, m.uasId)
    }

    @Test
    fun `basic id shorter than the field stops at the NUL padding`() {
        val m = single<RemoteIdMessage.BasicId>(V.basicId(idType = 2, uaType = 1, id = "D-ABCD"))
        assertEquals(RemoteIdIdType.CAA_REGISTRATION, m.idType)
        assertEquals(RemoteIdUaType.AEROPLANE, m.uaType)
        assertEquals("D-ABCD", m.uasId)
    }

    @Test
    fun `basic id with UTM UUID is rendered as hex`() {
        val uuid = ByteArray(16) { (0xA0 + it).toByte() }
        val m = single<RemoteIdMessage.BasicId>(V.basicIdBinary(idType = 3, uaType = 15, id = uuid))
        assertEquals(RemoteIdIdType.UTM_UUID, m.idType)
        assertEquals("A0A1A2A3A4A5A6A7A8A9AAABACADAEAF", m.uasId)
        assertEquals(RemoteIdUaType.OTHER, m.uaType)
    }

    @Test
    fun `basic id session id keeps leading type byte and drops zero padding`() {
        val m = single<RemoteIdMessage.BasicId>(
            V.basicIdBinary(idType = 4, uaType = 2, id = byteArrayOf(0x01, 0x7F, 0x00, 0x22))
        )
        assertEquals(RemoteIdIdType.SPECIFIC_SESSION, m.idType)
        assertEquals("017F0022", m.uasId)
    }

    @Test
    fun `non printable bytes in text fields are dropped`() {
        val bytes = V.basicId(idType = 1, uaType = 2, id = "AB")
        bytes[4] = 0x0A          // line feed inside the ID
        bytes[5] = 'C'.code.toByte()
        bytes[6] = 0x9B.toByte() // not ASCII
        bytes[7] = 'D'.code.toByte()
        assertEquals("ABCD", single<RemoteIdMessage.BasicId>(bytes).uasId)
    }

    // ==================== Location ====================

    @Test
    fun `location decodes position altitude speed and direction`() {
        val m = single<RemoteIdMessage.Location>(V.sampleLocation())
        assertEquals(RemoteIdStatus.AIRBORNE, m.status)
        assertTrue(m.heightIsAboveGround)
        assertEquals(270.0, m.directionDeg!!, 0.0)          // 90 + 180 (east/west bit)
        assertEquals(12.5, m.speedHorizontalMps!!, 1e-9)    // 50 * 0.25
        assertEquals(1.5, m.speedVerticalMps!!, 1e-9)       // 3 * 0.5
        assertEquals(V.DRONE_LAT, m.latitude!!, 1e-7)
        assertEquals(V.DRONE_LON, m.longitude!!, 1e-7)
        assertEquals(95.5, m.altitudeBaroM!!, 1e-9)
        assertEquals(140.0, m.altitudeGeoM!!, 1e-9)
        assertEquals(60.0, m.heightM!!, 1e-9)
        assertEquals(10, m.horizontalAccuracyCode)
        assertEquals(4, m.verticalAccuracyCode)
        assertEquals(0x1234, m.timestampTenths)
        assertTrue(m.hasPosition)
    }

    @Test
    fun `location with speed multiplier and southern western hemisphere`() {
        val m = single<RemoteIdMessage.Location>(
            V.location(
                status = 1, heightType = 0, eastWest = 0, speedMult = 1,
                rawDirection = 45, rawSpeed = 20, rawVerticalSpeed = -4,
                latitude = V.deg(-33.8688), longitude = V.deg(-70.6693),
                rawAltBaro = V.alt(-12.5), rawAltGeo = V.alt(520.0), rawHeight = V.alt(0.5)
            )
        )
        assertEquals(RemoteIdStatus.GROUND, m.status)
        assertFalse(m.heightIsAboveGround)
        assertEquals(45.0, m.directionDeg!!, 0.0)
        assertEquals(20 * 0.75 + 63.75, m.speedHorizontalMps!!, 1e-9)
        assertEquals(-2.0, m.speedVerticalMps!!, 1e-9)
        assertEquals(-33.8688, m.latitude!!, 1e-7)
        assertEquals(-70.6693, m.longitude!!, 1e-7)
        assertEquals(-12.5, m.altitudeBaroM!!, 1e-9)
        assertEquals(520.0, m.altitudeGeoM!!, 1e-9)
        assertEquals(0.5, m.heightM!!, 1e-9)
    }

    @Test
    fun `location unknown markers decode to null`() {
        val m = single<RemoteIdMessage.Location>(
            V.location(
                status = 0, heightType = 0, eastWest = 1, speedMult = 1,
                rawDirection = 181,      // 361 = unknown direction
                rawSpeed = 255,          // 255 m/s = unknown speed
                rawVerticalSpeed = 126,  // 63 m/s = unknown vertical speed
                latitude = 0, longitude = 0,
                rawAltBaro = 0, rawAltGeo = 0, rawHeight = 0,
                timestampTenths = 0xFFFF
            )
        )
        assertEquals(RemoteIdStatus.UNDECLARED, m.status)
        assertNull(m.directionDeg)
        assertNull(m.speedHorizontalMps)
        assertNull(m.speedVerticalMps)
        assertNull(m.latitude)
        assertNull(m.longitude)
        assertNull(m.altitudeBaroM)
        assertNull(m.altitudeGeoM)
        assertNull(m.heightM)
        assertNull(m.timestampTenths)
        assertFalse(m.hasPosition)
    }

    @Test
    fun `location with out of range coordinates has no position`() {
        val m = single<RemoteIdMessage.Location>(
            V.location(
                status = 2, heightType = 0, eastWest = 0, speedMult = 0,
                rawDirection = 0, rawSpeed = 0, rawVerticalSpeed = 0,
                latitude = V.deg(95.0), longitude = V.deg(10.0),
                rawAltBaro = 0, rawAltGeo = 0, rawHeight = 0
            )
        )
        assertFalse(m.hasPosition)
    }

    // ==================== System / Operator ID / Self ID / Auth ====================

    @Test
    fun `system decodes operator position area and timestamp`() {
        val m = single<RemoteIdMessage.System>(V.sampleSystem())
        assertEquals(RemoteIdOperatorLocationType.LIVE_GNSS, m.operatorLocationType)
        assertEquals(1, m.classificationType)
        assertEquals(V.OPERATOR_LAT, m.operatorLatitude!!, 1e-7)
        assertEquals(V.OPERATOR_LON, m.operatorLongitude!!, 1e-7)
        assertEquals(1, m.areaCount)
        assertEquals(50, m.areaRadiusM)
        assertEquals(120.0, m.areaCeilingM!!, 1e-9)
        assertEquals(0.0, m.areaFloorM!!, 1e-9)
        assertEquals(2, m.categoryEu)
        assertEquals(5, m.classEu)
        assertEquals(80.0, m.operatorAltitudeGeoM!!, 1e-9)
        // seconds since 2019-01-01T00:00:00Z (Unix 1546300800)
        assertEquals(1546300800L + 200_000_000L, m.timestampEpochSeconds)
        assertTrue(m.hasOperatorPosition)
    }

    @Test
    fun `system without operator position or timestamp`() {
        val m = single<RemoteIdMessage.System>(
            V.system(
                operatorLocationType = 0, classificationType = 0,
                operatorLatitude = 0, operatorLongitude = 0,
                areaCount = 1, rawAreaRadius = 0, rawOperatorAlt = 0, rawTimestamp = 0
            )
        )
        assertEquals(RemoteIdOperatorLocationType.TAKEOFF, m.operatorLocationType)
        assertFalse(m.hasOperatorPosition)
        assertNull(m.operatorAltitudeGeoM)
        assertNull(m.timestampEpochSeconds)
    }

    @Test
    fun `system timestamp above the signed 32 bit range stays positive`() {
        val m = single<RemoteIdMessage.System>(
            V.system(0, 0, V.deg(1.0), V.deg(1.0), 1, 0, 0, rawTimestamp = 0xF0000000L)
        )
        assertEquals(1546300800L + 0xF0000000L, m.timestampEpochSeconds)
    }

    @Test
    fun `operator id and self id text`() {
        assertEquals("FIN87astrdge12k8", single<RemoteIdMessage.OperatorId>(V.operatorId("FIN87astrdge12k8")).operatorId)
        val self = single<RemoteIdMessage.SelfId>(V.selfId("Roof inspection flight"))
        assertEquals("Roof inspection flight", self.description)
        assertEquals(0, self.descriptionType)
    }

    @Test
    fun `self id uses all 23 bytes without a terminator`() {
        val text = "ABCDEFGHIJKLMNOPQRSTUVW" // exactly 23 characters
        assertEquals(text, single<RemoteIdMessage.SelfId>(V.selfId(text)).description)
    }

    @Test
    fun `authentication message is recognised`() {
        val m = single<RemoteIdMessage.Authentication>(V.auth())
        assertEquals(1, m.authType)
        assertEquals(0, m.pageNumber)
    }

    // ==================== Invalid input ====================

    @Test
    fun `unknown message type is rejected`() {
        val bytes = ByteArray(25).also { it[0] = ((0x7 shl 4) or 2).toByte() }
        assertNull(RemoteIdParser.parseSingle(bytes))
        assertTrue(RemoteIdParser.parseMessages(bytes).isEmpty())
    }

    @Test
    fun `truncated message is rejected`() {
        assertNull(RemoteIdParser.parseSingle(V.sampleLocation().copyOf(24)))
        assertTrue(RemoteIdParser.parseMessages(ByteArray(0)).isEmpty())
        assertTrue(RemoteIdParser.parseMessages(V.sampleLocation(), offset = 5).isEmpty())
    }

    // ==================== Message pack ====================

    @Test
    fun `message pack yields every contained message in order`() {
        val pack = V.pack(V.sampleBasicId(), V.sampleLocation(), V.sampleSystem(), V.operatorId("OP-1"), V.selfId("hi"))
        val messages = RemoteIdParser.parseMessages(pack)
        assertEquals(5, messages.size)
        assertTrue(messages[0] is RemoteIdMessage.BasicId)
        assertTrue(messages[1] is RemoteIdMessage.Location)
        assertTrue(messages[2] is RemoteIdMessage.System)
        assertTrue(messages[3] is RemoteIdMessage.OperatorId)
        assertTrue(messages[4] is RemoteIdMessage.SelfId)
    }

    @Test
    fun `message pack with wrong message size or count is rejected`() {
        assertTrue(RemoteIdParser.parseMessages(V.pack(V.sampleBasicId(), declaredSize = 24)).isEmpty())
        assertTrue(RemoteIdParser.parseMessages(V.pack(V.sampleBasicId(), declaredCount = 0)).isEmpty())
        assertTrue(RemoteIdParser.parseMessages(V.pack(V.sampleBasicId(), declaredCount = 10)).isEmpty())
        // Declares two messages but carries one
        assertTrue(RemoteIdParser.parseMessages(V.pack(V.sampleBasicId(), declaredCount = 2)).isEmpty())
    }

    @Test
    fun `message pack skips unknown and nested pack entries`() {
        val unknown = ByteArray(25).also { it[0] = ((0x9 shl 4) or 2).toByte() }
        val nested = ByteArray(25).also { it[0] = ((0xF shl 4) or 2).toByte(); it[1] = 25; it[2] = 1 }
        val messages = RemoteIdParser.parseMessages(V.pack(unknown, V.sampleBasicId(), nested))
        assertEquals(1, messages.size)
        assertTrue(messages[0] is RemoteIdMessage.BasicId)
    }

    // ==================== Transport framing ====================

    @Test
    fun `bluetooth legacy service data with one message`() {
        val frame = RemoteIdParser.parseBleServiceData(V.bleServiceData(counter = 0x2A, payload = V.sampleLocation()))
        assertNotNull(frame)
        assertEquals(0x2A, frame!!.counter)
        assertEquals(1, frame.messages.size)
        assertTrue(frame.messages[0] is RemoteIdMessage.Location)
    }

    @Test
    fun `bluetooth 5 service data with a message pack`() {
        val frame = RemoteIdParser.parseBleServiceData(
            V.bleServiceData(counter = 255, payload = V.pack(V.sampleBasicId(), V.sampleLocation(), V.sampleSystem()))
        )
        assertEquals(255, frame!!.counter)
        assertEquals(3, frame.messages.size)
    }

    @Test
    fun `bluetooth service data with another app code or too short is not remote id`() {
        assertNull(RemoteIdParser.parseBleServiceData(V.bleServiceData(1, V.sampleLocation(), appCode = 0x0C)))
        assertNull(RemoteIdParser.parseBleServiceData(byteArrayOf(0x0D, 0x01, 0x10)))
        assertNull(RemoteIdParser.parseBleServiceData(null))
        assertNull(RemoteIdParser.parseBleServiceData(V.bleServiceData(1, ByteArray(25).also { it[0] = 0x72 })))
    }

    @Test
    fun `wifi beacon vendor element`() {
        val body = V.wifiVendorElement(counter = 7, pack = V.pack(V.sampleBasicId(), V.sampleLocation()))
        val frame = RemoteIdParser.parseWifiVendorElement(body)
        assertEquals(7, frame!!.counter)
        assertEquals(2, frame.messages.size)
    }

    @Test
    fun `wifi vendor element of another vendor or type is ignored`() {
        val pack = V.pack(V.sampleBasicId())
        // Microsoft WPA/WMM element (00-50-F2), same length
        assertNull(RemoteIdParser.parseWifiVendorElement(V.wifiVendorElement(1, pack, cid = intArrayOf(0x00, 0x50, 0xF2))))
        assertNull(RemoteIdParser.parseWifiVendorElement(V.wifiVendorElement(1, pack, type = 0x0E)))
        assertNull(RemoteIdParser.parseWifiVendorElement(byteArrayOf(0xFA.toByte(), 0x0B, 0xBC.toByte(), 0x0D)))
        // A bare message instead of a pack is still decoded leniently, but garbage is not
        assertNull(RemoteIdParser.parseWifiVendorElement(V.wifiVendorElement(1, ByteArray(28).also { it[0] = 0x62 })))
    }

    @Test
    fun `wifi nan service info`() {
        val info = byteArrayOf(0x11) + V.pack(V.sampleBasicId(), V.sampleSystem())
        val frame = RemoteIdParser.parseNanServiceInfo(info)
        assertEquals(0x11, frame!!.counter)
        assertEquals(2, frame.messages.size)
        assertNull(RemoteIdParser.parseNanServiceInfo(byteArrayOf(0x11, 0x00)))
        assertNull(RemoteIdParser.parseNanServiceInfo(null))
    }

    @Test
    fun `registry constants`() {
        // Bluetooth SIG assigned numbers, SDO UUIDs: 0xFFFA "ASTM Remote ID"
        assertEquals(0xFFFA, RemoteIdParser.BLE_SERVICE_UUID_16)
        assertEquals("0000fffa-0000-1000-8000-00805f9b34fb", RemoteIdParser.BLE_SERVICE_UUID)
        assertEquals(listOf(0xFA, 0x0B, 0xBC), RemoteIdParser.WIFI_VENDOR_CID.toList())
        assertEquals("org.opendroneid.remoteid", RemoteIdParser.NAN_SERVICE_NAME)
    }
}
