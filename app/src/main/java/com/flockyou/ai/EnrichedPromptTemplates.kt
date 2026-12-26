package com.flockyou.ai

import com.flockyou.data.model.Detection
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomalyAnalysis
import com.flockyou.service.CellularMonitor.CellularAnomalyAnalysis
import com.flockyou.service.RogueWifiMonitor.FollowingNetworkAnalysis
import com.flockyou.service.UltrasonicDetector.BeaconAnalysis

/**
 * Enriched prompt templates for detector-specific LLM analysis.
 *
 * These prompts leverage enriched detector data (cellular analysis, GNSS analysis,
 * ultrasonic beacon analysis, etc.) to produce more accurate and contextual LLM output.
 */
object EnrichedPromptTemplates {

    /**
     * Build an enriched prompt for cellular/IMSI catcher detections.
     */
    fun buildCellularEnrichedPrompt(
        detection: Detection,
        analysis: CellularAnomalyAnalysis
    ): String {
        val fpSection = if (analysis.falsePositiveLikelihood > 30f) {
            """

=== FALSE POSITIVE ANALYSIS ===
FP Likelihood: ${String.format("%.0f", analysis.falsePositiveLikelihood)}%
Likely Normal Handoff: ${if (analysis.isLikelyNormalHandoff) "YES - Routine cell tower switch" else "No"}
Likely Carrier Behavior: ${if (analysis.isLikelyCarrierBehavior) "YES - This carrier has aggressive handoff patterns" else "No"}
Likely Edge Coverage: ${if (analysis.isLikelyEdgeCoverage) "YES - User at cell coverage boundary" else "No"}
Likely 5G Beam Steering: ${if (analysis.isLikely5gBeamSteering) "YES - Normal 5G beam management" else "No"}
FP Indicators:
${analysis.fpIndicators.joinToString("\n") { "- $it" }.ifEmpty { "- None" }}

IMPORTANT: This detection has a ${String.format("%.0f", analysis.falsePositiveLikelihood)}% chance of being a FALSE POSITIVE.
Consider these FP indicators when analyzing. If FP likelihood > 50%, lean toward normal cellular behavior."""
        } else ""

        val content = """Analyze this potential IMSI catcher/cell site simulator detection.

=== IMSI CATCHER ANALYSIS ===
IMSI Catcher Likelihood: ${analysis.imsiCatcherScore}%
Radio Generation Chain: ${analysis.encryptionDowngradeChain.joinToString(" -> ")}
Current Radio Generation: ${analysis.currentEncryption.displayName}
Generation Downgraded: ${if (analysis.encryptionDowngraded) "YES - from ${analysis.previousEncryption?.displayName}" else "No"}
Cipher In Use: not measured (the app can only see the radio generation, never the cipher)
${analysis.vulnerabilityNote?.let { "Note: $it" } ?: ""}

=== MOVEMENT CONTEXT ===
Movement Type: ${analysis.movementType.displayName}
Speed: ${String.format("%.1f", analysis.speedKmh)} km/h
Distance: ${String.format("%.0f", analysis.distanceMeters)} meters
Time Window: ${analysis.timeBetweenSamplesMs / 1000} seconds
Impossible Movement: ${if (analysis.impossibleSpeed) "YES - SUSPICIOUS" else "No"}

=== CELL TOWER TRUST ===
Cell Trust Score: ${analysis.cellTrustScore}%
Times Seen: ${analysis.cellSeenCount}
Cell Age: ${analysis.cellAgeSeconds / 60} minutes in database
Familiar Area: ${if (analysis.isInFamiliarArea) "Yes" else "No"}
Trusted Cells Nearby: ${analysis.nearbyTrustedCells}

=== SIGNAL ANALYSIS ===
Current Signal: ${analysis.currentSignalDbm} dBm (${analysis.signalQuality})
Signal Delta: ${if (analysis.signalDeltaDbm > 0) "+" else ""}${analysis.signalDeltaDbm} dBm
Signal Spike: ${if (analysis.signalSpikeDetected) "YES" else "No"}
Downgrade + Spike: ${if (analysis.downgradeWithSignalSpike) "YES - Classic IMSI signature" else "No"}
Downgrade + New Tower: ${if (analysis.downgradeWithNewTower) "YES - Suspicious" else "No"}

=== NETWORK CONTEXT ===
Network Change: ${analysis.networkGenerationChange ?: "None"}
LAC/TAC Changed: ${if (analysis.lacTacChanged) "YES - Unusual" else "No"}
Operator Changed: ${if (analysis.operatorChanged) "YES - IMSI catchers may present different operator identity" else "No"}
Roaming: ${if (analysis.isRoaming) "YES - Unexpected roaming can indicate fake base station with foreign MCC-MNC" else "No"}
$fpSection

Based on this enriched data, provide:
1. A plain-English explanation for a non-technical user about what's happening to their phone - OR explain why this is likely a false positive
2. Whether this indicates active IMSI catcher surveillance (yes/no with confidence percentage)
3. The top 3 SPECIFIC actions they should take RIGHT NOW (or "No action needed" if FP)
4. What data may have been captured (or "No data at risk" if FP)

CRITICAL: If FP Likelihood > 50%, you MUST conclude this is likely NOT an IMSI catcher.
Common false positives include: normal handoffs while driving, carrier network optimization, 5G beam steering, entering/exiting buildings, areas with poor coverage.

Format as:
## Assessment
[Your assessment - OR why this is likely a false positive]

## Actions
1. [Action 1 - OR "No action needed"]
2. [Action 2]
3. [Action 3]

## Data at Risk
[What may have been captured - OR "No data at risk - likely normal network behavior"]"""

        return wrapGemmaPrompt(content)
    }

