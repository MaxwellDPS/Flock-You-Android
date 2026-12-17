package com.flockyou.ui.components

import com.flockyou.ai.EnrichedDetectorData
import com.flockyou.shannon.ShannonSeverity
import com.flockyou.ui.components.viz.TechBands
import com.flockyou.ui.components.viz.TechBar
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechChip
import com.flockyou.ui.components.viz.TechFlag
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone
import java.util.Locale

/*
 * Visual groups for the advanced "Enriched analysis" panel, one builder per detector. Each group answers one
 * question (is it a cell-site simulator? is it following you? could it be harmless?) with gauges on banded scales,
 * flag chips and tiles. The labels and values are the ones of [enrichedAdvancedRows]; a unit test checks that every
 * row there is shown here.
 */

/** Shown in a tile for a value that is not available. */
internal const val TECH_NOT_AVAILABLE = "—"

private fun v(value: String?): String = value?.takeIf { it.isNotBlank() } ?: TECH_NOT_AVAILABLE

private fun riskGauge(label: String, percent: Float) =
    TechBlock.Gauge(label, percent, 0f, 100f, enrichedPercent(percent), TechBands.risk)

private fun scoreGauge(label: String, score: Int, bands: List<com.flockyou.ui.components.viz.TechBand>) =
    TechBlock.Gauge(label, score.toFloat(), 0f, 100f, "$score/100", bands)

private fun fpGroup(likelihood: Float, indicators: List<String>, benign: List<TechFlag>) = TechGroup(
    "Could it be harmless?",
    buildList {
        add(TechBlock.Gauge("False positive likelihood", likelihood, 0f, 100f, enrichedPercent(likelihood), TechBands.falsePositive))
        if (benign.isNotEmpty()) add(TechBlock.Flags(benign))
        add(TechBlock.Bullets("False positive indicators", indicators, TechTone.GOOD))
    }
)

private fun good(label: String, on: Boolean) = TechFlag(label, on, TechTone.GOOD)
private fun bad(label: String, on: Boolean) = TechFlag(label, on, TechTone.HIGH)
private fun caution(label: String, on: Boolean) = TechFlag(label, on, TechTone.MEDIUM)
private fun info(label: String, on: Boolean) = TechFlag(label, on, TechTone.INFO)

private fun mapBars(map: Map<*, *>): List<TechBar> = map.entries.map { (k, value) ->
    TechBar(k.toString(), (value as? Number)?.toFloat() ?: 0f, value.toString())
}

/** Visual groups for [data]; see [enrichedAdvancedRows] for the same values as rows. */
internal fun enrichedTechGroups(data: EnrichedDetectorData): List<TechGroup> = when (data) {
    is EnrichedDetectorData.Cellular -> cellularGroups(data)
    is EnrichedDetectorData.Gnss -> gnssGroups(data)
    is EnrichedDetectorData.Ultrasonic -> ultrasonicGroups(data)
    is EnrichedDetectorData.WifiFollowing -> wifiFollowingGroups(data)
    is EnrichedDetectorData.Satellite -> satelliteGroups(data)
    is EnrichedDetectorData.RfEnvironment -> rfEnvironmentGroups(data)
    is EnrichedDetectorData.WifiSsidMatch -> wifiSsidGroups(data)
    is EnrichedDetectorData.Ble -> bleGroups(data)
    is EnrichedDetectorData.TpmsFollowing -> tpmsGroups(data)
    is EnrichedDetectorData.Shannon -> shannonGroups(data)
}

// region Cellular

