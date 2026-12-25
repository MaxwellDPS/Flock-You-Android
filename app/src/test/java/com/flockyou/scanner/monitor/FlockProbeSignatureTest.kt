package com.flockyou.scanner.monitor

import com.flockyou.data.model.ThreatLevel
import com.flockyou.scanner.monitor.FlockStationDetector.Strength
import com.flockyou.scanner.monitor.RawFrameTestFrames.element
import com.flockyou.service.WifiRawFrameReports
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The camera probe request, built from the published element string (no capture of a camera was
 * available). Addresses are made up under the listed prefixes.
 */
class FlockProbeSignatureTest {

    private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private val mbo = element(221, hex("506f9a16030103"))
    private val microsoft = element(221, hex("0050f208000000"))
    private fun filled(id: Int, size: Int) = element(id, ByteArray(size) { 1 })

    private fun join(vararg parts: ByteArray) = parts.fold(ByteArray(0)) { all, part -> all + part }
    private val afterName = join(filled(2, 5), filled(12, 7), filled(127, 8), mbo, filled(45, 26), filled(191, 12), microsoft)
    private val camera = element(0, ByteArray(0)) + afterName

    private fun matches(body: ByteArray) = FlockProbeSignature.matches(Dot11Body.of(body))

    /** A probe request with [body] from [mac], through the frame parser and the aggregator. */
    private fun station(mac: String, body: ByteArray): MonitorStation {
        val empty = MonitorTestFrames.probeRequest(mac, "")
        val frame = empty.copyOf(empty.size - 2) + body
        val aggregator = MonitorFrameAggregator()
        aggregator.onRawFrame(frame, 0, frame.size, 2437, -70)
        return aggregator.drain(1_000L).stations.single()
    }

    private fun strength(mac: String, body: ByteArray) =
        FlockStationDetector().onWindow(listOf(station(mac, body)), 1_000L).map { it.strength }

    @Test
    fun `the exact element list matches`() = assertTrue(matches(camera))

    @Test
    fun `another order, a missing or an extra element does not match`() {
        val name = element(0, ByteArray(0))
        assertFalse(matches(join(name, filled(12, 7), filled(2, 5), filled(127, 8), mbo, filled(45, 26), filled(191, 12), microsoft)))
        assertFalse(matches(join(name, filled(2, 5), filled(12, 7), filled(127, 8), mbo, filled(45, 26), microsoft)))
        assertFalse(matches(camera + filled(255, 3)))
    }

    @Test
    fun `a vendor element with other content or length does not match`() {
        for (other in listOf("506f9a16030102", "506f9a1603010300")) {
            assertFalse(other, matches(join(
                element(0, ByteArray(0)), filled(2, 5), filled(12, 7), filled(127, 8),
                element(221, hex(other)), filled(45, 26), filled(191, 12), microsoft
            )))
        }
    }

    @Test
    fun `a request for a named network, a cut frame or left over bytes do not match`() {
        assertFalse(matches(element(0, "Home".toByteArray()) + afterName))
        assertFalse(matches(camera.copyOf(camera.size - 1)))
        assertFalse(matches(camera + byteArrayOf(0)))
        assertFalse(matches(ByteArray(0)))
    }

    @Test
    fun `an ordinary device with the same vendor elements elsewhere in the list does not match`() {
        // Layout of an ordinary device given by FlipDeFlock: 1,50,3,45,191,221,255,127,255,221
        assertFalse(matches(join(
            element(0, ByteArray(0)), filled(1, 4), filled(50, 8), filled(3, 1), filled(45, 26), filled(191, 12),
            element(221, hex("0050f208002600")), filled(255, 3), filled(127, 8), filled(255, 3), mbo
        )))
    }

    @Test
    fun `a community prefix with the camera probe is medium, the prefix alone stays low`() {
        assertEquals(listOf(Strength.CAMERA_PROBE), strength("70:C9:4E:AA:BB:CC", camera))
        assertEquals(listOf(Strength.CAMERA_PROBE), strength("00:03:7F:50:00:01", camera))
        assertEquals(listOf(Strength.COMMUNITY_OUI), strength("70:C9:4E:AA:BB:CC", element(0, ByteArray(0)) + filled(1, 4)))
        fun report(strength: Strength) =
            WifiRawFrameReports.flockStationDetection(FlockStationMatch(strength, 1, -70, 2437), null, null, 1L)
        assertEquals(65, report(Strength.CAMERA_PROBE).threatScore)
        assertEquals(ThreatLevel.MEDIUM, report(Strength.CAMERA_PROBE).threatLevel)
        assertEquals("Possible Flock Safety camera (WiFi client)", report(Strength.CAMERA_PROBE).deviceName)
        assertEquals(35, report(Strength.COMMUNITY_OUI).threatScore)
    }

    @Test
    fun `the registered prefix keeps its own rating`() =
        assertEquals(listOf(Strength.REGISTERED_OUI), strength("B4:1E:52:00:11:22", camera))

    @Test
    fun `the camera probe without a known prefix is not reported`() {
        assertTrue(strength("C8:3A:10:F7:22:01", camera).isEmpty())
        assertTrue(strength("DA:A1:19:00:00:01", camera).isEmpty()) // random address
    }
}
