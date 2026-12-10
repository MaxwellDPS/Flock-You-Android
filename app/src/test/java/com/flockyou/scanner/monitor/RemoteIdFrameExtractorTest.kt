package com.flockyou.scanner.monitor

import com.flockyou.detection.remoteid.RemoteIdAdvertisement
import com.flockyou.detection.remoteid.RemoteIdMessage
import com.flockyou.detection.remoteid.RemoteIdParser
import com.flockyou.detection.remoteid.RemoteIdTestVectors as V
import com.flockyou.detection.remoteid.RemoteIdTransport
import com.flockyou.scanner.monitor.MonitorTestFrames as F
import com.flockyou.scanner.monitor.RawFrameTestFrames as R
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class RemoteIdFrameExtractorTest {

    private val drone = "60:60:1F:00:00:01"
    private val pack = V.pack(V.sampleBasicId(), V.sampleLocation(), V.sampleSystem())

    private fun parse(frame: ByteArray, end: Int = frame.size) = Dot11Frame.parse(frame, 0, end)!!

    // ==================== WiFi beacon ====================

    @Test
    fun `remote id element in a beacon is decoded by the existing parser`() {
        val beacon = F.beacon(drone, "DroneNet", dsChannel = 6, extra = R.element(221, V.wifiVendorElement(7, pack)))
        val found = RemoteIdFrameExtractor.extract(parse(beacon), -52)!!
        assertEquals(RemoteIdTransport.WIFI_BEACON, found.transport)
        assertEquals(drone, found.address)
        assertEquals(-52, found.signalDbm)
        assertEquals("DroneNet", found.ssid)
        assertEquals(7, found.frame.counter)
        val basic = found.frame.messages.filterIsInstance<RemoteIdMessage.BasicId>().single()
        assertEquals(V.SERIAL, basic.uasId)
        val location = found.frame.messages.filterIsInstance<RemoteIdMessage.Location>().single()
        assertEquals(V.DRONE_LAT, location.latitude!!, 1e-6)
        val system = found.frame.messages.filterIsInstance<RemoteIdMessage.System>().single()
        assertEquals(V.OPERATOR_LON, system.operatorLongitude!!, 1e-6)
    }

    @Test
    fun `beacon of an ordinary access point has no remote id`() {
        val wmm = byteArrayOf(0x00, 0x50, 0xF2.toByte(), 0x02, 0x01, 0x01)
        assertNull(RemoteIdFrameExtractor.extract(parse(F.beacon(drone, "Home", extra = F.rsn(2) + R.element(221, wmm))), -50))
        // Right CID, wrong vendor type
        val other = V.wifiVendorElement(1, pack, type = 0x0E)
        assertNull(RemoteIdFrameExtractor.extract(parse(F.beacon(drone, "Home", extra = R.element(221, other))), -50))
    }

    @Test
    fun `remote id element cut by the snap length is dropped, at every cut`() {
        val beacon = F.beacon(drone, "DroneNet", extra = R.element(221, V.wifiVendorElement(7, pack)))
        for (end in 10 until beacon.size) {
            val frame = Dot11Frame.parse(beacon, 0, end) ?: continue
            assertNull("cut at $end", RemoteIdFrameExtractor.extract(frame, -50))
        }
    }

    @Test
    fun `a hidden beacon name is not passed on as a name`() {
        val beacon = F.beacon(drone, "", extra = R.element(221, V.wifiVendorElement(7, pack)))
        assertNull(RemoteIdFrameExtractor.extract(parse(beacon), null)!!.ssid)
    }

    // ==================== WiFi NAN ====================

    @Test
    fun `remote id in a NAN service discovery frame is decoded`() {
        val info = byteArrayOf(0x21) + pack
        val found = RemoteIdFrameExtractor.extract(parse(R.action(drone, R.nanServiceDiscovery(info))), -70)!!
        assertEquals(RemoteIdTransport.WIFI_NAN, found.transport)
        assertEquals(drone, found.address)
        assertEquals(0x21, found.frame.counter)
        assertEquals(3, found.frame.messages.size)
        assertNull(found.ssid)
    }

    @Test
    fun `the NAN service id in the reference source is the hash of the service name`() {
        // Wi-Fi Aware: service ID = first 6 bytes of SHA-256 of the lower-case service name.
        // Checks the constant copied from wifi.c against the name RemoteIdParser already has.
        val hash = MessageDigest.getInstance("SHA-256").digest(RemoteIdParser.NAN_SERVICE_NAME.toByteArray())
        val info = byteArrayOf(1) + V.pack(V.sampleBasicId())
        val body = R.nanServiceDiscovery(info, serviceId = IntArray(6) { hash[it].toInt() and 0xFF })
        assertArrayEquals(info, RemoteIdFrameExtractor.nanServiceInfo(Dot11Body.of(body, Dot11Body.NO_ELEMENTS)))
    }

    @Test
    fun `the service descriptor is found after another attribute`() {
        val info = byteArrayOf(1) + V.pack(V.sampleBasicId())
        // Master Indication attribute (id 0, two bytes) first
        val leading = byteArrayOf(0x00, 0x02, 0x00, 0x10, 0x20)
        val body = R.nanServiceDiscovery(info, leadingAttribute = leading)
        assertArrayEquals(info, RemoteIdFrameExtractor.nanServiceInfo(Dot11Body.of(body, Dot11Body.NO_ELEMENTS)))
    }

    @Test
    fun `other action frames and other NAN services are not remote id`() {
        val info = byteArrayOf(1) + pack
        fun info(body: ByteArray) = RemoteIdFrameExtractor.nanServiceInfo(Dot11Body.of(body, Dot11Body.NO_ELEMENTS))
        assertNull(info(R.nanServiceDiscovery(info, serviceId = intArrayOf(1, 2, 3, 4, 5, 6))))
        assertNull(info(R.nanServiceDiscovery(info, serviceControl = 0x18)))
        // Another public action frame (category 4, action 7)
        assertNull(info(byteArrayOf(0x04, 0x07, 0x50, 0x6F, 0x9A.toByte(), 0x13, 0x03, 0x00, 0x00)))
        assertNull(info(ByteArray(0)))
        // Service info length pointing past its attribute
        assertNull(info(R.nanServiceDiscovery(info, declaredInfoLength = info.size + 20)))
        assertNull(RemoteIdFrameExtractor.extract(parse(R.action(drone, byteArrayOf(0x04, 0x09))), -50))
    }

    @Test
    fun `NAN frame cut anywhere never throws and never yields a partial pack`() {
        val frame = R.action(drone, R.nanServiceDiscovery(byteArrayOf(0x21) + pack))
        for (end in 10 until frame.size) {
            val parsed = Dot11Frame.parse(frame, 0, end) ?: continue
            assertNull("cut at $end", RemoteIdFrameExtractor.extract(parsed, -50))
        }
    }

    @Test
    fun `garbage bodies never throw`() {
        val random = java.util.Random(7)
        repeat(2000) {
            val body = ByteArray(random.nextInt(300)).also { random.nextBytes(it) }
            // Make half of them start like a NAN frame so the attribute walk is exercised
            if (it % 2 == 0 && body.size >= 6) byteArrayOf(0x04, 0x09, 0x50, 0x6F, 0x9A.toByte(), 0x13).copyInto(body)
            RemoteIdFrameExtractor.extract(parse(R.action(drone, body)), -50)
            RemoteIdFrameExtractor.extract(parse(F.beacon(drone, "X", extra = body)), -50)
            RemoteIdAdvertisement.parse(body)
        }
    }

    // ==================== Through the aggregator ====================

    @Test
    fun `batch carries the latest broadcast per transmitter`() {
        val agg = MonitorFrameAggregator()
        agg.onRecord(F.record(F.beacon(drone, "DroneNet", extra = R.element(221, V.wifiVendorElement(1, pack))), F.radiotap(2437, -60)))
        agg.onRecord(F.record(F.beacon(drone, "DroneNet", extra = R.element(221, V.wifiVendorElement(2, pack))), F.radiotap(2437, -55)))
        agg.onRecord(F.record(R.action("60:60:1F:00:00:02", R.nanServiceDiscovery(byteArrayOf(9) + pack)), F.radiotap(2437, -80)))
        agg.onRecord(F.record(F.beacon("AA:BB:CC:00:00:01", "Home"), F.radiotap(2437, -40)))
        val seen = agg.drain(1).rawFrames.remoteId
        assertEquals(2, seen.size)
        assertEquals(2, seen.first { it.address == drone }.frame.counter)
        assertEquals(RemoteIdTransport.WIFI_NAN, seen.first { it.address != drone }.transport)
        assertTrue(agg.drain(2).rawFrames.remoteId.isEmpty())
    }

    @Test
    fun `remote id senders per window are bounded`() {
        val agg = MonitorFrameAggregator()
        repeat(500) {
            val bssid = "02:22:00:00:%02X:%02X".format(it shr 8, it and 0xFF)
            agg.onRecord(F.record(F.beacon(bssid, "D", extra = R.element(221, V.wifiVendorElement(1, pack)))))
        }
        assertEquals(RawFrameCollector.MAX_REMOTE_ID_SENDERS, agg.drain(1).rawFrames.remoteId.size)
    }

    // ==================== Bluetooth advertisement bytes ====================

    @Test
    fun `service data is found among other AD structures`() {
        val serviceData = V.bleServiceData(0x2A, V.sampleLocation())
        val advertisement = R.ad(0x01, byteArrayOf(0x06)) +
            R.ad(0x16, byteArrayOf(0xFA.toByte(), 0xFF.toByte()) + serviceData)
        assertArrayEquals(serviceData, RemoteIdAdvertisement.serviceData(advertisement))
        val frame = RemoteIdAdvertisement.parse(advertisement)
        assertNotNull(frame)
        assertEquals(0x2A, frame!!.counter)
        assertTrue(frame.messages.single() is RemoteIdMessage.Location)
    }

    @Test
    fun `one message with its service data header fills a legacy advertisement exactly`() {
        val advertisement = R.ad(0x16, byteArrayOf(0xFA.toByte(), 0xFF.toByte()) + V.bleServiceData(1, V.sampleBasicId()))
        assertEquals(RemoteIdAdvertisement.LEGACY_ADVERTISEMENT_MAX_BYTES, advertisement.size)
        assertTrue(RemoteIdAdvertisement.parse(advertisement)!!.messages.single() is RemoteIdMessage.BasicId)
    }

    @Test
    fun `extended advertisement with a message pack`() {
        val advertisement = R.ad(0x16, byteArrayOf(0xFA.toByte(), 0xFF.toByte()) + V.bleServiceData(3, pack))
        assertEquals(3, RemoteIdAdvertisement.parse(advertisement)!!.messages.size)
    }

    @Test
    fun `other service data and malformed advertisements are not remote id`() {
        val serviceData = V.bleServiceData(1, V.sampleLocation())
        // Another 16-bit UUID (0xFD6F), and the right UUID in a 16-bit UUID list instead of service data
        assertNull(RemoteIdAdvertisement.serviceData(R.ad(0x16, byteArrayOf(0x6F, 0xFD.toByte()) + serviceData)))
        assertNull(RemoteIdAdvertisement.serviceData(R.ad(0x03, byteArrayOf(0xFA.toByte(), 0xFF.toByte()))))
        // Length byte running past the end
        assertNull(RemoteIdAdvertisement.serviceData(byteArrayOf(0x1F, 0x16, 0xFA.toByte(), 0xFF.toByte(), 0x0D)))
        // Zero length ends the payload before the service data
        assertNull(RemoteIdAdvertisement.serviceData(byteArrayOf(0x00) + R.ad(0x16, byteArrayOf(0xFA.toByte(), 0xFF.toByte()) + serviceData)))
        assertNull(RemoteIdAdvertisement.serviceData(null))
        assertNull(RemoteIdAdvertisement.serviceData(ByteArray(0)))
        assertNull(RemoteIdAdvertisement.serviceData(ByteArray(5000) { 0x02 }))
        // Right UUID, wrong application code: found as service data, rejected by the parser
        assertNull(RemoteIdAdvertisement.parse(R.ad(0x16, byteArrayOf(0xFA.toByte(), 0xFF.toByte()) + V.bleServiceData(1, V.sampleLocation(), appCode = 0x0C))))
    }
}
