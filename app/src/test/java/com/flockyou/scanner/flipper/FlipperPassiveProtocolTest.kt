package com.flockyou.scanner.flipper

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Passive listener messages: configs 0x20-0x22, 0x26, 0x27 and results 0x45-0x48. The byte layouts are
 * the ones of the firmware (`protocol/flock_protocol.h`), little-endian.
 */
class FlipperPassiveProtocolTest {

    private fun message(type: Int, payload: ByteArray, declaredLength: Int = payload.size): ByteArray {
        val header = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            .put(1).put(type.toByte()).putShort(declaredLength.toShort()).array()
        return header + payload
    }

    private fun le(build: ByteBuffer.() -> Unit, size: Int): ByteArray =
        ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(build).array()

    private fun assertParseError(parsed: FlipperMessage?) {
        assertTrue("expected a parse error, got $parsed", parsed is FlipperMessage.Error)
        assertTrue((parsed as FlipperMessage.Error).code < 0)
    }

    // ---- configs ----

    @Test
    fun `sub-ghz config carries probe type and frequency little-endian`() {
        val frame = FlipperProtocol.createSubGhzConfigRequest(SubGhzProbeType.LORAWAN, 868_100_000L, 1)
        val expected = byteArrayOf(1, 0x20, 6, 0, 8) +
            le({ putInt(868_100_000) }, 4) + byteArrayOf(1)
        assertArrayEquals(expected, frame)
    }

    @Test
    fun `sub-ghz config accepts every probe type and stop`() {
        for (type in SubGhzProbeType.TPMS..SubGhzProbeType.MIC_CHECK) {
            assertEquals(type, FlipperProtocol.createSubGhzConfigRequest(type)[4].toInt() and 0xFF)
        }
        val stop = FlipperProtocol.createSubGhzConfigRequest(SubGhzProbeType.STOP)
        assertEquals(0xFF, stop[4].toInt() and 0xFF)
    }

    @Test
    fun `sub-ghz config refuses an unknown probe type instead of sending another one`() {
        assertThrows(IllegalArgumentException::class.java) { FlipperProtocol.createSubGhzConfigRequest(11) }
        assertThrows(IllegalArgumentException::class.java) { FlipperProtocol.createSubGhzConfigRequest(-1) }
        assertThrows(IllegalArgumentException::class.java) { FlipperProtocol.createSubGhzConfigRequest(0x1FF) }
    }

    @Test
    fun `loop measure config`() {
        assertArrayEquals(
            byteArrayOf(1, 0x26, 3, 0, 1, 0xF4.toByte(), 0x01),
            FlipperProtocol.createGpioLoopMeasureRequest(true, 500)
        )
        assertArrayEquals(
            byteArrayOf(1, 0x26, 3, 0, 0, 0xF4.toByte(), 0x01),
            FlipperProtocol.createGpioLoopMeasureRequest(false)
        )
    }

