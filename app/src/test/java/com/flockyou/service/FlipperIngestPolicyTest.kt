package com.flockyou.service

import com.flockyou.data.DetectionSettings
import com.flockyou.data.ProtectionPreset
import com.flockyou.data.RfPattern
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.scanner.flipper.FlipperDetectionAdapter
import com.flockyou.scanner.flipper.FlipperIngestRoute
import com.flockyou.scanner.flipper.FlipperIrDetection
import com.flockyou.scanner.flipper.FlipperSubGhzDetection
import com.flockyou.scanner.flipper.SubGhzModulation
import com.flockyou.scanner.flipper.SubGhzProtocols
import com.flockyou.scanner.flipper.SubGhzSignalType
import com.flockyou.scanner.flipper.flipperIngestRoute
import com.flockyou.scanner.flipper.prepareLocalFlipperDetection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Flipper detections through the scanning service's gate (service/FlipperIngest.kt), the
 * main-process fallback (scanner/flipper/FlipperDetectionIngest.kt) and the RF pattern toggles.
 */
class FlipperIngestPolicyTest {

    private val adapter = FlipperDetectionAdapter()

    private fun subGhz(
        protocolId: Int = 0,
        name: String = "",
        type: SubGhzSignalType = SubGhzSignalType.UNKNOWN,
        rssi: Int = -70
    ) = adapter.subGhzDetectionToDetection(
        FlipperSubGhzDetection(433_920_000L, rssi, SubGhzModulation.OOK, 0, 0L, protocolId, name, type),
        timestamp = 1L, latitude = null, longitude = null
    )

    private val jamming = subGhz(name = "JAMMING", type = SubGhzSignalType.JAMMING, rssi = -30)
    private val remote = subGhz(protocolId = SubGhzProtocols.PRINCETON, name = "Princeton")
    private val replay = subGhz(protocolId = SubGhzProtocols.KEELOQ, name = "KeeLoq", type = SubGhzSignalType.REPLAY)
    private val infrared = adapter.irDetectionToDetection(
        FlipperIrDetection(0L, 1, "NEC", 0x10, 0x20, false, 0), timestamp = 1L, latitude = null, longitude = null
    )

    private val allRf = DetectionSettings().copy(enabledRfPatterns = RfPattern.values().toSet())
    private fun without(vararg off: RfPattern) = allRf.copy(enabledRfPatterns = allRf.enabledRfPatterns - off.toSet())

    // ---- Pattern toggles switch Flipper detections ----

    @Test
    fun `each Flipper RF detection follows its own toggle`() {
        assertEquals(RfPattern.JAMMER, DetectionSettingsGate.patternFor(jamming))
        assertEquals(RfPattern.SUBGHZ_SIGNAL, DetectionSettingsGate.patternFor(remote))
        assertEquals(RfPattern.SUBGHZ_REPLAY, DetectionSettingsGate.patternFor(replay))
        assertEquals(RfPattern.HIDDEN_TRANSMITTER, DetectionSettingsGate.patternFor(infrared))

        val noSignals = without(RfPattern.SUBGHZ_SIGNAL)
        assertFalse(DetectionSettingsGate.allows(remote, noSignals))
        // Replay is attack evidence with its own toggle: turning off ordinary signals keeps it
        assertTrue(DetectionSettingsGate.allows(replay, noSignals))
        assertFalse(DetectionSettingsGate.allows(replay, without(RfPattern.SUBGHZ_REPLAY)))
        // Jamming is not an ordinary signal: it has its own toggle
        assertTrue(DetectionSettingsGate.allows(jamming, noSignals))
        assertFalse(DetectionSettingsGate.allows(jamming, without(RfPattern.JAMMER)))
        assertFalse(DetectionSettingsGate.allows(infrared, without(RfPattern.HIDDEN_TRANSMITTER)))
        assertTrue(DetectionSettingsGate.allows(infrared, noSignals))
    }

    @Test
    fun `sub-GHz toggle is on by default and jamming and replay pass in every preset`() {
        assertTrue(RfPattern.SUBGHZ_SIGNAL.defaultEnabled)
        assertTrue(RfPattern.SUBGHZ_REPLAY.defaultEnabled)
        assertTrue(DetectionSettingsGate.allows(remote, DetectionSettings()))
        ProtectionPreset.values().forEach { preset ->
            val settings = DetectionSettings().copy(enabledRfPatterns = preset.getEnabledRfPatterns())
            assertTrue(preset.name, DetectionSettingsGate.allows(jamming, settings))
            // ESSENTIAL leaves SUBGHZ_SIGNAL out; replay must still pass there
            assertTrue(preset.name, DetectionSettingsGate.allows(replay, settings))
        }
    }

    @Test
    fun `the RF master switch does not silence Flipper findings`() {
        // enableRfDetection governs the phone's WiFi-derived analysis only (default off)
        val off = DetectionSettings(enableRfDetection = false)
        listOf(jamming, remote, replay, infrared).forEach {
            assertTrue(it.detectionMethod.name, DetectionSettingsGate.allows(it, off))
        }
        // Tyre-sensor following too: its toggle alone decides
        val tpmsOn = off.copy(enabledRfPatterns = off.enabledRfPatterns + RfPattern.TPMS_FOLLOWING)
        assertTrue(com.flockyou.detection.tpms.tpmsFollowingEnabled(tpmsOn))
        assertFalse(com.flockyou.detection.tpms.tpmsFollowingEnabled(tpmsOn.copy(enabledRfPatterns = tpmsOn.enabledRfPatterns - RfPattern.TPMS_FOLLOWING)))
    }

