package com.flockyou.ui.components

import com.flockyou.ai.BleAnalysisData
import com.flockyou.ai.BleDeviceCategory
import com.flockyou.ai.EnrichedDetectorData
import com.flockyou.detection.tpms.TpmsFollowingAnalysis
import com.flockyou.monitoring.GnssSatelliteMonitor
import com.flockyou.service.CellularMonitor
import com.flockyou.service.RfSignalAnalyzer
import com.flockyou.service.RogueWifiMonitor
import com.flockyou.service.UltrasonicDetector
import com.flockyou.shannon.ShannonAnomaly
import com.flockyou.shannon.ShannonAnomalyType
import com.flockyou.shannon.ShannonSeverity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import com.flockyou.ui.components.viz.entries
import org.junit.Test

class EnrichedDataAdvancedTest {

    private fun List<RawField>.valueOf(label: String): String {
        val match = firstOrNull { it.key == label }
        assertTrue("missing row '$label' in ${map { it.key }}", match != null)
        return match!!.value
    }

    private fun List<RawField>.assertHas(vararg labels: String) {
        labels.forEach { valueOf(it) }
    }

    // region Fixtures

    private fun cellular(fp: Float = 12f, indicators: List<String> = listOf("Known carrier handoff")) =
        EnrichedDetectorData.Cellular(
            CellularMonitor.CellularAnomalyAnalysis(
                encryptionDowngradeChain = listOf("4G", "2G"),
                downgradeWithSignalSpike = true,
                downgradeWithNewTower = false,
                imsiCatcherScore = 55,
                distanceMeters = 12.5,
                speedKmh = 3.0,
                movementType = CellularMonitor.MovementType.WALKING,
                impossibleSpeed = false,
                timeBetweenSamplesMs = 65_000L,
                cellTrustScore = 20,
                cellSeenCount = 2,
                isInFamiliarArea = true,
                nearbyTrustedCells = 4,
                cellAgeSeconds = 3_600L,
                currentEncryption = CellularMonitor.EncryptionStrength.WEAK,
                previousEncryption = CellularMonitor.EncryptionStrength.STRONG,
                encryptionDowngraded = true,
                vulnerabilityNote = "A5/1",
                networkGenerationChange = "4G -> 2G",
                lacTacChanged = true,
                operatorChanged = false,
                isRoaming = false,
                signalDeltaDbm = 18,
                signalSpikeDetected = false,
                currentSignalDbm = -70,
                signalQuality = "Good",
                falsePositiveLikelihood = fp,
                fpIndicators = indicators,
                isLikely5gBeamSteering = true
            )
        )

    private fun gnss() = EnrichedDetectorData.Gnss(
        GnssSatelliteMonitor.GnssAnomalyAnalysis(
            expectedConstellations = setOf(GnssSatelliteMonitor.ConstellationType.GPS, GnssSatelliteMonitor.ConstellationType.GALILEO),
            observedConstellations = setOf(GnssSatelliteMonitor.ConstellationType.GPS),
            missingConstellations = setOf(GnssSatelliteMonitor.ConstellationType.GALILEO),
            unexpectedConstellation = false,
            constellationMatchScore = 50,
            historicalCn0Mean = 35.0,
            historicalCn0StdDev = 4.0,
            currentCn0Mean = 40.0,
            cn0DeviationSigmas = 1.25,
            cn0Anomalous = false,
            cn0TooUniform = true,
            cn0Variance = 0.1,
            cumulativeDriftNs = 1200L,
            driftTrend = GnssSatelliteMonitor.DriftTrend.STABLE,
            driftAnomalous = false,
            maxDriftInWindowNs = 300L,
            driftJumpCount = 1,
            geometryScore = 0.7f,
            elevationDistribution = "Normal",
            azimuthCoverage = 270f,
            lowElevHighSignalCount = 0,
            uniformityScore = 0.4f,
            signalSpikeCount = 2,
            signalDropCount = 1,
            spoofingLikelihood = 20f,
            jammingLikelihood = 5f,
            spoofingIndicators = listOf("uniform C/N0"),
            jammingIndicators = emptyList(),
            hdop = 1.2f
        )
    )

