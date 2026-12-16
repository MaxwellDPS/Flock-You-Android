package com.flockyou.scanner.flipper

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class FlipperProbeProtocolTest {
    private fun payload(payload: ByteArray, type: Int): ByteArray =
        byteArrayOf(1, type.toByte(), (payload.size and 0xff).toByte(), (payload.size ushr 8).toByte()) + payload

    private fun le(bytes: ByteArray): ByteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    @Test
    fun `golden LF request and resync IDs`() {
        val frames = FlipperProbeProtocol.createRequestFrames(0x78563412L, FlipperProtocol.createLfProbeRequest(2500))
        assertEquals(1, frames.size)
        assertArrayEquals(
            byteArrayOf(0x01, 0x23, 0x0c, 0x00, 0x12, 0x34, 0x56, 0x78, 0x01, 0x0e, 0x02, 0x00, 0x01, 0x00, 0xc4.toByte(), 0x09),
            frames.single()
        )
        for (type in intArrayOf(0x23, 0x24, 0x25, 0x43, 0x44)) assertTrue(FlipperProtocol.isKnownMessageType(type))
        for (type in 0x0e..0x18) assertTrue(FlipperProtocol.isKnownMessageType(type))
        assertTrue(FlipperProtocol.isKnownMessageType(0x42))
        // 0x26 and 0x27 are passive listener configs; 0x28 is the first free id after them
        assertFalse(FlipperProtocol.isKnownMessageType(0x28))
    }

    @Test
    fun `golden schema 2 Tire body masks and old peer schema 1 interoperability`() {
        val params = FlipperProbeProtocol.createTireKickerParameters(2500, 500, 1000, 3)
        assertArrayEquals(
            byteArrayOf(0xc4.toByte(), 0x09, 0xf4.toByte(), 0x01, 0xe8.toByte(), 0x03, 3, 0),
            params
        )
        val frame = FlipperProbeProtocol.createRequestFrames(
            0x78563412L, FlipperProtocol.MSG_LF_PROBE_TX, params, FlipperProbeProtocol.SCHEMA_2
        ).single()
        assertArrayEquals(
            byteArrayOf(
                0x01, 0x23, 0x12, 0x00, 0x12, 0x34, 0x56, 0x78, 0x02, 0x0e, 0x08, 0x00,
                0x01, 0x00, 0xc4.toByte(), 0x09, 0xf4.toByte(), 0x01, 0xe8.toByte(), 0x03, 3, 0
            ), frame
        )
        val legacy = FlipperProbeProtocol.createRequestFrames(
            0x78563412L, FlipperProtocol.createLfProbeRequest(2500), FlipperProbeProtocol.SCHEMA
        ).single()
        assertEquals(1, legacy[8].toInt())
        assertFailsWith<IllegalArgumentException> {
            FlipperProbeProtocol.createRequestFrames(1, 0x0f, ByteArray(5), FlipperProbeProtocol.SCHEMA_2)
        }
        assertFailsWith<IllegalArgumentException> { FlipperProbeProtocol.createTireKickerParameters(2500, 500, 1000, 4) }
        assertFailsWith<IllegalArgumentException> { FlipperProbeProtocol.createTireKickerParameters(3001, 1000, 1500, 3) }
        // Exact 8000 ms budget is valid; 8001 ms above is refused rather than clamped.
        assertEquals(8, FlipperProbeProtocol.createTireKickerParameters(3000, 1000, 1500, 3).size)
        assertEquals(2, FlipperProbeProtocol.createTireKickerParameters(100, 0, 0, 2)[6].toInt())
    }

    @Test
    fun `chunking is bounded ordered and exact`() {
        val params = ByteArray(2048) { (it % 251).toByte() }
        val frames = FlipperProbeProtocol.createRequestFrames(7, FlipperProtocol.MSG_SUBGHZ_REPLAY_TX, params)
        assertEquals(5, frames.size)
        assertTrue(frames.all { it.size <= 504 })
        assertEquals(490, frames[0].size - 14)
        var index = 1
        var offset = 490
        while (index < frames.size) {
            val b = le(frames[index])
            assertEquals(1, b.u8())
            assertEquals(0x24, b.u8())
            assertEquals(6 + frames[index].size - 10, b.u16())
            assertEquals(7L, b.u32())
            assertEquals(index, b.u16())
            val fragment = b.readBytes(b.remaining())
            assertTrue(fragment.isNotEmpty())
            assertArrayEquals(params.copyOfRange(offset, offset + fragment.size), fragment)
            offset += fragment.size
            index++
        }
        assertEquals(params.size, offset)
    }

    @Test
    fun `zero params and invalid bounds do not allocate oversized frames`() {
        assertEquals(1, FlipperProbeProtocol.createRequestFrames(1, 0x10, byteArrayOf()).size)
        assertFailsWith<IllegalArgumentException> { FlipperProbeProtocol.createRequestFrames(1, 0x0e, byteArrayOf()) }
        assertFailsWith<IllegalArgumentException> { FlipperProbeProtocol.createRequestFrames(0, 0x10, byteArrayOf()) }
        assertFailsWith<IllegalArgumentException> { FlipperProbeProtocol.createRequestFrames(1, 0x0d, byteArrayOf()) }
        assertFailsWith<IllegalArgumentException> { FlipperProbeProtocol.createRequestFrames(1, 0x0e, ByteArray(2049)) }
        assertFailsWith<IllegalArgumentException> { FlipperProbeProtocol.createCancel(0) }
    }

    @Test
    fun `result parses every code and rejects trailing data unknown code and bad lengths`() {
        for (code in FlipperProbeResultCode.entries) {
            val body = le(ByteArray(14))
                .putInt(0x12345678).put(1).put(0x0e).put(code.wireValue.toByte()).put(5)
                .putInt(0x01020304).put(1).put('x'.code.toByte()).array()
            val parsed = FlipperProtocol.parseMessage(payload(body, FlipperProtocol.MSG_PROBE_RESULT))
            assertTrue(parsed is FlipperMessage.ProbeResult)
            val result = (parsed as FlipperMessage.ProbeResult).result
            assertEquals(0x12345678L, result.opId)
            assertEquals(code, result.result)
            assertEquals(5, result.errorCode)
            assertEquals(0x01020304L, result.firmwareUptimeMs)
            assertEquals("x", result.detail)
            assertTrue(code !in listOf(FlipperProbeResultCode.ACCEPTED) && result.result.terminal || code == FlipperProbeResultCode.ACCEPTED)
        }
        val valid = ByteArray(13).also {
            le(it).putInt(1).put(1).put(0x0e).put(1).put(0).putInt(1).put(0)
        }
        assertTrue(FlipperProtocol.parseMessage(payload(valid, 0x43)) is FlipperMessage.ProbeResult)
        assertTrue(FlipperProtocol.parseMessage(payload(valid + 1, 0x43)) is FlipperMessage.Error)
        assertTrue(FlipperProtocol.parseMessage(payload(valid.copyOf(12), 0x43)) is FlipperMessage.Error)
        valid[6] = 99
        assertTrue(FlipperProtocol.parseMessage(payload(valid, 0x43)) is FlipperMessage.Error)
    }

    @Test
    fun `wifi observation preserves frame control and exact SSID`() {
        val data = le(ByteArray(24))
            .putShort(0x0050).put((-55).toByte()).put(6)
            .put(byteArrayOf(1, 2, 3, 4, 5, 6)).put(byteArrayOf(7, 8, 9, 10, 11, 12))
            .put(byteArrayOf(13, 14, 15, 16, 17, 18)).put(1).put('A'.code.toByte()).array()
        val observation = observation(data, 1)
        val wifi = observation.data as FlipperProbeObservationData.WifiManagement
        assertEquals(0x0050, wifi.frameControl)
        assertEquals(-55, wifi.rssi)
        assertEquals("01:02:03:04:05:06", wifi.source)
        assertEquals("0D:0E:0F:10:11:12", wifi.bssid)
        assertEquals("A", wifi.ssid)
        assertTrue((FlipperProtocol.parseMessage(payload(observationPayload(data.copyOf(23), 1), 0x44)) as FlipperMessage.Error).code < 0)
    }

    @Test
    fun `ble and unknown observations retain bounded raw data`() {
        val data = le(ByteArray(15))
            .put(byteArrayOf(1, 2, 3, 4, 5, 6)).put(1).put((-60).toByte()).put(1).put('N'.code.toByte())
            .putShort(0x004c).put(2).put(0xaa.toByte()).put(0xbb.toByte()).array()
        val ble = observation(data, 2).data as FlipperProbeObservationData.BleScanResponse
        assertEquals(0x004c, ble.manufacturerId)
        assertArrayEquals(byteArrayOf(0xaa.toByte(), 0xbb.toByte()), ble.manufacturerData)
        val unknown = observation(byteArrayOf(9, 8, 7), 250).data as FlipperProbeObservationData.Unknown
        assertArrayEquals(byteArrayOf(9, 8, 7), unknown.bytes)
    }

    @Test
    fun `RF output and TPMS windows have exact bodies and schema 2 is preserved`() {
        val outputData = le(ByteArray(8)).put(1).putInt(125000).putShort(2500).put(0).array()
        val outputPayload = le(ByteArray(14 + outputData.size))
            .putInt(7).put(2).put(0x0e).put(4).put(1).putInt(99)
            .putShort(outputData.size.toShort()).put(outputData).array()
        val outputMessage = FlipperProtocol.parseMessage(payload(outputPayload, 0x44))
        val output = (outputMessage as FlipperMessage.ProbeObservation).observation
        assertEquals(2, output.schema)
        val outputBody = output.data as FlipperProbeObservationData.RfOutput
        assertTrue(outputBody.isStart)
        assertEquals(125000L, outputBody.frequency)
        assertEquals(2500, outputBody.plannedDurationMs)
        assertArrayEquals(outputData, output.rawData)
        for (bad in listOf(outputData.copyOf(7), outputData + 0)) {
            val body = le(ByteArray(14 + bad.size)).putInt(7).put(2).put(0x0e).put(4).put(1)
                .putInt(99).putShort(bad.size.toShort()).put(bad).array()
            assertTrue(FlipperProtocol.parseMessage(payload(body, 0x44)) is FlipperMessage.Error)
        }

        val windowData = le(ByteArray(11)).put(1).put(4).putInt(315000000).putShort(500)
            .put(0).putShort(3).array()
        val window = observation(windowData, 5)
        val body = window.data as FlipperProbeObservationData.TpmsListenWindow
        assertEquals(FlipperProbeObservationData.TpmsListenWindow.PHASE_PRE, body.phase)
        assertEquals(FlipperProbeObservationData.TpmsListenWindow.NO_TPMS_DECODER, body.windowStatus)
        assertEquals(315000000L, body.frequency)
        assertEquals(3, body.presetMask)
        val trailing = le(ByteArray(26)).putInt(1).put(1).put(0x10).put(5).put(3).putInt(123)
            .putShort(12).put(windowData + 0).array()
        assertTrue(FlipperProtocol.parseMessage(payload(trailing, 0x44)) is FlipperMessage.Error)
        assertTrue(FlipperProtocol.parseMessage(payload(outputPayload.copyOf(10), 0x44)) is FlipperMessage.Error)
    }

    @Test
    fun `status accepts legacy 42 and future suffix and rejects partial tails`() {
        val legacy = statusBytes(23)
        val old = FlipperProtocol.parseMessage(payload(legacy, 0x06)) as FlipperMessage.StatusResponse
        assertFalse(old.status.hasProbeStatusTail)
        assertEquals(0, old.status.probeSchemaVersion)
        assertFalse(old.status.probesArmed)
        val current = statusBytes(42).also {
            it[23] = 1
            le(it).apply {
                position(24)
                putLong(0x3ff)
                put(2)
                putInt(0x1234)
                put(1)
                putInt(0x4567)
            }
        }
        val parsed = FlipperProtocol.parseMessage(payload(current, 0x06)) as FlipperMessage.StatusResponse
        assertTrue(parsed.status.hasProbeStatusTail)
        assertEquals(1, parsed.status.probeSchemaVersion)
        assertEquals(0x3ffUL, parsed.status.implementedProbes)
        assertEquals(2, parsed.status.externalProtocolVersion)
        assertEquals(0x1234U, parsed.status.externalCapabilities)
        assertTrue(parsed.status.probesArmed)
        assertEquals(0x4567L, parsed.status.armRemainingMs)
        val future = parsedFuture(payload(current + byteArrayOf(99, 98), 0x06))
        assertEquals(0x3ffUL, future.status.implementedProbes)
        for (length in listOf(0, 22, 24, 41)) {
            assertTrue("length $length", FlipperProtocol.parseMessage(payload(statusBytes(length), 0x06)) is FlipperMessage.Error)
        }
    }

    private fun parsedFuture(frame: ByteArray): FlipperMessage.StatusResponse =
        FlipperProtocol.parseMessage(frame) as FlipperMessage.StatusResponse

    private fun statusBytes(length: Int): ByteArray = ByteArray(length) { index ->
        when (index) {
            0 -> 1
            1 -> 0
            6 -> 85
            else -> (index % 31).toByte()
        }
    }

    private fun observationPayload(data: ByteArray, typeOverride: Int? = null): ByteArray {
        val b = le(ByteArray(14 + data.size))
        b.putInt(1).put(1).put(0x10).put((typeOverride ?: 1).toByte()).put(3).putInt(123).putShort(data.size.toShort()).put(data)
        return b.array()
    }

    private fun observation(data: ByteArray, type: Int): FlipperProbeObservation {
        val message = FlipperProtocol.parseMessage(payload(observationPayload(data, type), 0x44))
        assertTrue(message.toString(), message is FlipperMessage.ProbeObservation)
        return (message as FlipperMessage.ProbeObservation).observation
    }

    private inline fun <reified T : Throwable> assertFailsWith(crossinline block: () -> Unit): T =
        org.junit.Assert.assertThrows(T::class.java) { block() }
}