    @Test
    fun `rows stored before the rename keep a toggle`() {
        // What Flipper sub-GHz and infrared rows were stored as before
        assertEquals(RfPattern.SUBGHZ_SIGNAL, DetectionSettingsGate.rfPatternForMethod(DetectionMethod.RF_SPECTRUM_ANOMALY))
        assertEquals(RfPattern.HIDDEN_TRANSMITTER, DetectionSettingsGate.rfPatternForMethod(DetectionMethod.RF_HIDDEN_TRANSMITTER))
        assertEquals(RfPattern.HIDDEN_NETWORK, DetectionSettingsGate.rfPatternForMethod(DetectionMethod.RF_UNUSUAL_ACTIVITY))
        assertNull(DetectionSettingsGate.rfAnomalyPattern("SPECTRUM_ANOMALY"))
    }

    @Test
    fun `analyser drone row follows the RF drone toggle, not the WiFi one`() {
        val drone = Detection(
            protocol = DetectionProtocol.WIFI, detectionMethod = DetectionMethod.RF_DRONE, deviceType = DeviceType.DRONE,
            rssi = -60, signalStrength = rssiToSignalStrength(-60), threatLevel = ThreatLevel.MEDIUM,
            macAddress = "60:60:1F:AA:BB:CC", ssid = "DJI-Mavic3-1234"
        )
        assertEquals(RfPattern.DRONE, DetectionSettingsGate.patternFor(drone))
        assertFalse(DetectionSettingsGate.allows(drone, without(RfPattern.DRONE)))
        assertTrue(DetectionSettingsGate.allows(drone, allRf.copy(enabledWifiPatterns = emptySet())))
        // A drone found by the WiFi handler keeps the WiFi toggle
        val wifiDrone = drone.copy(detectionMethod = DetectionMethod.SSID_PATTERN)
        assertTrue(DetectionSettingsGate.patternFor(wifiDrone) !is RfPattern)
    }

    // ---- Service side ----

    @Test
    fun `service decision`() {
        assertEquals(FlipperIngestDecision.NOT_SCANNING, flipperIngestDecision(remote, scanning = false, allRf, null))
        assertEquals(FlipperIngestDecision.PROCESS, flipperIngestDecision(remote, scanning = true, allRf, null))
        assertEquals(
            FlipperIngestDecision.SUPPRESSED,
            flipperIngestDecision(remote, scanning = true, without(RfPattern.SUBGHZ_SIGNAL), null)
        )
        // Not scanning wins: the sender decides, with its own copy of the settings
        assertEquals(
            FlipperIngestDecision.NOT_SCANNING,
            flipperIngestDecision(remote, scanning = false, without(RfPattern.SUBGHZ_SIGNAL), null)
        )
    }

    @Test
    fun `detection without coordinates gets the service fix`() {
        assertNull(remote.latitude)
        val located = withServiceLocation(remote, 47.6, -122.3)
        assertEquals(47.6, located.latitude!!, 0.0)
        assertEquals(-122.3, located.longitude!!, 0.0)
        // No fix: unchanged
        assertSame(remote, withServiceLocation(remote, null, -122.3))
        assertSame(remote, withServiceLocation(remote, null, null))
        // Coordinates it already carries are kept
        val own = remote.copy(latitude = 1.0, longitude = 2.0)
        assertSame(own, withServiceLocation(own, 47.6, -122.3))
    }

    // ---- Main-process side ----

    @Test
    fun `route after the service reply`() {
        fun reply(status: Int) = FlipperIngestReply(status, null, false)
        assertEquals(FlipperIngestRoute.SERVICE_STORED, flipperIngestRoute(reply(FlipperIngestWire.STATUS_STORED)))
        assertEquals(FlipperIngestRoute.SUPPRESSED, flipperIngestRoute(reply(FlipperIngestWire.STATUS_SUPPRESSED)))
        // Not scanning, failed, no answer: the detection is still kept, by the local path
        assertEquals(FlipperIngestRoute.LOCAL, flipperIngestRoute(reply(FlipperIngestWire.STATUS_NOT_SCANNING)))
        assertEquals(FlipperIngestRoute.LOCAL, flipperIngestRoute(reply(FlipperIngestWire.STATUS_FAILED)))
        // Refused as past its deadline: the service never processes it, so it is stored here
        assertEquals(FlipperIngestRoute.LOCAL, flipperIngestRoute(reply(FlipperIngestWire.STATUS_EXPIRED)))
        assertEquals(FlipperIngestRoute.LOCAL, flipperIngestRoute(null))
    }

    @Test
    fun `local path applies the same toggles and aligns the score`() {
        assertNull(prepareLocalFlipperDetection(remote, without(RfPattern.SUBGHZ_SIGNAL)))
        val kept = prepareLocalFlipperDetection(jamming, without(RfPattern.SUBGHZ_SIGNAL))
        assertNotNull(kept)
        // A single held carrier with no episode context starts at MEDIUM (HeldCarrierLadder)
        assertEquals(ThreatLevel.MEDIUM, kept!!.threatLevel)
        // MEDIUM band (ThreatScoring.reconcile); the adapter leaves the score at its default
        assertTrue("score ${kept.threatScore}", kept.threatScore in 50..69)
    }

    // ---- Link held by the scanning service ----

    @Test
    fun `Flipper link is held only while scanning with the integration on`() {
        assertTrue(flipperLinkWanted(flipperEnabled = true, scanning = true, featureEnabled = true))
        assertFalse(flipperLinkWanted(flipperEnabled = false, scanning = true, featureEnabled = true))
        assertFalse(flipperLinkWanted(flipperEnabled = true, scanning = false, featureEnabled = true))
        assertFalse(flipperLinkWanted(flipperEnabled = true, scanning = true, featureEnabled = false))
    }
}