    private fun ultrasonic() = EnrichedDetectorData.Ultrasonic(
        UltrasonicDetector.BeaconAnalysis(
            peakAmplitudeDb = -30.0,
            avgAmplitudeDb = -35.0,
            amplitudeVariance = 2f,
            amplitudeProfile = UltrasonicDetector.AmplitudeProfile.STEADY,
            frequencyHz = 18_500,
            signalType = UltrasonicDetector.UltrasonicAnomalyType.RETAIL_BEACON,
            locationsDetected = 2,
            persistenceScore = 0.6f,
            followingUser = false,
            totalDetectionCount = 5,
            detectionDurationMs = 90_000L,
            noiseFloorDb = -70.0,
            snrDb = 35.0,
            trackingLikelihood = 40f,
            riskIndicators = listOf("pulsed"),
            measuredActiveMs = 2_500L,
            longestBurstMs = 800L,
            dutyCycle = 0.4f,
            burstCount = 3,
            medianOnMs = 300L,
            toneFrequenciesHz = listOf(18_500),
            whatItDoes = "Links your devices",
            recommendedAction = "Mute the TV"
        )
    )

    private fun wifiFollowing() = EnrichedDetectorData.WifiFollowing(
        RogueWifiMonitor.FollowingNetworkAnalysis(
            sightingCount = 4,
            distinctLocations = 3,
            avgTimeBetweenSightingsMs = 600_000L,
            timePattern = RogueWifiMonitor.TimePattern.RANDOM,
            trackingDurationMs = 3_600_000L,
            pathCorrelation = 0.8f,
            leadsUser = false,
            lagTimeMs = null,
            totalDistanceTraveledMeters = 4200.0,
            signalConsistency = 0.5f,
            signalTrend = RogueWifiMonitor.SignalTrend.STABLE,
            avgSignalStrength = -60,
            signalVariance = 3f,
            likelyMobile = true,
            vehicleMounted = true,
            possibleFootSurveillance = false,
            followingConfidence = 70f,
            followingDurationMs = 3_000_000L,
            riskIndicators = listOf("follows across town"),
            isLikelyPublicTransit = true
        )
    )

    private fun satellite() = EnrichedDetectorData.Satellite(
        detectorType = "NTN",
        metadata = linkedMapOf("provider" to "Starlink", "customKey" to "customValue"),
        signalCharacteristics = mapOf("rsrp" to "-110"),
        riskIndicators = emptyList(),
        timestamp = 1_700_000_000_000L
    )

    private fun rf(withHidden: Boolean) = EnrichedDetectorData.RfEnvironment(
        anomalyType = "HIDDEN_TRANSMITTER",
        anomalyConfidence = "MEDIUM",
        anomalyDescription = "Many hidden networks",
        contributingFactors = listOf("12 hidden"),
        totalNetworks = 30,
        hiddenNetworkCount = 12,
        avgSignalStrength = -70,
        signalVariance = 4f,
        suspiciousPatterns = emptyList(),
        rfThreatScore = 45,
        hiddenNetworkAnalysis = if (withHidden) {
            RfSignalAnalyzer.HiddenNetworkAnalysis(
                hiddenAvgSignalStrength = -55,
                visibleAvgSignalStrength = -72,
                hiddenSignalStrongerThanVisible = true,
                hiddenSignalVariance = 1.5f,
                signalClusterCount = 2,
                hiddenBand24Count = 8,
                hiddenBand5Count = 4,
                hiddenBand6Count = 0,
                predominantBand = "2.4 GHz",
                hiddenChannelDistribution = mapOf(6 to 5, 11 to 3),
                channelConcentration = true,
                hiddenOuiDistribution = mapOf("AA:BB:CC" to 4),
                sharedOuiCount = 4,
                knownSurveillanceOuiCount = 1,
                uniqueOuiCount = 3,
                persistentHiddenBssids = 6,
                newHiddenBssidsThisScan = 2,
                simultaneousAppearance = false,
                hiddenNearSurveillanceCameras = 1,
                openAndHiddenFromSameOui = 0
            )
        } else {
            null
        },
        environmentStatus = null,
        falsePositiveLikelihood = 10f,
        fpIndicators = emptyList()
    )

