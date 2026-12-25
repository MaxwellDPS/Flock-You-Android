package com.flockyou.ui.screens

import com.flockyou.data.model.ThreatLevel
import com.flockyou.monitoring.GnssSatelliteMonitor
import com.flockyou.monitoring.GnssSatelliteMonitor.ConstellationType
import com.flockyou.monitoring.SatelliteMonitor
import com.flockyou.scanner.flipper.AutoReconnectState
import com.flockyou.scanner.flipper.FlipperClient
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.scanner.flipper.FlipperStatusResponse
import com.flockyou.scanner.flipper.FlipperSubGhzScanStatus
import com.flockyou.service.RfSignalAnalyzer
import com.flockyou.service.UltrasonicDetector
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.entries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Advanced mode is a superset (docs/ui-rework/advanced-data-manifest.md): every label/value row the old key/value
 * lists showed (the row builders, which simple mode still draws) must be shown by the visual groups too.
 */
class SensorTechnicalGroupsTest {

    private val dash = "—"

    private fun assertShown(rows: List<Pair<String, String?>>, groups: List<TechGroup>) {
        // A Fields row with no value is drawn by KeyValueRow as the dash, like the old row.
        val shown = groups.entries().map { (label, value) -> label to value.ifBlank { dash } }
        for ((label, value) in rows) {
            val expected = label to (value?.takeIf { it.isNotBlank() } ?: dash)
            assertTrue("missing $expected in $shown", expected in shown)
        }
    }

    private fun assertNoEmptyGroups(groups: List<TechGroup>) {
        groups.forEach { assertTrue("empty group ${it.title}", it.blocks.isNotEmpty()) }
    }

    // region GNSS

    private val fullStatus = GnssSatelliteMonitor.GnssEnvironmentStatus(
        timestamp = 1_700_000_000_000L,
        totalSatellites = 3,
        satellitesUsedInFix = 2,
        constellationCounts = mapOf(ConstellationType.GPS to 2, ConstellationType.GALILEO to 1),
        averageCn0DbHz = 38.25,
        hasFix = true,
        fixAccuracyMeters = 4.5f,
        hdop = 0.9f,
        vdop = 1.4f,
        pdop = 1.7f,
        spoofingRiskLevel = GnssSatelliteMonitor.SpoofingRiskLevel.MEDIUM,
        jammingDetected = true,
        hasRawMeasurements = true
    )

    private val satellites = listOf(
        GnssSatelliteMonitor.SatelliteInfo(5, ConstellationType.GPS, 41f, 60f, 120f, true, true, true),
        GnssSatelliteMonitor.SatelliteInfo(9, ConstellationType.GPS, 33f, 20f, 200f, true, false, true),
        GnssSatelliteMonitor.SatelliteInfo(11, ConstellationType.GALILEO, 29f, 35f, 300f, false, true, false)
    )

    @Test
    fun `gnss summary groups show every summary row, with and without optional values`() {
        for (status in listOf(fullStatus, GnssSatelliteMonitor.GnssEnvironmentStatus(timestamp = 1L))) {
            val rows = gnssSummaryRows(status)
            assertEquals(9, rows.size)
            assertShown(rows, gnssSummaryTechGroups(status))
        }
        assertEquals("38.3 dB-Hz", gnssSummaryRows(fullStatus).toMap()["Avg C/N0"])
        assertEquals("MEDIUM", gnssSummaryRows(fullStatus).toMap()["Spoofing risk"])
    }

    @Test
    fun `gnss summary puts C0 and DOPs on gauges`() {
        val gauges = gnssSummaryTechGroups(fullStatus).flatMap { it.blocks }.filterIsInstance<TechBlock.Gauge>()
        assertEquals(listOf("Avg C/N0", "HDOP", "VDOP", "PDOP"), gauges.map { it.label })
    }

