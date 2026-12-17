package com.flockyou.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.flockyou.ai.EnrichedDetectorData
import java.util.Locale

/*
 * Advanced-mode rows of the "Enriched Analysis" section (manifest 3f and 15a).
 *
 * [enrichedAdvancedRows] is pure (no Android imports): the per-subtype value list, kept as the contract of what the
 * panel must show. [EnrichedDataTechnicalDetails] draws the same values visually ([enrichedTechGroups]) and ends
 * with a folded [RawFieldsSection] over the whole enriched object. Nothing is filtered.
 */

/**
 * Advanced-only "Technical details" block of [EnrichedDataSection]: the [enrichedTechGroups] gauges, flags and
 * tiles, then every enriched field as a folded raw fallback. Renders nothing in simple mode.
 */
@Composable
internal fun EnrichedDataTechnicalDetails(enrichedData: EnrichedDetectorData) {
    val groups = remember(enrichedData) { enrichedTechGroups(enrichedData) }
    TechnicalDetailsSection(visibleInSimpleMode = false, subtitle = "Every measurement behind this analysis") {
        com.flockyou.ui.components.viz.TechGroups(groups)
        RawFieldsSection(obj = enrichedData, title = "All enriched fields", initiallyExpanded = false)
    }
}

/**
 * Labelled advanced rows for [data], one list per subtype. Includes the fields the curated widgets do not show
 * (manifest 15a) and the curated ones in exact form. A nullable value renders as "not available", never dropped.
 */
internal fun enrichedAdvancedRows(data: EnrichedDetectorData): List<RawField> = when (data) {
    is EnrichedDetectorData.Cellular -> cellularRows(data)
    is EnrichedDetectorData.Gnss -> gnssRows(data)
    is EnrichedDetectorData.Ultrasonic -> ultrasonicRows(data)
    is EnrichedDetectorData.WifiFollowing -> wifiFollowingRows(data)
    is EnrichedDetectorData.Satellite -> satelliteRows(data)
    is EnrichedDetectorData.RfEnvironment -> rfEnvironmentRows(data)
    is EnrichedDetectorData.WifiSsidMatch -> wifiSsidRows(data)
    is EnrichedDetectorData.Ble -> bleRows(data)
    is EnrichedDetectorData.TpmsFollowing -> tpmsRows(data)
    is EnrichedDetectorData.Shannon -> shannonAdvancedRows(data)
}

/** Shannon rows shown in simple mode too (manifest 15a: type and description). */
internal fun shannonSimpleRows(data: EnrichedDetectorData.Shannon): List<RawField> = listOf(
    RawField("Anomaly", data.anomaly.type.displayName),
    RawField("Description", data.anomaly.description)
)

// region Per-subtype rows

private fun cellularRows(data: EnrichedDetectorData.Cellular): List<RawField> {
    val a = data.analysis
    return rows {
        add("IMSI catcher score", "${a.imsiCatcherScore}/100")
        add("Encryption chain", enrichedList(a.encryptionDowngradeChain, " -> "))
        add("Downgrade with signal spike", enrichedYesNo(a.downgradeWithSignalSpike))
        add("Downgrade with new tower", enrichedYesNo(a.downgradeWithNewTower))
        add("Encryption downgraded", enrichedYesNo(a.encryptionDowngraded))
        add("Current encryption", a.currentEncryption.displayName)
        add("Previous encryption", a.previousEncryption?.displayName)
        add("Vulnerability note", a.vulnerabilityNote)
        add("Network generation change", a.networkGenerationChange)
        add("LAC/TAC changed", enrichedYesNo(a.lacTacChanged))
        add("Operator changed", enrichedYesNo(a.operatorChanged))
        add("Roaming", enrichedYesNo(a.isRoaming))
        add("Signal", "${a.currentSignalDbm} dBm (${a.signalQuality})")
        add("Signal delta", "${a.signalDeltaDbm} dB")
        add("Signal spike detected", enrichedYesNo(a.signalSpikeDetected))
        add("Distance moved", "%.1f m".format(Locale.US, a.distanceMeters))
        add("Speed", "%.1f km/h".format(Locale.US, a.speedKmh))
        add("Movement type", a.movementType.displayName)
        add("Movement known", enrichedYesNo(a.movementKnown))
        add("Impossible speed", enrichedYesNo(a.impossibleSpeed))
        add("Time between samples", enrichedDuration(a.timeBetweenSamplesMs))
        add("Cell trust", "${a.cellTrustScore}/100")
        add("Cell seen count", a.cellSeenCount.toString())
        add("In familiar area", enrichedYesNo(a.isInFamiliarArea))
        add("Nearby trusted cells", a.nearbyTrustedCells.toString())
        add("Cell age", enrichedDuration(a.cellAgeSeconds * 1000L))
        add("False positive likelihood", enrichedPercent(a.falsePositiveLikelihood))
        add("False positive indicators", enrichedList(a.fpIndicators))
        add("Likely normal handoff", enrichedYesNo(a.isLikelyNormalHandoff))
        add("Likely carrier behaviour", enrichedYesNo(a.isLikelyCarrierBehavior))
        add("Likely edge coverage", enrichedYesNo(a.isLikelyEdgeCoverage))
        add("Likely 5G beam steering", enrichedYesNo(a.isLikely5gBeamSteering))
    }
}

