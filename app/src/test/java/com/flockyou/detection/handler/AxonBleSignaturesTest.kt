package com.flockyou.detection.handler

import android.content.Context
import android.util.Log
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.handler.AxonBleSignatures.Kind
import com.flockyou.scanner.esp.EspBleAdData
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

/** Axon adverts ([AxonBleSignatures]), read from raw advertising bytes. Serials and addresses are made up. */
class AxonBleSignaturesTest {

    private lateinit var handler: BleDetectionHandler

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        handler = BleDetectionHandler(mockk<Context>(relaxed = true))
    }

    @After
    fun tearDown() = unmockkStatic(Log::class)

    private val tag = "AXJANUSBWCDEVICE"

    private fun ad(type: Int, vararg parts: ByteArray): ByteArray {
        val body = parts.fold(ByteArray(0)) { a, b -> a + b }
        return byteArrayOf((body.size + 1).toByte(), type.toByte()) + body
    }

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private fun match(raw: ByteArray) = EspBleAdData.parse(raw).let {
        AxonBleSignatures.match(it.serviceData16, it.serviceData128, it.manufacturerData)
    }

    private fun detect(raw: ByteArray, mac: String, rate: Float = 1f) = EspBleAdData.parse(raw).let {
        handler.handleDetection(
            BleDetectionContext(
                macAddress = mac, deviceName = it.name, rssi = -60, serviceUuids = it.serviceUuids,
                manufacturerData = it.manufacturerData, advertisingRate = rate,
                serviceData16 = it.serviceData16, serviceData128 = it.serviceData128
            )
        )?.detection
    }

    @Test
    fun `the body camera tag is matched in either byte order`() {
        for (text in listOf(tag, tag.reversed())) {
            assertEquals(Kind.BODY_CAMERA_TAG, match(ad(0x21, text.toByteArray(), bytes(1, 2)))!!.kind)
        }
        // The UUID as Android gives it when the tag is sent reversed
        val parsed = EspBleAdData.parse(ad(0x21, tag.reversed().toByteArray())).serviceData128.keys.single()
        assertEquals(UUID.fromString("41584a41-4e55-5342-5743-444556494345"), parsed)
        val d = detect(ad(0x21, tag.reversed().toByteArray(), bytes(1)), "4A:01:02:03:04:05")!!
        assertEquals(DeviceType.BODY_CAMERA, d.deviceType)
        assertEquals(90, d.threatScore)
        assertTrue(d.rawData!!.contains("128-bit Service Data (1):"))
    }

    @Test
    fun `a listed or solicited tag UUID is not the tag`() {
        assertNull(match(ad(0x07, tag.toByteArray())))
        assertNull(match(ad(0x15, tag.toByteArray())))
        assertNull(match(ad(0x14, bytes(0x6B, 0xFE))))
        assertNull(match(ad(0x21, "AXJANUSBWCDEVIC_".toByteArray())))
    }

    @Test
    fun `FE6B counts only as service data with a payload`() {
        val hit = match(ad(0x16, bytes(0x6B, 0xFE, 0x01, 0x00), "D01A12345".toByteArray()))!!
        assertEquals(Kind.AXON_ID, hit.kind)
        assertEquals("D01A12345", hit.serial)
        assertNull(match(ad(0x16, bytes(0x6B, 0xFE, 0x01, 0x00)))!!.serial)
        assertNull(match(ad(0x16, bytes(0x6B, 0xFE))))
        assertNull(match(ad(0x03, bytes(0x6B, 0xFE))))
        assertNull(match(ad(0x16, bytes(0x6D, 0xFE), "D01A12345".toByteArray())))
    }

    @Test
    fun `the TASER company ID needs the captured payload shape`() {
        fun company(vararg payload: ByteArray) = match(ad(0xFF, bytes(0x4D, 0x03), *payload))
        val hit = company(bytes(0x02), "X870012AB".toByteArray())!!
        assertEquals(Kind.AXON_ID, hit.kind)
        assertEquals("X870012AB", hit.serial)
        // The advert that motivated the check: the same ID with another payload
        assertNull(company(bytes(0x01), "X870012AB".toByteArray()))
        assertNull(company(bytes(0x02), "X870012a".toByteArray()))
        assertNull(company(bytes(0x02), "X87001".toByteArray()))
        assertNull(company())
    }

    @Test
    fun `the replayed trigger is a spoofing tool, also as a burst from Axon's own block`() {
        val raw = ad(0x16, bytes(0x6C, 0xFE, 0x01), "X87002FP4".toByteArray(), bytes(0))
        val d = detect(raw, "00:25:DF:01:02:03", rate = 40f)!!
        assertEquals(DeviceType.GENERIC_HACKING_TOOL, d.deviceType)
        assertEquals(ThreatLevel.MEDIUM, d.threatLevel)
        assertNull(d.manufacturer)
        // Another serial under 0xFE6C is not the tool, and has no rule of its own
        assertNull(match(ad(0x16, bytes(0x6C, 0xFE, 0x01), "X87002FP5".toByteArray())))
    }

    @Test
    fun `the field-observed block is a body camera hint, not Axon's registered block`() {
        val field = DetectionPatterns.matchMacPrefix("D8:1F:65:01:02:03")!!
        assertEquals(DeviceType.BODY_CAMERA, field.deviceType)
        assertEquals(65, field.threatScore)
        assertEquals(85, DetectionPatterns.matchMacPrefix("00:25:DF:01:02:03")!!.threatScore)
        assertNull(DetectionPatterns.matchMacPrefix("D8:1F:66:01:02:03"))
    }

    @Test
    fun `screen-off scan filters let the adverts through`() {
        for (type in listOf(0x16, 0x21, 0xFF)) assertTrue("AD type $type", type in com.flockyou.scanner.BleScanFilterPolicy.DETECTOR_AD_TYPES)
    }
}
