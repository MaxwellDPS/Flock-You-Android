package com.flockyou.service

import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The RF analyser's rules, through production code only: [JammerRule], [JammerEpisode],
 * the drone and camera tables of [RfSignalAnalyzer] and the stored form of its reports
 * ([rfAnomalyToDetection], [rfDroneToDetection]).
 *
 * The analyser class itself takes Android `ScanResult`s and is not constructed here; the
 * rules it applies are the Android-free pieces tested below. (This file used to test private
 * copies of the rules, which had drifted from the analyser.)
 */
class RfSignalAnalyzerTest {

    private val noEvidence = StrongBssidTracker.Evidence(lostStrong = 0, strongPresent = 0)
    private val knockedOut = StrongBssidTracker.Evidence(lostStrong = 6, strongPresent = 1)

    private fun jamming(
        baseline: Int = 30,
        current: Int = 5,
        baselineSignal: Int = -65,
        currentSignal: Int = -65,
        evidence: StrongBssidTracker.Evidence = noEvidence,
        signalDropDb: Int = RfSignalAnalyzer.JAMMER_SIGNAL_DROP_THRESHOLD
    ) = JammerRule.looksLikeJamming(baseline, baselineSignal, current, currentSignal, evidence, signalDropDb)

    // ---- One scan: does it look like jamming ----

    @Test
    fun `network drop needs evidence that networks were knocked out`() {
        // Fewer networks alone (walked out of range) is not jamming
        assertFalse(jamming())
        // Strong, stable networks vanished abruptly
        assertTrue(jamming(evidence = knockedOut))
        // Survivors' average fell by the slider's amount
        assertTrue(jamming(currentSignal = -65 - RfSignalAnalyzer.JAMMER_SIGNAL_DROP_THRESHOLD - 1))
        assertFalse(jamming(currentSignal = -65 - RfSignalAnalyzer.JAMMER_SIGNAL_DROP_THRESHOLD))
        // Nothing left at all
        assertTrue(jamming(current = 0))
    }

    @Test
    fun `evidence without a network drop is not jamming`() {
        // More than a third of the baseline still present
        assertFalse(jamming(current = 11, evidence = knockedOut))
        assertTrue(jamming(current = 9, evidence = knockedOut))
    }

    @Test
    fun `too few networks at baseline is never jamming`() {
        val below = RfSignalAnalyzer.NORMAL_NETWORK_FLOOR - 1
        assertFalse(jamming(baseline = below, current = 0, evidence = knockedOut))
        assertTrue(jamming(baseline = RfSignalAnalyzer.NORMAL_NETWORK_FLOOR, current = 0))
    }

    @Test
    fun `signal drop slider moves the threshold`() {
        assertFalse(jamming(currentSignal = -80, signalDropDb = 25))
        assertTrue(jamming(currentSignal = -80, signalDropDb = 10))
    }

    // ---- A run of readings: what is reported ----

    private fun episode() = JammerEpisode(
        RfSignalAnalyzer.MIN_CONSECUTIVE_ANOMALOUS_READINGS, RfSignalAnalyzer.JAMMER_CONFIRM_READINGS
    )

    @Test
    fun `sustained jamming is suspected then confirmed`() {
        val e = episode()
        val steps = (1..8).map { e.onReading(true) }
        assertEquals(
            listOf(
                JammerEpisode.Step.NONE, JammerEpisode.Step.NONE, JammerEpisode.Step.SUSPECTED,
                JammerEpisode.Step.NONE, JammerEpisode.Step.CONFIRMED,
                JammerEpisode.Step.NONE, JammerEpisode.Step.NONE, JammerEpisode.Step.NONE
            ),
            steps
        )
        // The count is not zeroed by a report (that made the confirmed step unreachable)
        assertEquals(8, e.consecutive)
    }

    @Test
    fun `a normal reading ends the episode and the next one reports again`() {
        val e = episode()
        repeat(5) { e.onReading(true) }
        assertEquals(JammerEpisode.Step.NONE, e.onReading(false))
        assertEquals(0, e.consecutive)
        assertEquals(JammerEpisode.Step.NONE, e.onReading(true))
        assertEquals(JammerEpisode.Step.NONE, e.onReading(true))
        assertEquals(JammerEpisode.Step.SUSPECTED, e.onReading(true))
    }

    @Test
    fun `two readings are not enough and reset clears the run`() {
        val e = episode()
        assertEquals(JammerEpisode.Step.NONE, e.onReading(true))
        assertEquals(JammerEpisode.Step.NONE, e.onReading(true))
        e.reset()
        assertEquals(JammerEpisode.Step.NONE, e.onReading(true))
        assertEquals(1, e.consecutive)
    }

