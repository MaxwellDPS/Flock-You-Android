package com.flockyou.scanner.flipper

import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Flipper Sub-GHz and infrared records as detections: the production classifier
 * ([FlipperSubGhzClassifier]), adapter ([FlipperDetectionAdapter]) and wire parser.
 */
class FlipperSubGhzDetectionTest {

    private fun record(
        frequency: Long = 433_920_000L,
        rssi: Int = -70,
        protocolId: Int = 0,
        name: String = "",
        type: SubGhzSignalType = SubGhzSignalType.UNKNOWN,
        durationMs: Int = 0,
        modulation: SubGhzModulation = SubGhzModulation.UNKNOWN
    ) = FlipperSubGhzDetection(frequency, rssi, modulation, durationMs, 0L, protocolId, name, type)

    private fun convert(d: FlipperSubGhzDetection) =
        FlipperDetectionAdapter().subGhzDetectionToDetection(d, timestamp = 1_000L, latitude = null, longitude = null)

    // ---- Jamming ----

    @Test
    fun `firmware jamming verdict is a jammer detection with its own row`() {
        val jam = convert(record(rssi = -35, name = "JAMMING", type = SubGhzSignalType.JAMMING, durationMs = 1100))
        assertEquals(DetectionProtocol.RF, jam.protocol)
        assertEquals(DetectionMethod.RF_JAMMER, jam.detectionMethod)
        assertEquals(DeviceType.RF_JAMMER, jam.deviceType)
        // One held carrier alone starts below HIGH (HeldCarrierLadder)
        assertEquals(ThreatLevel.MEDIUM, jam.threatLevel)
        assertEquals("subghz_jam_433920000", jam.macAddress)
        assertEquals(DetectionSource.FLIPPER_SUBGHZ, jam.detectionSource)
        assertTrue(jam.rawData!!.contains("duration_ms:1100"))

        // Never the row of an ordinary or unidentified signal on the same frequency
        val unidentified = convert(record(rssi = -35))
        val decoded = convert(record(protocolId = SubGhzProtocols.PRINCETON, name = "Princeton"))
        assertNotEquals(jam.macAddress, unidentified.macAddress)
        assertNotEquals(jam.macAddress, decoded.macAddress)
    }

    @Test
    fun `jamming from firmware without the type tail is recognised by its name`() {
        val jam = record(rssi = -40, name = "JAMMING")
        assertEquals(SubGhzKind.JAMMING, FlipperSubGhzClassifier.kindOf(jam))
        assertEquals(DetectionMethod.RF_JAMMER, convert(jam).detectionMethod)
        // A decoder that happens to be numbered is not a jamming report, whatever its name
        assertEquals(
            SubGhzKind.DECODED,
            FlipperSubGhzClassifier.kindOf(record(protocolId = SubGhzProtocols.CAME, name = "JAMMING"))
        )
    }

    // ---- Decoded frames ----

    @Test
    fun `decoded frame the firmware has no number for is decoded, not unknown`() {
        // Protocol id 0 with a decoder name: e.g. "Nero Radio", "Somfy Telis", "Schrader GG4"
        listOf(-30, -70).forEach { rssi ->
            val d = record(rssi = rssi, name = "Somfy Telis", type = SubGhzSignalType.REMOTE)
            assertEquals(SubGhzKind.DECODED, FlipperSubGhzClassifier.kindOf(d))
            val detection = convert(d)
            assertEquals(ThreatLevel.LOW, detection.threatLevel)
            assertEquals(DetectionMethod.RF_SUBGHZ_SIGNAL, detection.detectionMethod)
            assertEquals("Somfy Telis @ 433.920 MHz", detection.deviceName)
            assertEquals("subghz_433920000_somfy_telis", detection.macAddress)
        }
    }

    @Test
    fun `numbered protocols keep their row key and are named by the firmware numbering`() {
        val keeloq = convert(record(protocolId = 1, name = "KeeLoq", type = SubGhzSignalType.REMOTE))
        assertEquals("subghz_433920000_1", keeloq.macAddress)
        assertEquals(ThreatLevel.LOW, keeloq.threatLevel)
        // The name table follows the firmware when the record carries no name
        val princeton = FlipperSubGhzClassifier.assess(record(protocolId = 2))
        assertEquals("Princeton @ 433.920 MHz", princeton.deviceName)
    }

    @Test
    fun `nothing near 868 MHz is called a LoRa tracker`() {
        // The CC1101 cannot receive LoRa; a frame it decoded is what the decoder says it is
        listOf(868_100_000L, 868_300_000L, 868_350_000L, 868_500_000L, 903_900_000L, 916_800_000L).forEach { hz ->
            val detection = convert(record(frequency = hz, rssi = -40, protocolId = SubGhzProtocols.PRINCETON, name = "Princeton"))
            assertFalse(detection.deviceName!!.contains("LoRa", ignoreCase = true))
            assertEquals(DeviceType.RF_ANOMALY, detection.deviceType)
            assertEquals(ThreatLevel.LOW, detection.threatLevel)
        }
    }

    // ---- Repeated codes ----