    @Test
    fun `constellation distribution has one bar per constellation`() {
        val groups = gnssConstellationTechGroups(fullStatus, satellites)
        val distribution = groups.single().blocks.single() as TechBlock.Distribution
        assertEquals(listOf("GPS", "Galileo"), distribution.bars.map { it.label })
        assertTrue(distribution.bars.first().valueText.contains("2 sats (2 in fix)"))
        assertTrue(gnssConstellationTechGroups(null, emptyList()).isEmpty())
    }

    @Test
    fun `gnss measurement groups show every measurement row`() {
        val full = GnssSatelliteMonitor.GnssMeasurementData(
            timestamp = 1_700_000_000_000L,
            clockBiasNs = 2_500_000.0,
            clockDriftNsPerSec = 12.345,
            clockDiscontinuityCount = 2,
            measurementCount = 17,
            hasPseudorange = true,
            hasCarrierPhase = false,
            hasDoppler = true,
            multipathIndicators = listOf(0, 1, 1)
        )
        val empty = GnssSatelliteMonitor.GnssMeasurementData(timestamp = 1L)
        for (m in listOf(full, empty)) {
            assertShown(gnssMeasurementRows(m), gnssMeasurementTechGroups(m))
        }
        val rows = gnssMeasurementRows(full).toMap()
        assertEquals("2.50 ms", rows["Clock bias"])
        assertEquals("2", rows["Multipath satellites"])
        assertEquals(null, gnssMeasurementRows(empty).toMap()["Multipath satellites"])
    }

    private fun analysis() = GnssSatelliteMonitor.GnssAnomalyAnalysis(
        expectedConstellations = setOf(ConstellationType.GPS, ConstellationType.GALILEO),
        observedConstellations = setOf(ConstellationType.GPS),
        missingConstellations = setOf(ConstellationType.GALILEO),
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
        spoofingLikelihood = 62f,
        jammingLikelihood = 5f,
        spoofingIndicators = listOf("uniform C/N0"),
        jammingIndicators = emptyList(),
        crossConstellationConsistent = false,
        falsePositiveLikelihood = 33f,
        environmentType = "Urban Canyon",
        environmentConfidence = 0.75f,
        environmentGuidance = "Tall buildings reflect signals."
    )

    @Test
    fun `gnss analysis groups show every analysis row`() {
        val anomaly = GnssSatelliteMonitor.GnssAnomaly(
            id = "gnss-1",
            timestamp = 1_700_000_000_000L,
            type = GnssSatelliteMonitor.GnssAnomalyType.SPOOFING_DETECTED,
            severity = ThreatLevel.HIGH,
            confidence = GnssSatelliteMonitor.AnomalyConfidence.HIGH,
            description = "d",
            technicalDetails = "t",
            analysis = analysis()
        )
        val rows = gnssAnalysisRows(anomaly)
        assertEquals("62%", rows.toMap()["Spoofing likelihood"])
        assertEquals("No", rows.toMap()["Cross-constellation consistent"])
        val groups = gnssAnalysisTechGroups(anomaly)
        assertShown(rows, groups)
        assertTrue(groups.any { it.title == "Signal strength (C/N0)" })
    }

    // endregion

    // region Satellite

    private val cellInfo = SatelliteMonitor.SatelliteCellInfo(
        mcc = "310", mnc = "260", plmn = "310260", nci = 123456789L, tac = 4321, pci = 77, nrarfcn = 2_016_667,
        ssRsrp = -101, ssRsrq = null, ssSinr = 5, csiRsrp = null,
        signalStrength = SatelliteMonitor.NtnSignalStrength(level = 2, dbm = -108),
        isNtnBand = true, bandName = "n255", timestamp = 1_700_000_000_000L
    )

