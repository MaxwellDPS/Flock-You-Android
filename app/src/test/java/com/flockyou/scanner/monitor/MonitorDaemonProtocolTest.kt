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

    // ---- ACTION ----

    private val target = UnicastMac.parse("AA:BB:CC:00:00:01")!!
    private val body = PublicActionFrames.presenceCheckBody()

    @Test
    fun `hello reports whether the daemon has the action command`() {
        assertTrue(protocol("OK 1 iface=wlan0 bands=2g,5g inject=0 action=1\n".toByteArray()).hello().canAction)
        assertFalse(protocol("OK 1 iface=wlan0 bands=2g,5g inject=0 action=0\n".toByteArray()).hello().canAction)
        // An older daemon does not mention it at all
        assertFalse(protocol("OK 1 iface=wlan0 bands=2g,5g inject=0\n".toByteArray()).hello().canAction)
        assertFalse(protocol("OK 1 action=yes\n".toByteArray()).hello().canAction)
    }

    @Test
    fun `action writes one line and reads the acknowledgement`() {
        val sent = ByteArrayOutputStream()
        val reply = protocol("OK acked=1\n".toByteArray(), sent).action(2437, target, body)
        assertEquals(MonitorActionReply.Sent(acked = true), reply)
        assertEquals(
            "ACTION freq=2437 dst=aa:bb:cc:00:00:01 body=040b003b0000006c027f000000\n",
            sent.toString("US-ASCII")
        )
        assertEquals(
            MonitorActionReply.Sent(acked = false),
            protocol("OK acked=0 future=1\n".toByteArray()).action(5180, target, body)
        )
    }

    @Test
    fun `action errors are typed and nothing is repeated`() {
        for (code in listOf("unavailable", "ratelimit", "badarg", "busy", "internal")) {
            val sent = ByteArrayOutputStream()
            val reply = protocol("ERR $code no tx status\n".toByteArray(), sent).action(2412, target, body)
            assertEquals(MonitorActionReply.Refused(code, "no tx status"), reply)
            // Exactly one request line, whatever the answer
            assertEquals(1, sent.toString("US-ASCII").count { it == '\n' })
        }
    }

    @Test
    fun `an unclear action reply is an error, not a result`() {
        assertThrows(IOException::class.java) { protocol("OK\n".toByteArray()).action(2412, target, body) }
        assertThrows(IOException::class.java) { protocol("OK acked=2\n".toByteArray()).action(2412, target, body) }
        assertThrows(IOException::class.java) { protocol("WAT\n".toByteArray()).action(2412, target, body) }
        assertThrows(IOException::class.java) { protocol(ByteArray(0)).action(2412, target, body) }
    }

    @Test
    fun `bad action arguments are refused before anything is written`() {
        val sent = ByteArrayOutputStream()
        val p = protocol("OK acked=1\n".toByteArray(), sent)
        // Not a public action frame (category 127 = vendor specific)
        assertThrows(IllegalArgumentException::class.java) { p.action(2412, target, byteArrayOf(127, 0, 0)) }
        assertThrows(IllegalArgumentException::class.java) { p.action(2412, target, byteArrayOf(4)) }
        assertThrows(IllegalArgumentException::class.java) {
            p.action(2412, target, ByteArray(1025) { 4 })
        }
        assertThrows(IllegalArgumentException::class.java) { p.action(900, target, body) }
        assertEquals(0, sent.size())
    }

    @Test
    fun `stop asks for WiFi back only when told to`() {
        val plain = ByteArrayOutputStream()
        protocol(ByteArray(0), plain).stop()
        assertEquals("STOP\n", plain.toString("US-ASCII"))

        // Starts with STOP, so a daemon that does not know the argument still stops
        val wifiOn = ByteArrayOutputStream()
        protocol(ByteArray(0), wifiOn).stop(wifiOn = true)
        assertEquals("STOP wifi=on\n", wifiOn.toString("US-ASCII"))
    }
}
