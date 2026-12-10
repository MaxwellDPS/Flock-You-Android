package com.flockyou.scanner.esp

import java.io.IOException

/**
 * A byte pipe to one board. Implemented over USB serial ([EspUsbTransport]) and by a fake
 * in tests.
 */
interface EspTransport {
    /** Reads up to the buffer size; returns 0 when nothing arrived within [timeoutMs]. */
    @Throws(IOException::class)
    fun read(buffer: ByteArray, timeoutMs: Int): Int

    @Throws(IOException::class)
    fun write(data: ByteArray)

    fun close()
}

/** Receives what a board captured. Called on the session's reader thread. */
interface EspRecordListener {
    fun onWifiFrame(frame: EspWifiFrame) {}
    fun onBleAdvert(advert: EspBleAdvert) {}
    fun onIeee154Frame(frame: EspIeee154Frame) {}
    fun onSubGhzLevel(level: EspSubGhzLevel) {}
    fun onNrf24Energy(energy: EspNrf24Energy) {}
    fun onStats(stats: EspStats) {}
    fun onLog(text: String) {}
}

/** How a session with a board ended. */
sealed class EspSessionEnd {
    /** Nothing on this port answered HELLO: some other USB serial device. */
    object NotASniffer : EspSessionEnd()
    /** A sniffer, but one this app must not or cannot use. */
    data class Rejected(val reason: String) : EspSessionEnd()
    /** The board refused the capture configuration. */
    data class Refused(val status: Int, val detail: String) : EspSessionEnd()
    /** The board went quiet although it should be sending statistics every second. */
    object Stalled : EspSessionEnd()
    /** Cable pulled or the port failed. */
    data class Disconnected(val detail: String?) : EspSessionEnd()
    /** The app asked for the stop. */
    object Stopped : EspSessionEnd()
}

/**
 * One connection to one board: handshake, capture configuration, keep-alive, and decoding of
 * the record stream. Blocking; the caller runs it on an I/O thread. Pure Kotlin over
 * [EspTransport], unit tested with a scripted transport.
 *
 * The session only ever sends HELLO, START, STOP and PING. None of them makes the board
 * transmit, and a board that reports it can transmit is rejected.
 */
