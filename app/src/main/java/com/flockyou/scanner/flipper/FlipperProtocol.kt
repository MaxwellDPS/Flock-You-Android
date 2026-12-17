package com.flockyou.scanner.flipper

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Binary protocol for communication with Flipper Zero over BLE Serial or USB CDC.
 *
 * Message Format:
 * [version:1][type:1][payload_length:2][payload:N]
 *
 * All multi-byte values are little-endian.
 */
object FlipperProtocol {
    const val VERSION = 1

    // Message types
    const val MSG_HEARTBEAT = 0x00
    const val MSG_WIFI_SCAN_REQUEST = 0x01
    const val MSG_WIFI_SCAN_RESULT = 0x02
    const val MSG_SUBGHZ_SCAN_REQUEST = 0x03
    const val MSG_SUBGHZ_SCAN_RESULT = 0x04
    const val MSG_STATUS_REQUEST = 0x05
    const val MSG_STATUS_RESPONSE = 0x06
    const val MSG_WIPS_ALERT = 0x07
    const val MSG_BLE_SCAN_REQUEST = 0x08
    const val MSG_BLE_SCAN_RESULT = 0x09
    const val MSG_IR_SCAN_REQUEST = 0x0A
    const val MSG_IR_SCAN_RESULT = 0x0B
    const val MSG_NFC_SCAN_REQUEST = 0x0C
    const val MSG_NFC_SCAN_RESULT = 0x0D

    // Active Probe TX Commands - Public Safety & Fleet
    const val MSG_LF_PROBE_TX = 0x0E          // Tire Kicker - 125kHz TPMS wake
    const val MSG_IR_STROBE_TX = 0x0F         // Opticom Verifier - Traffic preemption
    const val MSG_WIFI_PROBE_TX = 0x10        // Honey-Potter - Fleet SSID probing
    const val MSG_BLE_ACTIVE_SCAN = 0x11      // BlueForce Handshake - Force SCAN_RSP

    // Active Probe TX Commands - Infrastructure
    const val MSG_ZIGBEE_BEACON_TX = 0x12     // Zigbee Knocker - Mesh mapping
    const val MSG_GPIO_PULSE_TX = 0x13        // Ghost Car - Inductive loop spoof

    // Active Probe TX Commands - Physical Access
    const val MSG_SUBGHZ_REPLAY_TX = 0x14     // Sleep Denial - Alarm fatigue
    const val MSG_WIEGAND_REPLAY_TX = 0x15    // Replay Injector - Card bypass
    const val MSG_MAGSPOOF_TX = 0x16          // MagSpoof - Magstripe emulation
    const val MSG_IBUTTON_EMULATE = 0x17      // Master Key - 1-Wire emulation

    // Active Probe TX Commands - Digital
    const val MSG_NRF24_INJECT_TX = 0x18      // MouseJacker - Keystroke injection

    // Passive Scan Configuration
    const val MSG_SUBGHZ_CONFIG = 0x20        // Configure Sub-GHz listener params
    const val MSG_IR_CONFIG = 0x21            // Configure IR listener
    const val MSG_NRF24_CONFIG = 0x22         // Configure NRF24 scanner
    // 0x23-0x25 belong to the probe envelope messages, not to the passive listeners
    const val MSG_GPIO_LOOP_MEASURE = 0x26    // Inductive-loop frequency measurement on/off
    const val MSG_NFCV_CONFIG = 0x27          // ISO 15693 (NFC-V) UID reporting on/off

    // Correlated active-probe envelope (outer VERSION remains 1)
    const val MSG_PROBE_REQUEST = 0x23
    const val MSG_PROBE_CHUNK = 0x24
    const val MSG_PROBE_CANCEL = 0x25

    // Scanner Status/Metadata Messages
    const val MSG_SUBGHZ_SCAN_STATUS = 0x40   // Sub-GHz scanner status/metadata
    const val MSG_SUBGHZ_DECODED = 0x41       // Decoded Sub-GHz frame: decoder name + decoder text
    const val MSG_PROBE_DONE = 0x42           // Active probe completed: payload = probe message type
    const val MSG_PROBE_RESULT = 0x43         // Correlated probe lifecycle/result
    const val MSG_PROBE_OBSERVATION = 0x44   // Correlated optional observation

    // Passive listener results (Flipper -> phone), see FlipperPassiveModels.kt
    // 0x43-0x44 belong to the probe envelope messages
    const val MSG_LOOP_MEASUREMENT = 0x45     // Inductive-loop measurement window
    const val MSG_PASSIVE_STATUS = 0x46       // Reply to every passive config (0x20-0x22, 0x26, 0x27)
    const val MSG_SUBGHZ_ACTIVITY = 0x47      // Activity window of a Sub-GHz listener profile
    const val MSG_NRF24_DEVICE = 0x48         // Device seen by the nRF24 sniffer
    // There is no IR strobe message. Opticom hits arrive as MSG_IR_SCAN_RESULT with protocol name
    // OPTICOM_PROTOCOL_NAME and the strobe rate (Hz x 10) in the command field.

    /** Protocol name of an Opticom strobe hit in an IR scan result. */
    const val OPTICOM_PROTOCOL_NAME = "OPTICOM"

    /** Limits of the loop measurement window (firmware FLOCK_LOOP_WINDOW_*). */
    const val LOOP_WINDOW_MIN_MS = 100
    const val LOOP_WINDOW_MAX_MS = 2000
    const val LOOP_WINDOW_DEFAULT_MS = 500

    const val MSG_ERROR = 0xFF

    private const val HEADER_SIZE = 4

    /** Firmware FLOCK_MAX_PAYLOAD_SIZE (flipper_app/.../flock_protocol.h): larger is never valid. */
    const val MAX_PAYLOAD_SIZE = 500

    /** Firmware limits for the replay probes (handlers/probes/subghz/replay.c, access/wiegand.c). */
    const val MAX_SUBGHZ_REPLAY_REPEATS = 10

    /** Firmware FLOCK_PROBE_MAX_AIRTIME_MS (handlers/probes/probes.h): longest single probe. */
    const val MAX_PROBE_AIRTIME_MS = 5000
    const val WIEGAND_BIT_LENGTH = 26

    /** Maximum SSID length in bytes (802.11). */
    private const val MAX_SSID_BYTES = 32