private fun cellularGroups(data: EnrichedDetectorData.Cellular): List<TechGroup> {
    val a = data.analysis
    return listOf(
        TechGroup(
            "Cell-site simulator assessment",
            listOf(scoreGauge("IMSI catcher score", a.imsiCatcherScore, TechBands.risk))
        ),
        TechGroup(
            "Encryption",
            listOf(
                TechBlock.Chain(
                    "Encryption chain",
                    a.encryptionDowngradeChain,
                    if (a.encryptionDowngraded) TechTone.HIGH else TechTone.NEUTRAL
                ),
                TechBlock.Stats(
                    listOf(
                        TechStat("Current encryption", a.currentEncryption.displayName, if (a.encryptionDowngraded) TechTone.HIGH else TechTone.NEUTRAL),
                        TechStat("Previous encryption", v(a.previousEncryption?.displayName)),
                        TechStat("Network generation change", v(a.networkGenerationChange))
                    )
                ),
                TechBlock.Flags(
                    listOf(
                        bad("Encryption downgraded", a.encryptionDowngraded),
                        bad("Downgrade with signal spike", a.downgradeWithSignalSpike),
                        bad("Downgrade with new tower", a.downgradeWithNewTower)
                    )
                ),
                TechBlock.Note("Vulnerability note", a.vulnerabilityNote, if (a.vulnerabilityNote.isNullOrBlank()) TechTone.NEUTRAL else TechTone.HIGH)
            )
        ),
        TechGroup(
            "Tower",
            listOf(
                scoreGauge("Cell trust", a.cellTrustScore, TechBands.trust),
                TechBlock.Stats(
                    listOf(
                        TechStat("Cell seen count", a.cellSeenCount.toString()),
                        TechStat("Nearby trusted cells", a.nearbyTrustedCells.toString()),
                        TechStat("Cell age", enrichedDuration(a.cellAgeSeconds * 1000L))
                    )
                ),
                TechBlock.Flags(
                    listOf(
                        caution("LAC/TAC changed", a.lacTacChanged),
                        caution("Operator changed", a.operatorChanged),
                        info("Roaming", a.isRoaming),
                        good("In familiar area", a.isInFamiliarArea)
                    )
                )
            )
        ),
        TechGroup(
            "Signal",
            listOf(
                TechBlock.Gauge(
                    "Signal",
                    a.currentSignalDbm.toFloat(),
                    TechBands.cellularDbm.first().from,
                    TechBands.cellularDbm.last().to,
                    "${a.currentSignalDbm} dBm (${a.signalQuality})",
                    TechBands.cellularDbm
                ),
                TechBlock.Stats(
                    listOf(
                        TechStat("Signal delta", "${a.signalDeltaDbm} dB", if (a.signalSpikeDetected) TechTone.HIGH else TechTone.NEUTRAL)
                    )
                ),
                TechBlock.Flags(listOf(bad("Signal spike detected", a.signalSpikeDetected)))
            )
        ),
        TechGroup(
            "Your movement",
            listOf(
                TechBlock.Stats(
                    listOf(
                        TechStat("Movement type", a.movementType.displayName),
                        TechStat("Distance moved", "%.1f m".format(Locale.US, a.distanceMeters)),
                        TechStat("Speed", "%.1f km/h".format(Locale.US, a.speedKmh), if (a.impossibleSpeed) TechTone.HIGH else TechTone.NEUTRAL),
                        TechStat("Time between samples", enrichedDuration(a.timeBetweenSamplesMs))
                    )
                ),
                TechBlock.Flags(listOf(info("Movement known", a.movementKnown), bad("Impossible speed", a.impossibleSpeed)))
            )
        ),
        fpGroup(
            a.falsePositiveLikelihood,
            a.fpIndicators,
            listOf(
                good("Likely normal handoff", a.isLikelyNormalHandoff),
                good("Likely carrier behaviour", a.isLikelyCarrierBehavior),
                good("Likely edge coverage", a.isLikelyEdgeCoverage),
                good("Likely 5G beam steering", a.isLikely5gBeamSteering)
            )
        )
    )
}

// endregion

// region GNSS