class EspSnifferSession(
    private val transport: EspTransport,
    private val listener: EspRecordListener,
    private val clock: () -> Long = System::currentTimeMillis
) {
    companion object {
        /** A board that was just plugged in may still be booting; HELLO is repeated meanwhile. */
        const val HELLO_TIMEOUT_MS = 6_000L
        const val HELLO_INTERVAL_MS = 750L
        const val ACK_TIMEOUT_MS = 3_000L
        /** The board stops by itself after 15 s without a packet from the host. */
        const val PING_INTERVAL_MS = 5_000L
        /** While capturing, STATS arrive every second. */
        const val STALL_TIMEOUT_MS = 10_000L
        private const val READ_TIMEOUT_MS = 200
    }

    private val decoder = EspPacketDecoder()
    private val buffer = ByteArray(4096)

    var info: EspBoardInfo? = null
        private set
    var recordsReceived: Long = 0
        private set
    @Volatile var lastStats: EspStats? = null
        private set
    val rejectedPackets: Long get() = decoder.rejected

    /**
     * Asks the port whether a sniffer is on it. Returns the board's description, or the
     * reason there is no usable board.
     */
    @Throws(IOException::class)
    fun handshake(isActive: () -> Boolean): EspSessionEnd? {
        val deadline = clock() + HELLO_TIMEOUT_MS
        var nextHello = 0L
        var found: EspBoardInfo? = null
        var refusedVersion = false
        while (found == null && !refusedVersion) {
            val now = clock()
            if (!isActive()) return EspSessionEnd.Stopped
            if (now >= deadline) return EspSessionEnd.NotASniffer
            if (now >= nextHello) {
                transport.write(EspFraming.encode(EspProtocol.HELLO, EspProtocol.helloPayload()))
                nextHello = now + HELLO_INTERVAL_MS
            }
            pump { packet ->
                when (packet.type) {
                    EspProtocol.HELLO_RSP -> EspBoardInfo.parse(packet.payload)?.let { found = it }
                    EspProtocol.ACK -> EspAck.parse(packet.payload)?.let {
                        if (it.answeredType == EspProtocol.HELLO && it.status != EspProtocol.ACK_OK) refusedVersion = true
                    }
                }
            }
        }
        val board = found ?: return EspSessionEnd.Rejected("The board's firmware does not speak protocol version ${EspProtocol.VERSION}")
        if (board.protocol != EspProtocol.VERSION) {
            return EspSessionEnd.Rejected("The board's firmware speaks protocol version ${board.protocol}, the app needs ${EspProtocol.VERSION}")
        }
        if (board.transmits) {
            return EspSessionEnd.Rejected("The board's firmware can transmit; only the receive-only firmware is used")
        }
        info = board
        return null
    }

    /**
     * Captures until the transport fails, the board stalls or refuses, or [isActive] turns
     * false. [config] is read on every pass; when it changes the board is reconfigured, and a
     * configuration that captures nothing stops the board but keeps the session open.
     */
    @Throws(IOException::class)
    fun run(isActive: () -> Boolean, config: () -> EspCaptureConfig): EspSessionEnd {
        var applied: EspCaptureConfig? = null
        var awaitingAck = -1
        var ackDeadline = 0L
        var lastSent = clock()
        var lastHeard = clock()
        var refusal: EspSessionEnd? = null

        while (true) {
            val now = clock()
            if (!isActive()) {
                try { transport.write(EspFraming.encode(EspProtocol.STOP)) } catch (_: IOException) {}
                return EspSessionEnd.Stopped
            }
            refusal?.let { return it }

            val wanted = config()
            if (wanted != applied && awaitingAck < 0) {
                awaitingAck = if (wanted.capturesAnything) {
                    transport.write(EspFraming.encode(EspProtocol.START, wanted.toPayload()))
                    EspProtocol.START
                } else {
                    transport.write(EspFraming.encode(EspProtocol.STOP))
                    EspProtocol.STOP
                }
                applied = wanted
                ackDeadline = now + ACK_TIMEOUT_MS
                lastSent = now
                lastHeard = now
            } else if (now - lastSent >= PING_INTERVAL_MS) {
                transport.write(EspFraming.encode(EspProtocol.PING))
                lastSent = now
            }

            if (awaitingAck >= 0 && now >= ackDeadline) return EspSessionEnd.Stalled
            if (applied?.capturesAnything == true && awaitingAck < 0 && now - lastHeard >= STALL_TIMEOUT_MS) {
                return EspSessionEnd.Stalled
            }

            val got = pump { packet ->
                when (packet.type) {
                    EspProtocol.ACK -> {
                        val ack = EspAck.parse(packet.payload) ?: return@pump
                        if (ack.answeredType == awaitingAck) {
                            awaitingAck = -1
                            if (ack.status != EspProtocol.ACK_OK) refusal = EspSessionEnd.Refused(ack.status, ack.detail)
                        }
                    }
                    else -> dispatch(packet)
                }
            }
            if (got) lastHeard = clock()
        }
    }

    private fun dispatch(packet: EspPacket) {
        val p = packet.payload
        when (packet.type) {
            EspProtocol.WIFI_FRAME -> EspWifiFrame.parse(p)?.let { recordsReceived++; listener.onWifiFrame(it) }
            EspProtocol.BLE_ADV -> EspBleAdvert.parse(p)?.let { recordsReceived++; listener.onBleAdvert(it) }
            EspProtocol.IEEE154_FRAME -> EspIeee154Frame.parse(p)?.let { recordsReceived++; listener.onIeee154Frame(it) }
            EspProtocol.SUBGHZ_LEVEL -> EspSubGhzLevel.parse(p)?.let { recordsReceived++; listener.onSubGhzLevel(it) }
            EspProtocol.NRF24_ENERGY -> EspNrf24Energy.parse(p)?.let { recordsReceived++; listener.onNrf24Energy(it) }
            EspProtocol.STATS -> EspStats.parse(p)?.let { lastStats = it; listener.onStats(it) }
            EspProtocol.LOG -> listener.onLog(EspProtocol.ascii(p))
        }
    }

    /** One read; true if at least one valid packet arrived. */
    private inline fun pump(crossinline onPacket: (EspPacket) -> Unit): Boolean {
        val n = transport.read(buffer, READ_TIMEOUT_MS)
        if (n < 0) throw IOException("port closed")
        if (n == 0) return false
        var any = false
        decoder.feed(buffer, n) { any = true; onPacket(it) }
        return any
    }
}