    // ---- Drone tables ----

    @Test
    fun `drone network names`() {
        listOf(
            "DJI-Mavic3-1234", "dji_phantom", "Phantom4-ABC", "Mavic-Air2", "TELLO-A1B2C3",
            "Parrot-Anafi-123", "ANAFI-0012", "Bebop2-1234", "Skydio2-AB12", "SkydioX2", "Skydio-X10-4F2A", "Skydio X2E", "Autel-EVO",
            "EVO-II-1234", "Yuneec-Typhoon", "Hubsan-Zino", "HolyStone-HS720", "Potensic-T25", "Snaptain-S5C"
        ).forEach { assertTrue(it, RfSignalAnalyzer.isDroneSsid(it)) }
    }

    @Test
    fun `ordinary network names are not drones`() {
        listOf(
            "", "NETGEAR-5G", "Phantom", "Mavic", "Inspire", "EVO", "Spark-Guest", "drone-shop",
            "fpv-club", "mini-cooper", "DJI", "Typhoon",
            "Skydio", "Skydio-Guest"
        ).forEach { assertFalse(it, RfSignalAnalyzer.isDroneSsid(it)) }
    }

    @Test
    fun `every listed drone prefix is matched and named`() {
        assertEquals(16, RfSignalAnalyzer.DRONE_OUI_MAKERS.size)
        RfSignalAnalyzer.DRONE_OUI_MAKERS.forEach { (oui, maker) ->
            assertTrue(oui, RfSignalAnalyzer.isDroneOui(oui))
            // Confirmed by its address, so the name is never "Unknown" (it was for most prefixes)
            assertEquals(oui, maker, RfSignalAnalyzer.droneManufacturer(oui, ""))
        }
        assertEquals("DJI", RfSignalAnalyzer.droneManufacturer("8C:58:23", "MyNet"))
        assertEquals("Skydio", RfSignalAnalyzer.droneManufacturer("38:1D:14", ""))
        assertEquals("Parrot", RfSignalAnalyzer.droneManufacturer("90:3A:E6", ""))
    }

    @Test
    fun `payment terminal prefix once listed as DJI is not a drone`() {
        // 60:C7:98 is Verifone, Inc. in the IEEE registry
        assertFalse(RfSignalAnalyzer.isDroneOui("60:C7:98"))
        assertFalse(RfSignalAnalyzer.isDroneOui("00:11:22"))
    }

    @Test
    fun `maker from the name when the address is not a drone maker's`() {
        assertEquals("DJI", RfSignalAnalyzer.droneManufacturer("00:11:22", "Mavic-Air2"))
        assertEquals("Parrot", RfSignalAnalyzer.droneManufacturer("00:11:22", "ANAFI-0012"))
        assertEquals("Autel", RfSignalAnalyzer.droneManufacturer("00:11:22", "EVO-II-1234"))
        assertEquals("Yuneec", RfSignalAnalyzer.droneManufacturer("00:11:22", "Typhoon-H"))
        assertEquals("Unknown", RfSignalAnalyzer.droneManufacturer("00:11:22", "HomeWifi"))
    }

    @Test
    fun `camera maker prefixes are formatted as the analyser reads them`() {
        assertTrue(RfSignalAnalyzer.SURVEILLANCE_AREA_OUIS.isNotEmpty())
        RfSignalAnalyzer.SURVEILLANCE_AREA_OUIS.forEach {
            assertTrue(it, Regex("[0-9A-F]{2}:[0-9A-F]{2}:[0-9A-F]{2}").matches(it))
        }
        // No drone prefix doubles as a camera prefix
        assertTrue(RfSignalAnalyzer.SURVEILLANCE_AREA_OUIS.intersect(RfSignalAnalyzer.DRONE_OUI_MAKERS.keys).isEmpty())
    }

    // ---- Stored form ----

    private fun anomaly(
        type: RfSignalAnalyzer.RfAnomalyType,
        severity: ThreatLevel = ThreatLevel.MEDIUM
    ) = RfSignalAnalyzer.RfAnomaly(
        type = type, severity = severity, confidence = RfSignalAnalyzer.AnomalyConfidence.MEDIUM,
        description = "d", technicalDetails = "t", latitude = 47.0, longitude = -122.0,
        contributingFactors = listOf("one", "two")
    )

