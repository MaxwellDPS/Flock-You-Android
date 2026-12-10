package com.flockyou.service

import com.flockyou.data.DetectionSettings
import com.flockyou.data.ProtectionPreset
import com.flockyou.data.WifiPattern
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.MatchedPatterns
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.OwnDeviceMatcher
import com.flockyou.detection.ThreatScoring
import com.flockyou.scanner.monitor.BeaconInconsistency
import com.flockyou.scanner.monitor.ChannelReservationFlood
import com.flockyou.scanner.monitor.KarmaResponder
import com.flockyou.scanner.monitor.MonitorFrameAggregator
import com.flockyou.scanner.monitor.MonitorTestFrames as F
import com.flockyou.scanner.monitor.ProbeRequestMatch
import com.flockyou.scanner.monitor.RawFrameDetectors
import com.flockyou.scanner.monitor.RawFrameTestFrames as R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiRawFrameReportsTest {

    private val ap = "AA:BB:CC:00:00:01"

    // ==================== Anomalies ====================

    @Test
    fun `karma report names the address, lists the names and uses the karma anomaly type`() {
        val report = WifiRawFrameReports.karma(KarmaResponder(ap, listOf("Home", "Cafe", "Airport"), -50, high = false))
        assertEquals(RogueWifiMonitor.WifiAnomalyType.KARMA_ATTACK, report.type)
        assertEquals(RogueWifiMonitor.AnomalyConfidence.MEDIUM, report.confidence)
        assertEquals(ap, report.bssid)
        assertNull(report.ssid)
        assertTrue(report.description.contains("3 different network names"))
        assertTrue(report.factors.any { it.contains("\"Home\" / \"Cafe\" / \"Airport\"") })
        assertEquals(WifiRawFrameReports.RAW_FRAME_SOURCE_LINE, report.factors.last())
    }

    @Test
    fun `a long list of names is shortened and a high responder is high confidence`() {
        val report = WifiRawFrameReports.karma(KarmaResponder(ap, (1..12).map { "Net$it" }, null, high = true))
        assertEquals(RogueWifiMonitor.AnomalyConfidence.HIGH, report.confidence)
        assertTrue(report.factors.any { it.endsWith("and 7 more") })
        assertFalse(report.factors.any { it.contains("Net6") })
    }

    @Test
    fun `inconsistency reports are evil twin anomalies with their own cooldown key per kind`() {
        val security = WifiRawFrameReports.inconsistency(BeaconInconsistency(BeaconInconsistency.Kind.SECURITY, ap, "Home", signalDbm = -40))
        val name = WifiRawFrameReports.inconsistency(BeaconInconsistency(BeaconInconsistency.Kind.SSID, ap, "Home", otherSsid = "Free WiFi", signalDbm = -40))
        val channel = WifiRawFrameReports.inconsistency(BeaconInconsistency(BeaconInconsistency.Kind.CHANNEL, ap, "Home", channels = listOf(1, 11), signalDbm = null))
        for (report in listOf(security, name, channel)) {
            assertEquals(RogueWifiMonitor.WifiAnomalyType.EVIL_TWIN, report.type)
            assertEquals(ap, report.bssid)
            assertEquals("Home", report.ssid)
        }
        assertEquals(RogueWifiMonitor.AnomalyConfidence.HIGH, security.confidence)
        assertEquals(RogueWifiMonitor.AnomalyConfidence.MEDIUM, name.confidence)
        assertEquals(RogueWifiMonitor.AnomalyConfidence.MEDIUM, channel.confidence)
        assertEquals(3, setOf(security.cooldownKey, name.cooldownKey, channel.cooldownKey).size)
        assertTrue(name.description.contains("\"Free WiFi\""))
        assertTrue(channel.technicalDetails.contains("channels 1 and 11"))
    }

    @Test
    fun `factor lines carry no commas because the anomaly path joins them with commas`() {
        val reports = listOf(
            WifiRawFrameReports.karma(KarmaResponder(ap, (1..12).map { "Net$it" }, null, high = true)),
            WifiRawFrameReports.inconsistency(BeaconInconsistency(BeaconInconsistency.Kind.SECURITY, ap, "Home", signalDbm = null)),
            WifiRawFrameReports.inconsistency(BeaconInconsistency(BeaconInconsistency.Kind.SSID, ap, "Home", otherSsid = "B", signalDbm = null)),
            WifiRawFrameReports.inconsistency(BeaconInconsistency(BeaconInconsistency.Kind.CHANNEL, ap, "Home", channels = listOf(1, 6), signalDbm = null))
        )
        for (report in reports) for (line in report.factors) assertFalse(line, line.contains(","))
    }

    // ==================== Channel flood ====================

    @Test
    fun `flood detection is a WiFi jammer row keyed on the channel`() {
        val flood = ChannelReservationFlood(2437, frames = 40, reservedMs = 1310, rtsFrames = 0, ctsFrames = 40, signalDbm = -45, high = false)
        val d = WifiRawFrameReports.floodDetection(flood, 1.0, 2.0, 5_000)
        assertEquals(DetectionProtocol.WIFI, d.protocol)
        assertEquals(DetectionMethod.WIFI_CHANNEL_RESERVATION_FLOOD, d.detectionMethod)
        assertEquals(DeviceType.RF_JAMMER, d.deviceType)
        assertEquals("rts-cts-flood:2437", d.macAddress)
        assertEquals("WiFi channel jamming (channel 6)", d.deviceName)
        assertEquals(ThreatLevel.MEDIUM, d.threatLevel)
        assertEquals(d, ThreatScoring.reconcile(d))
        assertEquals(-45, d.rssi)
        val lines = MatchedPatterns.parse(d.matchedPatterns)
        assertTrue(lines[0].startsWith("40 RTS/CTS frames each reserving the channel for 30 ms or more within 10 seconds"))
        assertTrue(lines[1].endsWith("about 1 second"))
        // Same channel again is the same row
        assertEquals(d.macAddress, WifiRawFrameReports.floodDetection(flood.copy(frames = 300, high = true), null, null, 9_000).macAddress)
    }

    @Test
    fun `high flood is high and a missing signal or channel is unknown, not a value`() {
        val flood = ChannelReservationFlood(0, frames = 300, reservedMs = 900, rtsFrames = 300, ctsFrames = 0, signalDbm = null, high = true)
        val d = WifiRawFrameReports.floodDetection(flood, null, null, 5_000)
        assertEquals(ThreatLevel.HIGH, d.threatLevel)
        assertEquals(d, ThreatScoring.reconcile(d))
        assertEquals(0, d.rssi)
        assertEquals(SignalStrength.UNKNOWN, d.signalStrength)
        assertEquals("WiFi channel jamming", d.deviceName)
        assertTrue(MatchedPatterns.parse(d.matchedPatterns)[1].endsWith("900 ms"))
    }

    @Test
    fun `a channel flood cannot be marked as an own device and has its own toggle`() {
        val flood = ChannelReservationFlood(2437, 40, 1310, 0, 40, -45, false)
        val d = WifiRawFrameReports.floodDetection(flood, null, null, 5_000)
        assertTrue(OwnDeviceMatcher.isBehavioural(d))
        assertEquals(WifiPattern.CHANNEL_RESERVATION_FLOOD, DetectionSettingsGate.patternFor(d))
        val off = DetectionSettings(enabledWifiPatterns = WifiPattern.values().toSet() - WifiPattern.CHANNEL_RESERVATION_FLOOD)
        assertFalse(DetectionSettingsGate.allows(d, off))
        assertTrue(DetectionSettingsGate.allows(d, DetectionSettings()))
    }

    // ==================== Probe request match ====================

    private fun probeMatch(ssid: String = "Cellebrite_UFED", devices: Int = 2) =
        ProbeRequestMatch(ssid, DetectionPatterns.matchSsidPattern(ssid)!!, devices, -55, 2437)

    @Test
    fun `probe match says it is a client and stores no device address`() {
        val d = WifiRawFrameReports.probeDetection(probeMatch(), 1.0, 2.0, 5_000)
        assertEquals(DetectionMethod.WIFI_PROBE_REQUEST_MATCH, d.detectionMethod)
        assertEquals(DetectionProtocol.WIFI, d.protocol)
        // A client, not the forensics tool itself
        assertEquals(DeviceType.UNKNOWN_SURVEILLANCE, d.deviceType)
        assertEquals("Device looking for \"Cellebrite_UFED\"", d.deviceName)
        assertEquals("probe-for:Cellebrite_UFED", d.macAddress)
        // Not in the SSID column: it must not merge with the row of a real network of that name
        assertNull(d.ssid)
        assertNull(d.manufacturer)
        val lines = MatchedPatterns.parse(d.matchedPatterns)
        assertTrue(lines[0].contains("not the network itself"))
        assertTrue(lines.any { it.startsWith("Network name matches: Cellebrite") })
        assertTrue(lines.any { it.startsWith("2 devices asked for it") })
    }

    @Test
    fun `probe match is low at most and its level and score agree`() {
        val strong = WifiRawFrameReports.probeDetection(probeMatch(), null, null, 5_000)
        assertEquals(ThreatLevel.LOW, strong.threatLevel)
        assertEquals(strong, ThreatScoring.reconcile(strong))
        val weakPattern = DetectionPatterns.matchSsidPattern("Cellebrite_UFED")!!.copy(threatScore = 60)
        val weak = WifiRawFrameReports.probeDetection(ProbeRequestMatch("X", weakPattern, 1, null, null), null, null, 5_000)
        assertEquals(ThreatLevel.INFO, weak.threatLevel)
        assertEquals(weak, ThreatScoring.reconcile(weak))
    }

    @Test
    fun `probe match has its own toggle, on in balanced and paranoid, off in essential`() {
        val d = WifiRawFrameReports.probeDetection(probeMatch(), null, null, 5_000)
        assertEquals(WifiPattern.PROBE_REQUEST_MATCH, DetectionSettingsGate.patternFor(d))
        assertTrue(WifiPattern.PROBE_REQUEST_MATCH in ProtectionPreset.BALANCED.getEnabledWifiPatterns())
        assertTrue(WifiPattern.PROBE_REQUEST_MATCH in ProtectionPreset.PARANOID.getEnabledWifiPatterns())
        assertFalse(WifiPattern.PROBE_REQUEST_MATCH in ProtectionPreset.ESSENTIAL.getEnabledWifiPatterns())
        for (preset in listOf(ProtectionPreset.ESSENTIAL, ProtectionPreset.BALANCED, ProtectionPreset.PARANOID)) {
            assertTrue(preset.name, WifiPattern.CHANNEL_RESERVATION_FLOOD in preset.getEnabledWifiPatterns())
        }
    }

    // ==================== Frames to findings ====================

    private fun MonitorFrameAggregator.feed(frame: ByteArray, frequency: Int = 2437) =
        onRecord(F.record(frame, F.radiotap(frequency, -50)))

    @Test
    fun `frames of a karma responder, a twin, a flood and a probing client give one finding each`() {
        val agg = MonitorFrameAggregator()
        val detectors = RawFrameDetectors()
        val pineapple = "AA:BB:CC:00:00:07"
        val twin = "AA:BB:CC:00:00:09"
        var findings = detectors.evaluate(agg.drain(0), 0)
        for (window in 1..2) {
            for (name in listOf("Home", "Cafe", "Airport", "Hotel")) agg.feed(F.beacon(pineapple, name, probeResponse = true))
            agg.feed(F.beacon(twin, "Office", dsChannel = 1, extra = F.rsn(2)), frequency = 2412)
            agg.feed(F.beacon(twin, "Office", dsChannel = 11, capability = 0x0001), frequency = 2462)
            repeat(30) { agg.feed(R.cts("02:00:00:00:00:01", 32767), frequency = 5180) }
            agg.feed(F.probeRequest("DA:A1:19:00:00:01", "Cellebrite_UFED"))
            agg.feed(F.probeRequest("DA:A1:19:00:00:01", "MyHomeWifi"))
            // Ordinary surroundings
            agg.feed(F.beacon(ap, "Home", dsChannel = 6, extra = F.rsn(2)))
            repeat(200) { agg.feed(R.rts("10:20:30:40:50:60", ap, 1500)) }
            findings = detectors.evaluate(agg.drain(window * 10_000L), window * 10_000L)
        }
        assertEquals(pineapple, findings.karmaResponders.single().bssid)
        assertEquals(
            setOf(BeaconInconsistency.Kind.SECURITY, BeaconInconsistency.Kind.CHANNEL),
            findings.beaconInconsistencies.filter { it.bssid == twin }.mapTo(HashSet()) { it.kind }
        )
        assertTrue(findings.beaconInconsistencies.all { it.bssid == twin })
        assertEquals(5180, findings.reservationFloods.single().frequencyMhz)
        // Reported in the first window, not again ten seconds later
        assertTrue(findings.probeMatches.isEmpty())
    }

    @Test
    fun `ordinary surroundings give no findings`() {
        val agg = MonitorFrameAggregator()
        val detectors = RawFrameDetectors()
        for (window in 1..6) {
            for (i in 0 until 30) {
                val bssid = "AA:BB:CC:00:01:%02X".format(i)
                agg.feed(F.beacon(bssid, "Net$i", dsChannel = 1 + i % 11, extra = F.rsn(2)))
                agg.feed(F.beacon(bssid, "Net$i", dsChannel = 1 + i % 11, extra = F.rsn(2), probeResponse = true))
            }
            agg.feed(F.beacon("AA:BB:CC:00:02:01", ""))
            agg.feed(F.beacon("AA:BB:CC:00:02:01", "Hidden One", probeResponse = true))
            agg.feed(F.probeRequest("DA:A1:19:00:00:01", "MyHomeWifi"))
            agg.feed(F.probeRequest("10:20:30:40:50:60", "eduroam"))
            repeat(500) { agg.feed(R.rts("10:20:30:40:50:60", ap, 2400)) }
            repeat(500) { agg.feed(R.cts(ap, 2000)) }
            repeat(5) { agg.feed(R.cts(ap, 32767)) }
            val findings = detectors.evaluate(agg.drain(window * 10_000L), window * 10_000L)
            assertTrue("window $window: $findings", findings.isEmpty)
        }
    }

    @Test
    fun `probes are not looked at when the caller says so`() {
        val agg = MonitorFrameAggregator()
        agg.feed(F.probeRequest("DA:A1:19:00:00:01", "Cellebrite_UFED"))
        val batch = agg.drain(10_000)
        assertTrue(RawFrameDetectors().evaluate(batch, 10_000, matchProbes = false).probeMatches.isEmpty())
        assertEquals(1, RawFrameDetectors().evaluate(batch, 10_000).probeMatches.size)
    }
}