    // Fixed record sizes of the variable-count results (the wire layout is unchanged)
    private const val SUBGHZ_RESULT_HEADER = 13   // timestamp + freq start + freq end + count
    private const val SUBGHZ_RECORD_SIZE = 29     // freq 4 + rssi 1 + mod 1 + dur 2 + bw 4 + proto 1 + name 16
    // Identity tail of a single-record scan result (flock_protocol.h): version, flags, hash u64 LE
    internal const val SUBGHZ_IDENTITY_TAIL_VERSION = 1
    internal const val SUBGHZ_IDENTITY_TAIL_SIZE = 10
    // Floor tail after the 28-byte scan status: version, frequency u32 LE, floor i8, samples, decodes, preset
    internal const val SUBGHZ_FLOOR_TAIL_VERSION = 1
    internal const val SUBGHZ_FLOOR_TAIL_SIZE = 9
    private const val IR_RESULT_HEADER = 5        // timestamp + count
    private const val IR_RECORD_SIZE = 31         // ts 4 + proto 1 + name 16 + addr 4 + cmd 4 + repeat 1 + signal 1
    private const val NFC_RESULT_HEADER = 5       // timestamp + count
    private const val NFC_RECORD_SIZE = 31        // uid 10 + uidLen 1 + type 1 + sak 1 + atqa 2 + name 16
    private const val MAX_WIFI_NETWORKS = 32
    private const val MAX_SUBGHZ_DETECTIONS = 16
    // FlockSubGhzDecodedHeader: timestamp 4 + freq 4 + rssi 1 + proto 1 + text length 1 + name 16
    private const val SUBGHZ_DECODED_HEADER = 27
    private const val MAX_BLE_DEVICES = 32
    private const val MAX_IR_DETECTIONS = 16
    private const val MAX_NFC_DETECTIONS = 8

    // ========================================================================
    // Request Creation
    // ========================================================================

    fun createHeartbeat(): ByteArray = createHeader(MSG_HEARTBEAT, 0)

    fun createWifiScanRequest(): ByteArray = createHeader(MSG_WIFI_SCAN_REQUEST, 0)

    /**
     * Create a Sub-GHz scan request with frequency range.
     * Frequencies are stored as unsigned 32-bit integers in the protocol.
     * Valid range: 0 to 4,294,967,295 Hz (0 to ~4.3 GHz)
     *
     * @throws IllegalArgumentException if frequency is out of valid range
     */
    fun createSubGhzScanRequest(
        frequencyStart: Long = 300_000_000L,
        frequencyEnd: Long = 928_000_000L
    ): ByteArray {
        // Validate frequency range fits in unsigned 32-bit integer
        val maxFrequency = 0xFFFFFFFFL // 4,294,967,295 Hz
        require(frequencyStart in 0..maxFrequency) {
            "frequencyStart must be between 0 and $maxFrequency Hz, got $frequencyStart"
        }
        require(frequencyEnd in 0..maxFrequency) {
            "frequencyEnd must be between 0 and $maxFrequency Hz, got $frequencyEnd"
        }
        require(frequencyStart <= frequencyEnd) {
            "frequencyStart ($frequencyStart) must be <= frequencyEnd ($frequencyEnd)"
        }

        val payload = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        // Store as unsigned 32-bit by masking with 0xFFFFFFFF
        payload.putInt((frequencyStart and 0xFFFFFFFFL).toInt())
        payload.putInt((frequencyEnd and 0xFFFFFFFFL).toInt())
        return createHeader(MSG_SUBGHZ_SCAN_REQUEST, 8) + payload.array()
    }

    fun createStatusRequest(): ByteArray = createHeader(MSG_STATUS_REQUEST, 0)

    fun createBleScanRequest(): ByteArray = createHeader(MSG_BLE_SCAN_REQUEST, 0)

    fun createIrScanRequest(): ByteArray = createHeader(MSG_IR_SCAN_REQUEST, 0)

    fun createNfcScanRequest(): ByteArray = createHeader(MSG_NFC_SCAN_REQUEST, 0)

    // ========================================================================
    // Active Probe Request Creation
    // ========================================================================

    // --- Public Safety & Fleet ---

