package com.flockyou.scanner.flipper

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Parser bounds and request limits of [FlipperProtocol] (audit 69/70/197). */
class FlipperProtocolBoundsTest {

    private fun message(type: Int, payload: ByteArray, declaredLength: Int = payload.size): ByteArray {
        val header = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            .put(FlipperProtocol.VERSION.toByte()).put(type.toByte())
            .putShort(declaredLength.toShort()).array()
        return header + payload
    }

    @Test
    fun `payload larger than firmware limit is rejected`() {
        val oversized = message(FlipperProtocol.MSG_HEARTBEAT, ByteArray(0), declaredLength = 501)
        assertEquals(-1, FlipperProtocol.getExpectedMessageSize(oversized))
        assertTrue(FlipperProtocol.parseMessage(oversized + ByteArray(501)) is FlipperMessage.Error)
        val max = message(FlipperProtocol.MSG_HEARTBEAT, ByteArray(500))
        assertEquals(504, FlipperProtocol.getExpectedMessageSize(max))
    }

    @Test
    fun `incomplete message returns null`() {
        val msg = message(FlipperProtocol.MSG_ERROR, byteArrayOf(1, 'a'.code.toByte()), declaredLength = 10)
        assertNull(FlipperProtocol.parseMessage(msg))
    }

    @Test
    fun `error text does not read past its payload into the next message`() {
        val first = message(FlipperProtocol.MSG_ERROR, byteArrayOf(6) + "bad".toByteArray())
        val next = message(FlipperProtocol.MSG_ERROR, byteArrayOf(2) + "NEXT".toByteArray())
        val parsed = FlipperProtocol.parseMessage(first + next) as FlipperMessage.Error
        assertEquals(6, parsed.code)
        assertEquals("bad", parsed.message)
    }

    @Test
    fun `nfc count larger than payload yields only the records present`() {
        val payload = ByteBuffer.allocate(5 + 31).order(ByteOrder.LITTLE_ENDIAN)
        payload.putInt(1)
        payload.put(8) // declares 8 records, carries 1
        payload.put(ByteArray(31))
        val trailing = ByteArray(200) { 0x55 } // bytes of a following message
        val parsed = FlipperProtocol.parseMessage(
            message(FlipperProtocol.MSG_NFC_SCAN_RESULT, payload.array()) + trailing
        ) as FlipperMessage.NfcScanResult
        assertEquals(1, parsed.result.detections.size)
    }

    @Test
    fun `subghz and ir counts are bounded by payload length`() {
        val sub = ByteBuffer.allocate(13 + 29).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(1).putInt(300_000_000).putInt(928_000_000).put(16).put(ByteArray(29)).array()
        val subParsed = FlipperProtocol.parseMessage(
            message(FlipperProtocol.MSG_SUBGHZ_SCAN_RESULT, sub) + ByteArray(300) { 0x11 }
        ) as FlipperMessage.SubGhzScanResult
        assertEquals(1, subParsed.result.detections.size)

        val ir = ByteBuffer.allocate(5 + 31 * 2).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(1).put(16).put(ByteArray(62)).array()
        val irParsed = FlipperProtocol.parseMessage(
            message(FlipperProtocol.MSG_IR_SCAN_RESULT, ir) + ByteArray(300) { 0x22 }
        ) as FlipperMessage.IrScanResult
        assertEquals(2, irParsed.result.detections.size)
    }

    @Test
    fun `truncated status response is an error, not a read of the next message`() {
        val short = message(FlipperProtocol.MSG_STATUS_RESPONSE, ByteArray(3))
        val parsed = FlipperProtocol.parseMessage(short + ByteArray(40) { 1 })
        assertTrue(parsed is FlipperMessage.Error)
    }

    @Test
    fun `wifi probe ssid is cut to 32 bytes on a code point boundary`() {
        val ssid = "a".repeat(31) + "é" + "b" // 31 + 2 + 1 bytes
        val req = FlipperProtocol.createWifiProbeRequest(ssid)
        val len = req[4].toInt()
        assertEquals(31, len) // the 2-byte character does not fit and is not split
        assertEquals(4 + 1 + len, req.size)
        assertArrayEquals("a".repeat(31).toByteArray(), req.copyOfRange(5, req.size))

        val emoji = "😀".repeat(10) // 4 bytes each
        assertEquals(32, FlipperProtocol.truncateUtf8(emoji, 32).size)
        assertEquals(28, FlipperProtocol.truncateUtf8(emoji, 31).size)
    }

    @Test
    fun `replay repeats are capped at the firmware limit`() {
        val req = FlipperProtocol.createSubGhzReplayRequest(433_920_000L, ByteArray(4), repeatCount = 50)
        assertEquals(FlipperProtocol.MAX_SUBGHZ_REPLAY_REPEATS, req[4 + 6].toInt())
    }

    @Test
    fun `ir strobe stays inside what the firmware accepts`() {
        // Firmware (handlers/probes/ir/strobe.c) rejects duty 0 and more than 5000 ms
        val req = FlipperProtocol.createIrStrobeRequest(14, durationMs = 10_000, dutyCycle = 0)
        assertEquals(4 + 5, req.size)
        assertEquals(1, req[4 + 2].toInt())
        val duration = (req[4 + 3].toInt() and 0xFF) or ((req[4 + 4].toInt() and 0xFF) shl 8)
        assertEquals(FlipperProtocol.MAX_PROBE_AIRTIME_MS, duration)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `wiegand formats other than 26 bit are rejected`() {
        FlipperProtocol.createWiegandReplayRequest(1, 2, bitLength = 34)
    }

    @Test
    fun `wiegand 26 bit keeps wire layout`() {
        val req = FlipperProtocol.createWiegandReplayRequest(12, 3456)
        assertEquals(4 + 9, req.size)
        assertEquals(26, req[12].toInt())
    }

    @Test
    fun `not armed error is described as an instruction`() {
        val err = FlipperMessage.Error(6, "Active probes not armed")
        assertTrue(FlipperProtocol.isProbesNotArmedError(err))
        assertEquals(FlipperProtocol.PROBES_NOT_ARMED_MESSAGE, FlipperProtocol.describeError(err))
        val other = FlipperMessage.Error(3, "Hardware failure")
        assertEquals("Flipper error 3: Hardware failure", FlipperProtocol.describeError(other))
    }
}