    @Test
    fun `anomaly is an RF row with no signal strength of its own`() {
        val detection = rfAnomalyToDetection(anomaly(RfSignalAnalyzer.RfAnomalyType.POSSIBLE_JAMMER, ThreatLevel.HIGH))
        assertEquals(DetectionProtocol.RF, detection.protocol)
        assertEquals(DetectionMethod.RF_JAMMER, detection.detectionMethod)
        assertEquals(DeviceType.RF_JAMMER, detection.deviceType)
        assertEquals(ThreatLevel.HIGH, detection.threatLevel)
        // Inferred condition: nothing was measured at -50 dBm
        assertEquals(0, detection.rssi)
        assertEquals(SignalStrength.UNKNOWN, detection.signalStrength)
        assertNull(detection.macAddress)
        assertEquals(47.0, detection.latitude!!, 0.0)
        assertEquals("[\"one\",\"two\"]", detection.matchedPatterns)
    }

    @Test
    fun `every anomaly type has a method and a device type of its own`() {
        val expected = mapOf(
            RfSignalAnalyzer.RfAnomalyType.POSSIBLE_JAMMER to (DetectionMethod.RF_JAMMER to DeviceType.RF_JAMMER),
            RfSignalAnalyzer.RfAnomalyType.DRONE_DETECTED to (DetectionMethod.RF_DRONE to DeviceType.DRONE),
            RfSignalAnalyzer.RfAnomalyType.SURVEILLANCE_AREA to
                (DetectionMethod.RF_SURVEILLANCE_AREA to DeviceType.SURVEILLANCE_INFRASTRUCTURE),
            RfSignalAnalyzer.RfAnomalyType.UNUSUAL_ACTIVITY to (DetectionMethod.RF_UNUSUAL_ACTIVITY to DeviceType.RF_ANOMALY),
            RfSignalAnalyzer.RfAnomalyType.SIGNAL_INTERFERENCE to (DetectionMethod.RF_INTERFERENCE to DeviceType.RF_INTERFERENCE)
        )
        assertEquals(RfSignalAnalyzer.RfAnomalyType.entries.toSet(), expected.keys)
        expected.forEach { (type, pair) ->
            val detection = rfAnomalyToDetection(anomaly(type))
            assertEquals(pair.first, detection.detectionMethod)
            assertEquals(pair.second, detection.deviceType)
            assertEquals(DetectionProtocol.RF, detection.protocol)
        }
    }

    @Test
    fun `every stored anomaly is switched by an RF pattern toggle`() {
        RfSignalAnalyzer.RfAnomalyType.entries.forEach { type ->
            val method = rfAnomalyDetectionMethod(type)
            assertTrue(type.name, DetectionSettingsGate.rfPatternForMethod(method) != null)
            // The broadcast and the stored row go through the same toggle
            assertEquals(type.name, DetectionSettingsGate.rfPatternForMethod(method), DetectionSettingsGate.rfAnomalyPattern(type.name))
        }
    }

    @Test
    fun `labels say what was observed`() {
        RfSignalAnalyzer.RfAnomalyType.entries.forEach { type ->
            assertTrue(type.displayName.isNotBlank())
            assertTrue(type.baseScore in 1..100)
            val shown = anomaly(type).displayName
            assertFalse(shown, shown.contains("Detected", ignoreCase = true) && type == RfSignalAnalyzer.RfAnomalyType.POSSIBLE_JAMMER)
            assertFalse(shown, shown.contains("Hidden Transmitter", ignoreCase = true))
            assertFalse(shown, shown.contains("Spectrum", ignoreCase = true))
        }
    }

    @Test
    fun `drone is a WiFi row with the measured address and signal`() {
        val drone = RfSignalAnalyzer.DroneInfo(
            bssid = "60:60:1F:AA:BB:CC", ssid = "DJI-Mavic3-1234", manufacturer = "DJI",
            firstSeen = 1L, lastSeen = 2L, rssi = -58, latitude = 47.0, longitude = -122.0,
            estimatedDistance = "~20m"
        )
        val detection = rfDroneToDetection(drone)
        assertEquals(DetectionProtocol.WIFI, detection.protocol)
        assertEquals(DetectionMethod.RF_DRONE, detection.detectionMethod)
        assertEquals(DeviceType.DRONE, detection.deviceType)
        assertEquals("60:60:1F:AA:BB:CC", detection.macAddress)
        assertEquals("DJI-Mavic3-1234", detection.ssid)
        assertEquals(-58, detection.rssi)
        assertEquals("DJI", detection.manufacturer)
    }
}