private fun gnssRows(data: EnrichedDetectorData.Gnss): List<RawField> {
    val a = data.analysis
    return rows {
        add("Expected constellations", enrichedList(a.expectedConstellations.map { it.displayName }))
        add("Observed constellations", enrichedList(a.observedConstellations.map { it.displayName }))
        add("Missing constellations", enrichedList(a.missingConstellations.map { it.displayName }))
        add("Unexpected constellation", enrichedYesNo(a.unexpectedConstellation))
        add("Constellation match score", "${a.constellationMatchScore}/100")
        add("Historical C/N0 mean", "%.2f dB-Hz".format(Locale.US, a.historicalCn0Mean))
        add("Historical C/N0 std dev", "%.2f dB-Hz".format(Locale.US, a.historicalCn0StdDev))
        add("Current C/N0 mean", "%.2f dB-Hz".format(Locale.US, a.currentCn0Mean))
        add("C/N0 variance", "%.3f".format(Locale.US, a.cn0Variance))
        add("C/N0 deviation", "%.2f sigma".format(Locale.US, a.cn0DeviationSigmas))
        add("C/N0 anomalous", enrichedYesNo(a.cn0Anomalous))
        add("C/N0 too uniform", enrichedYesNo(a.cn0TooUniform))
        add("Cumulative clock drift", "${a.cumulativeDriftNs} ns")
        add("Drift trend", a.driftTrend.displayName)
        add("Drift anomalous", enrichedYesNo(a.driftAnomalous))
        add("Max drift in window", "${a.maxDriftInWindowNs} ns")
        add("Drift jumps", a.driftJumpCount.toString())
        add("Geometry score", "%.2f".format(Locale.US, a.geometryScore))
        add("Elevation distribution", a.elevationDistribution)
        add("Azimuth coverage", "%.0f".format(Locale.US, a.azimuthCoverage))
        add("Low-elevation high-signal satellites", a.lowElevHighSignalCount.toString())
        add("Uniformity score", "%.2f".format(Locale.US, a.uniformityScore))
        add("Signal spikes", a.signalSpikeCount.toString())
        add("Signal drops", a.signalDropCount.toString())
        add("Spoofing likelihood", enrichedPercent(a.spoofingLikelihood))
        add("Jamming likelihood", enrichedPercent(a.jammingLikelihood))
        add("Spoofing indicators", enrichedList(a.spoofingIndicators))
        add("Jamming indicators", enrichedList(a.jammingIndicators))
        add("Cross-constellation count", a.crossConstellationCount.toString())
        add("Cross-constellation consistent", enrichedYesNo(a.crossConstellationConsistent))
        add("All constellations identical signals", enrichedYesNo(a.allConstellationsIdenticalSignals))
        add("Cross-constellation spoofing adjustment", "%+.1f".format(Locale.US, a.crossConstellationSpoofingAdjustment))
        add("False positive likelihood", enrichedPercent(a.falsePositiveLikelihood))
        add("False positive indicators", enrichedList(a.fpIndicators))
        add("Likely normal operation", enrichedYesNo(a.isLikelyNormalOperation))
        add("Likely urban multipath", enrichedYesNo(a.isLikelyUrbanMultipath))
        add("Likely indoor signal loss", enrichedYesNo(a.isLikelyIndoorSignalLoss))
        add("Satellites visible", a.totalSatellitesVisible.toString())
        add("Satellites used in fix", a.satellitesUsedInFix.toString())
        add("Has fix", enrichedYesNo(a.hasFix))
        add("HDOP", a.hdop?.let { "%.2f".format(Locale.US, it) })
        add("PDOP", a.pdop?.let { "%.2f".format(Locale.US, it) })
        add("Environment", a.environmentType)
        add("Environment confidence", enrichedPercent(a.environmentConfidence * 100f))
        add("Environment guidance", a.environmentGuidance)
    }
}