    private val connected = SatelliteMonitor.SatelliteConnectionState(
        isConnected = true,
        connectionType = SatelliteMonitor.SatelliteConnectionType.T_MOBILE_STARLINK,
        networkName = "T-Mobile SpaceX",
        operatorName = null,
        signalStrength = 3,
        lastUpdate = 1_700_000_000_000L,
        provider = SatelliteMonitor.SatelliteProvider.STARLINK,
        platformConfirmed = true,
        subscriptionId = 1,
        modemState = SatelliteMonitor.SatelliteModemState.CONNECTED,
        ntnSignalStrength = SatelliteMonitor.NtnSignalStrength(level = 3, dbm = null),
        nrarfcn = 2_016_667,
        satelliteManagerSupported = true,
        cellInfo = cellInfo,
        observation = SatelliteMonitor.SatelliteObservation(
            evaluated = true,
            operatorInfoReadable = true,
            registrationFlag = SatelliteMonitor.RegistrationFlagSource.PLATFORM,
            terrestrialSignalReadable = true,
            modemCallbacks = false,
            subscriptionsMonitored = 2
        )
    )

    private val bare = SatelliteMonitor.SatelliteConnectionState(lastUpdate = 1L)

    @Test
    fun `modem callbacks without the modem state are not shown as registered`() {
        fun row(modem: Boolean, any: Boolean) = satObservationRows(
            connected.copy(observation = connected.observation.copy(modemCallbacks = any, modemStateCallback = modem))
        ).single { it.label == "Satellite modem callbacks" }
        assertEquals("Registered", row(modem = true, any = true).value)
        assertTrue(row(modem = false, any = true).value.startsWith("Partly registered"))
        assertEquals("Not available on this install", row(modem = false, any = false).value)
    }

    @Test
    fun `satellite groups show every connection, raw API, cell and support row`() {
        for (state in listOf(connected, bare)) {
            for (api in listOf(28, 35)) {
                val groups = satelliteTechGroups(state, api)
                assertNoEmptyGroups(groups)
                assertShown(satConnectionParameterRows(state), groups)
                assertShown(satRawApiSections(state).flatMap { it.rows }, groups)
                assertShown(satCellInfoRows(state.cellInfo), groups)
                assertShown(satApiSupportRows(state, api).map { it.label to it.value }, groups)
                assertShown(satObservationRows(state).map { it.label to it.value }, groups)
                assertShown(satDataCollectionRows(state).map { it.label to it.value }, groups)
            }
        }
        val noState = satelliteTechGroups(null, 30)
        assertShown(satApiSupportRows(null, 30).map { it.label to it.value }, noState)
        assertShown(satDataCollectionRows(null).map { it.label to it.value }, noState)
    }

    @Test
    fun `satellite rows state how the link was identified and claim no timing or orbit`() {
        val rows = satConnectionParameterRows(connected).toMap()
        assertEquals("Android (registration flag or modem state)", rows["Identified by"])
        assertEquals("Network name only", satConnectionParameterRows(connected.copy(platformConfirmed = false)).toMap()["Identified by"])
        assertEquals("Unknown", rows["Operator"])
        assertEquals("24250 MHz", rows["Frequency"])
        val raw = satRawApiSections(connected).flatMap { it.rows }.toMap()
        assertEquals("true", raw["isConnected"])
        assertEquals("true", raw["platformConfirmed"])
        assertEquals("3/4", raw["level"])
        assertEquals("null", raw["dbm"])
        val labels = (rows.keys + raw.keys + satelliteTechGroups(connected, 35).map { it.title }).joinToString(" ").lowercase()
        for (unmeasured in listOf("rtt", "round-trip", "orbit", "capabilit")) {
            assertTrue(unmeasured, unmeasured !in labels)
        }
        val cell = satCellInfoRows(cellInfo).toMap()
        assertEquals("-101 dBm", cell["SS-RSRP"])
        assertEquals("null", cell["SS-RSRQ"])
        assertEquals(listOf("cellInfo" to "null"), satCellInfoRows(null))
    }