private fun gnssGroups(data: EnrichedDetectorData.Gnss): List<TechGroup> {
    val a = data.analysis
    val expected = a.expectedConstellations
    val observed = a.observedConstellations
    return listOf(
        TechGroup(
            "Spoofing and jamming",
            listOf(
                riskGauge("Spoofing likelihood", a.spoofingLikelihood),
                TechBlock.Bullets("Spoofing indicators", a.spoofingIndicators, TechTone.HIGH),
                riskGauge("Jamming likelihood", a.jammingLikelihood),
                TechBlock.Bullets("Jamming indicators", a.jammingIndicators, TechTone.HIGH)
            )
        ),
        TechGroup(
            "Constellations",
            listOf(
                scoreGauge("Constellation match score", a.constellationMatchScore, TechBands.trust),
                TechBlock.Chips(
                    "Expected constellations",
                    expected.map { TechChip(it.displayName, if (it in observed) TechTone.GOOD else TechTone.HIGH) },
                    entryText = enrichedList(expected.map { it.displayName })
                ),
                TechBlock.Chips(
                    "Observed constellations",
                    observed.map { TechChip(it.displayName, if (it in expected) TechTone.NEUTRAL else TechTone.MEDIUM) },
                    entryText = enrichedList(observed.map { it.displayName })
                ),
                TechBlock.Chips(
                    "Missing constellations",
                    a.missingConstellations.map { TechChip(it.displayName, TechTone.HIGH) },
                    entryText = enrichedList(a.missingConstellations.map { it.displayName })
                ),
                TechBlock.Stats(
                    listOf(
                        TechStat("Cross-constellation count", a.crossConstellationCount.toString()),
                        TechStat(
                            "Cross-constellation spoofing adjustment",
                            "%+.1f".format(Locale.US, a.crossConstellationSpoofingAdjustment),
                            if (a.crossConstellationSpoofingAdjustment > 0f) TechTone.HIGH else TechTone.NEUTRAL
                        )
                    )
                ),
                TechBlock.Flags(
                    listOf(
                        caution("Unexpected constellation", a.unexpectedConstellation),
                        good("Cross-constellation consistent", a.crossConstellationConsistent),
                        bad("All constellations identical signals", a.allConstellationsIdenticalSignals)
                    )
                )
            )
        ),
        TechGroup(
            "Signal strength (C/N0)",
            listOf(
                TechBlock.Gauge(
                    "Current C/N0 mean",
                    a.currentCn0Mean.toFloat(),
                    TechBands.cn0.first().from,
                    TechBands.cn0.last().to,
                    "%.2f dB-Hz".format(Locale.US, a.currentCn0Mean),
                    TechBands.cn0
                ),
                TechBlock.Stats(
                    listOf(
                        TechStat("Historical C/N0 mean", "%.2f dB-Hz".format(Locale.US, a.historicalCn0Mean)),
                        TechStat("Historical C/N0 std dev", "%.2f dB-Hz".format(Locale.US, a.historicalCn0StdDev)),
                        TechStat(
                            "C/N0 deviation",
                            "%.2f sigma".format(Locale.US, a.cn0DeviationSigmas),
                            if (a.cn0Anomalous) TechTone.HIGH else TechTone.NEUTRAL
                        ),
                        TechStat("C/N0 variance", "%.3f".format(Locale.US, a.cn0Variance), if (a.cn0TooUniform) TechTone.HIGH else TechTone.NEUTRAL),
                        TechStat("Uniformity score", "%.2f".format(Locale.US, a.uniformityScore)),
                        TechStat("Signal spikes", a.signalSpikeCount.toString()),
                        TechStat("Signal drops", a.signalDropCount.toString())
                    )
                ),
                TechBlock.Flags(listOf(bad("C/N0 anomalous", a.cn0Anomalous), bad("C/N0 too uniform", a.cn0TooUniform)))
            )
        ),
        TechGroup(
            "Receiver clock",
            listOf(
                TechBlock.Stats(
                    listOf(
                        TechStat("Cumulative clock drift", "${a.cumulativeDriftNs} ns"),
                        TechStat("Max drift in window", "${a.maxDriftInWindowNs} ns"),
                        TechStat("Drift jumps", a.driftJumpCount.toString(), if (a.driftJumpCount > 0) TechTone.MEDIUM else TechTone.NEUTRAL),
                        TechStat("Drift trend", a.driftTrend.displayName)
                    )
                ),
                TechBlock.Flags(listOf(bad("Drift anomalous", a.driftAnomalous)))
            )
        ),
        TechGroup(
            "Fix and sky geometry",
            listOf(
                TechBlock.Stats(
                    listOf(
                        TechStat("Satellites visible", a.totalSatellitesVisible.toString()),
                        TechStat("Satellites used in fix", a.satellitesUsedInFix.toString()),
                        TechStat("HDOP", v(a.hdop?.let { "%.2f".format(Locale.US, it) })),
                        TechStat("PDOP", v(a.pdop?.let { "%.2f".format(Locale.US, it) })),
                        TechStat("Geometry score", "%.2f".format(Locale.US, a.geometryScore)),
                        TechStat("Azimuth coverage", "%.0f".format(Locale.US, a.azimuthCoverage)),
                        TechStat("Elevation distribution", a.elevationDistribution),
                        TechStat(
                            "Low-elevation high-signal satellites",
                            a.lowElevHighSignalCount.toString(),
                            if (a.lowElevHighSignalCount > 0) TechTone.MEDIUM else TechTone.NEUTRAL
                        )
                    )
                ),
                TechBlock.Flags(listOf(good("Has fix", a.hasFix)))
            )
        ),
        TechGroup(
            "Environment",
            listOf(
                TechBlock.Stats(
                    listOf(
                        TechStat("Environment", a.environmentType),
                        TechStat("Environment confidence", enrichedPercent(a.environmentConfidence * 100f))
                    )
                ),
                TechBlock.Note("Environment guidance", a.environmentGuidance)
            )
        ),
        fpGroup(
            a.falsePositiveLikelihood,
            a.fpIndicators,
            listOf(
                good("Likely normal operation", a.isLikelyNormalOperation),
                good("Likely urban multipath", a.isLikelyUrbanMultipath),
                good("Likely indoor signal loss", a.isLikelyIndoorSignalLoss)
            )
        )
    )
}

