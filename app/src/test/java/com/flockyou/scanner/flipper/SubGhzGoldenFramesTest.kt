package com.flockyou.scanner.flipper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Kotlin parser against frames written by the firmware's real C serializers
 * (`flipper_app/flock_bridge/protocol/proto_serialize.c`). The frames are in
 * `src/test/resources/flipper/subghz_golden_frames.txt`; the firmware's host test
 * `tests/unit/test_golden_frames.c` builds them from the field values asserted here and
 * checks the file byte for byte against the serializers' output (and rewrites it with
 * `--write`). So both sides are tested against the same bytes: neither only against frames
 * built by hand on its own side.
 *
 * The values are the ones set in test_golden_frames.c; change both together.
 */
class SubGhzGoldenFramesTest {

    private val frames: Map<String, ByteArray> by lazy { loadFrames() }

    private fun loadFrames(): Map<String, ByteArray> {
        val text = checkNotNull(javaClass.getResourceAsStream("/flipper/subghz_golden_frames.txt")) {
            "golden file flipper/subghz_golden_frames.txt not on the test classpath"
        }.use { it.readBytes().toString(Charsets.UTF_8) }
        val result = LinkedHashMap<String, ByteArray>()
        text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .forEach { line ->
                val parts = line.split(' ')
                check(parts.size == 2) { "malformed golden line: $line" }
                val (name, hex) = parts
                check(hex.length % 2 == 0) { "odd hex length in $name" }
                check(result.put(name, hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()) == null) {
                    "frame $name listed twice"
                }
            }
        return result
    }

    private fun frame(name: String): ByteArray = checkNotNull(frames[name]) { "frame $name missing from the golden file" }

    /** Parses a golden frame with the production entry point; the frame is exactly one message. */
    private fun parse(name: String): FlipperMessage {
        val bytes = frame(name)
        assertTrue("$name is a complete message", FlipperProtocol.hasCompleteMessage(bytes))
        assertEquals("$name header length covers the whole frame", bytes.size, FlipperProtocol.getExpectedMessageSize(bytes))
        return checkNotNull(FlipperProtocol.parseMessage(bytes)) { "$name parsed as incomplete" }
    }

    private fun scanResult(name: String): FlipperSubGhzScanResult {
        val message = parse(name)
        assertTrue("$name is a Sub-GHz scan result, got $message", message is FlipperMessage.SubGhzScanResult)
        return (message as FlipperMessage.SubGhzScanResult).result
    }

    private fun scanStatus(name: String): FlipperSubGhzScanStatus {
        val message = parse(name)
        assertTrue("$name is a Sub-GHz scan status, got $message", message is FlipperMessage.SubGhzScanStatus)
        return (message as FlipperMessage.SubGhzScanStatus).status
    }

    @Test
    fun `golden file holds exactly the frames of the C test`() {
        assertEquals(
            setOf(
                "result_two_records", "single_identity", "single_no_identity", "single_rolling_only",
                "single_jamming", "status_floor", "status_no_floor"
            ),
            frames.keys
        )
    }

    @Test
    fun `batch result with two records`() {
        // flock_protocol_serialize_subghz_result writes no signal-type tail: both UNKNOWN
        assertEquals(
            FlipperSubGhzScanResult(
                timestamp = 74_565_000L, // seconds on the wire, milliseconds in the app
                frequencyStart = 315_000_000L,
                frequencyEnd = 433_920_000L,
                detections = listOf(
                    FlipperSubGhzDetection(
                        frequency = 433_920_000L,
                        rssi = -67,
                        modulation = SubGhzModulation.OOK,
                        durationMs = 180,
                        bandwidth = 650_000L,
                        protocolId = SubGhzProtocols.PRINCETON,
                        protocolName = "Princeton",
                        signalType = SubGhzSignalType.UNKNOWN,
                        identity = null,
                        firmwareRollingCode = false
                    ),
                    FlipperSubGhzDetection(
                        frequency = 315_000_000L,
                        rssi = -42,
                        modulation = SubGhzModulation.UNKNOWN,
                        durationMs = 1500,
                        bandwidth = 0L,
                        protocolId = 0,
                        protocolName = "JAMMING",
                        signalType = SubGhzSignalType.UNKNOWN,
                        identity = null,
                        firmwareRollingCode = false
                    )
                )
            ),
            scanResult("result_two_records")
        )
    }

