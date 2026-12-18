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
        /**
         * While capturing, STATS arrive every second. Only STATS and capture records count:
         * the board keeps answering PING after its capture stopped (host timeout, USB
         * reset), so control traffic does not prove that it is capturing.
         */
        const val STALL_TIMEOUT_MS = 10_000L
        /** Without STATS or records for this long, START is sent once more before giving up. */
        const val RESTART_AFTER_MS = 3_000L
        /** PING ACK detail of a board that is not capturing (firmware 0.1.1 and later). */
        const val PING_DETAIL_IDLE = "idle"
        private const val READ_TIMEOUT_MS = 200
    }

    private val decoder = EspPacketDecoder()
    private val buffer = ByteArray(4096)

    var info: EspBoardInfo? = null
        private set
    var recordsReceived: Long = 0
        private set
    /** WiFi frames received, by band ([EspWifiBand]), and BLE advertisements received. */
    var wifiFrames24: Long = 0
        private set
    var wifiFrames5: Long = 0
        private set
    /** WiFi frames whose frequency is outside both bands, or not known. */
    var wifiFramesOtherBand: Long = 0
        private set
    var bleAdverts: Long = 0
        private set
    @Volatile var lastStats: EspStats? = null
        private set
    val rejectedPackets: Long get() = decoder.rejected
    /** START sent again because the board had stopped capturing on its own. */
    var restarts: Int = 0
        private set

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
        // Last STATS or capture record; ACK and LOG do not count (see STALL_TIMEOUT_MS)
        var lastCapture = clock()
        var restartSent = false
        var boardIdle = false
        var refusal: EspSessionEnd? = null

        while (true) {
            val now = clock()
            if (!isActive()) {
                try { transport.write(EspFraming.encode(EspProtocol.STOP)) } catch (_: IOException) {}
                return EspSessionEnd.Stopped
            }
            refusal?.let { return it }

            val wanted = config()
            val expectCapture = applied?.capturesAnything == true && awaitingAck < 0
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
                lastCapture = now
                restartSent = false
                boardIdle = false
            } else if (expectCapture && (boardIdle || (!restartSent && now - lastCapture >= RESTART_AFTER_MS))) {
                // The board stopped capturing on its own (or says so): start it again
                transport.write(EspFraming.encode(EspProtocol.START, applied!!.toPayload()))
                awaitingAck = EspProtocol.START
                ackDeadline = now + ACK_TIMEOUT_MS
                lastSent = now
                restartSent = true
                boardIdle = false
                restarts++
            } else if (now - lastSent >= PING_INTERVAL_MS) {
                transport.write(EspFraming.encode(EspProtocol.PING))
                lastSent = now
            }

            if (awaitingAck >= 0 && now >= ackDeadline) return EspSessionEnd.Stalled
            if (applied?.capturesAnything == true && awaitingAck < 0 && now - lastCapture >= STALL_TIMEOUT_MS) {
                return EspSessionEnd.Stalled
            }

            pump { packet ->
                when (packet.type) {
                    EspProtocol.ACK -> {
                        val ack = EspAck.parse(packet.payload) ?: return@pump
                        if (ack.answeredType == awaitingAck) {
                            awaitingAck = -1
                            if (ack.status != EspProtocol.ACK_OK) refusal = EspSessionEnd.Refused(ack.status, ack.detail)
                        } else if (ack.answeredType == EspProtocol.PING && ack.detail == PING_DETAIL_IDLE &&
                            applied?.capturesAnything == true
                        ) {
                            boardIdle = true
                        }
                    }
                    EspProtocol.LOG -> dispatch(packet)
                    else -> {
                        if (dispatch(packet)) {
                            lastCapture = clock()
                            restartSent = false
                        }
                    }
                }
            }
        }
    }

    /** Hands the packet to the listener; true if it was a valid STATS or capture record. */
    private fun dispatch(packet: EspPacket): Boolean {
        val p = packet.payload
        return when (packet.type) {
            EspProtocol.WIFI_FRAME -> EspWifiFrame.parse(p)?.let {
                recordsReceived++
                when (EspWifiBand.of(it.frequencyMhz)) {
                    EspWifiBand.GHZ_2_4 -> wifiFrames24++
                    EspWifiBand.GHZ_5 -> wifiFrames5++
                    EspWifiBand.OTHER -> wifiFramesOtherBand++
                }
                listener.onWifiFrame(it)
            }
            EspProtocol.BLE_ADV -> EspBleAdvert.parse(p)?.let { recordsReceived++; bleAdverts++; listener.onBleAdvert(it) }
            EspProtocol.IEEE154_FRAME -> EspIeee154Frame.parse(p)?.let { recordsReceived++; listener.onIeee154Frame(it) }
            EspProtocol.SUBGHZ_LEVEL -> EspSubGhzLevel.parse(p)?.let { recordsReceived++; listener.onSubGhzLevel(it) }
            EspProtocol.NRF24_ENERGY -> EspNrf24Energy.parse(p)?.let { recordsReceived++; listener.onNrf24Energy(it) }
            EspProtocol.STATS -> EspStats.parse(p)?.let { lastStats = it; listener.onStats(it) }
            EspProtocol.LOG -> { listener.onLog(EspProtocol.ascii(p)); null }
            else -> null
        } != null
    }

    /** One read; every valid packet goes to [onPacket]. */
    private inline fun pump(crossinline onPacket: (EspPacket) -> Unit) {
        val n = transport.read(buffer, READ_TIMEOUT_MS)
        if (n < 0) throw IOException("port closed")
        if (n == 0) return
        decoder.feed(buffer, n) { onPacket(it) }
    }
}

/** Band of a WiFi frame from the board, by its channel's centre frequency. */
enum class EspWifiBand {
    GHZ_2_4, GHZ_5, OTHER;

    companion object {
        fun of(frequencyMhz: Int): EspWifiBand = when (frequencyMhz) {
            in 2_400..2_500 -> GHZ_2_4
            // 4.9 GHz (Japan) through channel 177 (5885 MHz, 20 MHz wide)
            in 4_900..5_925 -> GHZ_5
            else -> OTHER // 0 = the board did not say; 6 GHz is not a band these boards capture
        }
    }
}