// endregion

// region Ultrasonic

private fun ultrasonicGroups(data: EnrichedDetectorData.Ultrasonic): List<TechGroup> {
    val a = data.analysis
    return listOf(
        TechGroup(
            "What was measured",
            listOf(
                TechBlock.Note("Measured signal", a.probableSourceDescription),
                TechBlock.Stats(listOf(TechStat("Signal type", a.signalType.displayName))),
                TechBlock.Note("What it can mean", a.whatItDoes),
                TechBlock.Note("Recommended action", a.recommendedAction, TechTone.MEDIUM)
            )
        ),
        TechGroup(
            "Likelihood and places",
            listOf(
                riskGauge("Beacon likelihood", a.trackingLikelihood),
                TechBlock.Flags(listOf(bad("Heard at several places", a.followingUser))),
                TechBlock.Stats(
                    listOf(
                        TechStat("Separate places", a.locationsDetected.toString()),
                        TechStat("Scans heard in", a.totalDetectionCount.toString()),
                        TechStat("First to last heard", enrichedDuration(a.detectionDurationMs)),
                        TechStat("Persistence score", "%.2f".format(Locale.US, a.persistenceScore)),
                        TechStat("Other signals in scan", a.concurrentBeaconCount.toString())
                    )
                ),
                TechBlock.Bullets("Risk indicators", a.riskIndicators, TechTone.HIGH)
            )
        ),
        TechGroup(
            "On/off timing",
            listOf(
                TechBlock.Stats(
                    listOf(
                        TechStat("Measured on-time", enrichedDuration(a.measuredActiveMs)),
                        TechStat("Longest run", enrichedDuration(a.longestBurstMs)),
                        TechStat("Duty cycle (last scan)", enrichedPercent(a.dutyCycle * 100f)),
                        TechStat("On-runs (last scan)", a.burstCount.toString()),
                        TechStat("Typical on time", v(a.medianOnMs?.let { "$it ms" })),
                        TechStat("Typical off time", v(a.medianOffMs?.let { "$it ms" }))
                    )
                ),
                TechBlock.Flags(listOf(info("Confirmed within one scan", a.confirmedInScan)))
            )
        ),
        TechGroup(
            "Tone",
            listOf(
                TechBlock.Stats(
                    listOf(
                        TechStat("Frequency", "${a.frequencyHz} Hz"),
                        TechStat("Tones", v(ultrasonicTonesText(a.toneFrequenciesHz))),
                        TechStat("Peak amplitude", "%.1f dBFS".format(Locale.US, a.peakAmplitudeDb)),
                        TechStat("Average amplitude", "%.1f dBFS".format(Locale.US, a.avgAmplitudeDb)),
                        TechStat("Noise floor", "%.1f dBFS".format(Locale.US, a.noiseFloorDb)),
                        TechStat("Above noise floor", "%.1f dB".format(Locale.US, a.snrDb)),
                        TechStat("Level variance", "%.2f dB²".format(Locale.US, a.amplitudeVariance)),
                        TechStat("Level pattern", a.amplitudeProfile.displayName),
                        TechStat("Frequency spread", "%.1f Hz".format(Locale.US, a.frequencyStabilityHz)),
                        TechStat("Modulation seen", v(a.modulationPatternType)),
                        TechStat("Sweep rate", v(a.sweepRateHzPerSec?.let { "%.0f Hz/s".format(Locale.US, it) }))
                    )
                ),
                TechBlock.Flags(listOf(info("Frequency stable", a.isFrequencyStable)))
            )
        ),
        fpGroup(
            a.falsePositiveLikelihood,
            a.fpIndicators,
            listOf(good("Wideband, no distinct tone", a.isLikelyAmbientNoise), good("Steady unmodulated tone", a.isLikelyDeviceArtifact))
        )
    )
}

/** "18000 Hz, 18400 Hz", or null when there are no tones. Shared with the advanced rows. */
internal fun ultrasonicTonesText(tones: List<Int>): String? =
    tones.takeIf { it.isNotEmpty() }?.joinToString(", ") { "$it Hz" }

// endregion

// region Wi-Fi following