    @Test
    fun `loop measure window is limited to 100-2000 ms`() {
        fun window(ms: Int): Int {
            val frame = FlipperProtocol.createGpioLoopMeasureRequest(true, ms)
            return ByteBuffer.wrap(frame, 5, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
        }
        assertEquals(100, window(0))
        assertEquals(100, window(-5))
        assertEquals(100, window(99))
        assertEquals(2000, window(2001))
        assertEquals(2000, window(70_000))
        assertEquals(1234, window(1234))
    }

    @Test
    fun `nfc-v, ir and nrf24 configs are one flag byte`() {
        assertArrayEquals(byteArrayOf(1, 0x27, 1, 0, 1), FlipperProtocol.createNfcVConfigRequest(true))
        assertArrayEquals(byteArrayOf(1, 0x27, 1, 0, 0), FlipperProtocol.createNfcVConfigRequest(false))
        assertArrayEquals(byteArrayOf(1, 0x21, 1, 0, 0), FlipperProtocol.createIrConfigRequest(false))
        assertArrayEquals(byteArrayOf(1, 0x22, 1, 0, 1), FlipperProtocol.createNrf24ConfigRequest(true))
    }

    @Test
    fun `new message types are known`() {
        for (type in listOf(0x20, 0x21, 0x22, 0x26, 0x27, 0x45, 0x46, 0x47, 0x48)) {
            assertTrue("0x${type.toString(16)}", FlipperProtocol.isKnownMessageType(type))
        }
        // 0x23-0x25 and 0x43-0x44 are the probe envelope's ids, not passive messages
        assertEquals(listOf(0x23, 0x24, 0x25, 0x43, 0x44), listOf(
            FlipperProtocol.MSG_PROBE_REQUEST, FlipperProtocol.MSG_PROBE_CHUNK, FlipperProtocol.MSG_PROBE_CANCEL,
            FlipperProtocol.MSG_PROBE_RESULT, FlipperProtocol.MSG_PROBE_OBSERVATION
        ))
        for (type in listOf(0x19, 0x1F, 0x28, 0x3F, 0x49, 0x4F)) {
            assertFalse("0x${type.toString(16)}", FlipperProtocol.isKnownMessageType(type))
        }
        assertEquals(0x26, FlipperProtocol.MSG_GPIO_LOOP_MEASURE)
        assertEquals(0x27, FlipperProtocol.MSG_NFCV_CONFIG)
        assertEquals(0x47, FlipperProtocol.MSG_SUBGHZ_ACTIVITY)
        assertEquals(0x48, FlipperProtocol.MSG_NRF24_DEVICE)
    }

    // ---- 0x47 Sub-GHz activity ----

    private val activityPayload = le({
        put(1) // P25
        putInt(851_012_500)
        put(-72)
        put(-41)
        put(97)
        putShort(3)
        putShort(480)
        putShort(0)
        putShort(1500)
    }, 16)

    @Test
    fun `sub-ghz activity is parsed`() {
        val parsed = FlipperProtocol.parseMessage(message(FlipperProtocol.MSG_SUBGHZ_ACTIVITY, activityPayload))
        assertEquals(
            FlipperMessage.SubGhzActivity(
                FlipperSubGhzActivity(
                    probeType = SubGhzProbeType.P25, frequencyHz = 851_012_500L, rssiAvg = -72,
                    rssiPeak = -41, dutyPercent = 97, burstCount = 3, burstMeanMs = 480,
                    burstPeriodMs = 0, windowMs = 1500
                )
            ),
            parsed
        )
    }

    @Test
    fun `sub-ghz activity fields are unsigned where the wire is`() {
        val payload = le({
            put(10)
            putInt(0xFFFFFFFF.toInt())
            put(-128)
            put(127)
            put(0xFF.toByte()) // duty above 100 is capped
            putShort(0xFFFF.toShort())
            putShort(0xFFFF.toShort())
            putShort(0xFFFF.toShort())
            putShort(0xFFFF.toShort())
        }, 16)
        val a = (FlipperProtocol.parseMessage(message(0x47, payload)) as FlipperMessage.SubGhzActivity).activity
        assertEquals(0xFFFFFFFFL, a.frequencyHz)
        assertEquals(-128, a.rssiAvg)
        assertEquals(127, a.rssiPeak)
        assertEquals(100, a.dutyPercent)
        assertEquals(65535, a.burstCount)
        assertEquals(65535, a.windowMs)
    }

    @Test
    fun `truncated sub-ghz activity is an error, not a crash`() {
        for (length in 0 until 16) {
            assertParseError(FlipperProtocol.parseMessage(message(0x47, activityPayload.copyOf(length))))
        }
    }

    // ---- 0x48 nRF24 device ----

    private val nrf24Payload = le({
        put(byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55))
        put(5)
        put(74)
        putShort(300)
        put(1)
        put(1)
    }, 11)

    @Test
    fun `nrf24 device is parsed`() {
        val device = (FlipperProtocol.parseMessage(message(0x48, nrf24Payload)) as FlipperMessage.Nrf24Device).device
        assertEquals("11:22:33:44:55", device.addressString)
        assertEquals(5, device.addressLength)
        assertEquals(74, device.channel)
        assertEquals(300, device.packetCount)
        assertEquals(Nrf24DeviceType.LOGITECH_UNIFYING, device.deviceType)
        assertTrue(device.unencryptedKeystrokes)
    }

