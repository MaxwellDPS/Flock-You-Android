package com.flockyou.scanner.esp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class EspSnifferSessionTest {

    /** A scripted board: answers what the host writes, and time only passes in read(). */
    private class FakeBoard(
        val hello: String? = "proto=1 fw=1.0.0 chip=esp32c5 bands=2g,5g caps=wifi,ble tx=0",
        val startStatus: Int = EspProtocol.ACK_OK
    ) : EspTransport {
        var now = 0L
        val received = ArrayList<EspPacket>()
        private val pending = ArrayDeque<ByteArray>()
        private val decoder = EspPacketDecoder()
        var capturing = false
        var sendStats = true
        var failReads = false
        /** Firmware 0.1.1+: the PING ACK says "idle" while nothing is captured. */
        var reportsIdle = true
        /** False: START is acknowledged but capture does not come back. */
        var startWorks = true
        private var lastStats = 0L

        fun queue(type: Int, payload: ByteArray = ByteArray(0)) { pending += EspFraming.encode(type, payload) }

        override fun read(buffer: ByteArray, timeoutMs: Int): Int {
            if (failReads) throw IOException("gone")
            if (capturing && sendStats && now - lastStats >= 1000) { lastStats = now; queue(EspProtocol.STATS, ByteArray(30)) }
            val next = pending.removeFirstOrNull()
            if (next == null) { now += timeoutMs; return 0 }
            next.copyInto(buffer)
            now += 1
            return next.size
        }

        override fun write(data: ByteArray) {
            decoder.feed(data, data.size) { packet ->
                received += packet
                when (packet.type) {
                    EspProtocol.HELLO -> if (hello != null) {
                        queue(EspProtocol.HELLO_RSP, hello.toByteArray())
                        queue(EspProtocol.ACK, byteArrayOf(EspProtocol.HELLO.toByte(), 0))
                    }
                    EspProtocol.START -> {
                        capturing = startStatus == EspProtocol.ACK_OK && startWorks
                        queue(EspProtocol.ACK, byteArrayOf(EspProtocol.START.toByte(), startStatus.toByte()))
                    }
                    EspProtocol.STOP -> { capturing = false; queue(EspProtocol.ACK, byteArrayOf(EspProtocol.STOP.toByte(), 0)) }
                    EspProtocol.PING -> queue(
                        EspProtocol.ACK,
                        byteArrayOf(EspProtocol.PING.toByte(), 0) +
                            (if (reportsIdle && !capturing) "idle".toByteArray() else ByteArray(0))
                    )
                }
            }
        }

        override fun close() {}
    }

    private class Recorder : EspRecordListener {
        var wifi = 0; var ble = 0; var stats = 0
        override fun onWifiFrame(frame: EspWifiFrame) { wifi++ }
        override fun onBleAdvert(advert: EspBleAdvert) { ble++ }
        override fun onStats(stats: EspStats) { this.stats++ }
    }

    private fun session(board: FakeBoard, listener: EspRecordListener = Recorder()) =
        EspSnifferSession(board, listener) { board.now }

    @Test
    fun `handshake reads the board description`() {
        val board = FakeBoard()
        val s = session(board)
        assertNull(s.handshake { true })
        assertEquals("esp32c5", s.info!!.chip)
    }

    @Test
    fun `a silent port is not a sniffer, and hello is repeated while waiting`() {
        val board = FakeBoard(hello = null)
        assertEquals(EspSessionEnd.NotASniffer, session(board).handshake { true })
        assertTrue(board.received.count { it.type == EspProtocol.HELLO } >= 3)
        assertTrue(board.now >= EspSnifferSession.HELLO_TIMEOUT_MS)
    }

    @Test
    fun `a transmitting or wrong-version firmware is rejected`() {
        assertTrue(session(FakeBoard(hello = "proto=1 caps=wifi tx=1")).handshake { true } is EspSessionEnd.Rejected)
        assertTrue(session(FakeBoard(hello = "proto=2 caps=wifi tx=0")).handshake { true } is EspSessionEnd.Rejected)
    }

    @Test
    fun `capture delivers records, pings, and stops on request`() {
        val board = FakeBoard()
        val recorder = Recorder()
        val s = session(board, recorder)
        s.handshake { true }
        board.queue(EspProtocol.WIFI_FRAME, ByteArray(40))
        board.queue(EspProtocol.BLE_ADV, ByteArray(24))
        board.queue(EspProtocol.WIFI_FRAME, ByteArray(3)) // too short: ignored
        val end = s.run({ board.now < 20_000 }) { EspCaptureConfig(wifi = true, ble = true) }
        assertEquals(EspSessionEnd.Stopped, end)
        assertEquals(1, recorder.wifi)
        assertEquals(1, recorder.ble)
        assertTrue(recorder.stats >= 15)
        assertEquals(1, board.received.count { it.type == EspProtocol.START })
        assertTrue(board.received.count { it.type == EspProtocol.PING } in 2..5)
        assertEquals(EspProtocol.STOP, board.received.last().type)
        // Nothing but the four host commands is ever written
        assertTrue(board.received.all { it.type in setOf(EspProtocol.HELLO, EspProtocol.START, EspProtocol.STOP, EspProtocol.PING) })
    }

    @Test
    fun `a changed configuration is sent again, and an empty one stops the board`() {
        val board = FakeBoard()
        val s = session(board)
        s.handshake { true }
        val end = s.run({ board.now < 30_000 }) {
            when {
                board.now < 8_000 -> EspCaptureConfig(wifi = true)
                board.now < 16_000 -> EspCaptureConfig(ble = true)
                else -> EspCaptureConfig()
            }
        }
        assertEquals(EspSessionEnd.Stopped, end)
        val starts = board.received.filter { it.type == EspProtocol.START }.map { String(it.payload) }
        assertEquals(2, starts.size)
        assertTrue(starts[0].startsWith("wifi=1"))
        assertEquals("ble=1", starts[1])
        // Idle with nothing to capture is not a stall
        assertTrue(board.received.count { it.type == EspProtocol.STOP } >= 1)
    }

    @Test
    fun `a refused configuration ends the session with the status`() {
        val board = FakeBoard(startStatus = EspProtocol.ACK_UNSUPPORTED)
        val s = session(board)
        s.handshake { true }
        val end = s.run({ true }) { EspCaptureConfig(wifi = true) }
        assertEquals(EspProtocol.ACK_UNSUPPORTED, (end as EspSessionEnd.Refused).status)
    }

    @Test
    fun `a board that goes quiet while capturing is reported as stalled`() {
        val board = FakeBoard()
        val s = session(board)
        s.handshake { true }
        board.sendStats = false
        // Pings are still answered, but statistics have stopped: packets do arrive, so use a
        // board that answers nothing at all after START
        val silent = object : EspTransport by board {
            var started = false
            override fun write(data: ByteArray) { if (!started) board.write(data); if (board.capturing) started = true }
        }
        val quiet = EspSnifferSession(silent, Recorder()) { board.now }
        quiet.handshake { true }
        assertEquals(EspSessionEnd.Stalled, quiet.run({ true }) { EspCaptureConfig(wifi = true) })
    }

    @Test(expected = IOException::class)
    fun `a failing port surfaces as an io error for the caller to retry`() {
        val board = FakeBoard()
        val s = session(board)
        s.handshake { true }
        board.failReads = true
        s.run({ true }) { EspCaptureConfig(wifi = true) }
    }

    @Test
    fun `a board that stops capturing on its own is started again when it reports idle`() {
        val board = FakeBoard()
        val recorder = Recorder()
        val s = session(board, recorder)
        s.handshake { true }
        var dropped = false
        val end = s.run({
            // The board's own host watchdog or a USB reset stops capture; PING is still answered
            if (!dropped && board.now >= 6_000) { dropped = true; board.capturing = false }
            board.now < 40_000
        }) { EspCaptureConfig(wifi = true) }
        assertEquals(EspSessionEnd.Stopped, end)
        assertTrue(s.restarts >= 1)
        assertEquals(2, board.received.count { it.type == EspProtocol.START })
        assertTrue(board.capturing || board.received.last().type == EspProtocol.STOP)
    }

    @Test
    fun `an older board that stops capturing is started again after a few seconds without statistics`() {
        val board = FakeBoard().apply { reportsIdle = false }
        val s = session(board)
        s.handshake { true }
        var dropped = false
        var stoppedAt = 0L
        var restartedAt = 0L
        val end = s.run({
            if (!dropped && board.now >= 6_000) { dropped = true; board.capturing = false; stoppedAt = board.now }
            if (dropped && restartedAt == 0L && board.capturing) restartedAt = board.now
            board.now < 40_000
        }) { EspCaptureConfig(wifi = true) }
        assertEquals(EspSessionEnd.Stopped, end)
        assertEquals(1, s.restarts)
        // Statistics stop at the drop; the restart comes once RESTART_AFTER_MS has passed
        assertTrue(restartedAt - stoppedAt <= EspSnifferSession.RESTART_AFTER_MS + 1_500)
    }

    @Test
    fun `a board whose capture does not come back is reported as stalled although it answers ping`() {
        val board = FakeBoard()
        val s = session(board)
        s.handshake { true }
        var dropped = false
        val end = s.run({
            if (!dropped && board.now >= 6_000) { dropped = true; board.startWorks = false; board.capturing = false }
            board.now < 60_000
        }) { EspCaptureConfig(wifi = true) }
        assertEquals(EspSessionEnd.Stalled, end)
        assertTrue(board.now < 6_000 + EspSnifferSession.STALL_TIMEOUT_MS + 2_000)
    }
}