    @Test
    fun `observation rows say what this install can and cannot see`() {
        assertTrue(satObservationRows(null).isEmpty())
        assertTrue("nothing claimed before the first check", satObservationRows(bare).isEmpty())
        assertEquals(null, satObservationLimit(bare))
        assertEquals(null, satObservationLimit(connected))

        val rows = satObservationRows(connected).associate { it.label to it }
        assertEquals("Reported by Android", rows.getValue("Satellite registration flag").value)
        assertEquals(false, rows.getValue("Satellite modem callbacks").supported)
        assertEquals("2", rows.getValue("SIMs monitored").value)

        val nameOnly = connected.copy(
            observation = connected.observation.copy(registrationFlag = SatelliteMonitor.RegistrationFlagSource.UNAVAILABLE)
        )
        assertEquals(nameOnly.observation.nameOnly, satObservationLimit(nameOnly) != null)
        assertEquals("Not available", satObservationRows(nameOnly).associate { it.label to it.value }["Satellite registration flag"])
    }

    @Test
    fun `history card blocks show every raw event row`() {
        val events = listOf(
            SatelliteMonitor.SatelliteConnectionEvent(1L, SatelliteMonitor.SatelliteConnectionType.SKYLO_NTN, "Skylo", false, -112, 65_000L),
            SatelliteMonitor.SatelliteConnectionEvent(2L, SatelliteMonitor.SatelliteConnectionType.NONE, null, true, null, null)
        )
        for (event in events) {
            val shown = satHistoryEventBlocks(event).flatMap { it.entries() }
            satHistoryEventRows(event).forEach { assertTrue("missing $it", it in shown) }
        }
    }

    @Test
    fun `overview groups show every advanced overview row`() {
        val sat = SatelliteUiState(satelliteState = connected)
        val gnss = GnssUiState(
            gnssStatus = fullStatus,
            satellites = satellites,
            measurements = GnssSatelliteMonitor.GnssMeasurementData(clockDriftNsPerSec = -3.21, clockDiscontinuityCount = 1)
        )
        val now = 1_700_000_000_000L
        for ((s, g) in listOf(sat to gnss, SatelliteUiState() to GnssUiState())) {
            val model = satelliteOverviewModel(s, g, advanced = true, nowMs = now)
            val rows = satOverviewTechRows(s, g, model, 34, advanced = true)
            assertEquals(14, rows.size)
            assertShown(rows, satOverviewTechGroups(s, g, model, 34))
            assertEquals(10, satOverviewTechRows(s, g, model, 34, advanced = false).size)
        }
        val model = satelliteOverviewModel(sat, gnss, advanced = true, nowMs = now)
        val rows = satOverviewTechRows(sat, gnss, model, 34, advanced = true).toMap()
        assertEquals("Android 14 · satellite support declared", rows["Satellite API"])
        assertEquals(
            "Android 14 · no satellite support declared",
            satOverviewTechRows(SatelliteUiState(), GnssUiState(), model, 34, advanced = true).toMap()["Satellite API"]
        )
        assertEquals("-3.2 ns/s", rows["Clock drift"])
        assertEquals("0.9 / 1.4 / 1.7", rows["HDOP / VDOP / PDOP"])
    }

    // endregion

    // region Ultrasonic

    private fun beacon(anomalyReported: Boolean) = UltrasonicDetector.BeaconDetection(
        frequency = 18_500,
        firstDetected = 1_700_000_000_000L,
        lastDetected = 1_700_000_090_000L,
        peakAmplitudeDb = -42.5,
        detectionCount = 6,
        possibleSource = "Pulsed carrier",
        latitude = 47.6062,
        longitude = -122.3321,
        amplitudeHistory = listOf(-40.0, -42.0),
        anomalyReported = anomalyReported,
        confirmed = true,
        activeMs = 2_500L,
        longestBurstMs = 900L,
        lastDutyCycle = 0.4f,
        lastBurstCount = 3,
        lastMedianOnMs = 300L,
        lastMedianOffMs = 450L,
        toneFrequenciesHz = listOf(18_500)
    )