private fun wifiFollowingGroups(data: EnrichedDetectorData.WifiFollowing): List<TechGroup> {
    val a = data.analysis
    return listOf(
        TechGroup(
            "Is it following you?",
            listOf(
                riskGauge("Following confidence", a.followingConfidence),
                TechBlock.Gauge(
                    "Path correlation",
                    a.pathCorrelation * 100f,
                    0f,
                    100f,
                    enrichedPercent(a.pathCorrelation * 100f),
                    TechBands.risk
                ),
                TechBlock.Flags(
                    listOf(
                        bad("Leads user", a.leadsUser),
                        caution("Likely mobile", a.likelyMobile),
                        bad("Vehicle-mounted", a.vehicleMounted),
                        bad("Possible foot surveillance", a.possibleFootSurveillance)
                    )
                ),
                TechBlock.Stats(
                    listOf(
                        TechStat("Sightings", a.sightingCount.toString()),
                        TechStat("Distinct locations", a.distinctLocations.toString()),
                        TechStat("Total distance travelled", "%.0f m".format(Locale.US, a.totalDistanceTraveledMeters)),
                        TechStat("Tracking duration", enrichedDuration(a.trackingDurationMs)),
                        TechStat("Following duration", enrichedDuration(a.followingDurationMs)),
                        TechStat("Average time between sightings", enrichedDuration(a.avgTimeBetweenSightingsMs)),
                        TechStat("Time pattern", a.timePattern.displayName),
                        TechStat("Lag time", v(a.lagTimeMs?.let { enrichedDuration(it) }))
                    )
                ),
                TechBlock.Bullets("Risk indicators", a.riskIndicators, TechTone.HIGH)
            )
        ),
        TechGroup(
            "Signal",
            listOf(
                TechBlock.Gauge(
                    "Average signal",
                    a.avgSignalStrength.toFloat(),
                    TechBands.rssi.first().from,
                    TechBands.rssi.last().to,
                    "${a.avgSignalStrength} dBm",
                    TechBands.rssi
                ),
                TechBlock.Stats(
                    listOf(
                        TechStat("Signal consistency", enrichedPercent(a.signalConsistency * 100f)),
                        TechStat("Signal trend", a.signalTrend.displayName),
                        TechStat("Signal variance", "%.2f".format(Locale.US, a.signalVariance))
                    )
                )
            )
        ),
        fpGroup(
            a.falsePositiveLikelihood,
            a.fpIndicators,
            listOf(
                good("Likely neighbour network", a.isLikelyNeighborNetwork),
                good("Likely mobile hotspot", a.isLikelyMobileHotspot),
                good("Likely commuter device", a.isLikelyCommuterDevice),
                good("Likely public transit", a.isLikelyPublicTransit)
            )
        )
    )
}

// endregion

// region Satellite, RF, Wi-Fi SSID

private fun satelliteGroups(data: EnrichedDetectorData.Satellite): List<TechGroup> = listOf(
    TechGroup(
        "Satellite analysis",
        buildList {
            add(TechBlock.Stats(listOf(TechStat("Detector type", data.detectorType), TechStat("Timestamp", v(enrichedTimestamp(data.timestamp))))))
            add(TechBlock.Bullets("Risk indicators", data.riskIndicators, TechTone.HIGH))
            add(
                TechBlock.Fields(
                    (if (data.metadata.isEmpty()) listOf("Metadata" to "none") else data.metadata.map { (k, value) -> "Metadata: $k" to value }) +
                        if (data.signalCharacteristics.isEmpty()) listOf("Signal characteristics" to "none")
                        else data.signalCharacteristics.map { (k, value) -> "Signal: $k" to value }
                )
            )
        }
    )
)