    /**
     * Build an enriched prompt for GNSS spoofing/jamming detections.
     */
    fun buildGnssEnrichedPrompt(
        detection: Detection,
        analysis: GnssAnomalyAnalysis
    ): String {
        val fpSection = if (analysis.falsePositiveLikelihood > 30f) {
            """

=== FALSE POSITIVE ANALYSIS ===
FP Likelihood: ${String.format("%.0f", analysis.falsePositiveLikelihood)}%
Likely Normal Operation: ${if (analysis.isLikelyNormalOperation) "YES" else "No"}
Likely Urban Multipath: ${if (analysis.isLikelyUrbanMultipath) "YES - Building reflections causing signal variance" else "No"}
Likely Indoor Signal Loss: ${if (analysis.isLikelyIndoorSignalLoss) "YES - Weak indoor reception" else "No"}
FP Indicators:
${analysis.fpIndicators.joinToString("\n") { "- $it" }.ifEmpty { "- None" }}

IMPORTANT: This detection has a ${String.format("%.0f", analysis.falsePositiveLikelihood)}% chance of being a FALSE POSITIVE.
Consider these FP indicators when analyzing. If FP likelihood > 50%, lean toward dismissing as normal GPS behavior."""
        } else ""

        // Fix quality section - satellite count, HDOP/PDOP for context
        val fixQualitySection = buildString {
            appendLine("=== FIX QUALITY ===")
            appendLine("Satellites Visible: ${analysis.totalSatellitesVisible}")
            appendLine("Satellites Used in Fix: ${analysis.satellitesUsedInFix}")
            appendLine("Has Fix: ${if (analysis.hasFix) "YES" else "No"}")
            if (analysis.hdop != null) {
                appendLine("HDOP: ${String.format("%.1f", analysis.hdop)} ${when {
                    analysis.hdop!! < 1f -> "(Excellent)"
                    analysis.hdop!! < 2f -> "(Good)"
                    analysis.hdop!! < 5f -> "(Moderate)"
                    analysis.hdop!! < 10f -> "(Fair)"
                    else -> "(Poor)"
                }}")
            } else {
                appendLine("HDOP: Unavailable (no fix)")
            }
            if (analysis.pdop != null) {
                appendLine("PDOP: ${String.format("%.1f", analysis.pdop)} ${when {
                    analysis.pdop!! < 1f -> "(Excellent)"
                    analysis.pdop!! < 2f -> "(Good)"
                    analysis.pdop!! < 5f -> "(Moderate)"
                    analysis.pdop!! < 10f -> "(Fair)"
                    else -> "(Poor)"
                }}")
            } else {
                appendLine("PDOP: Unavailable (no fix)")
            }
        }.trimEnd()

        // Environment context section - critical for FP assessment
        val environmentSection = if (analysis.environmentType != "Unknown") {
            """

=== ENVIRONMENT CONTEXT ===
Environment: ${analysis.environmentType} (${String.format("%.0f", analysis.environmentConfidence * 100)}% confidence)
Guidance: ${analysis.environmentGuidance}
NOTE: Environmental context is critical for false positive assessment. ${analysis.environmentType} environments commonly cause signal anomalies that mimic attacks."""
        } else ""

        // Cross-constellation consistency line
        val crossConstellationLine = when {
            analysis.missingConstellations.isEmpty() && !analysis.unexpectedConstellation ->
                "Cross-Constellation Consistency: All constellations consistent"
            analysis.missingConstellations.isNotEmpty() ->
                "Cross-Constellation Consistency: Missing ${analysis.missingConstellations.size} expected constellation(s) - possible selective jamming"
            else ->
                "Cross-Constellation Consistency: Unexpected constellation detected - anomalous"
        }

        val content = """Analyze this GNSS (GPS/satellite) anomaly detection.

=== SPOOFING/JAMMING LIKELIHOOD ===
Spoofing Likelihood: ${String.format("%.0f", analysis.spoofingLikelihood)}%
Jamming Likelihood: ${String.format("%.0f", analysis.jammingLikelihood)}%

$fixQualitySection

=== CONSTELLATION ANALYSIS ===
Expected Constellations: ${analysis.expectedConstellations.joinToString { it.code }}
Observed Constellations: ${analysis.observedConstellations.joinToString { it.code }}
Missing Constellations: ${analysis.missingConstellations.joinToString { it.code }.ifEmpty { "None" }}
Constellation Match: ${analysis.constellationMatchScore}%
Unexpected Constellation: ${if (analysis.unexpectedConstellation) "YES" else "No"}
$crossConstellationLine

=== SIGNAL ANALYSIS (C/N0) ===
Historical Baseline: ${String.format("%.1f", analysis.historicalCn0Mean)} +/- ${String.format("%.1f", analysis.historicalCn0StdDev)} dB-Hz
Current C/N0: ${String.format("%.1f", analysis.currentCn0Mean)} dB-Hz
Deviation: ${String.format("%.1f", analysis.cn0DeviationSigmas)}s from baseline
Signal Uniformity: ${if (analysis.cn0TooUniform) "TOO UNIFORM - Spoofing indicator" else "Normal variance"}
Variance: ${String.format("%.2f", analysis.cn0Variance)}
Spread Across Satellites: ${String.format("%.1f", analysis.cn0StdDevDb)} dB standard deviation (open sky is typically 3-6 dB)
Receiver Gain (AGC) Fall: ${analysis.agcDropDb?.let { String.format("%.1f dB", it) } ?: "Not available on this device"}
Recent Position Discontinuity: ${analysis.positionJumpMeters?.let { String.format("%.0f m", it) } ?: "None"}

=== SATELLITE GEOMETRY ===
Geometry Score: ${String.format("%.0f", analysis.geometryScore * 100)}%
Elevation Distribution: ${analysis.elevationDistribution}
Azimuth Coverage: ${String.format("%.0f", analysis.azimuthCoverage)}%
Low-Elev High-Signal: ${analysis.lowElevHighSignalCount} satellites (spoofing indicator if > 0)

=== CLOCK ANALYSIS ===
Cumulative Drift: ${analysis.cumulativeDriftNs / 1_000_000} ms
Drift Trend: ${analysis.driftTrend.displayName}
Drift Anomalous: ${if (analysis.driftAnomalous) "YES" else "No"}
Drift Jumps: ${analysis.driftJumpCount}
$environmentSection
$fpSection

=== INDICATORS ===
Spoofing Indicators:
${analysis.spoofingIndicators.joinToString("\n") { "- $it" }.ifEmpty { "- None detected" }}

Jamming Indicators:
${analysis.jammingIndicators.joinToString("\n") { "- $it" }.ifEmpty { "- None detected" }}

Based on this enriched data, provide:
1. A clear explanation of whether the user's GPS/location is being manipulated - OR explain why this is likely a false positive
2. What this means for their safety and privacy (if applicable)
3. The top 3 actions they should take (or "No action needed" if FP)
4. Whether they should trust their current location on maps
5. Whether the environmental context supports or contradicts an attack scenario

CRITICAL: If FP Likelihood > 50%, you MUST conclude this is likely NOT an attack.
Common false positives include: urban multipath (signal reflections off buildings), indoor signal attenuation, normal GPS variation during cold start, transitioning between environments.
Environmental context (if available) should heavily influence your assessment - indoor/urban canyon environments cause signal anomalies that closely mimic spoofing/jamming.

Format as:
## Assessment
[Your assessment - is GPS being spoofed or jammed? OR why this is likely a false positive. Factor in environment context.]

## Impact
[What this means for the user - OR "Likely no impact - normal GPS behavior"]

## Actions
1. [Action 1 - OR "No action needed"]
2. [Action 2]
3. [Action 3]

## Location Trustworthiness
[Can they trust their GPS right now? A healthy fix with many satellites does not rule out spoofing - a spoofer provides exactly that. The app did not compare the position with cell towers or Wi-Fi.]"""

        return wrapGemmaPrompt(content)
    }

    /**
     * Build an enriched prompt for ultrasonic beacon detections.
     */
    fun buildUltrasonicEnrichedPrompt(
        detection: Detection,
        analysis: BeaconAnalysis
    ): String {
        val fpSection = if (analysis.falsePositiveLikelihood > 30f) {
            """
=== FALSE POSITIVE ANALYSIS ===
FP Likelihood: ${String.format("%.0f", analysis.falsePositiveLikelihood)}%
Other signals in the same scan: ${analysis.concurrentBeaconCount}
Wideband energy without a distinct tone: ${if (analysis.isLikelyAmbientNoise) "YES" else "No"}
Steady unmodulated tone: ${if (analysis.isLikelyDeviceArtifact) "YES" else "No"}
FP Indicators:
${analysis.fpIndicators.joinToString("\n") { "- $it" }.ifEmpty { "- None" }}

IMPORTANT: This detection has a ${String.format("%.0f", analysis.falsePositiveLikelihood)}% chance of being a FALSE POSITIVE.
Consider these FP indicators when analyzing. If FP likelihood > 50%, lean toward dismissing as noise."""
        } else ""

        val content = """Analyze this near-ultrasonic carrier detection. The app measured an inaudible tone with the
microphone. It did NOT decode it and does NOT know who emits it. Use only the data below.

=== MEASURED SIGNAL ===
Kind: ${analysis.signalType.displayName}
Frequency: ${analysis.frequencyHz} Hz
Tones: ${analysis.toneFrequenciesHz.joinToString(", ").ifEmpty { analysis.frequencyHz.toString() }} Hz
Frequency Stable: ${if (analysis.isFrequencyStable) "YES" else "No"} (spread ${String.format("%.1f", analysis.frequencyStabilityHz)} Hz)
Modulation seen across frames: ${analysis.modulationPatternType ?: "None"}
Signal fingerprint (a hash of tone set, symbol duration and repeating sequence; NOT a decoded ID): ${analysis.fingerprintId ?: "none"}
Symbol duration: ${analysis.symbolMs?.let { "$it ms" } ?: "not resolved"}
Repeating symbol sequence seen: ${if (analysis.repeatingUnitHz.isNotEmpty()) "${analysis.repeatingUnitHz.size} symbols" else "No"}
${analysis.sweepRateHzPerSec?.let { "Sweep rate: ${String.format("%.0f", it)} Hz/s" } ?: ""}

=== LEVEL ===
Peak: ${String.format("%.1f", analysis.peakAmplitudeDb)} dBFS
Average: ${String.format("%.1f", analysis.avgAmplitudeDb)} dBFS
Noise Floor: ${String.format("%.1f", analysis.noiseFloorDb)} dBFS
Above Noise Floor: ${String.format("%.1f", analysis.snrDb)} dB
Level Pattern: ${analysis.amplitudeProfile.displayName}

=== TIMING (measured on audio frames of about 90 ms) ===
Measured On-Time: ${analysis.measuredActiveMs} ms
Longest Uninterrupted Run: ${analysis.longestBurstMs} ms
Duty Cycle (last scan): ${String.format("%.0f", analysis.dutyCycle * 100)}%
On-Runs (last scan): ${analysis.burstCount}
Typical On / Off: ${analysis.medianOnMs?.let { "$it ms" } ?: "n/a"} / ${analysis.medianOffMs?.let { "$it ms" } ?: "n/a"}
Scans Heard In: ${analysis.totalDetectionCount}
First To Last Heard: ${analysis.detectionDurationMs / 1000} s

=== PLACES ===
Separate Places Heard At: ${analysis.locationsDetected}
Heard At Several Places: ${if (analysis.followingUser) "YES" else "No"}
Places Linked By Fingerprint Across Separate Sightings: ${if (analysis.placesByFingerprint) "YES (same emitter, same broadcast or same kind of installed system)" else "No"}
$fpSection

=== APP'S READING ===
Measured: ${analysis.probableSourceDescription.ifEmpty { "Near-ultrasonic carrier" }}
What It Can Mean: ${analysis.whatItDoes.ifEmpty { "Not determined" }}
Suggested Action: ${analysis.recommendedAction.ifEmpty { "Monitor" }}

=== ASSESSMENT ===
Beacon Likelihood: ${String.format("%.0f", analysis.trackingLikelihood)}%
Indicators:
${analysis.riskIndicators.joinToString("\n") { "- $it" }.ifEmpty { "- None" }}

Explain in plain English:
1. What was measured
2. What such a signal can be, including harmless sources (electronics, sensors)
3. What the user can do

RULES: Do not name any company or product. Do not say the signal is tracking the user; say what it could be.
If FP Likelihood > 50%, conclude it is probably not a beacon.

Format as:
## What Was Measured
[The measurements in plain words]

## What It Could Be
[Possibilities, harmless ones included]

## What You Can Do
1. [Step 1 OR "No action needed"]
2. [Step 2]
3. [Step 3]"""

        return wrapGemmaPrompt(content)
    }

    /**
     * Build an enriched prompt for following WiFi network detections.
     */
    fun buildWifiFollowingEnrichedPrompt(
        detection: Detection,
        analysis: FollowingNetworkAnalysis
    ): String {
        val fpSection = if (analysis.falsePositiveLikelihood > 30f) {
            """

=== FALSE POSITIVE ANALYSIS ===
FP Likelihood: ${String.format("%.0f", analysis.falsePositiveLikelihood)}%
Likely Neighbor Network: ${if (analysis.isLikelyNeighborNetwork) "YES - Common business/residential WiFi in your area" else "No"}
Likely Mobile Hotspot: ${if (analysis.isLikelyMobileHotspot) "YES - Personal hotspot from family/coworker" else "No"}
Likely Commuter Device: ${if (analysis.isLikelyCommuterDevice) "YES - Same commute pattern (not following you)" else "No"}
Likely Public Transit: ${if (analysis.isLikelyPublicTransit) "YES - Bus/train WiFi you regularly use" else "No"}
FP Indicators:
${analysis.fpIndicators.joinToString("\n") { "- $it" }.ifEmpty { "- None" }}

IMPORTANT: This detection has a ${String.format("%.0f", analysis.falsePositiveLikelihood)}% chance of being a FALSE POSITIVE.
Consider these FP indicators when analyzing. If FP likelihood > 50%, lean toward coincidental overlap."""
        } else ""

        val content = """Analyze this "following network" detection - a WiFi network appearing at multiple locations.

=== FOLLOWING PATTERN ===
Network SSID: ${sanitize(detection.ssid, 64).ifEmpty { "Unknown" }}
${promptAddressLine(detection.macAddress, "MAC Address")?.let { it + "\n" } ?: ""}Times Spotted: ${analysis.sightingCount}
Distinct Locations: ${analysis.distinctLocations}
Following Confidence: ${String.format("%.0f", analysis.followingConfidence)}%
Tracking Duration: ${analysis.trackingDurationMs / 60000} minutes

=== TEMPORAL PATTERNS ===
Time Pattern: ${analysis.timePattern.displayName}
Avg Time Between Sightings: ${analysis.avgTimeBetweenSightingsMs / 60000} minutes
Following Duration: ${analysis.followingDurationMs / 60000} minutes

=== MOVEMENT CORRELATION ===
Path Correlation: ${String.format("%.0f", analysis.pathCorrelation * 100)}%
Reappeared Elsewhere: ${if (analysis.reappearedElsewhere) "YES - lost for a while, then heard again at least 500 m away" else "No"}

=== SIGNAL ANALYSIS ===
Signal Consistency: ${String.format("%.0f", analysis.signalConsistency * 100)}%
Signal Trend: ${analysis.signalTrend.displayName}
Average Signal: ${analysis.avgSignalStrength} dBm
Signal Variance: ${String.format("%.1f", analysis.signalVariance)}

=== DEVICE CLASSIFICATION ===
Likely Mobile Device: ${if (analysis.likelyMobile) "YES" else "No - Fixed location"}
Vehicle Mounted: ${if (analysis.vehicleMounted) "YES - Large movements suggest vehicle" else "No"}
Foot Surveillance: ${if (analysis.possibleFootSurveillance) "POSSIBLE - Slower, closer movements" else "No"}

=== RISK INDICATORS ===
${analysis.riskIndicators.joinToString("\n") { "- $it" }.ifEmpty { "- None" }}
$fpSection

Based on this enriched data, provide:
1. Whether this network is genuinely following the user or a coincidence - OR explain why this is likely a false positive
2. The likely type of device/vehicle carrying this network (if applicable)
3. Whether this indicates physical surveillance or stalking (if applicable)
4. Immediate safety recommendations (or "No action needed" if FP)

CRITICAL: If FP Likelihood > 50%, you MUST conclude this is likely NOT surveillance.
Common false positives include: neighbor's WiFi visible from multiple locations, coworker/family member's mobile hotspot, commuters on same route, public transit WiFi, nearby businesses.

Format as:
## Assessment
[Is this network following the user? OR why this is likely a coincidence]

## Device Analysis
[What type of device is this likely? OR "Likely benign - neighbor/commuter/family device"]

## Safety Concern
[Physical safety assessment OR "No safety concern - likely coincidental overlap"]

## Immediate Actions
1. [Action 1 - OR "No action needed"]
2. [Action 2]
3. [Action 3]"""

        return wrapGemmaPrompt(content)
    }

    /**
     * Analysis guidance for a forced-to-satellite finding, built only from the signs that were
     * found (SatelliteDetectionHandler.buildEnrichedData metadata). Says what each sign is
     * worth and nothing about the satellite link itself, which is not measured.
     */
    internal fun forcedToSatelliteGuidance(metadata: Map<String, String>): String {
        val signs = buildList {
            metadata["cellularAnomalyBefore"]?.let {
                add("a cellular finding that indicates interference with terrestrial service ($it) shortly before the switch")
            }
            metadata["jammingReported"]?.let {
                add("a jamming report from another detector ($it) around the switch")
            }
            metadata["terrestrialLostAbruptly"]?.let {
                add("$it before the switch, rather than fading out")
            }
            metadata["trustedCellsNearby"]?.let {
                add("$it trusted mobile cell(s) near here that the phone used in the last few minutes")
            }
        }
        val count = metadata["disruptionSignsOf4"] ?: signs.size.toString()
        val found = if (signs.isEmpty()) "No individual signs were recorded." else "Signs found: " + signs.joinToString("; ") + "."
        val weight = when (signs.size) {
            0, 1 -> "One sign alone is weak: a mobile network outage, a tunnel or building, or a coverage edge look the same from the phone."
            2 -> "Two independent signs agree; an outage combined with an unrelated finding is still possible, so say what would tell them apart."
            else -> "Several independent signs agree, which is what deliberate disruption of the mobile network would look like."
        }
        val absent = buildList {
            if (metadata["jammingReported"] == null) add("no jamming was reported")
            if (metadata["cellularAnomalyBefore"] == null) add("no interference-type cellular finding was recorded")
        }.takeIf { it.isNotEmpty() }?.joinToString(" and ", prefix = " Note that ", postfix = ".") ?: ""
        return "The phone switched to satellite with $count of 4 signs that terrestrial service was disrupted rather " +
            "than simply absent. $found $weight$absent Base the assessment only on these signs; nothing about the " +
            "satellite link itself was measured."
    }

    /**
     * Build a prompt for satellite/NTN detection analysis with enriched data.
     *
     * The enriched data (SatelliteDetectionHandler.buildEnrichedData) holds only what the
     * monitor observed: provider / network name, whether Android confirmed the satellite
     * registration, the terrestrial signal before the switch, the number of satellite
     * connections in the window, and the NR-ARFCN of the registered 5G cell. There is no
     * round-trip time, orbit, Doppler or cipher information, and the prompt says so.
     */
    fun buildSatelliteEnrichedPrompt(
        detection: Detection,
        enrichedData: EnrichedDetectorData.Satellite
    ): String {
        val provider = enrichedData.metadata["provider"] ?: "Unknown"
        val anomalyType = enrichedData.metadata["anomalyType"] ?: "Unknown"

        val contextGuidance = when {
            anomalyType == "FORCED_TO_SATELLITE" -> forcedToSatelliteGuidance(enrichedData.metadata)
            anomalyType.contains("BAND") || anomalyType.contains("NRARFCN") ->
                "The network is named as a satellite service but its 5G cell is on a terrestrial frequency. Direct-to-cell services in carrier spectrum are excluded before this is reported. Consider a mislabelled network first, a transmitter imitating a satellite service second."
            anomalyType.contains("COVERED") ->
                "The phone moved to satellite although terrestrial coverage had been steady and strong. Consider a user-started satellite session, a network outage, and jamming of terrestrial bands."
            anomalyType.contains("UNEXPECTED") ->
                "The phone moved to satellite shortly after a usable terrestrial signal. Consider coverage edges and outages before interference."
            anomalyType.contains("UNKNOWN") ->
                "The satellite claim rests on the network name and no known provider matches. Consider an unlisted carrier satellite partner before a spoofed network name."
            anomalyType.contains("SWITCHING") || anomalyType.contains("RAPID") ->
                "The phone connected to satellite repeatedly in a short time. This is typical at the edge of coverage; intermittent interference is the less likely cause."
            else ->
                "Weigh ordinary satellite use against the listed indicators."
        }

        val content = """Analyze this satellite/NTN (Non-Terrestrial Network) detection.

=== DETECTION INFO ===
Device Type: ${detection.deviceType.displayName}
Threat Level: ${detection.threatLevel.displayName}
Threat Score: ${detection.threatScore}
First Detected: ${formatTimestamp(detection.timestamp)}
${if (detection.latitude != null && detection.longitude != null) "Location: ${String.format("%.4f", detection.latitude)}, ${String.format("%.4f", detection.longitude)}" else "Location: Unknown"}

=== OBSERVED ===
Provider: $provider
${enrichedData.metadata.entries.joinToString("\n") { "${it.key}: ${it.value}" }}
${enrichedData.signalCharacteristics.entries.joinToString("\n") { "${it.key}: ${it.value}" }}

=== INDICATORS ===
${enrichedData.riskIndicators.joinToString("\n") { "- $it" }.ifEmpty { "- None identified" }}

=== LIMITS OF THE DATA ===
Only the items above were observed. The phone cannot measure satellite link timing, orbit, Doppler shift or encryption, so do not infer or mention them.

=== ANALYSIS GUIDANCE ===
$contextGuidance

T-Mobile Starlink and Skylo are legitimate commercial satellite services; a satellite connection from a known provider is not suspicious in itself.

Provide:
1. What most likely happened
2. Whether it is consistent with ordinary satellite use
3. Risk level for the user
4. Recommended actions

Format as:
## Assessment
[What most likely happened]

## Legitimate vs Anomalous
[Is this consistent with normal satellite connectivity?]

## Risk Level
[Overall risk assessment]

## Recommended Actions
1. [Action 1]
2. [Action 2]
3. [Action 3]"""

        return wrapGemmaPrompt(content)
    }

    /**
     * Build an enriched prompt for BLE device detections.
     *
     * Provides detailed BLE context including device identification, signal analysis,
     * tracker following patterns, BLE spam characteristics, and false positive indicators.
     */
    fun buildBleEnrichedPrompt(
        detection: Detection,
        analysis: BleAnalysisData
    ): String {
        val fpSection = if (analysis.falsePositiveLikelihood > 30f) {
            """

=== FALSE POSITIVE ANALYSIS ===
FP Likelihood: ${String.format("%.0f", analysis.falsePositiveLikelihood)}%
Likely Consumer Device: ${if (analysis.isLikelyConsumerDevice) "YES - Common consumer BLE device" else "No"}
Likely Own Device: ${if (analysis.isLikelyOwnDevice) "YES - Appears to be user's own device" else "No"}
Passing By: ${if (analysis.isPassingBy) "YES - Weak/transient signal, likely not targeting you" else "No"}
FP Indicators:
${analysis.fpIndicators.joinToString("\n") { "- $it" }.ifEmpty { "- None" }}

IMPORTANT: This detection has a ${String.format("%.0f", analysis.falsePositiveLikelihood)}% chance of being a FALSE POSITIVE.
Consider these FP indicators when analyzing. If FP likelihood > 50%, lean toward benign explanation."""
        } else ""

        val trackerSection = if (analysis.isTrackerDevice) {
            """

=== TRACKER FOLLOWING ANALYSIS ===
Following User: ${if (analysis.isFollowingUser) "YES - Detected at ${analysis.distinctLocationCount} distinct locations" else "No"}
Sightings: ${analysis.trackerSightingCount}
Distinct Locations: ${analysis.distinctLocationCount}
Duration: ${analysis.durationMinutes} minutes
Average Signal: ${analysis.averageRssi} dBm
Signal Variance: ${String.format("%.1f", analysis.rssiVariance)}
Possession Signal: ${if (analysis.isPossessionSignal) "YES - Strong consistent signal suggests tracker is on your person or in your belongings" else "No"}
Suspicion Score: ${analysis.suspicionScore}/100
${if (analysis.suspicionReasons.isNotEmpty()) "Suspicion Indicators:\n${analysis.suspicionReasons.joinToString("\n") { "- $it" }}" else ""}"""
        } else ""

        val spamSection = if (analysis.isBleSpam) {
            """

=== BLE SPAM ATTACK ANALYSIS ===
Spam Type: ${analysis.spamType ?: "Unknown"}
Total Events: ${analysis.spamEventsCount}
Rate: ${String.format("%.1f", analysis.spamEventsPerSecond)} events/second
This indicates an active BLE spam attack, likely from a Flipper Zero or similar device."""
        } else ""

        val content = """Analyze this Bluetooth Low Energy (BLE) surveillance detection.

=== DEVICE IDENTIFICATION ===
Device Name: ${sanitize(analysis.deviceName) ?: "Unknown"}
MAC Address: ${sanitize(analysis.macAddress)}
Manufacturer: ${sanitize(analysis.manufacturer) ?: "Unknown"}
Device Category: ${analysis.deviceCategory.displayName}
Device Type: ${detection.deviceType.displayName}
Detection Method: ${detection.detectionMethod.displayName}

=== SIGNAL CHARACTERISTICS ===
RSSI: ${analysis.rssi} dBm (${detection.signalStrength.displayName})
Advertising Rate: ${String.format("%.1f", analysis.advertisingRate)} packets/sec
Connectable: ${if (analysis.isConnectable) "Yes" else "No"}
${analysis.txPowerLevel?.let { "TX Power Level: $it dBm" } ?: ""}
${analysis.estimatedDistanceMeters?.let { "Estimated Distance: ${String.format("%.1f", it)} meters" } ?: ""}

=== BLE SERVICE & MANUFACTURER DATA ===
Service UUIDs: ${if (analysis.serviceUuids.isNotEmpty()) analysis.serviceUuids.joinToString(", ") else "(none)"}
Manufacturer IDs: ${if (analysis.manufacturerIds.isNotEmpty()) analysis.manufacturerIds.joinToString(", ") { "0x${"%04X".format(it)}" } else "(none)"}
$trackerSection
$spamSection
$fpSection

Based on this enriched BLE data, provide:
1. A plain-English explanation of what this device is and what it does - OR explain why this is likely a false positive
2. Whether this device poses a genuine privacy/surveillance threat
3. The top 3 SPECIFIC actions the user should take (or "No action needed" if FP)
4. What data this device may be collecting about the user (or "No data at risk" if FP)

CRITICAL: If FP Likelihood > 50%, you MUST conclude this is likely NOT a surveillance device.
Common BLE false positives include: neighbor's smart home devices, passing pedestrians' trackers, consumer IoT devices, retail beacons in stores, fitness wearables.

Format as:
## Assessment
[Your assessment - what is this device? OR why this is likely a false positive]

## Privacy Risk
[Privacy implications - OR "Likely no privacy risk - benign BLE device"]

## Actions
1. [Action 1 - OR "No action needed"]
2. [Action 2]
3. [Action 3]

## Data Collection
[What data may be collected - OR "No data at risk - likely normal BLE device"]"""

        return wrapGemmaPrompt(content)
    }

    /** Build an enriched prompt for standard WiFi SSID/MAC pattern match detections. */
    fun buildWifiSsidEnrichedPrompt(detection: Detection, enrichedData: EnrichedDetectorData.WifiSsidMatch): String {
        val proximityAssessment = when {
            !com.flockyou.data.model.isMeasuredRssi(enrichedData.rssiDbm) -> "UNKNOWN: no signal measurement for this sighting"
            enrichedData.rssiDbm > -40 -> "VERY CLOSE: Device within 5-10 meters"
            enrichedData.rssiDbm > -50 -> "CLOSE: Device within 10-25 meters"
            enrichedData.rssiDbm > -65 -> "MODERATE: Device within 25-50 meters"
            enrichedData.rssiDbm > -80 -> "FAR: Device approximately 50-100 meters away"
            else -> "VERY FAR: Device more than 100 meters away"
        }
        val envNote = when {
            enrichedData.nearbyApCount > 30 -> "Dense WiFi environment (${enrichedData.nearbyApCount} APs)"
            enrichedData.nearbyApCount < 5 -> "Sparse WiFi environment (${enrichedData.nearbyApCount} APs)"
            else -> "Normal WiFi density (${enrichedData.nearbyApCount} APs)"
        }
        return wrapGemmaPrompt("""Analyze this WiFi surveillance device detection matched via ${enrichedData.detectionMethodName}.

=== DETECTION INFO ===
Device Type: ${detection.deviceType.displayName}
Threat Level: ${detection.threatLevel.displayName}
Threat Score: ${detection.threatScore}/100

=== NETWORK CHARACTERISTICS ===
SSID: ${sanitize(enrichedData.ssid, 64).ifEmpty { "(Hidden Network)" }}
BSSID (MAC): ${sanitize(enrichedData.bssid, 32)}
Channel: ${enrichedData.channel} (${enrichedData.frequencyMhz} MHz, ${enrichedData.frequencyBand})
Security/Capabilities: ${enrichedData.capabilities}
Signal Strength: ${enrichedData.rssiDbm} dBm
Hidden Network: ${if (enrichedData.isHidden) "YES" else "No"}

=== IDENTIFICATION ===
OUI Vendor: ${enrichedData.ouiVendor ?: "Unknown"}
Pattern Manufacturer: ${enrichedData.patternManufacturer ?: "Unknown"}
Pattern Match: ${enrichedData.matchedPatternDescription}

=== ENVIRONMENT ===
$envNote
Proximity: $proximityAssessment

Provide:
1. Assessment of what this device is and its surveillance capabilities
2. Whether the signal strength and environment suggest this is nearby or distant
3. Privacy implications specific to this device type
4. Recommended actions for the user""")
    }

    /**
     * Build an enriched prompt for RF environment anomaly detections.
     *
     * Most RF detections are inferred from WiFi scan data rather than true RF
     * spectrum analysis (which requires SDR hardware like Flipper Zero). The
     * prompt communicates this limitation to the LLM.
     */
    fun buildRfEnvironmentEnrichedPrompt(
        detection: Detection,
        enrichedData: EnrichedDetectorData.RfEnvironment
    ): String {
        val sb = StringBuilder()
        sb.appendLine("Analyze this RF environment anomaly.")
        sb.appendLine()
        sb.appendLine("=== RF ANOMALY ===")
        sb.appendLine("Type: ${enrichedData.anomalyType}")
        sb.appendLine("Confidence: ${enrichedData.anomalyConfidence}")
        sb.appendLine("Score: ${enrichedData.rfThreatScore}/100")
        sb.appendLine("Method: ${if (enrichedData.isWifiProxyBased) "WiFi-proxy (LIMITED)" else "Direct RF"}")
        sb.appendLine("Networks: ${enrichedData.totalNetworks} total, ${enrichedData.hiddenNetworkCount} hidden")
        sb.appendLine("Signal: ${enrichedData.avgSignalStrength} dBm, variance ${String.format("%.1f", enrichedData.signalVariance)}")

        enrichedData.hiddenNetworkAnalysis?.let { a ->
            sb.appendLine()
            sb.appendLine("=== HIDDEN NETWORK ANALYSIS ===")
            sb.appendLine("Hidden vs Visible: ${a.hiddenAvgSignalStrength} dBm vs ${a.visibleAvgSignalStrength} dBm")
            sb.appendLine("Hidden Stronger: ${if (a.hiddenSignalStrongerThanVisible) "YES" else "No"}")
            sb.appendLine("Variance: ${String.format("%.1f", a.hiddenSignalVariance)}${if (a.hiddenSignalVariance < 50f) " (LOW - same hardware)" else ""}")
            sb.appendLine("Surveillance OUIs: ${a.knownSurveillanceOuiCount}")
            sb.appendLine("Channel Concentration: ${if (a.channelConcentration) "YES" else "No"}")
            sb.appendLine("Simultaneous Appearance: ${if (a.simultaneousAppearance) "YES" else "No"}")
        }

        enrichedData.environmentStatus?.let { s ->
            sb.appendLine()
            sb.appendLine("=== ENVIRONMENT ===")
            sb.appendLine("Noise: ${s.noiseLevel.displayName}, Jammer: ${if (s.jammerSuspected) "YES" else "No"}")
            sb.appendLine("Drones: ${s.dronesDetected}, Cameras: ${s.surveillanceCameras}")
            sb.appendLine("Risk: ${s.environmentRisk.displayName}")
        }

        sb.appendLine()
        sb.appendLine("=== FACTORS ===")
        if (enrichedData.contributingFactors.isNotEmpty()) {
            enrichedData.contributingFactors.forEach { sb.appendLine("- $it") }
        } else {
            sb.appendLine("- None")
        }

        if (enrichedData.falsePositiveLikelihood > 30f) {
            sb.appendLine()
            sb.appendLine("=== FALSE POSITIVE ANALYSIS ===")
            sb.appendLine("FP Likelihood: ${String.format("%.0f", enrichedData.falsePositiveLikelihood)}%")
            if (enrichedData.fpIndicators.isNotEmpty()) {
                enrichedData.fpIndicators.forEach { sb.appendLine("- $it") }
            }
            sb.appendLine("IMPORTANT: ${String.format("%.0f", enrichedData.falsePositiveLikelihood)}% chance of FALSE POSITIVE.")
            if (enrichedData.isWifiProxyBased) {
                sb.appendLine("Based on WiFi data, not direct RF measurement.")
            }
        }

        if (enrichedData.isWifiProxyBased) {
            sb.appendLine()
            sb.appendLine("NOTE: WiFi proxy cannot detect true RF jamming, sub-GHz signals, or perform spectrum analysis without SDR hardware.")
        }

        sb.appendLine()
        sb.appendLine("Provide:")
        sb.appendLine("1. Is this genuine surveillance or false positive?")
        sb.appendLine("2. Privacy impact")
        sb.appendLine("3. Recommended actions")
        sb.appendLine()
        sb.appendLine("Format as:")
        sb.appendLine("## Assessment")
        sb.appendLine("[Analysis or why likely normal]")
        sb.appendLine()
        sb.appendLine("## Actions")
        sb.appendLine("1. [Action or \"No action needed\"]")
        sb.appendLine("2. [Action 2]")
        sb.appendLine("3. [Action 3]")

        return wrapGemmaPrompt(sb.toString())
    }
}