    @Test
    fun `beacon groups show every beacon detail row`() {
        val anomaly = UltrasonicDetector.UltrasonicAnomaly(
            id = "u-1",
            timestamp = 1_700_000_050_000L,
            type = UltrasonicDetector.UltrasonicAnomalyType.TRACKING_BEACON,
            severity = ThreatLevel.HIGH,
            confidence = UltrasonicDetector.AnomalyConfidence.HIGH,
            description = "d",
            technicalDetails = "t",
            frequency = 18_500,
            amplitudeDb = -42.5,
            latitude = null,
            longitude = null
        )
        val rows = listOf(
            UltrasonicBeaconRow(beacon(true), "Coded Ultrasonic Signal", ThreatLevel.HIGH, 3, anomaly),
            UltrasonicBeaconRow(
                beacon(false).copy(
                    latitude = null, firstDetected = 0L, lastMedianOnMs = null, toneFrequenciesHz = emptyList()
                ),
                "Pulsed carrier", null, 0, null
            )
        )
        for (row in rows) {
            assertShown(ultrasonicBeaconRows(row), ultrasonicBeaconTechGroups(row))
        }
        val first = ultrasonicBeaconRows(rows[0]).toMap()
        assertEquals("1 min", first["Heard for"])
        assertEquals("300 ms on · 450 ms off", first["On / off timing"])
        assertEquals("3", first["Separate places"])
        // No vendor attribution rows
        assertTrue(first.keys.none { it == "Known signature" || it == "Manufacturer" })
    }

    @Test
    fun `ultrasonic technical groups show every technical row`() {
        val status = UltrasonicDetector.UltrasonicStatus(
            isScanning = true,
            lastScanTime = 1_700_000_000_000L,
            noiseFloorDb = -88.0,
            ultrasonicActivityDetected = true,
            activeBeaconCount = 1,
            peakFrequency = 19_000,
            peakAmplitudeDb = -40.0,
            threatLevel = ThreatLevel.MEDIUM,
            captureHealthy = false,
            captureIssue = "The microphone is delivering silence.",
            sampleRateHz = 48_000,
            audioSource = "unprocessed",
            analysedLowHz = 17_500,
            analysedHighHz = 22_000,
            framesAnalysed = 0,
            framesSilent = 58,
            nearUltrasoundDeclared = true,
            micResponseLearnedFrames = 140,
            micResponseRangeDb = 7.2,
            jammerCheck = "No signature in the last scan"
        )
        val lists = UltrasonicLists(spectrumHeardHz = listOf(18_500, 19_000))
        val counts = UltrasonicRawCounts(anomalies = 3, beacons = 2, events = 5)
        for (s in listOf(status, null)) {
            for (refused in listOf(true, false)) {
                val rows = ultrasonicTechnicalRows(s, true, refused, lists, counts).flatMap { it.second }
                assertEquals(26, rows.size)
                assertShown(rows, ultrasonicTechnicalGroups(s, true, refused, lists, counts))
            }
        }
        val rows = ultrasonicTechnicalRows(status, false, false, lists, counts).flatMap { it.second }.toMap()
        assertEquals("19000 Hz · -40.0 dBFS", rows["Peak"])
        assertEquals("3 (0 unique)", rows["Anomalies"])
        // The capture setup and its health come from the detector, not from constants
        assertEquals("48000 Hz · frame 4096", rows["Sample rate"])
        assertEquals("No", rows["Capture working"])
        assertEquals("The microphone is delivering silence.", rows["Capture issue"])
        assertEquals("0 analysed · 0 clipped · 58 silent", rows["Frames (last scan)"])
        assertEquals("Learnt from 140 frames · bucket floors span 7.2 dB", rows["Microphone response"])
        assertEquals("No signature in the last scan", rows["Jammer check"])
        assertEquals(
            "Not learnt yet (one floor for the whole band)",
            ultrasonicMicResponseText(status.copy(micResponseLearnedFrames = 0, micResponseRangeDb = null))
        )
    }