private fun rfEnvironmentGroups(data: EnrichedDetectorData.RfEnvironment): List<TechGroup> = buildList {
    add(
        TechGroup(
            "RF anomaly",
            listOf(
                scoreGauge("RF threat score", data.rfThreatScore, TechBands.risk),
                TechBlock.Stats(
                    listOf(TechStat("Anomaly type", data.anomalyType), TechStat("Anomaly confidence", data.anomalyConfidence))
                ),
                TechBlock.Note("Anomaly description", data.anomalyDescription),
                TechBlock.Bullets("Contributing factors", data.contributingFactors, TechTone.MEDIUM),
                TechBlock.Bullets("Suspicious patterns", data.suspiciousPatterns, TechTone.HIGH),
                TechBlock.Flags(listOf(info("Based on Wi-Fi proxy data", data.isWifiProxyBased)))
            )
        )
    )
    add(
        TechGroup(
            "Networks around you",
            listOf(
                TechBlock.Stats(
                    listOf(
                        TechStat("Total networks", data.totalNetworks.toString()),
                        TechStat("Hidden networks", data.hiddenNetworkCount.toString()),
                        TechStat("Average signal", "${data.avgSignalStrength} dBm"),
                        TechStat("Signal variance", "%.2f".format(Locale.US, data.signalVariance))
                    )
                )
            )
        )
    )

    val s = data.environmentStatus
    add(
        TechGroup(
            "Environment",
            if (s == null) {
                listOf(TechBlock.Fields(listOf("Environment status" to null)))
            } else {
                listOf(
                    TechBlock.Flags(listOf(TechFlag("Environment: jammer suspected", s.jammerSuspected, TechTone.CRITICAL))),
                    TechBlock.Distribution(
                        "Environment: 2.4 / 5 / 6 GHz",
                        listOf(
                            TechBar("2.4 GHz", s.band24GHz.toFloat(), s.band24GHz.toString()),
                            TechBar("5 GHz", s.band5GHz.toFloat(), s.band5GHz.toString()),
                            TechBar("6 GHz", s.band6GHz.toFloat(), s.band6GHz.toString())
                        ),
                        "${s.band24GHz} / ${s.band5GHz} / ${s.band6GHz}"
                    ),
                    TechBlock.Stats(
                        listOf(
                            TechStat("Environment: risk", s.environmentRisk.displayName),
                            TechStat("Environment: networks", s.totalNetworks.toString()),
                            TechStat("Environment: average signal", "${s.averageSignalStrength} dBm"),
                            TechStat("Environment: noise level", s.noiseLevel.displayName),
                            TechStat("Environment: channel congestion", s.channelCongestion.displayName),
                            TechStat("Environment: drones", s.dronesDetected.toString(), if (s.dronesDetected > 0) TechTone.HIGH else TechTone.NEUTRAL),
                            TechStat(
                                "Environment: surveillance cameras",
                                s.surveillanceCameras.toString(),
                                if (s.surveillanceCameras > 0) TechTone.MEDIUM else TechTone.NEUTRAL
                            ),
                            TechStat("Environment: last scan", v(enrichedTimestamp(s.lastScanTime)))
                        )
                    )
                )
            }
        )
    )

    val h = data.hiddenNetworkAnalysis
    add(
        TechGroup(
            "Hidden networks",
            if (h == null) {
                listOf(TechBlock.Fields(listOf("Hidden network analysis" to null)))
            } else {
                listOf(
                    TechBlock.Flags(
                        listOf(
                            bad("Hidden: stronger than visible", h.hiddenSignalStrongerThanVisible),
                            caution("Hidden: channel concentration", h.channelConcentration),
                            bad("Hidden: appeared simultaneously", h.simultaneousAppearance)
                        )
                    ),
                    TechBlock.Stats(
                        listOf(
                            TechStat("Hidden: average signal", "${h.hiddenAvgSignalStrength} dBm"),
                            TechStat("Hidden: visible average signal", "${h.visibleAvgSignalStrength} dBm"),
                            TechStat("Hidden: signal variance", "%.2f".format(Locale.US, h.hiddenSignalVariance)),
                            TechStat("Hidden: signal clusters", h.signalClusterCount.toString()),
                            TechStat("Hidden: predominant band", h.predominantBand),
                            TechStat(
                                "Hidden: surveillance vendor OUIs",
                                h.knownSurveillanceOuiCount.toString(),
                                if (h.knownSurveillanceOuiCount > 0) TechTone.HIGH else TechTone.NEUTRAL
                            ),
                            TechStat("Hidden: near surveillance cameras", h.hiddenNearSurveillanceCameras.toString()),
                            TechStat("Hidden: shared OUI count", h.sharedOuiCount.toString()),
                            TechStat("Hidden: unique OUIs", h.uniqueOuiCount.toString()),
                            TechStat("Hidden: open and hidden from same OUI", h.openAndHiddenFromSameOui.toString()),
                            TechStat("Hidden: persistent BSSIDs", h.persistentHiddenBssids.toString()),
                            TechStat("Hidden: new BSSIDs this scan", h.newHiddenBssidsThisScan.toString())
                        )
                    ),
                    TechBlock.Distribution(
                        "Hidden: 2.4 / 5 / 6 GHz",
                        listOf(
                            TechBar("2.4 GHz", h.hiddenBand24Count.toFloat(), h.hiddenBand24Count.toString()),
                            TechBar("5 GHz", h.hiddenBand5Count.toFloat(), h.hiddenBand5Count.toString()),
                            TechBar("6 GHz", h.hiddenBand6Count.toFloat(), h.hiddenBand6Count.toString())
                        ),
                        "${h.hiddenBand24Count} / ${h.hiddenBand5Count} / ${h.hiddenBand6Count}"
                    ),
                    TechBlock.Distribution(
                        "Hidden: channel distribution",
                        mapBars(h.hiddenChannelDistribution),
                        enrichedMap(h.hiddenChannelDistribution)
                    ),
                    TechBlock.Distribution("Hidden: OUI distribution", mapBars(h.hiddenOuiDistribution), enrichedMap(h.hiddenOuiDistribution))
                )
            }
        )
    )
    add(fpGroup(data.falsePositiveLikelihood, data.fpIndicators, emptyList()))
}