private fun ultrasonicRows(data: EnrichedDetectorData.Ultrasonic): List<RawField> {
    val a = data.analysis
    return rows {
        add("Measured signal", a.probableSourceDescription)
        add("Signal type", a.signalType.displayName)
        add("What it can mean", a.whatItDoes)
        add("Recommended action", a.recommendedAction)
        add("Frequency", "${a.frequencyHz} Hz")
        add("Tones", ultrasonicTonesText(a.toneFrequenciesHz))
        add("Peak amplitude", "%.1f dBFS".format(Locale.US, a.peakAmplitudeDb))
        add("Average amplitude", "%.1f dBFS".format(Locale.US, a.avgAmplitudeDb))
        add("Level variance", "%.2f dB²".format(Locale.US, a.amplitudeVariance))
        add("Level pattern", a.amplitudeProfile.displayName)
        add("Noise floor", "%.1f dBFS".format(Locale.US, a.noiseFloorDb))
        add("Above noise floor", "%.1f dB".format(Locale.US, a.snrDb))
        add("Measured on-time", enrichedDuration(a.measuredActiveMs))
        add("Longest run", enrichedDuration(a.longestBurstMs))
        add("Duty cycle (last scan)", enrichedPercent(a.dutyCycle * 100f))
        add("On-runs (last scan)", a.burstCount.toString())
        add("Typical on time", a.medianOnMs?.let { "$it ms" })
        add("Typical off time", a.medianOffMs?.let { "$it ms" })
        add("Confirmed within one scan", enrichedYesNo(a.confirmedInScan))
        add("Separate places", a.locationsDetected.toString())
        add("Scans heard in", a.totalDetectionCount.toString())
        add("Persistence score", "%.2f".format(Locale.US, a.persistenceScore))
        add("First to last heard", enrichedDuration(a.detectionDurationMs))
        add("Heard at several places", enrichedYesNo(a.followingUser))
        add("Beacon likelihood", enrichedPercent(a.trackingLikelihood))
        add("Risk indicators", enrichedList(a.riskIndicators))
        add("False positive likelihood", enrichedPercent(a.falsePositiveLikelihood))
        add("False positive indicators", enrichedList(a.fpIndicators))
        add("Other signals in scan", a.concurrentBeaconCount.toString())
        add("Wideband, no distinct tone", enrichedYesNo(a.isLikelyAmbientNoise))
        add("Steady unmodulated tone", enrichedYesNo(a.isLikelyDeviceArtifact))
        add("Frequency spread", "%.1f Hz".format(Locale.US, a.frequencyStabilityHz))
        add("Frequency stable", enrichedYesNo(a.isFrequencyStable))
        add("Modulation seen", a.modulationPatternType)
        add("Sweep rate", a.sweepRateHzPerSec?.let { "%.0f Hz/s".format(Locale.US, it) })
    }
}

