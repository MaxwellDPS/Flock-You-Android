package com.flockyou.scanner.monitor

import com.flockyou.scanner.monitor.MonitorTestFrames as F
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

class MonitorDaemonProtocolTest {

    private fun protocol(reply: ByteArray, sent: ByteArrayOutputStream = ByteArrayOutputStream()) =
        MonitorDaemonProtocol(ByteArrayInputStream(reply), sent)

    @Test
    fun `handshake, start and the capture share one stream`() {
        val frame = F.radiotap() + F.beacon("AA:BB:CC:00:00:01", "Net")
        val reply = "OK 1 iface=radiotap0 bands=2g,5g inject=0 future=x\n".toByteArray() +
            "OK\n".toByteArray() + F.pcap(listOf(frame))
        val sent = ByteArrayOutputStream()
        val p = protocol(reply, sent)

        val info = p.hello()
        assertEquals("radiotap0", info.interfaceName)
        assertEquals(setOf("2g", "5g"), info.bands)
        assertFalse(info.canInject)

        val reader = p.start(MonitorCaptureRequest(listOf(2412, 2437, 99), dwellMs = 10, snapLength = 100_000))
        // The line reader must not have consumed any pcap bytes
        assertEquals(frame.size, reader.next()!!.data.size)
        // Out-of-range values are clamped to what the contract allows
        assertEquals(
            "HELLO 1\nSTART channels=2412,2437 dwell_ms=50 snaplen=4096\n",
            sent.toString("US-ASCII")
        )
    }

    @Test
    fun `daemon errors carry their code`() {
        val e = assertThrows(MonitorDaemonException::class.java) {
            protocol("ERR unsupported no monitor iovar\n".toByteArray()).hello()
        }
        assertEquals("unsupported", e.code)
        assertEquals("no monitor iovar", e.detail)
    }

    @Test
    fun `other protocol versions, garbage and a closed stream are refused`() {
        val version = assertThrows(MonitorDaemonException::class.java) { protocol("OK 2\n".toByteArray()).hello() }
        assertEquals(MonitorDaemonException.CODE_VERSION, version.code)
        assertThrows(IOException::class.java) { protocol("HTTP/1.1 200\n".toByteArray()).hello() }
        assertThrows(IOException::class.java) { protocol(ByteArray(0)).hello() }
        assertThrows(IOException::class.java) { protocol(ByteArray(4096) { 'A'.code.toByte() }).hello() }
        assertTrue(true)
    }
}