private fun wifiSsidGroups(data: EnrichedDetectorData.WifiSsidMatch): List<TechGroup> = listOf(
    TechGroup(
        "Pattern match",
        listOf(
            TechBlock.Note("Matched pattern", data.matchedPatternDescription, TechTone.MEDIUM),
            TechBlock.Stats(
                listOf(
                    TechStat("Detection method", v(data.detectionMethodName)),
                    TechStat("Pattern manufacturer", v(data.patternManufacturer))
                )
            )
        )
    ),
    TechGroup(
        "Access point",
        listOf(
            TechBlock.Gauge(
                "RSSI",
                data.rssiDbm.toFloat(),
                TechBands.rssi.first().from,
                TechBands.rssi.last().to,
                "${data.rssiDbm} dBm",
                TechBands.rssi
            ),
            TechBlock.Stats(
                listOf(
                    TechStat("SSID", v(data.ssid)),
                    TechStat("Band", v(data.frequencyBand)),
                    TechStat("Channel", data.channel.toString()),
                    TechStat("Frequency", "${data.frequencyMhz} MHz"),
                    TechStat("Nearby access points", data.nearbyApCount.toString())
                )
            ),
            TechBlock.Flags(listOf(caution("Hidden", data.isHidden))),
            TechBlock.Fields(listOf("BSSID" to data.bssid, "OUI vendor" to data.ouiVendor, "Capabilities" to data.capabilities))
        )
    )
)

// endregion

// region BLE, TPMS, Shannon

private fun bleGroups(data: EnrichedDetectorData.Ble): List<TechGroup> {
    val a = data.analysis
    return listOf(
        TechGroup(
            "Is it tracking you?",
            listOf(
                scoreGauge("Suspicion score", a.suspicionScore, TechBands.risk),
                TechBlock.Flags(
                    listOf(
                        bad("Tracker device", a.isTrackerDevice),
                        bad("Following user", a.isFollowingUser),
                        caution("Possession signal", a.isPossessionSignal)
                    )
                ),
                TechBlock.Stats(
                    listOf(
                        TechStat("Tracker sightings", a.trackerSightingCount.toString()),
                        TechStat("Distinct locations", a.distinctLocationCount.toString()),
                        TechStat("Duration", "${a.durationMinutes} min")
                    )
                ),
                TechBlock.Bullets("Suspicion reasons", a.suspicionReasons, TechTone.HIGH)
            )
        ),
        TechGroup(
            "Signal",
            listOf(
                TechBlock.Gauge(
                    "RSSI",
                    a.rssi.toFloat(),
                    TechBands.rssi.first().from,
                    TechBands.rssi.last().to,
                    "${a.rssi} dBm",
                    TechBands.rssi
                ),
                TechBlock.Stats(
                    listOf(
                        TechStat("Average RSSI", "${a.averageRssi} dBm"),
                        TechStat("RSSI variance", "%.2f".format(Locale.US, a.rssiVariance)),
                        TechStat("Advertising rate", "%.1f pkt/s".format(Locale.US, a.advertisingRate)),
                        TechStat("TX power", v(a.txPowerLevel?.let { "$it dBm" })),
                        TechStat("Estimated distance", v(a.estimatedDistanceMeters?.let { "%.1f m".format(Locale.US, it) }))
                    )
                )
            )
        ),
        TechGroup(
            "Device",
            listOf(
                TechBlock.Stats(listOf(TechStat("Device category", a.deviceCategory.displayName))),
                TechBlock.Flags(listOf(info("Connectable", a.isConnectable))),
                TechBlock.Fields(listOf("Device name" to a.deviceName, "MAC address" to a.macAddress, "Manufacturer" to a.manufacturer)),
                TechBlock.Chips(
                    "Service UUIDs",
                    a.serviceUuids.map { TechChip(it.toString()) },
                    mono = true,
                    entryText = enrichedList(a.serviceUuids)
                ),
                a.manufacturerIds.map { "0x%04X".format(Locale.US, it) }.let { ids ->
                    TechBlock.Chips("Manufacturer IDs", ids.map { TechChip(it) }, mono = true, entryText = enrichedList(ids))
                }
            )
        ),
        TechGroup(
            "BLE spam",
            listOf(
                TechBlock.Flags(listOf(bad("BLE spam", a.isBleSpam))),
                TechBlock.Stats(
                    listOf(
                        TechStat("Spam type", v(a.spamType)),
                        TechStat("Spam events", a.spamEventsCount.toString()),
                        TechStat("Spam events per second", "%.1f".format(Locale.US, a.spamEventsPerSecond))
                    )
                )
            )
        ),
        fpGroup(
            a.falsePositiveLikelihood,
            a.fpIndicators,
            listOf(
                good("Likely consumer device", a.isLikelyConsumerDevice),
                good("Likely own device", a.isLikelyOwnDevice),
                good("Passing by", a.isPassingBy)
            )
        )
    )
}