    private fun wifiSsid() = EnrichedDetectorData.WifiSsidMatch(
        ssid = "Flock-1234",
        bssid = "AA:BB:CC:DD:EE:FF",
        channel = 6,
        frequencyMhz = 2437,
        capabilities = "[WPA2-PSK-CCMP][ESS]",
        rssiDbm = -61,
        isHidden = false,
        ouiVendor = null,
        nearbyApCount = 14,
        matchedPatternDescription = "Flock Safety camera",
        detectionMethodName = "SSID_PATTERN",
        patternManufacturer = "Flock Safety",
        frequencyBand = "2.4 GHz"
    )

    private fun ble() = EnrichedDetectorData.Ble(
        BleAnalysisData(
            deviceName = "AirTag",
            macAddress = "11:22:33:44:55:66",
            manufacturer = "Apple",
            deviceCategory = BleDeviceCategory.values().first(),
            rssi = -60,
            advertisingRate = 2f,
            isConnectable = false,
            txPowerLevel = null,
            estimatedDistanceMeters = 1.5,
            serviceUuids = listOf("0000fd44-0000-1000-8000-00805f9b34fb"),
            manufacturerIds = listOf(0x004C),
            isTrackerDevice = true,
            trackerSightingCount = 3,
            distinctLocationCount = 2,
            isFollowingUser = false,
            durationMinutes = 42L,
            averageRssi = -62,
            rssiVariance = 2.0,
            isPossessionSignal = false,
            suspicionScore = 40,
            suspicionReasons = emptyList(),
            isBleSpam = false,
            spamType = null,
            spamEventsCount = 0,
            spamEventsPerSecond = 0f,
            falsePositiveLikelihood = 20f,
            fpIndicators = emptyList(),
            isLikelyConsumerDevice = true,
            isLikelyOwnDevice = false,
            isPassingBy = true
        )
    )

    private fun tpms() = EnrichedDetectorData.TpmsFollowing(
        TpmsFollowingAnalysis(
            sensorId = "0x1A2B3C4D",
            protocol = "Schrader",
            frequencyHz = 433_920_000L,
            firstSeen = 1_700_000_000_000L,
            lastSeen = 1_700_000_600_000L,
            sightings = 5,
            distinctLocations = 3,
            episodes = 2,
            days = 1,
            score = 60,
            ownVehicleCandidate = false,
            lastRssi = -80,
            lastPressureKpa = 230.0,
            lastTemperatureC = null,
            reasons = listOf("seen at 3 places")
        )
    )

    private fun shannon() = EnrichedDetectorData.Shannon(
        ShannonAnomaly(
            id = "anomaly-1",
            timestamp = 1_700_000_000_000L,
            type = ShannonAnomalyType.NULL_CIPHER,
            severity = ShannonSeverity.HIGH,
            confidence = 0.85f,
            description = "EEA0 negotiated",
            details = mapOf("cipher" to "EEA0")
        )
    )

    // endregion

    @Test
    fun `cellular rows include low FP likelihood and indicators`() {
        val rows = enrichedAdvancedRows(cellular(fp = 12f, indicators = listOf("Known carrier handoff")))
        assertEquals("12 %", rows.valueOf("False positive likelihood"))
        assertTrue(rows.valueOf("False positive indicators").contains("Known carrier handoff"))
    }

    @Test
    fun `cellular rows include every 15a field`() {
        val rows = enrichedAdvancedRows(cellular())
        rows.assertHas(
            "Downgrade with signal spike", "Downgrade with new tower", "Encryption downgraded", "Distance moved",
            "Speed", "Movement type", "Impossible speed", "Time between samples", "In familiar area",
            "Nearby trusted cells", "Cell age", "Current encryption", "Previous encryption", "Vulnerability note",
            "Network generation change", "LAC/TAC changed", "Operator changed", "Roaming", "Signal delta",
            "Signal spike detected", "Movement known", "Likely normal handoff", "Likely carrier behaviour",
            "Likely edge coverage", "Likely 5G beam steering"
        )
        assertEquals("Walking", rows.valueOf("Movement type"))
        assertEquals("Yes", rows.valueOf("Likely 5G beam steering"))
    }

    @Test
    fun `cellular empty FP indicators still render a row`() {
        val rows = enrichedAdvancedRows(cellular(fp = 0f, indicators = emptyList()))
        assertEquals("none", rows.valueOf("False positive indicators"))
    }