    @Test
    fun `single record with identity tail`() {
        val result = scanResult("single_identity")
        assertEquals(123_456_000L, result.timestamp)
        assertEquals(433_920_000L, result.frequencyStart)
        assertEquals(433_920_000L, result.frequencyEnd)
        assertEquals(1, result.detections.size)
        val d = result.detections[0]
        assertEquals(433_920_000L, d.frequency)
        assertEquals(-58, d.rssi)
        assertEquals(SubGhzModulation.OOK, d.modulation)
        assertEquals(0, d.durationMs)
        assertEquals(0L, d.bandwidth)
        assertEquals(SubGhzProtocols.KEELOQ, d.protocolId)
        assertEquals("KeeLoq", d.protocolName)
        assertEquals(SubGhzSignalType.REPLAY, d.signalType)

        val identity = checkNotNull(d.identity) { "identity tail not read" }
        // FNV hash with the top bit set: read as unsigned 64-bit little-endian
        assertEquals(0xF1E2D3C4B5A69788uL.toLong(), identity.hash)
        assertEquals("f1e2d3c4b5a69788", identity.hex)
        assertEquals(SubGhzIdentity.FLAG_PRESENT or SubGhzIdentity.FLAG_FIX or SubGhzIdentity.FLAG_ROLLING, identity.flags)
        assertTrue(identity.isRollingCode)
        assertFalse(identity.isWeak)
        assertEquals("fixed part of the rolling code", identity.basis)
        assertTrue(d.firmwareRollingCode)
    }

    @Test
    fun `single record without identity`() {
        val result = scanResult("single_no_identity")
        assertEquals(
            FlipperSubGhzScanResult(
                timestamp = 123_456_000L,
                frequencyStart = 433_920_000L,
                frequencyEnd = 433_920_000L,
                detections = listOf(
                    FlipperSubGhzDetection(
                        frequency = 433_920_000L,
                        rssi = -58,
                        modulation = SubGhzModulation.OOK,
                        durationMs = 0,
                        bandwidth = 0L,
                        protocolId = SubGhzProtocols.KEELOQ,
                        protocolName = "KeeLoq",
                        signalType = SubGhzSignalType.REPLAY,
                        identity = null,
                        firmwareRollingCode = false
                    )
                )
            ),
            result
        )
        // The identity tail is the only difference from the frame with identity
        assertEquals(frame("single_identity").size - FlipperProtocol.SUBGHZ_IDENTITY_TAIL_SIZE, frame("single_no_identity").size)
    }

    @Test
    fun `rolling flag alone is a rolling code without identity`() {
        val result = scanResult("single_rolling_only")
        assertEquals(4_242_000L, result.timestamp)
        assertEquals(433_420_000L, result.frequencyStart)
        assertEquals(433_420_000L, result.frequencyEnd)
        val d = result.detections.single()
        assertEquals(433_420_000L, d.frequency)
        assertEquals(-73, d.rssi)
        assertEquals(SubGhzModulation.OOK, d.modulation)
        assertEquals(0, d.protocolId)
        assertEquals("Somfy Telis", d.protocolName)
        assertEquals(SubGhzSignalType.REMOTE, d.signalType)
        assertNull(d.identity)
        assertTrue(d.firmwareRollingCode)
    }

    @Test
    fun `single jamming record`() {
        val result = scanResult("single_jamming")
        assertEquals(98_765_000L, result.timestamp)
        assertEquals(315_000_000L, result.frequencyStart)
        assertEquals(315_000_000L, result.frequencyEnd)
        assertEquals(
            listOf(
                FlipperSubGhzDetection(
                    frequency = 315_000_000L,
                    rssi = -42,
                    modulation = SubGhzModulation.UNKNOWN,
                    durationMs = 1500,
                    bandwidth = 0L,
                    protocolId = 0,
                    protocolName = "JAMMING",
                    signalType = SubGhzSignalType.JAMMING,
                    identity = null,
                    firmwareRollingCode = false
                )
            ),
            result.detections
        )
    }

    private fun expectedStatus(floor: SubGhzFloorReading?) = FlipperSubGhzScanStatus(
        timestamp = 3_600_000L,
        currentFrequency = 868_350_000L,
        currentPreset = 2,
        frequencyIndex = 3,
        totalFrequencies = 10,
        scanActive = true,
        decodeInProgress = false,
        jammingDetected = true,
        currentRssi = -71,
        hopCount = 74_565L,
        detectionCount = 42L,
        dwellTimeMs = 250L,
        floor = floor
    )

    @Test
    fun `scan status with floor tail`() {
        assertEquals(
            expectedStatus(
                SubGhzFloorReading(frequency = 433_920_000L, floorDbm = -97, samples = 20, decodes = 3, preset = 1)
            ),
            scanStatus("status_floor")
        )
    }

    @Test
    fun `scan status without floor`() {
        assertEquals(expectedStatus(null), scanStatus("status_no_floor"))
        assertEquals(
            frame("status_floor").size - FlipperProtocol.SUBGHZ_FLOOR_TAIL_SIZE,
            frame("status_no_floor").size
        )
    }
}