    // endregion

    // region RF

    private fun flipper(ready: Boolean) = FlipperUiState(
        connectionState = if (ready) FlipperConnectionState.READY else FlipperConnectionState.DISCONNECTED,
        connectionType = if (ready) FlipperClient.ConnectionType.BLUETOOTH else FlipperClient.ConnectionType.NONE,
        status = if (ready) flipperStatus else null,
        detectionCount = 4,
        wipsAlertCount = 1,
        lastError = if (ready) null else "Timeout",
        autoReconnectState = AutoReconnectState(isReconnecting = !ready, attemptNumber = 2, lastAttemptTimestamp = 1_700_000_000_000L),
        connectionRssi = if (ready) -64 else null
    )

    private val flipperStatus = FlipperStatusResponse(
        protocolVersion = 2, wifiBoardConnected = true, subGhzReady = true, bleReady = false, irReady = false,
        nfcReady = true, batteryPercent = 15, uptimeSeconds = 3725, wifiScanCount = 10, subGhzDetectionCount = 3,
        bleScanCount = 7, irDetectionCount = 0, nfcDetectionCount = 1, wipsAlertCount = 2
    )

    private val subGhz = SubGhzActivity().plus(
        FlipperSubGhzScanStatus(
            timestamp = 1L, currentFrequency = 433_920_000L, currentPreset = 0, frequencyIndex = 1, totalFrequencies = 4,
            scanActive = true, decodeInProgress = false, jammingDetected = false, currentRssi = -72, hopCount = 3,
            detectionCount = 0, dwellTimeMs = 100
        ),
        nowMs = 1_700_000_000_000L
    )

    private val rfStatus = RfSignalAnalyzer.RfEnvironmentStatus(
        totalNetworks = 12, band24GHz = 7, band5GHz = 4, band6GHz = 1, averageSignalStrength = -68,
        noiseLevel = RfSignalAnalyzer.NoiseLevel.MODERATE, jammerSuspected = false, dronesDetected = 0,
        surveillanceCameras = 2, channelCongestion = RfSignalAnalyzer.ChannelCongestion.HEAVY,
        lastScanTime = 1_700_000_000_000L, environmentRisk = RfSignalAnalyzer.EnvironmentRisk.ELEVATED
    )

    @Test
    fun `rf groups show every flipper, sub-GHz and environment row`() {
        for (ready in listOf(true, false)) {
            for (activity in listOf(subGhz, SubGhzActivity())) {
                val input = RfFlipperTechInput(flipper(ready), isInstalling = !ready, installProgress = null, subGhz = activity)
                for (env in listOf(rfStatus, null)) {
                    val groups = rfScreenTechGroups(env, input)
                    assertNoEmptyGroups(groups)
                    assertShown(rfFlipperLinkRows(input, advanced = true), groups)
                    assertShown(rfSubGhzRows(activity, input.flipper.scanSchedulerStatus), groups)
                    assertShown(rfSubGhzBandRows(activity), groups)
                    if (env != null) assertShown(rfEnvironmentRows(env), groups) else assertShown(listOf("Radio environment" to RF_NO_SCAN_YET), groups)
                    if (activity.latest == null) assertShown(listOf("Sub-GHz scanner status" to RF_SUB_GHZ_STATUS_NONE), groups)
                    if (!rfFlipperShowsLinkBars(input.flipper)) assertShown(listOf("Bluetooth link" to RF_BLUETOOTH_LINK_ONLY), groups)
                }
            }
        }
        val noFlipper = rfScreenTechGroups(rfStatus, null)
        assertShown(rfEnvironmentRows(rfStatus), noFlipper)
        val bands = noFlipper.flatMap { it.blocks }.filterIsInstance<TechBlock.Distribution>().single()
        assertEquals(listOf("2.4 GHz", "5 GHz", "6 GHz"), bands.bars.map { it.label })
    }