    /**
     * Tire Kicker: 125kHz LF burst to wake TPMS sensors on parked vehicles.
     * @param durationMs Duration to hold carrier (100-5000ms, firmware caps at 5s for battery)
     */
    fun createLfProbeRequest(durationMs: Int = 2500): ByteArray {
        val payload = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN)
        payload.putShort(durationMs.coerceIn(100, 5000).toShort())
        return createHeader(MSG_LF_PROBE_TX, 2) + payload.array()
    }

    /**
     * Opticom Verifier: Emit IR strobe to test traffic preemption infrastructure.
     * @param freqHz 14 for High Priority (Emergency), 10 for Low Priority (Transit)
     * @param durationMs Strobe duration (100-5000 ms; the firmware rejects anything else)
     * @param dutyCycle PWM duty cycle 1-100 (the firmware rejects 0)
     */
    fun createIrStrobeRequest(freqHz: Int, durationMs: Int = 5000, dutyCycle: Int = 50): ByteArray {
        val payload = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
        payload.putShort(freqHz.coerceIn(1, 100).toShort())
        payload.put(dutyCycle.coerceIn(1, 100).toByte())
        payload.putShort(durationMs.coerceIn(100, MAX_PROBE_AIRTIME_MS).toShort())
        return createHeader(MSG_IR_STROBE_TX, 5) + payload.array()
    }

    /**
     * Honey-Potter: Send directed Wi-Fi probe requests for fleet SSIDs.
     * Forces hidden MDT networks to decloak.
     * @param targetSsid Target SSID (max 32 chars)
     */
    fun createWifiProbeRequest(targetSsid: String): ByteArray {
        // The 32-byte limit is on the encoded bytes, not characters; cut at a code point
        // boundary so a multi-byte character is never split.
        val ssidBytes = truncateUtf8(targetSsid, MAX_SSID_BYTES)
        val payload = ByteBuffer.allocate(1 + ssidBytes.size).order(ByteOrder.LITTLE_ENDIAN)
        payload.put(ssidBytes.size.toByte())
        payload.put(ssidBytes)
        return createHeader(MSG_WIFI_PROBE_TX, payload.position()) + payload.array()
    }

    /**
     * BlueForce Handshake: Enable active BLE scanning to force SCAN_RSP.
     * Reveals device model/unit ID from body cams and holsters.
     * @param activeMode true to enable active scanning
     */
    fun createBleActiveScanRequest(activeMode: Boolean = true): ByteArray {
        val payload = ByteBuffer.allocate(1).order(ByteOrder.LITTLE_ENDIAN)
        payload.put(if (activeMode) 1.toByte() else 0.toByte())
        return createHeader(MSG_BLE_ACTIVE_SCAN, 1) + payload.array()
    }

    // --- Infrastructure & Utilities ---

    /**
     * Zigbee Knocker: Send Zigbee beacon request to map smart meter mesh.
     * @param channel Zigbee channel (11-26), 0 for channel hop
     */
    fun createZigbeeBeaconRequest(channel: Int = 0): ByteArray {
        val payload = ByteBuffer.allocate(1).order(ByteOrder.LITTLE_ENDIAN)
        payload.put(channel.coerceIn(0, 26).toByte())
        return createHeader(MSG_ZIGBEE_BEACON_TX, 1) + payload.array()
    }

    /**
     * Ghost Car: Pulse GPIO coil at resonant frequency to spoof inductive loop.
     * @param frequencyHz Resonant frequency of target loop (typically 20000-150000 Hz)
     * @param durationMs Pulse duration
     * @param pulseCount Number of pulses to simulate vehicle presence
     */
    fun createGpioLoopPulseRequest(frequencyHz: Int, durationMs: Int = 500, pulseCount: Int = 0): ByteArray {
        val payload = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        payload.putInt(frequencyHz.coerceIn(1000, 200000))
        payload.putShort(durationMs.coerceIn(50, 5000).toShort())
        // 0 = pulse for the whole duration; 1-20 = at most that many pulses
        payload.putShort(pulseCount.coerceIn(0, 20).toShort())
        return createHeader(MSG_GPIO_PULSE_TX, 8) + payload.array()
    }

    // --- Physical Access ---

    /**
     * Sleep Denial: Replay Sub-GHz signal to cause alarm fatigue.
     * @param frequency Target frequency in Hz
     * @param rawData Pulse durations in microseconds as two-byte pairs, HIGH byte first (unlike
     *   the rest of the protocol, which is little-endian); at most 256 bytes are sent
     * @param repeatCount Number of times to replay
     */
    fun createSubGhzReplayRequest(frequency: Long, rawData: ByteArray, repeatCount: Int = 5): ByteArray {
        val dataLen = rawData.size.coerceAtMost(256)
        val payload = ByteBuffer.allocate(7 + dataLen).order(ByteOrder.LITTLE_ENDIAN)
        payload.putInt((frequency and 0xFFFFFFFFL).toInt())
        payload.putShort(dataLen.toShort())
        // Firmware rejects more than 10 repeats
        payload.put(repeatCount.coerceIn(1, MAX_SUBGHZ_REPLAY_REPEATS).toByte())
        payload.put(rawData, 0, dataLen)
        return createHeader(MSG_SUBGHZ_REPLAY_TX, payload.position()) + payload.array()
    }

    /**
     * Replay Injector: Replay captured Wiegand signal to bypass card reader.
     * @param facilityCode Facility code from captured card
     * @param cardNumber Card number from captured card
     * @param bitLength Wiegand format. The firmware only builds 26-bit frames (any other
     *   length would be sent as all zeros), so anything else is rejected here.
     * @throws IllegalArgumentException if [bitLength] is not 26
     */
    fun createWiegandReplayRequest(facilityCode: Int, cardNumber: Int, bitLength: Int = WIEGAND_BIT_LENGTH): ByteArray {
        require(bitLength == WIEGAND_BIT_LENGTH) {
            "Only $WIEGAND_BIT_LENGTH-bit Wiegand is supported by the Flipper firmware, got $bitLength"
        }
        val payload = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
        payload.putInt(facilityCode)
        payload.putInt(cardNumber)
        payload.put(bitLength.toByte())
        return createHeader(MSG_WIEGAND_REPLAY_TX, 9) + payload.array()
    }

    /**
     * MagSpoof: Emulate magstripe via electromagnetic pulses.
     * @param track1 Track 1 data (max 79 chars, alphanumeric)
     * @param track2 Track 2 data (max 40 chars, numeric)
     */
    fun createMagSpoofRequest(track1: String?, track2: String?): ByteArray {
        val t1Bytes = (track1?.take(79) ?: "").toByteArray(Charsets.US_ASCII)
        val t2Bytes = (track2?.take(40) ?: "").toByteArray(Charsets.US_ASCII)
        val payload = ByteBuffer.allocate(2 + t1Bytes.size + t2Bytes.size).order(ByteOrder.LITTLE_ENDIAN)
        payload.put(t1Bytes.size.toByte())
        payload.put(t1Bytes)
        payload.put(t2Bytes.size.toByte())
        payload.put(t2Bytes)
        return createHeader(MSG_MAGSPOOF_TX, payload.position()) + payload.array()
    }

    /**
     * Master Key: Emulate iButton/Dallas 1-Wire key.
     * @param keyId 8-byte key ID (DS1990A format)
     */
    fun createIButtonEmulateRequest(keyId: ByteArray): ByteArray {
        require(keyId.size == 8) { "iButton key ID must be 8 bytes" }
        val payload = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        payload.put(keyId)
        return createHeader(MSG_IBUTTON_EMULATE, 8) + payload.array()
    }

    // --- Digital Peripherals ---

    /**
     * MouseJacker: Inject keystrokes into vulnerable wireless HID dongle.
     * @param address 5-byte NRF24 address of target dongle
     * @param keystrokes HID keycodes to inject
     */
    fun createNrf24InjectRequest(address: ByteArray, keystrokes: ByteArray): ByteArray {
        require(address.size == 5) { "NRF24 address must be 5 bytes" }
        val ksLen = keystrokes.size.coerceAtMost(64)
        val payload = ByteBuffer.allocate(6 + ksLen).order(ByteOrder.LITTLE_ENDIAN)
        payload.put(address)
        payload.put(ksLen.toByte())
        payload.put(keystrokes, 0, ksLen)
        return createHeader(MSG_NRF24_INJECT_TX, payload.position()) + payload.array()
    }

    // ========================================================================
    // Passive Scan Configuration
    // ========================================================================

    /**
     * Select a Sub-GHz listener profile on the Flipper, or stop it. The Flipper answers with
     * a [FlipperMessage.PassiveStatus].
     * @param probeType one of [SubGhzProbeType]; [SubGhzProbeType.STOP] (0xFF) returns the
     *   Flipper to its default hopping
     * @param frequencyHz one frequency to listen on instead of the profile's own list (0 = the
     *   profile's list). Outside the CC1101 bands the Flipper refuses it.
     * @param modulation 0=ASK, 1=FSK, 2=GFSK. Carried for compatibility; the profile decides
     *   the preset.
     * @throws IllegalArgumentException if [probeType] is not a [SubGhzProbeType] value
     */
    fun createSubGhzConfigRequest(probeType: Int, frequencyHz: Long = 0, modulation: Int = 0): ByteArray {
        require(SubGhzProbeType.isValid(probeType)) { "Unknown Sub-GHz probe type $probeType" }
        val payload = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
        payload.put(probeType.toByte())
        payload.putInt((frequencyHz and 0xFFFFFFFFL).toInt())
        payload.put(modulation.coerceIn(0, 10).toByte())
        return createHeader(MSG_SUBGHZ_CONFIG, 6) + payload.array()
    }

    /**
     * Configure IR scanner for specific detection mode.
     * @param detectOpticom true to detect 14/10Hz emergency strobes
     */
    fun createIrConfigRequest(detectOpticom: Boolean = true): ByteArray {
        val payload = ByteBuffer.allocate(1).order(ByteOrder.LITTLE_ENDIAN)
        payload.put(if (detectOpticom) 1.toByte() else 0.toByte())
        return createHeader(MSG_IR_CONFIG, 1) + payload.array()
    }

    /**
     * Configure NRF24 scanner for promiscuous mode.
     * @param promiscuous true to scan all channels for vulnerable devices
     */
    fun createNrf24ConfigRequest(promiscuous: Boolean = true): ByteArray {
        val payload = ByteBuffer.allocate(1).order(ByteOrder.LITTLE_ENDIAN)
        payload.put(if (promiscuous) 1.toByte() else 0.toByte())
        return createHeader(MSG_NRF24_CONFIG, 1) + payload.array()
    }

    /**
     * Inductive Loop: measure the frequency on the Flipper's loop input pin (passive, input
     * only). While enabled the Flipper sends one [FlipperMessage.LoopMeasurement] per window.
     * @param enable false stops the measurement
     * @param windowMs measurement window, limited to 100-2000 ms
     */
    fun createGpioLoopMeasureRequest(enable: Boolean, windowMs: Int = LOOP_WINDOW_DEFAULT_MS): ByteArray {
        val payload = ByteBuffer.allocate(3).order(ByteOrder.LITTLE_ENDIAN)
        payload.put(if (enable) 1.toByte() else 0.toByte())
        payload.putShort(windowMs.coerceIn(LOOP_WINDOW_MIN_MS, LOOP_WINDOW_MAX_MS).toShort())
        return createHeader(MSG_GPIO_LOOP_MEASURE, 3) + payload.array()
    }

    /**
     * Vicinity Tracker: report ISO 15693 (NFC-V) tags with their UID. The NFC scanner polls
     * NFC-V anyway but reports such tags without a UID unless this is enabled.
     */
    fun createNfcVConfigRequest(enable: Boolean): ByteArray {
        val payload = byteArrayOf(if (enable) 1 else 0)
        return createHeader(MSG_NFCV_CONFIG, 1) + payload
    }

    // ========================================================================
    // Response Parsing
    // ========================================================================

    fun parseMessage(data: ByteArray): FlipperMessage? {
        if (data.size < HEADER_SIZE) return null

        val header = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val version = header.get().toInt() and 0xFF
        val type = header.get().toInt() and 0xFF
        val payloadLength = header.short.toInt() and 0xFFFF

        if (version != VERSION) {
            return FlipperMessage.Error(-1, "Protocol version mismatch: expected $VERSION, got $version")
        }

        if (payloadLength > MAX_PAYLOAD_SIZE) {
            return FlipperMessage.Error(-12, "Payload too large: $payloadLength > $MAX_PAYLOAD_SIZE")
        }

        if (data.size < HEADER_SIZE + payloadLength) {
            return null // Incomplete message
        }

        // Parse from a view of exactly this message's payload, so no parser can read past
        // payloadLength into whatever follows it (a field read beyond it underflows instead).
        val buffer = ByteBuffer.wrap(data, HEADER_SIZE, payloadLength).slice().order(ByteOrder.LITTLE_ENDIAN)

        return when (type) {
            MSG_HEARTBEAT -> FlipperMessage.Heartbeat
            MSG_WIFI_SCAN_RESULT -> parseWifiScanResult(buffer, payloadLength)
            MSG_SUBGHZ_SCAN_RESULT -> parseSubGhzScanResult(buffer, payloadLength)
            MSG_SUBGHZ_SCAN_STATUS -> parseSubGhzScanStatus(buffer)
            MSG_SUBGHZ_DECODED -> parseSubGhzDecoded(buffer, payloadLength)
            MSG_STATUS_RESPONSE -> parseStatusResponse(buffer)
            MSG_WIPS_ALERT -> parseWipsAlert(buffer)
            MSG_BLE_SCAN_RESULT -> parseBleScanResult(buffer, payloadLength)
            MSG_IR_SCAN_RESULT -> parseIrScanResult(buffer, payloadLength)
            MSG_NFC_SCAN_RESULT -> parseNfcScanResult(buffer, payloadLength)
            MSG_PROBE_DONE ->
                if (payloadLength < 1) FlipperMessage.Error(-13, "Probe result too short")
                else FlipperMessage.ProbeDone(buffer.get().toInt() and 0xFF)
            MSG_PROBE_RESULT -> FlipperProbeProtocol.parseResult(buffer)
            MSG_PROBE_OBSERVATION -> FlipperProbeProtocol.parseObservation(buffer)
            MSG_SUBGHZ_ACTIVITY -> FlipperPassiveParsers.parseSubGhzActivity(buffer, payloadLength)
            MSG_NRF24_DEVICE -> FlipperPassiveParsers.parseNrf24Device(buffer, payloadLength)
            MSG_LOOP_MEASUREMENT -> FlipperPassiveParsers.parseLoopMeasurement(buffer, payloadLength)
            MSG_PASSIVE_STATUS -> FlipperPassiveParsers.parsePassiveStatus(buffer, payloadLength)
            MSG_ERROR -> parseError(buffer)
            else -> FlipperMessage.Error(-2, "Unknown message type: $type")
        }
    }

    private fun parseWifiScanResult(buffer: ByteBuffer, payloadLength: Int): FlipperMessage {
        // Minimum: 4 bytes timestamp + 1 byte count = 5 bytes
        if (payloadLength < 5) return FlipperMessage.Error(-3, "WiFi scan result too short")

        val timestamp = buffer.int.toLong() and 0xFFFFFFFFL
        val declaredNetworkCount = (buffer.get().toInt() and 0xFF).coerceAtMost(MAX_WIFI_NETWORKS)

        // Each network entry is 43 bytes: 33 SSID + 6 BSSID + 1 RSSI + 1 channel + 1 security + 1 hidden
        val bytesPerNetwork = 43
        val availableBytes = payloadLength - 5
        val maxNetworksFromPayload = availableBytes / bytesPerNetwork

        // Use the smaller of declared count or what the payload can actually contain
        val networkCount = minOf(declaredNetworkCount, maxNetworksFromPayload)

        if (networkCount < declaredNetworkCount) {
            android.util.Log.w("FlipperProtocol", "WiFi scan: declared $declaredNetworkCount networks but payload only supports $networkCount")
        }

        val networks = mutableListOf<FlipperWifiNetwork>()
        repeat(networkCount) { index ->
            // Check remaining buffer capacity before each read
            if (buffer.remaining() < bytesPerNetwork) {
                android.util.Log.w("FlipperProtocol", "Buffer underflow at network $index, stopping parse")
                return@repeat
            }

            try {
                val ssidBytes = ByteArray(33)
                buffer.get(ssidBytes)
                val ssid = ssidBytes.takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.UTF_8)

                val bssid = ByteArray(6)
                buffer.get(bssid)
                val bssidStr = bssid.joinToString(":") { "%02X".format(it) }

                val rssi = buffer.get().toInt()
                val channel = buffer.get().toInt() and 0xFF
                val security = WifiSecurityType.fromByte(buffer.get())
                val hidden = buffer.get() != 0.toByte()

                networks.add(FlipperWifiNetwork(ssid, bssidStr, rssi, channel, security, hidden))
            } catch (e: Exception) {
                android.util.Log.w("FlipperProtocol", "Error parsing WiFi network $index: ${e.message}")
                return@repeat
            }
        }

        return FlipperMessage.WifiScanResult(FlipperWifiScanResult(timestamp * 1000, networks))
    }

    private fun parseSubGhzScanResult(buffer: ByteBuffer, payloadLength: Int): FlipperMessage {
        if (payloadLength < 13) return FlipperMessage.Error(-4, "Sub-GHz scan result too short")

        val timestamp = buffer.int.toLong() and 0xFFFFFFFFL
        val frequencyStart = buffer.int.toLong() and 0xFFFFFFFFL
        val frequencyEnd = buffer.int.toLong() and 0xFFFFFFFFL
        val declaredCount = (buffer.get().toInt() and 0xFF).coerceAtMost(MAX_SUBGHZ_DETECTIONS)
        // Never more records than the payload holds
        val detectionCount = minOf(declaredCount, (payloadLength - SUBGHZ_RESULT_HEADER) / SUBGHZ_RECORD_SIZE)

        // Signal-type tail (firmware with FLOCK_SUBGHZ_SIGNAL_TYPE_TAIL): one byte per record
        // after the records. A payload without it comes from older firmware: type unknown.
        val recordsEnd = SUBGHZ_RESULT_HEADER + detectionCount * SUBGHZ_RECORD_SIZE
        val hasTypeTail = detectionCount > 0 && payloadLength >= recordsEnd + detectionCount

        val detections = mutableListOf<FlipperSubGhzDetection>()
        repeat(detectionCount) {
            try {
                val frequency = buffer.int.toLong() and 0xFFFFFFFFL
                val rssi = buffer.get().toInt()
                val modulation = SubGhzModulation.fromByte(buffer.get())
                val durationMs = buffer.short.toInt() and 0xFFFF
                val bandwidth = buffer.int.toLong() and 0xFFFFFFFFL
                val protocolId = buffer.get().toInt() and 0xFF

                val protocolNameBytes = ByteArray(16)
                buffer.get(protocolNameBytes)
                val protocolName = protocolNameBytes.takeWhile { it != 0.toByte() }
                    .toByteArray().toString(Charsets.UTF_8)
                    .ifEmpty { SubGhzProtocols.getName(protocolId) }

                detections.add(FlipperSubGhzDetection(frequency, rssi, modulation, durationMs, bandwidth, protocolId, protocolName))
            } catch (e: Exception) {
                android.util.Log.w("FlipperProtocol", "Error parsing Sub-GHz detection $it: ${e.message}")
                return@repeat
            }
        }

        // Only when every record parsed: the tail is indexed by record position
        if (hasTypeTail && detections.size == detectionCount) {
            for (index in detections.indices) {
                val type = SubGhzSignalType.fromWire(buffer.get(recordsEnd + index).toInt() and 0xFF)
                detections[index] = detections[index].copy(signalType = type)
            }

            // Identity tail (firmware with FLOCK_SUBGHZ_IDENTITY_TAIL_VERSION): follows the type
            // tail of a single-record result. Absent, shorter or another version: no identity.
            val tailStart = recordsEnd + detectionCount
            if (detectionCount == 1 && payloadLength >= tailStart + SUBGHZ_IDENTITY_TAIL_SIZE &&
                (buffer.get(tailStart).toInt() and 0xFF) == SUBGHZ_IDENTITY_TAIL_VERSION
            ) {
                val flags = buffer.get(tailStart + 1).toInt() and 0xFF
                val hash = buffer.getLong(tailStart + 2)
                // The rolling flag also comes alone (no PRESENT bit, hash 0): a rolling-code
                // frame with nothing stable to hash
                val rolling = flags and SubGhzIdentity.FLAG_ROLLING != 0
                if (flags and SubGhzIdentity.FLAG_PRESENT != 0 && hash != 0L) {
                    detections[0] = detections[0].copy(identity = SubGhzIdentity(hash, flags), firmwareRollingCode = rolling)
                } else if (rolling) {
                    detections[0] = detections[0].copy(firmwareRollingCode = true)
                }
            }
        }

        return FlipperMessage.SubGhzScanResult(FlipperSubGhzScanResult(timestamp * 1000, frequencyStart, frequencyEnd, detections))
    }

    private fun parseSubGhzDecoded(buffer: ByteBuffer, payloadLength: Int): FlipperMessage {
        if (payloadLength < SUBGHZ_DECODED_HEADER) return FlipperMessage.Error(-4, "Sub-GHz decoded frame too short")

        val timestamp = buffer.int.toLong() and 0xFFFFFFFFL
        val frequency = buffer.int.toLong() and 0xFFFFFFFFL
        val rssi = buffer.get().toInt()
        val protocolId = buffer.get().toInt() and 0xFF
        val declaredTextLength = buffer.get().toInt() and 0xFF

        val nameBytes = ByteArray(16)
        buffer.get(nameBytes)
        val protocolName = nameBytes.takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.UTF_8)

        // Never more text than the payload holds
        val textBytes = ByteArray(minOf(declaredTextLength, buffer.remaining()))
        buffer.get(textBytes)
        val text = textBytes.takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.UTF_8)

        return FlipperMessage.SubGhzDecoded(
            FlipperSubGhzDecodedFrame(timestamp * 1000, frequency, rssi, protocolId, protocolName, text)
        )
    }

    private fun parseSubGhzScanStatus(buffer: ByteBuffer): FlipperMessage {
        return try {
            val timestamp = buffer.int.toLong() and 0xFFFFFFFFL
            val currentFrequency = buffer.int.toLong() and 0xFFFFFFFFL
            val currentPreset = buffer.get().toInt() and 0xFF
            val frequencyIndex = buffer.get().toInt() and 0xFF
            val totalFrequencies = buffer.get().toInt() and 0xFF
            val scanActive = buffer.get() != 0.toByte()
            val decodeInProgress = buffer.get() != 0.toByte()
            val jammingDetected = buffer.get() != 0.toByte()
            val currentRssi = buffer.get().toInt()
            buffer.get() // reserved byte
            val hopCount = buffer.int.toLong() and 0xFFFFFFFFL
            val detectionCount = buffer.int.toLong() and 0xFFFFFFFFL
            val dwellTimeMs = buffer.int.toLong() and 0xFFFFFFFFL

            // Floor tail (firmware with FLOCK_SUBGHZ_FLOOR_TAIL_VERSION). Absent, shorter or
            // another version: no floor reading.
            val floor = if (buffer.remaining() >= SUBGHZ_FLOOR_TAIL_SIZE &&
                (buffer.get(buffer.position()).toInt() and 0xFF) == SUBGHZ_FLOOR_TAIL_VERSION
            ) {
                buffer.get() // version
                val floorFrequency = buffer.int.toLong() and 0xFFFFFFFFL
                val floorDbm = buffer.get().toInt()
                val samples = buffer.get().toInt() and 0xFF
                val decodes = buffer.get().toInt() and 0xFF
                val preset = buffer.get().toInt() and 0xFF
                SubGhzFloorReading(floorFrequency, floorDbm, samples, decodes, preset)
                    .takeIf { samples > 0 && floorFrequency > 0 }
            } else null

            FlipperMessage.SubGhzScanStatus(
                FlipperSubGhzScanStatus(
                    timestamp = timestamp * 1000,
                    currentFrequency = currentFrequency,
                    currentPreset = currentPreset,
                    frequencyIndex = frequencyIndex,
                    totalFrequencies = totalFrequencies,
                    scanActive = scanActive,
                    decodeInProgress = decodeInProgress,
                    jammingDetected = jammingDetected,
                    currentRssi = currentRssi,
                    hopCount = hopCount,
                    detectionCount = detectionCount,
                    dwellTimeMs = dwellTimeMs,
                    floor = floor
                )
            )
        } catch (e: Exception) {
            FlipperMessage.Error(-11, "Failed to parse Sub-GHz scan status: ${e.message}")
        }
    }

    private fun parseStatusResponse(buffer: ByteBuffer): FlipperMessage {
        val length = buffer.remaining()
        if (length < FlipperProbeProtocol.STATUS_PREFIX_SIZE ||
            (length > FlipperProbeProtocol.STATUS_PREFIX_SIZE && length < FlipperProbeProtocol.STATUS_WITH_PROBE_TAIL_SIZE)
        ) return FlipperMessage.Error(-5, "Malformed status response length: $length")
        return try {
            val protocolVersion = buffer.u8()
            val wifiBoardConnected = buffer.get() != 0.toByte()
            val subGhzReady = buffer.get() != 0.toByte()
            val bleReady = buffer.get() != 0.toByte()
            val irReady = buffer.get() != 0.toByte()
            val nfcReady = buffer.get() != 0.toByte()
            val batteryPercent = buffer.u8()
            val uptimeSeconds = buffer.u32()
            val wifiScanCount = buffer.u16()
            val subGhzDetectionCount = buffer.u16()
            val bleScanCount = buffer.u16()
            val irDetectionCount = buffer.u16()
            val nfcDetectionCount = buffer.u16()
            val wipsAlertCount = buffer.u16()
            val hasTail = length >= FlipperProbeProtocol.STATUS_WITH_PROBE_TAIL_SIZE
            val probeSchemaVersion = if (hasTail) buffer.u8() else 0
            val implementedProbes = if (hasTail) buffer.long.toULong() else 0u
            val externalProtocolVersion = if (hasTail) buffer.u8() else 0
            val externalCapabilities = if (hasTail) buffer.int.toUInt() else 0u
            val probesArmed = hasTail && buffer.get() != 0.toByte()
            val armRemainingMs = if (hasTail) buffer.u32() else 0L
            FlipperMessage.StatusResponse(
                FlipperStatusResponse(
                    protocolVersion, wifiBoardConnected, subGhzReady, bleReady, irReady, nfcReady,
                    batteryPercent, uptimeSeconds, wifiScanCount, subGhzDetectionCount, bleScanCount,
                    irDetectionCount, nfcDetectionCount, wipsAlertCount, probeSchemaVersion,
                    implementedProbes, externalProtocolVersion, externalCapabilities, probesArmed,
                    armRemainingMs, hasTail
                )
            )
        } catch (e: Exception) {
            FlipperMessage.Error(-5, "Failed to parse status response: ${e.message}")
        }
    }

    private fun parseWipsAlert(buffer: ByteBuffer): FlipperMessage {
        return try {
            val timestamp = buffer.int.toLong() and 0xFFFFFFFFL
            val alertType = WipsAlertType.fromByte(buffer.get())
            val severity = WipsSeverity.fromByte(buffer.get())

            val ssidBytes = ByteArray(33)
            buffer.get(ssidBytes)
            val ssid = ssidBytes.takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.UTF_8)

            val bssidCount = (buffer.get().toInt() and 0xFF).coerceAtMost(4)
            val bssids = mutableListOf<String>()
            repeat(4) { i ->
                val bssid = ByteArray(6)
                buffer.get(bssid)
                if (i < bssidCount) {
                    bssids.add(bssid.joinToString(":") { "%02X".format(it) })
                }
            }

            val descBytes = ByteArray(64)
            buffer.get(descBytes)
            val description = descBytes.takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.UTF_8)

            FlipperMessage.WipsAlert(FlipperWipsAlert(timestamp * 1000, alertType, severity, ssid, bssids, description))
        } catch (e: Exception) {
            FlipperMessage.Error(-7, "Failed to parse WIPS alert: ${e.message}")
        }
    }

    private fun parseBleScanResult(buffer: ByteBuffer, payloadLength: Int): FlipperMessage {
        // Minimum: 4 bytes timestamp + 1 byte count = 5 bytes
        if (payloadLength < 5) return FlipperMessage.Error(-8, "BLE scan result too short")

        val timestamp = buffer.int.toLong() and 0xFFFFFFFFL
        val declaredDeviceCount = (buffer.get().toInt() and 0xFF).coerceAtMost(MAX_BLE_DEVICES)

        // Each BLE device entry is: 6 MAC + 32 name + 1 rssi + 1 addrType + 1 connectable
        // + 1 uuidCount + 64 uuids (4*16) + 2 mfrId + 1 mfrDataLen + 32 mfrData = 141 bytes
        val bytesPerDevice = 141
        val availableBytes = payloadLength - 5
        val maxDevicesFromPayload = availableBytes / bytesPerDevice

        // Use the smaller of declared count or what the payload can actually contain
        val deviceCount = minOf(declaredDeviceCount, maxDevicesFromPayload)

        if (deviceCount < declaredDeviceCount) {
            android.util.Log.w("FlipperProtocol", "BLE scan: declared $declaredDeviceCount devices but payload only supports $deviceCount")
        }

        val devices = mutableListOf<FlipperBleDevice>()
        repeat(deviceCount) { index ->
            // Check remaining buffer capacity before each read
            if (buffer.remaining() < bytesPerDevice) {
                android.util.Log.w("FlipperProtocol", "Buffer underflow at device $index, stopping parse")
                return@repeat
            }

            try {
                val mac = ByteArray(6)
                buffer.get(mac)
                val macStr = mac.joinToString(":") { "%02X".format(it) }

                val nameBytes = ByteArray(32)
                buffer.get(nameBytes)
                val name = nameBytes.takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.UTF_8)

                val rssi = buffer.get().toInt()
                val addressType = BleAddressType.fromByte(buffer.get())
                val isConnectable = buffer.get() != 0.toByte()

                val uuidCount = (buffer.get().toInt() and 0xFF).coerceAtMost(4)
                val serviceUuids = mutableListOf<String>()
                repeat(4) { i ->
                    val uuid = ByteArray(16)
                    buffer.get(uuid)
                    if (i < uuidCount) {
                        serviceUuids.add(formatUuid(uuid))
                    }
                }

                val manufacturerId = buffer.short.toInt() and 0xFFFF
                val mfrDataLen = (buffer.get().toInt() and 0xFF).coerceAtMost(32)
                val mfrDataBytes = ByteArray(32)
                buffer.get(mfrDataBytes)
                val manufacturerData = mfrDataBytes.take(mfrDataLen).toByteArray()

                devices.add(FlipperBleDevice(macStr, name, rssi, addressType, isConnectable, serviceUuids, manufacturerId, manufacturerData))
            } catch (e: Exception) {
                android.util.Log.w("FlipperProtocol", "Error parsing BLE device $index: ${e.message}")
                return@repeat
            }
        }

        return FlipperMessage.BleScanResult(FlipperBleScanResult(timestamp * 1000, devices))
    }

    private fun parseIrScanResult(buffer: ByteBuffer, payloadLength: Int): FlipperMessage {
        if (payloadLength < 5) return FlipperMessage.Error(-9, "IR scan result too short")

        val timestamp = buffer.int.toLong() and 0xFFFFFFFFL
        val declaredCount = (buffer.get().toInt() and 0xFF).coerceAtMost(MAX_IR_DETECTIONS)
        // Never more records than the payload holds
        val detectionCount = minOf(declaredCount, (payloadLength - IR_RESULT_HEADER) / IR_RECORD_SIZE)

        val detections = mutableListOf<FlipperIrDetection>()
        repeat(detectionCount) {
            try {
                val detectionTimestamp = buffer.int.toLong() and 0xFFFFFFFFL
                val protocolId = buffer.get().toInt() and 0xFF

                val protocolNameBytes = ByteArray(16)
                buffer.get(protocolNameBytes)
                val protocolName = protocolNameBytes.takeWhile { it != 0.toByte() }
                    .toByteArray().toString(Charsets.UTF_8)
                    .ifEmpty { IrProtocols.getName(protocolId) }

                val address = buffer.int.toLong() and 0xFFFFFFFFL
                val command = buffer.int.toLong() and 0xFFFFFFFFL
                val isRepeat = buffer.get() != 0.toByte()
                val signalStrength = buffer.get().toInt()

                detections.add(FlipperIrDetection(detectionTimestamp * 1000, protocolId, protocolName, address, command, isRepeat, signalStrength))
            } catch (e: Exception) {
                android.util.Log.w("FlipperProtocol", "Error parsing IR detection $it: ${e.message}")
                return@repeat
            }
        }

        return FlipperMessage.IrScanResult(FlipperIrScanResult(timestamp * 1000, detections))
    }

    private fun parseNfcScanResult(buffer: ByteBuffer, payloadLength: Int): FlipperMessage {
        if (payloadLength < 5) return FlipperMessage.Error(-10, "NFC scan result too short")

        val timestamp = buffer.int.toLong() and 0xFFFFFFFFL
        val declaredCount = (buffer.get().toInt() and 0xFF).coerceAtMost(MAX_NFC_DETECTIONS)
        // Never more records than the payload holds
        val detectionCount = minOf(declaredCount, (payloadLength - NFC_RESULT_HEADER) / NFC_RECORD_SIZE)

        val detections = mutableListOf<FlipperNfcDetection>()
        repeat(detectionCount) {
            try {
                val uid = ByteArray(10)
                buffer.get(uid)
                val uidLen = buffer.get().toInt() and 0xFF
                val nfcType = NfcType.fromByte(buffer.get())
                val sak = buffer.get().toInt() and 0xFF
                val atqa = ByteArray(2)
                buffer.get(atqa)

                val typeNameBytes = ByteArray(16)
                buffer.get(typeNameBytes)
                val typeName = typeNameBytes.takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.UTF_8)

                detections.add(FlipperNfcDetection(uid, uidLen, nfcType, sak, atqa, typeName))
            } catch (e: Exception) {
                android.util.Log.w("FlipperProtocol", "Error parsing NFC detection $it: ${e.message}")
                return@repeat
            }
        }

        return FlipperMessage.NfcScanResult(FlipperNfcScanResult(timestamp * 1000, detections))
    }

    private fun parseError(buffer: ByteBuffer): FlipperMessage {
        return try {
            // The buffer is already limited to this message's payload
            val code = buffer.get().toInt() and 0xFF
            val remaining = ByteArray(buffer.remaining().coerceAtMost(64))
            buffer.get(remaining)
            val message = remaining.takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.UTF_8)
            FlipperMessage.Error(code, message)
        } catch (e: Exception) {
            android.util.Log.w("FlipperProtocol", "Error parsing error message: ${e.message}")
            FlipperMessage.Error(-6, "Failed to parse error message")
        }
    }

    // ========================================================================
    // Helper Functions
    // ========================================================================

    /** UTF-8 bytes of [text], at most [maxBytes], cut at a code point boundary. */
    internal fun truncateUtf8(text: String, maxBytes: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(maxBytes)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val encoded = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8)
            if (out.size() + encoded.size > maxBytes) break
            out.write(encoded)
            i += Character.charCount(cp)
        }
        return out.toByteArray()
    }

    // ---- Error replies ----

    /** Text shown when the Flipper refuses a transmitting probe because probes are not armed. */
    const val PROBES_NOT_ARMED_MESSAGE =
        "Active probes are not armed. Arm active probes on the Flipper (Flock Bridge settings), then try again."

    private val NOT_ARMED_PATTERN = Regex("(?i)\\b(not\\s+armed|disarmed|arm(ed)?\\s+(active\\s+)?probes?)\\b")

    /**
     * True when [error] is the firmware refusing a transmit command because active probes
     * are not armed on the Flipper. The firmware answers with one of the existing error
     * codes, so the reply is recognised by its text.
     */
    fun isProbesNotArmedError(error: FlipperMessage.Error): Boolean =
        NOT_ARMED_PATTERN.containsMatchIn(error.message)

    /** User-facing text for an error reply from the Flipper. */
    fun describeError(error: FlipperMessage.Error): String =
        if (isProbesNotArmedError(error)) PROBES_NOT_ARMED_MESSAGE
        else "Flipper error ${error.code}: ${error.message}"

    /**
     * Canonical text of a 128-bit service UUID as the Flipper reports it.
     *
     * The firmware copies the 16 bytes straight out of the advertisement
     * (scanners/ble/ble_tracker_detect.c, AD types 0x06/0x07), and Bluetooth sends 128-bit
     * UUIDs least significant byte first (Core Specification Supplement, Part A, 1.1), so
     * the bytes are reversed here to get the usual most-significant-first text.
     */
    internal fun formatUuid(bytes: ByteArray): String {
        if (bytes.size != 16) return bytes.joinToString("") { "%02X".format(it) }
        return buildString {
            for (i in bytes.indices) {
                append("%02x".format(bytes[bytes.size - 1 - i]))
                if (i == 3 || i == 5 || i == 7 || i == 9) append("-")
            }
        }
    }

    private fun createHeader(type: Int, payloadLength: Int): ByteArray {
        return ByteBuffer.allocate(HEADER_SIZE)
            .order(ByteOrder.LITTLE_ENDIAN)
            .put(VERSION.toByte())
            .put(type.toByte())
            .putShort(payloadLength.toShort())
            .array()
    }

    fun getExpectedMessageSize(header: ByteArray): Int {
        if (header.size < HEADER_SIZE) return -1
        val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)

        // Validate version byte - if not our protocol version, this isn't a valid message
        val version = buffer.get().toInt() and 0xFF
        if (version != VERSION) {
            // Invalid header - return -1 to signal the caller to skip this byte
            return -1
        }

        // A frame starts with the version byte 0x01, which is also a common data byte. Only
        // accept it as a header when the type byte is one the protocol defines; otherwise a
        // stray 0x01 would make the reader wait for (and swallow) up to 504 bytes.
        val type = buffer.get().toInt() and 0xFF
        if (!isKnownMessageType(type)) {
            return -1
        }

        val payloadLength = buffer.short.toInt() and 0xFFFF

        // The firmware never sends more than FLOCK_MAX_PAYLOAD_SIZE; anything larger is a
        // corrupt header, so resync instead of waiting for (up to 64 KB of) bytes.
        if (payloadLength > MAX_PAYLOAD_SIZE) {
            return -1
        }

        return HEADER_SIZE + payloadLength
    }

    /** True for every message type of the protocol (FlockMessageType in flock_protocol.h). */
    fun isKnownMessageType(type: Int): Boolean =
        type in MSG_HEARTBEAT..MSG_NRF24_INJECT_TX || type in OTHER_MESSAGE_TYPES

    /**
     * The message types above the scan and probe commands, one by one. Not ranges: the ids
     * between them are not all this protocol's.
     */
    private val OTHER_MESSAGE_TYPES: Set<Int> = setOf(
        MSG_SUBGHZ_CONFIG, MSG_IR_CONFIG, MSG_NRF24_CONFIG, MSG_GPIO_LOOP_MEASURE, MSG_NFCV_CONFIG,
        MSG_PROBE_REQUEST, MSG_PROBE_CHUNK, MSG_PROBE_CANCEL,
        MSG_SUBGHZ_SCAN_STATUS, MSG_SUBGHZ_DECODED, MSG_PROBE_DONE,
        MSG_PROBE_RESULT, MSG_PROBE_OBSERVATION,
        MSG_LOOP_MEASUREMENT, MSG_PASSIVE_STATUS, MSG_SUBGHZ_ACTIVITY, MSG_NRF24_DEVICE,
        MSG_ERROR
    )

    fun hasCompleteMessage(data: ByteArray): Boolean {
        if (data.size < HEADER_SIZE) return false
        val expected = getExpectedMessageSize(data)
        return expected > 0 && data.size >= expected
    }
}
