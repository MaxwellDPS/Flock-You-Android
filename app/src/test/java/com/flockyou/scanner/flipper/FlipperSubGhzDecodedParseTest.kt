package com.flockyou.scanner.flipper

import com.flockyou.detection.tpms.TpmsFrameParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Wire format of FlockMsgTypeSubGhzDecoded (flipper_app/flock_bridge/protocol/flock_protocol.h). */
class FlipperSubGhzDecodedParseTest {

    private fun message(name: String, text: ByteArray, declaredLength: Int = text.size): ByteArray {
        val payload = ByteBuffer.allocate(27 + text.size).order(ByteOrder.LITTLE_ENDIAN)
        payload.putInt(120)                 // uptime seconds
        payload.putInt(433_920_000)
        payload.put((-71).toByte())
        payload.put(0)                      // protocol id: not in the firmware name table
        payload.put(declaredLength.toByte())
        payload.put(name.toByteArray().copyOf(16))
        payload.put(text)
        val header = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        header.put(FlipperProtocol.VERSION.toByte())
        header.put(FlipperProtocol.MSG_SUBGHZ_DECODED.toByte())
        header.putShort(payload.capacity().toShort())
        return header.array() + payload.array()
    }

    @Test
    fun `parses header and text`() {
        val text = "Schrader GG4\r\nId:0x1A2B3C4D\r\nTemp:21 C Bar:2.3"
        val parsed = FlipperProtocol.parseMessage(message("Schrader GG4", text.toByteArray()))
        assertTrue(parsed is FlipperMessage.SubGhzDecoded)
        val frame = (parsed as FlipperMessage.SubGhzDecoded).frame
        assertEquals(120_000L, frame.timestamp)
        assertEquals(433_920_000L, frame.frequency)
        assertEquals(-71, frame.rssi)
        assertEquals(0, frame.protocolId)
        assertEquals("Schrader GG4", frame.protocolName)
        assertEquals(text, frame.text)

        val reading = TpmsFrameParser.parse(frame.protocolId, frame.protocolName, frame.text)
        assertEquals("1A2B3C4D", reading!!.sensorId)
    }

    @Test
    fun `text length beyond the payload is clamped`() {
        val parsed = FlipperProtocol.parseMessage(message("TPMS", "Id:0x01".toByteArray(), declaredLength = 200))
        assertEquals("Id:0x01", (parsed as FlipperMessage.SubGhzDecoded).frame.text)
    }

    @Test
    fun `empty text and short payload`() {
        val empty = FlipperProtocol.parseMessage(message("TPMS", ByteArray(0)))
        assertEquals("", (empty as FlipperMessage.SubGhzDecoded).frame.text)

        val short = ByteBuffer.allocate(4 + 10).order(ByteOrder.LITTLE_ENDIAN)
        short.put(FlipperProtocol.VERSION.toByte()).put(FlipperProtocol.MSG_SUBGHZ_DECODED.toByte()).putShort(10)
        assertTrue(FlipperProtocol.parseMessage(short.array()) is FlipperMessage.Error)
    }
}