    @Test
    fun `nrf24 address length is bounded and short addresses are cut`() {
        val short = nrf24Payload.copyOf().also { it[5] = 3 }
        val three = (FlipperProtocol.parseMessage(message(0x48, short)) as FlipperMessage.Nrf24Device).device
        assertEquals("11:22:33", three.addressString)

        val bogus = nrf24Payload.copyOf().also { it[5] = 0xFF.toByte(); it[9] = 0x7F; it[10] = 0 }
        val device = (FlipperProtocol.parseMessage(message(0x48, bogus)) as FlipperMessage.Nrf24Device).device
        assertEquals(5, device.addressLength)
        assertEquals(5, device.address.size)
        assertEquals(Nrf24DeviceType.UNKNOWN, device.deviceType)
        assertFalse(device.unencryptedKeystrokes)
    }

    @Test
    fun `truncated nrf24 device is an error`() {
        for (length in 0 until 11) {
            assertParseError(FlipperProtocol.parseMessage(message(0x48, nrf24Payload.copyOf(length))))
        }
    }

    // ---- 0x45 loop measurement ----

    private val loopPayload = le({
        putInt(87_500)
        putInt(43_750)
        putShort(500)
        put(1)
    }, 11)

    @Test
    fun `loop measurement is parsed`() {
        assertEquals(
            FlipperMessage.LoopMeasurement(FlipperLoopMeasurement(87_500L, 43_750L, 500, stable = true)),
            FlipperProtocol.parseMessage(message(0x45, loopPayload))
        )
        val unstable = loopPayload.copyOf().also { it[10] = 0 }
        val parsed = FlipperProtocol.parseMessage(message(0x45, unstable)) as FlipperMessage.LoopMeasurement
        assertFalse(parsed.measurement.stable)
    }

    @Test
    fun `truncated loop measurement is an error`() {
        for (length in 0 until 11) {
            assertParseError(FlipperProtocol.parseMessage(message(0x45, loopPayload.copyOf(length))))
        }
    }

    // ---- 0x46 passive status ----

    @Test
    fun `passive status is parsed for every status code`() {
        val expected = listOf(
            PassiveStatusCode.LISTENING, PassiveStatusCode.STOPPED,
            PassiveStatusCode.FREQUENCY_NOT_SUPPORTED, PassiveStatusCode.HARDWARE_MISSING,
            PassiveStatusCode.BUSY, PassiveStatusCode.NOT_IMPLEMENTED, PassiveStatusCode.INVALID_REQUEST
        )
        expected.forEachIndexed { code, status ->
            val parsed = FlipperProtocol.parseMessage(message(0x46, byteArrayOf(0x20, 2, code.toByte())))
            assertEquals(
                FlipperMessage.PassiveStatus(FlipperPassiveStatus(0x20, SubGhzProbeType.LOJACK, status, code)),
                parsed
            )
        }
    }

    @Test
    fun `an unknown status code is kept as unknown with its raw value`() {
        val parsed = FlipperProtocol.parseMessage(message(0x46, byteArrayOf(0x26, 0, 0x63)))
        val status = (parsed as FlipperMessage.PassiveStatus).status
        assertEquals(PassiveStatusCode.UNKNOWN, status.status)
        assertEquals(0x63, status.rawStatus)
        assertEquals(0x26, status.configMessageType)
    }

    @Test
    fun `stop status carries probe type 0xFF unsigned`() {
        val parsed = FlipperProtocol.parseMessage(message(0x46, byteArrayOf(0x20, 0xFF.toByte(), 1)))
        assertEquals(SubGhzProbeType.STOP, (parsed as FlipperMessage.PassiveStatus).status.probeType)
    }

    @Test
    fun `truncated passive status is an error`() {
        for (length in 0 until 3) {
            assertParseError(FlipperProtocol.parseMessage(message(0x46, ByteArray(length))))
        }
    }

    // ---- framing ----

    @Test
    fun `a frame shorter than its declared length is incomplete, not parsed`() {
        // Header says 16 bytes, only 10 arrived
        val partial = message(0x47, activityPayload.copyOf(10), declaredLength = 16)
        assertNull(FlipperProtocol.parseMessage(partial))
    }

    @Test
    fun `bytes after the declared payload are not read`() {
        // Declared 2 bytes of status; the third byte belongs to the next frame
        val frame = message(0x46, byteArrayOf(0x20, 0, 0), declaredLength = 2)
        assertParseError(FlipperProtocol.parseMessage(frame))
    }
}