private fun wifiFollowingRows(data: EnrichedDetectorData.WifiFollowing): List<RawField> {
    val a = data.analysis
    return rows {
        add("Sightings", a.sightingCount.toString())
        add("Distinct locations", a.distinctLocations.toString())
        add("Average time between sightings", enrichedDuration(a.avgTimeBetweenSightingsMs))
        add("Time pattern", a.timePattern.displayName)
        add("Tracking duration", enrichedDuration(a.trackingDurationMs))
        add("Path correlation", enrichedPercent(a.pathCorrelation * 100f))
        add("Leads user", enrichedYesNo(a.leadsUser))
        add("Lag time", a.lagTimeMs?.let { enrichedDuration(it) })
        add("Total distance travelled", "%.0f m".format(Locale.US, a.totalDistanceTraveledMeters))
        add("Average signal", "${a.avgSignalStrength} dBm")
        add("Signal consistency", enrichedPercent(a.signalConsistency * 100f))
        add("Signal trend", a.signalTrend.displayName)
        add("Signal variance", "%.2f".format(Locale.US, a.signalVariance))
        add("Likely mobile", enrichedYesNo(a.likelyMobile))
        add("Vehicle-mounted", enrichedYesNo(a.vehicleMounted))
        add("Possible foot surveillance", enrichedYesNo(a.possibleFootSurveillance))
        add("Following confidence", enrichedPercent(a.followingConfidence))
        add("Following duration", enrichedDuration(a.followingDurationMs))
        add("Risk indicators", enrichedList(a.riskIndicators))
        add("False positive likelihood", enrichedPercent(a.falsePositiveLikelihood))
        add("False positive indicators", enrichedList(a.fpIndicators))
        add("Likely neighbour network", enrichedYesNo(a.isLikelyNeighborNetwork))
        add("Likely mobile hotspot", enrichedYesNo(a.isLikelyMobileHotspot))
        add("Likely commuter device", enrichedYesNo(a.isLikelyCommuterDevice))
        add("Likely public transit", enrichedYesNo(a.isLikelyPublicTransit))
    }
}

private fun satelliteRows(data: EnrichedDetectorData.Satellite): List<RawField> = rows {
    add("Detector type", data.detectorType)
    add("Timestamp", enrichedTimestamp(data.timestamp))
    if (data.metadata.isEmpty()) add("Metadata", "none")
    data.metadata.forEach { (key, value) -> add("Metadata: $key", value) }
    if (data.signalCharacteristics.isEmpty()) add("Signal characteristics", "none")
    data.signalCharacteristics.forEach { (key, value) -> add("Signal: $key", value) }
    add("Risk indicators", enrichedList(data.riskIndicators))
}

private fun rfEnvironmentRows(data: EnrichedDetectorData.RfEnvironment): List<RawField> = rows {
    add("Anomaly type", data.anomalyType)
    add("Anomaly confidence", data.anomalyConfidence)
    add("Anomaly description", data.anomalyDescription)
    add("Contributing factors", enrichedList(data.contributingFactors))
    add("RF threat score", "${data.rfThreatScore}/100")
    add("Total networks", data.totalNetworks.toString())
    add("Hidden networks", data.hiddenNetworkCount.toString())
    add("Average signal", "${data.avgSignalStrength} dBm")
    add("Signal variance", "%.2f".format(Locale.US, data.signalVariance))
    add("Suspicious patterns", enrichedList(data.suspiciousPatterns))
    add("Based on Wi-Fi proxy data", enrichedYesNo(data.isWifiProxyBased))
    add("False positive likelihood", enrichedPercent(data.falsePositiveLikelihood))
    add("False positive indicators", enrichedList(data.fpIndicators))

    val s = data.environmentStatus
    if (s == null) {
        add("Environment status", null)
    } else {
        add("Environment: networks", s.totalNetworks.toString())
        add("Environment: 2.4 / 5 / 6 GHz", "${s.band24GHz} / ${s.band5GHz} / ${s.band6GHz}")
        add("Environment: average signal", "${s.averageSignalStrength} dBm")
        add("Environment: noise level", s.noiseLevel.displayName)
        add("Environment: jammer suspected", enrichedYesNo(s.jammerSuspected))
        add("Environment: drones", s.dronesDetected.toString())
        add("Environment: surveillance cameras", s.surveillanceCameras.toString())
        add("Environment: channel congestion", s.channelCongestion.displayName)
        add("Environment: risk", s.environmentRisk.displayName)
        add("Environment: last scan", enrichedTimestamp(s.lastScanTime))
    }

    val h = data.hiddenNetworkAnalysis
    if (h == null) {
        add("Hidden network analysis", null)
    } else {
        add("Hidden: average signal", "${h.hiddenAvgSignalStrength} dBm")
        add("Hidden: visible average signal", "${h.visibleAvgSignalStrength} dBm")
        add("Hidden: stronger than visible", enrichedYesNo(h.hiddenSignalStrongerThanVisible))
        add("Hidden: signal variance", "%.2f".format(Locale.US, h.hiddenSignalVariance))
        add("Hidden: signal clusters", h.signalClusterCount.toString())
        add("Hidden: 2.4 / 5 / 6 GHz", "${h.hiddenBand24Count} / ${h.hiddenBand5Count} / ${h.hiddenBand6Count}")
        add("Hidden: predominant band", h.predominantBand)
        add("Hidden: channel distribution", enrichedMap(h.hiddenChannelDistribution))
        add("Hidden: channel concentration", enrichedYesNo(h.channelConcentration))
        add("Hidden: OUI distribution", enrichedMap(h.hiddenOuiDistribution))
        add("Hidden: shared OUI count", h.sharedOuiCount.toString())
        add("Hidden: surveillance vendor OUIs", h.knownSurveillanceOuiCount.toString())
        add("Hidden: unique OUIs", h.uniqueOuiCount.toString())
        add("Hidden: persistent BSSIDs", h.persistentHiddenBssids.toString())
        add("Hidden: new BSSIDs this scan", h.newHiddenBssidsThisScan.toString())
        add("Hidden: appeared simultaneously", enrichedYesNo(h.simultaneousAppearance))
        add("Hidden: near surveillance cameras", h.hiddenNearSurveillanceCameras.toString())
        add("Hidden: open and hidden from same OUI", h.openAndHiddenFromSameOui.toString())
    }
}