    @Test
    fun `gnss rows include every 15a field`() {
        val rows = enrichedAdvancedRows(gnss())
        rows.assertHas(
            "Expected constellations", "Observed constellations", "Missing constellations", "Unexpected constellation",
            "Constellation match score", "Historical C/N0 mean", "Historical C/N0 std dev", "C/N0 deviation",
            "C/N0 anomalous", "C/N0 too uniform", "Cumulative clock drift", "Drift trend", "Drift anomalous",
            "Max drift in window", "Drift jumps", "Geometry score", "Elevation distribution", "Azimuth coverage",
            "Low-elevation high-signal satellites", "Uniformity score", "Signal spikes", "Signal drops",
            "Jamming indicators", "Cross-constellation count", "Cross-constellation consistent",
            "All constellations identical signals", "Cross-constellation spoofing adjustment",
            "Likely normal operation", "Likely urban multipath", "Likely indoor signal loss", "Has fix", "HDOP",
            "PDOP", "Environment guidance"
        )
        assertEquals("Galileo", rows.valueOf("Missing constellations"))
        assertEquals("", rows.valueOf("PDOP"))
    }

    @Test
    fun `ultrasonic rows include every 15a field`() {
        val rows = enrichedAdvancedRows(ultrasonic())
        rows.assertHas(
            "Measured signal", "Signal type", "Average amplitude", "Level variance", "Level pattern",
            "Persistence score", "First to last heard", "Noise floor", "Above noise floor",
            "Measured on-time", "Longest run", "Duty cycle (last scan)", "On-runs (last scan)",
            "Typical on time", "Typical off time", "Confirmed within one scan", "Tones",
            "Other signals in scan", "Wideband, no distinct tone", "Steady unmodulated tone", "Frequency spread",
            "Frequency stable", "Modulation seen", "Sweep rate", "What it can mean",
            "Recommended action", "Heard at several places"
        )
        assertEquals("Links your devices", rows.valueOf("What it can mean"))
        assertEquals("1m 30s (90000 ms)", rows.valueOf("First to last heard"))
        // Not measured: an empty row, never an invented value
        assertEquals("", rows.valueOf("Typical off time"))
        assertEquals("", rows.valueOf("Modulation seen"))
        // No vendor attribution is shown anywhere
        assertTrue(rows.none { it.key.contains("Matched source") || it.key.contains("Source category") })
    }

    @Test
    fun `wifi following rows include every field`() {
        val rows = enrichedAdvancedRows(wifiFollowing())
        rows.assertHas(
            "Average time between sightings", "Time pattern", "Tracking duration", "Leads user", "Lag time",
            "Total distance travelled", "Signal trend", "Signal variance", "Following duration", "Risk indicators",
            "Likely neighbour network", "Likely mobile hotspot", "Likely commuter device", "Likely public transit"
        )
        assertEquals("Yes", rows.valueOf("Likely public transit"))
    }

    @Test
    fun `satellite rows include every metadata and signal key and the timestamp`() {
        val rows = enrichedAdvancedRows(satellite())
        assertEquals("Starlink", rows.valueOf("Metadata: provider"))
        assertEquals("customValue", rows.valueOf("Metadata: customKey"))
        assertEquals("-110", rows.valueOf("Signal: rsrp"))
        assertTrue(rows.valueOf("Timestamp").contains("1700000000000"))
    }

    @Test
    fun `rf environment rows include anomaly fields and the whole hidden network analysis`() {
        val rows = enrichedAdvancedRows(rf(withHidden = true))
        rows.assertHas(
            "Anomaly type", "Anomaly confidence", "Anomaly description", "Contributing factors", "Environment status",
            "Based on Wi-Fi proxy data", "Hidden: average signal", "Hidden: visible average signal",
            "Hidden: stronger than visible", "Hidden: signal variance", "Hidden: signal clusters",
            "Hidden: 2.4 / 5 / 6 GHz", "Hidden: predominant band", "Hidden: channel distribution",
            "Hidden: channel concentration", "Hidden: OUI distribution", "Hidden: shared OUI count",
            "Hidden: surveillance vendor OUIs", "Hidden: unique OUIs", "Hidden: persistent BSSIDs",
            "Hidden: new BSSIDs this scan", "Hidden: appeared simultaneously", "Hidden: near surveillance cameras",
            "Hidden: open and hidden from same OUI"
        )
        assertEquals("6: 5\n11: 3", rows.valueOf("Hidden: channel distribution"))
    }