    @Test
    fun `rf rows keep their old wording`() {
        val input = RfFlipperTechInput(flipper(true), false, null, subGhz)
        val rows = rfFlipperLinkRows(input, advanced = false).toMap()
        assertEquals("BLUETOOTH · READY", rows["Link"])
        assertEquals("Flock Bridge · running", rows["FAP"])
        assertTrue(rows.getValue("WIPS")!!.endsWith(" · 1 alerts (device 2)"))
        assertEquals(11, rfFlipperLinkRows(input, advanced = false).size)
        assertEquals(15, rfFlipperLinkRows(input, advanced = true).size)
        val sub = rfSubGhzRows(subGhz, input.flipper.scanSchedulerStatus).toMap()
        assertEquals("433.92 MHz · -72 dBm", sub["Current frequency"])
        assertEquals("frequency 2 of 4", sub["Hop list"])
        assertEquals("-72 dBm @433", sub["RSSI floor"])
    }

    @Test
    fun `flagged anomaly and drone groups show every detail row`() {
        val anomalies = listOf(
            RfSignalAnalyzer.RfAnomaly(
                id = "rf-1", timestamp = 1_700_000_000_000L, type = RfSignalAnalyzer.RfAnomalyType.POSSIBLE_JAMMER,
                severity = ThreatLevel.HIGH, confidence = RfSignalAnalyzer.AnomalyConfidence.HIGH, description = "d",
                technicalDetails = "Signal drop 40 dB", latitude = 1.0, longitude = 2.0,
                contributingFactors = listOf("Sudden drop", "All bands")
            ),
            RfSignalAnalyzer.RfAnomaly(
                id = "rf-2", timestamp = 1L, type = RfSignalAnalyzer.RfAnomalyType.SIGNAL_INTERFERENCE,
                severity = ThreatLevel.LOW, confidence = RfSignalAnalyzer.AnomalyConfidence.LOW, description = "d",
                technicalDetails = "", latitude = null, longitude = null
            )
        )
        for (anomaly in anomalies) {
            val shown = rfAnomalyTechGroups(anomaly).entries()
            rfAnomalyDetailRows(anomaly).forEach { assertTrue("missing ${it.key}", (it.key to it.value) in shown) }
            if (anomaly.contributingFactors.isNotEmpty()) {
                assertTrue(("Contributing factors" to anomaly.contributingFactors.joinToString("\n")) in shown)
            }
            if (anomaly.technicalDetails.isNotBlank()) assertTrue(("Details" to anomaly.technicalDetails) in shown)
        }
        val drone = RfSignalAnalyzer.DroneInfo(
            bssid = "60:60:1F:00:00:01", ssid = "DJI-Mavic", manufacturer = "DJI", firstSeen = 1_700_000_000_000L,
            lastSeen = 1_700_000_300_000L, rssi = -61, seenCount = 4, latitude = null, longitude = null,
            estimatedDistance = "~50 m"
        )
        assertShown(rfDroneDetailRows(drone), rfDroneTechGroups(drone))
    }

    // endregion

    // region Flipper

    @Test
    fun `flipper counter groups show every counter row`() {
        assertShown(flipperCounterRows(flipperStatus, advanced = true), flipperCounterTechGroups(flipperStatus))
        assertEquals(4, flipperCounterRows(flipperStatus, advanced = false).size)
        assertEquals("v2", flipperCounterRows(flipperStatus, advanced = true).toMap()["Protocol version"])
        for ((installing, progress) in listOf(true to "42%", false to null)) {
            assertShown(flipperInstallRows(installing, progress), listOf(flipperInstallTechGroup(installing, progress)))
        }
    }

    // endregion
}