private fun wifiSsidRows(data: EnrichedDetectorData.WifiSsidMatch): List<RawField> = rows {
    add("SSID", data.ssid.ifEmpty { null })
    add("Hidden", enrichedYesNo(data.isHidden))
    add("BSSID", data.bssid)
    add("Channel", data.channel.toString())
    add("Frequency", "${data.frequencyMhz} MHz")
    add("Band", data.frequencyBand)
    add("RSSI", "${data.rssiDbm} dBm")
    add("Capabilities", data.capabilities)
    add("OUI vendor", data.ouiVendor)
    add("Nearby access points", data.nearbyApCount.toString())
    add("Matched pattern", data.matchedPatternDescription)
    add("Detection method", data.detectionMethodName)
    add("Pattern manufacturer", data.patternManufacturer)
}

private fun bleRows(data: EnrichedDetectorData.Ble): List<RawField> {
    val a = data.analysis
    return rows {
        add("Device name", a.deviceName)
        add("MAC address", a.macAddress)
        add("Manufacturer", a.manufacturer)
        add("Device category", a.deviceCategory.displayName)
        add("RSSI", "${a.rssi} dBm")
        add("Average RSSI", "${a.averageRssi} dBm")
        add("RSSI variance", "%.2f".format(Locale.US, a.rssiVariance))
        add("Advertising rate", "%.1f pkt/s".format(Locale.US, a.advertisingRate))
        add("Connectable", enrichedYesNo(a.isConnectable))
        add("TX power", a.txPowerLevel?.let { "$it dBm" })
        add("Estimated distance", a.estimatedDistanceMeters?.let { "%.1f m".format(Locale.US, it) })
        add("Service UUIDs", enrichedList(a.serviceUuids))
        add("Manufacturer IDs", enrichedList(a.manufacturerIds.map { "0x%04X".format(Locale.US, it) }))
        add("Tracker device", enrichedYesNo(a.isTrackerDevice))
        add("Tracker sightings", a.trackerSightingCount.toString())
        add("Distinct locations", a.distinctLocationCount.toString())
        add("Following user", enrichedYesNo(a.isFollowingUser))
        add("Duration", "${a.durationMinutes} min")
        add("Possession signal", enrichedYesNo(a.isPossessionSignal))
        add("Suspicion score", "${a.suspicionScore}/100")
        add("Suspicion reasons", enrichedList(a.suspicionReasons))
        add("BLE spam", enrichedYesNo(a.isBleSpam))
        add("Spam type", a.spamType)
        add("Spam events", a.spamEventsCount.toString())
        add("Spam events per second", "%.1f".format(Locale.US, a.spamEventsPerSecond))
        add("False positive likelihood", enrichedPercent(a.falsePositiveLikelihood))
        add("False positive indicators", enrichedList(a.fpIndicators))
        add("Likely consumer device", enrichedYesNo(a.isLikelyConsumerDevice))
        add("Likely own device", enrichedYesNo(a.isLikelyOwnDevice))
        add("Passing by", enrichedYesNo(a.isPassingBy))
    }
}