    @Test
    fun `rf environment without hidden analysis keeps a not-available row`() {
        val rows = enrichedAdvancedRows(rf(withHidden = false))
        assertEquals("", rows.valueOf("Hidden network analysis"))
    }

    @Test
    fun `wifi ssid rows include bssid, frequency, capabilities and pattern fields`() {
        val rows = enrichedAdvancedRows(wifiSsid())
        rows.assertHas(
            "BSSID", "Frequency", "Capabilities", "Nearby access points", "Detection method", "Pattern manufacturer"
        )
        assertEquals("2437 MHz", rows.valueOf("Frequency"))
        assertEquals("", rows.valueOf("OUI vendor"))
    }

    @Test
    fun `ble rows include every 15a field`() {
        val rows = enrichedAdvancedRows(ble())
        rows.assertHas(
            "Device name", "MAC address", "Manufacturer", "Device category", "Connectable", "TX power",
            "Service UUIDs", "Manufacturer IDs", "Duration", "Average RSSI", "RSSI variance", "Possession signal",
            "Spam events", "Likely consumer device", "Likely own device", "Passing by"
        )
        assertEquals("0x004C", rows.valueOf("Manufacturer IDs"))
    }

    @Test
    fun `tpms rows include frequency, times, rssi, pressure and temperature`() {
        val rows = enrichedAdvancedRows(tpms())
        rows.assertHas("Frequency", "First seen", "Last seen", "Last RSSI", "Last pressure", "Last temperature")
        assertEquals("433920000 Hz (433.92 MHz)", rows.valueOf("Frequency"))
        assertEquals("230.0 kPa", rows.valueOf("Last pressure"))
    }

    @Test
    fun `shannon rows include every anomaly field and simple rows show type and description`() {
        val data = shannon()
        val rows = enrichedAdvancedRows(data)
        rows.assertHas("Anomaly ID", "Timestamp", "Type", "Severity", "Confidence", "Description")
        assertEquals("EEA0", rows.valueOf("Detail: cipher"))
        assertEquals("85 %", rows.valueOf("Confidence"))

        val simple = shannonSimpleRows(data)
        assertEquals("Null Cipher Negotiated", simple.valueOf("Anomaly"))
        assertEquals("EEA0 negotiated", simple.valueOf("Description"))
    }

    @Test
    fun `raw fallback covers every enriched field`() {
        // The section always ends with RawFieldsSection(obj = enrichedData); unknown keys must survive flattening.
        val fields = flattenRawFields(satellite())
        assertTrue(fields.any { it.key == "metadata.customKey" && it.value == "customValue" })
        assertTrue(fields.any { it.key == "signalCharacteristics.rsrp" })
    }

    // region Visual panel contract: every row of enrichedAdvancedRows is drawn by enrichedTechGroups

    private fun allSamples(): List<EnrichedDetectorData> = listOf(
        cellular(), cellular(fp = 80f, indicators = emptyList()), gnss(), ultrasonic(), wifiFollowing(), satellite(),
        rf(withHidden = true), rf(withHidden = false), wifiSsid(), ble(), tpms(), shannon()
    )

    /** A tile shows a missing value as an em dash where the row showed nothing. */
    private fun normalise(value: String) = if (value == com.flockyou.ui.components.TECH_NOT_AVAILABLE) "" else value

    @Test
    fun `visual groups show every advanced row with the same value`() {
        for (data in allSamples()) {
            val shown = enrichedTechGroups(data).entries().groupBy({ it.first }, { normalise(it.second) })
            for (row in enrichedAdvancedRows(data)) {
                val values = shown[row.key]
                assertTrue("${data::class.simpleName}: '${row.key}' not drawn", values != null)
                assertTrue(
                    "${data::class.simpleName}: '${row.key}' drawn as $values, row says '${row.value}'",
                    values!!.contains(row.value)
                )
            }
        }
    }

    @Test
    fun `every visual group has blocks`() {
        for (data in allSamples()) {
            val groups = enrichedTechGroups(data)
            assertTrue(groups.isNotEmpty())
            groups.forEach { assertTrue("${data::class.simpleName}: empty group ${it.title}", it.blocks.isNotEmpty()) }
        }
    }

    // endregion
}