private fun tpmsGroups(data: EnrichedDetectorData.TpmsFollowing): List<TechGroup> {
    val a = data.analysis
    val first = enrichedTimestamp(a.firstSeen)
    val last = enrichedTimestamp(a.lastSeen)
    return listOf(
        TechGroup(
            "Is this car following you?",
            listOf(
                scoreGauge("Following score", a.score, TechBands.risk),
                TechBlock.Flags(listOf(good("Own vehicle candidate", a.ownVehicleCandidate))),
                TechBlock.Span(
                    "First seen",
                    first.orEmpty(),
                    "Last seen",
                    last.orEmpty(),
                    if (a.firstSeen > 0 && a.lastSeen >= a.firstSeen) enrichedDuration(a.lastSeen - a.firstSeen).substringBefore(" (") else "span unknown"
                ),
                TechBlock.Stats(
                    listOf(
                        TechStat("Sightings", a.sightings.toString()),
                        TechStat("Encounters", a.episodes.toString()),
                        TechStat("Distinct locations", a.distinctLocations.toString()),
                        TechStat("Days", a.days.toString())
                    )
                ),
                TechBlock.Bullets("Evidence", a.reasons, TechTone.HIGH)
            )
        ),
        TechGroup(
            "Sensor",
            listOf(
                TechBlock.Stats(
                    listOf(
                        TechStat("Protocol", a.protocol),
                        TechStat("Frequency", "${a.frequencyHz} Hz (%.2f MHz)".format(Locale.US, a.frequencyHz / 1_000_000.0)),
                        TechStat("Last RSSI", "${a.lastRssi} dBm"),
                        TechStat("Last pressure", v(a.lastPressureKpa?.let { "%.1f kPa".format(Locale.US, it) })),
                        TechStat("Last temperature", v(a.lastTemperatureC?.let { "%.1f °C".format(Locale.US, it) }))
                    )
                ),
                TechBlock.Fields(listOf("Sensor ID" to a.sensorId))
            )
        )
    )
}

private fun shannonGroups(data: EnrichedDetectorData.Shannon): List<TechGroup> {
    val a = data.anomaly
    val severityTone = when (a.severity) {
        ShannonSeverity.CRITICAL -> TechTone.CRITICAL
        ShannonSeverity.HIGH -> TechTone.HIGH
        ShannonSeverity.MEDIUM -> TechTone.MEDIUM
        ShannonSeverity.LOW -> TechTone.LOW
    }
    return listOf(
        TechGroup(
            "Modem anomaly",
            listOf(
                TechBlock.Stats(
                    listOf(
                        TechStat("Type", "${a.type.displayName} (${a.type.name})"),
                        TechStat("Severity", a.severity.displayName, severityTone)
                    )
                ),
                TechBlock.Gauge("Confidence", a.confidence * 100f, 0f, 100f, enrichedPercent(a.confidence * 100f), TechBands.trust),
                TechBlock.Note("Description", a.description, severityTone),
                TechBlock.Fields(
                    listOf("Anomaly ID" to a.id, "Timestamp" to enrichedTimestamp(a.timestamp)) +
                        if (a.details.isEmpty()) listOf("Details" to "none") else a.details.map { (k, value) -> "Detail: $k" to value }
                )
            )
        )
    )
}

// endregion