    @Test
    fun `repeated rolling code is medium, repeated fixed code is low, same row as the signal`() {
        val rolling = convert(record(protocolId = SubGhzProtocols.KEELOQ, name = "KeeLoq", type = SubGhzSignalType.REPLAY))
        assertEquals(DetectionMethod.RF_SUBGHZ_REPLAY, rolling.detectionMethod)
        assertEquals(ThreatLevel.MEDIUM, rolling.threatLevel)
        assertEquals("subghz_433920000_1", rolling.macAddress)

        val fixed = convert(record(protocolId = SubGhzProtocols.PRINCETON, name = "Princeton", type = SubGhzSignalType.REPLAY))
        assertEquals(DetectionMethod.RF_SUBGHZ_REPLAY, fixed.detectionMethod)
        assertEquals(ThreatLevel.LOW, fixed.threatLevel)
    }

    // ---- Undecoded ----

    @Test
    fun `external raw capture is low and never promoted`() {
        val raw = convert(record(rssi = -20, name = "EXT RAW"))
        assertEquals(ThreatLevel.LOW, raw.threatLevel)
        assertEquals(DetectionMethod.RF_SUBGHZ_SIGNAL, raw.detectionMethod)
    }

    @Test
    fun `unidentified signal is a LOW record however strong it is`() {
        // No verdict, no decoder: strength is distance (the user's own key fob), not intent
        assertEquals(ThreatLevel.LOW, convert(record(rssi = -45)).threatLevel)
        assertEquals(ThreatLevel.LOW, convert(record(rssi = -60)).threatLevel)
        assertEquals(ThreatLevel.LOW, convert(record(frequency = 390_000_000L, rssi = -45)).threatLevel)
        assertEquals("subghz_433920000_0", convert(record(rssi = -45)).macAddress)
    }

    @Test
    fun `raw data carries only what was measured`() {
        val detection = convert(record(protocolId = 2, name = "Princeton", modulation = SubGhzModulation.OOK))
        val raw = detection.rawData!!
        assertTrue(raw.contains("modulation:OOK"))
        assertFalse("no duration for a decoded frame", raw.contains("duration_ms"))
        assertFalse("bandwidth is never measured", raw.contains("bandwidth"))
    }

    // ---- Infrared ----

    @Test
    fun `infrared signal is not a hidden transmitter`() {
        val ir = FlipperDetectionAdapter().irDetectionToDetection(
            FlipperIrDetection(0L, 1, "NEC", 0x10, 0x20, false, 0),
            timestamp = 1L, latitude = null, longitude = null
        )
        assertEquals(DetectionMethod.IR_SIGNAL, ir.detectionMethod)
        assertNotEquals(DeviceType.HIDDEN_TRANSMITTER, ir.deviceType)
        assertEquals(SignalStrength.UNKNOWN, ir.signalStrength)
        assertEquals(ThreatLevel.LOW, ir.threatLevel)
    }

    // ---- Wire: signal-type tail ----

    private fun scanResult(typeTail: ByteArray?, count: Int = 1): ByteArray {
        val tail = typeTail ?: ByteArray(0)
        val payload = ByteBuffer.allocate(13 + 29 * count + tail.size).order(ByteOrder.LITTLE_ENDIAN)
        payload.putInt(120).putInt(433_920_000).putInt(433_920_000).put(count.toByte())
        repeat(count) { index ->
            payload.putInt(433_920_000)
            payload.put((-35).toByte())
            payload.put(5)                      // ModulationOOK
            payload.putShort(1100)
            payload.putInt(0)
            payload.put(if (index == 0) 0 else 2)
            payload.put((if (index == 0) "JAMMING" else "Princeton").toByteArray().copyOf(16))
        }
        payload.put(tail)
        val header = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        header.put(FlipperProtocol.VERSION.toByte())
        header.put(FlipperProtocol.MSG_SUBGHZ_SCAN_RESULT.toByte())
        header.putShort(payload.capacity().toShort())
        return header.array() + payload.array()
    }

    private fun parse(bytes: ByteArray) =
        (FlipperProtocol.parseMessage(bytes) as FlipperMessage.SubGhzScanResult).result.detections

    @Test
    fun `signal type tail is read after the records`() {
        val detections = parse(scanResult(byteArrayOf(5)))
        assertEquals(1, detections.size)
        assertEquals(SubGhzSignalType.JAMMING, detections[0].signalType)
        assertEquals(SubGhzModulation.OOK, detections[0].modulation)
        assertEquals(1100, detections[0].durationMs)
        assertEquals("JAMMING", detections[0].protocolName)
    }

    @Test
    fun `payload without the tail is older firmware, type unknown`() {
        val detections = parse(scanResult(null))
        assertEquals(1, detections.size)
        assertEquals(SubGhzSignalType.UNKNOWN, detections[0].signalType)
    }

    @Test
    fun `tail has one byte per record and unknown values read as unknown`() {
        val two = parse(scanResult(byteArrayOf(5, 4), count = 2))
        assertEquals(listOf(SubGhzSignalType.JAMMING, SubGhzSignalType.REPLAY), two.map { it.signalType })
        // A tail shorter than the record count is not a tail
        val short = parse(scanResult(byteArrayOf(5), count = 2))
        assertEquals(listOf(SubGhzSignalType.UNKNOWN, SubGhzSignalType.UNKNOWN), short.map { it.signalType })
        assertEquals(SubGhzSignalType.UNKNOWN, parse(scanResult(byteArrayOf(99)))[0].signalType)
    }
}