private fun tpmsRows(data: EnrichedDetectorData.TpmsFollowing): List<RawField> {
    val a = data.analysis
    return rows {
        add("Sensor ID", a.sensorId)
        add("Protocol", a.protocol)
        add("Frequency", "${a.frequencyHz} Hz (%.2f MHz)".format(Locale.US, a.frequencyHz / 1_000_000.0))
        add("First seen", enrichedTimestamp(a.firstSeen))
        add("Last seen", enrichedTimestamp(a.lastSeen))
        add("Sightings", a.sightings.toString())
        add("Distinct locations", a.distinctLocations.toString())
        add("Encounters", a.episodes.toString())
        add("Days", a.days.toString())
        add("Following score", "${a.score}/100")
        add("Own vehicle candidate", enrichedYesNo(a.ownVehicleCandidate))
        add("Last RSSI", "${a.lastRssi} dBm")
        add("Last pressure", a.lastPressureKpa?.let { "%.1f kPa".format(Locale.US, it) })
        add("Last temperature", a.lastTemperatureC?.let { "%.1f °C".format(Locale.US, it) })
        add("Evidence", enrichedList(a.reasons))
    }
}

private fun shannonAdvancedRows(data: EnrichedDetectorData.Shannon): List<RawField> {
    val a = data.anomaly
    return rows {
        add("Anomaly ID", a.id)
        add("Timestamp", enrichedTimestamp(a.timestamp))
        add("Type", "${a.type.displayName} (${a.type.name})")
        add("Severity", a.severity.displayName)
        add("Confidence", enrichedPercent(a.confidence * 100f))
        add("Description", a.description)
        if (a.details.isEmpty()) add("Details", "none")
        a.details.forEach { (key, value) -> add("Detail: $key", value) }
    }
}

// endregion

// region Formatting helpers (pure)

private class RowsBuilder {
    val out = ArrayList<RawField>()

    /** A null or blank value is kept as a row; [KeyValueRow] renders it as "not available". */
    fun add(label: String, value: String?) {
        out.add(RawField(label, value.orEmpty()))
    }
}

private inline fun rows(block: RowsBuilder.() -> Unit): List<RawField> = RowsBuilder().apply(block).out

internal fun enrichedYesNo(value: Boolean): String = if (value) "Yes" else "No"

internal fun enrichedPercent(value: Float): String = "%.0f %%".format(Locale.US, value)

internal fun enrichedList(items: Collection<Any?>, separator: String = "\n"): String =
    if (items.isEmpty()) "none" else items.joinToString(separator) { it.toString() }

internal fun enrichedMap(entries: Map<*, *>): String =
    if (entries.isEmpty()) "none" else entries.entries.joinToString("\n") { "${it.key}: ${it.value}" }

internal fun enrichedTimestamp(epochMillis: Long): String? =
    epochMillis.takeIf { it > 0 }?.let { "${UiTimeFormat.format(it, "yyyy-MM-dd HH:mm:ss")} ($it)" }

/** "1h 02m 03s (3723000 ms)"; the raw milliseconds stay visible for advanced users. */
internal fun enrichedDuration(ms: Long): String {
    val totalSeconds = ms / 1000
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    val s = totalSeconds % 60
    val readable = when {
        h > 0 -> "%dh %02dm %02ds".format(Locale.US, h, m, s)
        m > 0 -> "%dm %02ds".format(Locale.US, m, s)
        else -> "${s}s"
    }
    return "$readable ($ms ms)"
}

// endregion
