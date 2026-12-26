package com.flockyou.ai

import com.flockyou.data.model.Detection
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.profile.DeviceTypeProfileRegistry
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomalyAnalysis
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.service.CellularMonitor.CellularAnomalyAnalysis
import com.flockyou.service.RogueWifiMonitor.FollowingNetworkAnalysis
import com.flockyou.service.UltrasonicDetector.BeaconAnalysis

/**
 * Compact prompt templates for LLM-based analysis.
 *
 * These prompts are compressed by 50-70% compared to PromptTemplates for faster inference
 * on resource-constrained devices or when using smaller models.
 *
 * Compression strategies:
 * - Abbreviations with legend (e.g., "det" for detection, "dev" for device)
 * - Structured JSON-like output format
 * - Minimal instructions, maximum signal
 * - Removed verbose explanations
 *
 * Token estimates (vs PromptTemplates):
 * - compactAnalysisPrompt: ~400 tokens (vs ~1200)
 * - compactFalsePositivePrompt: ~250 tokens (vs ~800)
 * - compactSummaryPrompt: ~350 tokens (vs ~900)
 */
object CompactPromptTemplates {

    // ==================== ABBREVIATION LEGEND ====================

    /**
     * Legend for abbreviations used in compact prompts.
     * Placed at the start of prompts so LLM understands the shorthand.
     */
    private const val ABBREVIATION_LEGEND = """KEY: det=detection, dev=device, sig=signal, thr=threat, FP=false positive, enc=encryption, loc=location, conf=confidence"""

    // ==================== INPUT SANITIZATION ====================

    private const val MAX_INPUT_LENGTH = 128

    private fun sanitize(input: String?, maxLength: Int = MAX_INPUT_LENGTH): String {
        // Shared sanitizer: single-line, markers stripped to a fixpoint, no angle brackets.
        return PromptSanitizer.clean(input, maxLength)
    }

    // ==================== PROMPT WRAPPER ====================

    private fun wrapGemmaPrompt(content: String): String {
        return """<start_of_turn>user
$content
<end_of_turn>
<start_of_turn>model
"""
    }

    // ==================== COMPACT ANALYSIS PROMPT ====================

    private const val DEVICE_DETAIL_MAX_LENGTH = 220
    private const val LIKELY_FALSE_ALARM_PERCENT = 50

    /**
     * Compact analysis prompt - ~400 tokens (target: <500)
     *
     * The reply is a small JSON object that [AnalysisResponseFormatter] turns into the card text.
     *
     * Written for 1-4 GB models (Gemma 2B, Gemma 3n, Gemma 4 E2B) and checked against Gemma 4 E2B:
     * - field names are spelled out; with the abbreviation legend the model skipped the evidence
     * - the device is described from [DeviceTypeProfileRegistry], because a small model does not
     *   know what most of this equipment is and otherwise guesses
     * - the keys are described as a list, not as a JSON example: placeholder values in an
     *   example ("what to do or null", "calm tone") came back copied
     * - the model is not asked for a threat level, a false-alarm figure or advice. It echoed the
     *   first two and invented the third; the app shows its own
     * - rules that depend on the detection are only included when they apply
     * - the privilege-mode context is left out. It lists what the build can do in general
     *   ("SDM detections=DEFINITIVE modem evidence" on OEM), and on a phone the model reported
     *   that as evidence for a WiFi camera: "the evidence is definitive modem proof"
     *
     * @param privilegeMode not used; kept for the callers that pass it to every prompt builder
     */
    @Suppress("UNUSED_PARAMETER")
    fun compactAnalysisPrompt(
        detection: Detection,
        enrichedData: EnrichedDetectorData? = null,
        privilegeMode: PrivilegeMode? = null
    ): String {
        val enrichedLine = enrichedData?.let { "evidence=${buildCompactEnrichedSection(it)}" }
        val fpLikelihood = estimateFalsePositiveLikelihood(detection, enrichedData)
        val likelyFalseAlarm = fpLikelihood > LIKELY_FALSE_ALARM_PERCENT
        val calm = likelyFalseAlarm ||
            detection.threatLevel.severity <= ThreatLevel.LOW.severity
        val profile = DeviceTypeProfileRegistry.getProfile(detection.deviceType)

        val detectionLines = listOfNotNull(
            "type=${detection.deviceType.displayName}",
            "radio=${detection.protocol.displayName}",
            "found_by=${detection.detectionMethod.displayName}",
            "signal=${SignalLabels.compactDescribe(detection)}",
            "threat=${detection.threatLevel.displayName}(${detection.threatScore}/100)",
            "times_seen=${detection.seenCount}",
            sanitize(detection.manufacturer).takeIf { it.isNotEmpty() }?.let { "maker=$it" },
            sanitize(detection.deviceName).takeIf { it.isNotEmpty() }?.let { "name=$it" },
            enrichedLine,
            "false_alarm_estimate=$fpLikelihood%"
        ).joinToString("\n")

        val deviceLines = listOfNotNull(
            profile.simpleDescription?.takeIf { it.isNotBlank() }?.let { "is=$it" },
            "detail=${firstSentence(profile.description)}"
        ).joinToString("\n")

        val headlineRule = (if (likelyFalseAlarm) "starts with \"Possible\", " else "") +
            "names the device and says it is nearby"
        val rules = listOfNotNull(
            "-threat is set by the app; do not restate or change it",
            "-write in your own words; never copy the key descriptions above",
            "-headline and simple: everyday words, no numbers, no abbreviations, no radio terms",
            "-false_alarm_estimate is over $LIKELY_FALSE_ALARM_PERCENT: this is probably a false alarm; simple must say so and must not state that the device is present"
                .takeIf { likelyFalseAlarm },
            "-calm wording, no alarm words".takeIf { calm }
        ).joinToString("\n")

        val content = """You explain a surveillance-equipment detection to the phone's owner. The phone picked up the device below nearby. Use only the facts given; invent nothing; give no advice.

DETECTION:
$detectionLines

DEVICE:
$deviceLines

Reply with one JSON object and nothing else: no markdown, no code fence. Keys, in this order:
headline: string, 5-10 words, $headlineRule
what: string, 1 sentence, what the device is and does
why: string, 1 short sentence, how the phone found it (found_by) and the strongest evidence
simple: string, 1-2 sentences for a non-technical reader, what this means for them

RULES:
$rules

JSON:"""

        return wrapGemmaPrompt(content)
    }

    /**
     * The first sentence of a profile description. The later ones often describe how the app
     * analyses the device, and the model then reports that as evidence it has.
     */
    private fun firstSentence(description: String): String {
        val end = Regex("""[.!?](\s|$)""").find(description)?.range?.first ?: description.lastIndex
        return description.substring(0, end + 1).take(DEVICE_DETAIL_MAX_LENGTH)
    }

    // ==================== COMPACT FALSE POSITIVE PROMPT ====================

    /**
     * Compact false positive check prompt - ~250 tokens (target: <300)
     */
    fun compactFalsePositivePrompt(
        detection: Detection,
        enrichedData: EnrichedDetectorData? = null
    ): String {
        val enrichedSection = enrichedData?.let { buildCompactEnrichedSection(it) } ?: ""

        val content = """$ABBREVIATION_LEGEND

Is det likely FP? Respond JSON:
{"fp_pct":0-100,"reasons":["reason1","reason2"],"is_benign":true/false,"explain":"why if benign"}

DET:
type=${detection.deviceType.displayName}
proto=${detection.protocol.displayName}
sig=${SignalLabels.compactValue(detection)}
thr=${detection.threatLevel.displayName}(${detection.threatScore})
seen=${detection.seenCount}
$enrichedSection

Common FPs:normal cell handoff,urban GPS multipath,neighbor wifi,device noise

JSON:"""

        return wrapGemmaPrompt(content)
    }

    // ==================== COMPACT SUMMARY PROMPT ====================

    /**
     * Compact summary prompt - ~350 tokens (target: <400)
     */
    fun compactSummaryPrompt(
        detections: List<Detection>,
        periodDescription: String,
        previousPeriodComparison: String? = null
    ): String {
        val byType = detections.groupBy { it.deviceType }
            .mapValues { it.value.size }
            .toList()
            .sortedByDescending { it.second }
            .take(5)
            .joinToString(",") { "${it.first.displayName}:${it.second}" }

        val byThreat = mapOf(
            "C" to detections.count { it.threatLevel == ThreatLevel.CRITICAL },
            "H" to detections.count { it.threatLevel == ThreatLevel.HIGH },
            "M" to detections.count { it.threatLevel == ThreatLevel.MEDIUM },
            "L" to detections.count { it.threatLevel == ThreatLevel.LOW }
        ).filter { it.value > 0 }
            .map { "${it.key}:${it.value}" }
            .joinToString(",")

        val content = """$ABBREVIATION_LEGEND

Generate surveillance summary, respond JSON:
{"headline":"1 sentence","findings":["point1","point2","point3"],"trend":"UP|DOWN|STABLE","hotspots":"locations or none","actions":["action1","action2"]}

PERIOD:$periodDescription
TOTAL:${detections.size}
${previousPeriodComparison?.let { "VS_PREV:$it" } ?: ""}
BY_TYPE:$byType
BY_THR:$byThreat(C=critical,H=high,M=medium,L=low)

JSON:"""

        return wrapGemmaPrompt(content)
    }

    // ==================== COMPACT CELLULAR/IMSI PROMPT ====================

    /**
     * Compact IMSI catcher analysis prompt - ~350 tokens
     */
    fun compactCellularPrompt(
        detection: Detection,
        analysis: CellularAnomalyAnalysis
    ): String {
        val content = """$ABBREVIATION_LEGEND

IMSI catcher det analysis. Respond JSON:
{"is_imsi":true/false,"conf":0-100,"explain":"1-2 sentences","data_risk":["type1","type2"],"action":"what to do"}

CELL_DATA:
imsi_score=${analysis.imsiCatcherScore}%
gen_chain=${analysis.encryptionDowngradeChain.joinToString(">")}
gen_down=${analysis.encryptionDowngraded}
move=${analysis.movementType.displayName}@${String.format("%.1f", analysis.speedKmh)}kmh
impossible_speed=${analysis.impossibleSpeed}
cell_trust=${analysis.cellTrustScore}%
sig_spike=${analysis.signalSpikeDetected}
down+spike=${analysis.downgradeWithSignalSpike}
down+new_tower=${analysis.downgradeWithNewTower}
lac_tac_changed=${analysis.lacTacChanged}
operator_changed=${analysis.operatorChanged}
roaming=${analysis.isRoaming}
fp_pct=${String.format("%.0f", analysis.falsePositiveLikelihood)}%
normal_handoff=${analysis.isLikelyNormalHandoff}
5g_beam=${analysis.isLikely5gBeamSteering}

RULES:fp_pct>50=likely NOT imsi catcher

JSON:"""

        return wrapGemmaPrompt(content)
    }

    // ==================== COMPACT GNSS PROMPT ====================

    /**
     * Compact GNSS spoofing/jamming prompt - ~300 tokens
     */
    fun compactGnssPrompt(
        detection: Detection,
        analysis: GnssAnomalyAnalysis
    ): String {
        val content = """$ABBREVIATION_LEGEND

GPS anomaly analysis. Respond JSON:
{"is_attack":true/false,"type":"SPOOF|JAM|NONE","conf":0-100,"trust_gps":true/false,"explain":"1-2 sentences","action":"what to do"}

GNSS_DATA:
spoof_pct=${String.format("%.0f", analysis.spoofingLikelihood)}%
jam_pct=${String.format("%.0f", analysis.jammingLikelihood)}%
cn0=${String.format("%.1f", analysis.currentCn0Mean)}dB
cn0_uniform=${analysis.cn0TooUniform}
low_elev_high_sig=${analysis.lowElevHighSignalCount}
geom_score=${String.format("%.0f", analysis.geometryScore * 100)}%
missing_const=${analysis.missingConstellations.joinToString(",") { it.code }}
fp_pct=${String.format("%.0f", analysis.falsePositiveLikelihood)}%
urban_multipath=${analysis.isLikelyUrbanMultipath}
indoor=${analysis.isLikelyIndoorSignalLoss}

RULES:fp_pct>50=likely normal GPS

JSON:"""

        return wrapGemmaPrompt(content)
    }

    // ==================== COMPACT ULTRASONIC PROMPT ====================

    /**
     * Compact ultrasonic beacon prompt - ~280 tokens
     */
    fun compactUltrasonicPrompt(
        detection: Detection,
        analysis: BeaconAnalysis
    ): String {
        val content = """$ABBREVIATION_LEGEND

Near-ultrasonic carrier det (measured tone; not decoded; source unidentified). Respond JSON:
{"is_tracking":true/false,"source":"unidentified","conf":0-100,"following":${analysis.followingUser},"explain":"1-2 sentences","action":"what to do"}

BEACON_DATA:
freq=${analysis.frequencyHz}Hz
kind=${analysis.signalType.displayName}
modulation=${analysis.modulationPatternType ?: "none"}
on_ms=${analysis.measuredActiveMs}
duty=${String.format("%.0f", analysis.dutyCycle * 100)}%
snr=${String.format("%.1f", analysis.snrDb)}dB
following=${analysis.followingUser}
locs=${analysis.locationsDetected}
persist=${String.format("%.0f", analysis.persistenceScore * 100)}%
fp_pct=${String.format("%.0f", analysis.falsePositiveLikelihood)}%
ambient_noise=${analysis.isLikelyAmbientNoise}

RULES:fp_pct>50=likely noise not beacon;never name a company

JSON:"""

        return wrapGemmaPrompt(content)
    }

    // ==================== COMPACT WIFI FOLLOWING PROMPT ====================

    /**
     * Compact WiFi following network prompt - ~300 tokens
     */
    fun compactWifiFollowingPrompt(
        detection: Detection,
        analysis: FollowingNetworkAnalysis
    ): String {
        val content = """$ABBREVIATION_LEGEND

WiFi network following user? Respond JSON:
{"is_following":true/false,"conf":0-100,"dev_type":"vehicle|foot|fixed|unknown","safety_concern":true/false,"explain":"1-2 sentences","action":"what to do"}

WIFI_DATA:
ssid=${sanitize(detection.ssid, 32).ifEmpty { "hidden" }}
sightings=${analysis.sightingCount}
locations=${analysis.distinctLocations}
follow_conf=${String.format("%.0f", analysis.followingConfidence)}%
path_corr=${String.format("%.0f", analysis.pathCorrelation * 100)}%
reappeared_elsewhere=${analysis.reappearedElsewhere}
vehicle=${analysis.vehicleMounted}
foot_surv=${analysis.possibleFootSurveillance}
fp_pct=${String.format("%.0f", analysis.falsePositiveLikelihood)}%
neighbor=${analysis.isLikelyNeighborNetwork}
commuter=${analysis.isLikelyCommuterDevice}

RULES:fp_pct>50=likely coincidence

JSON:"""

        return wrapGemmaPrompt(content)
    }

    // ==================== COMPACT PATTERN RECOGNITION PROMPT ====================

    /**
     * Compact pattern recognition prompt - ~400 tokens
     */
    fun compactPatternPrompt(
        detections: List<Detection>,
        timeWindowDescription: String
    ): String {
        val detectionList = detections.take(8).mapIndexed { i, d ->
            "${i + 1}:${d.deviceType.displayName},${d.threatLevel.displayName},${SignalLabels.compactValue(d)}"
        }.joinToString(";")

        val content = """$ABBREVIATION_LEGEND

Find patterns in dets. Respond JSON:
{"patterns":[{"type":"COORD|FOLLOW|TIME|GEO|ESCALATE|MULTI","dets":[1,2],"conf":"LOW|MED|HIGH","what":"meaning","action":"response"}],"no_patterns":true/false}

WINDOW:$timeWindowDescription
COUNT:${detections.size}
DETS:$detectionList

PATTERN_TYPES:
COORD=multiple devs working together
FOLLOW=devs appearing where user goes
TIME=devs activating same times
GEO=cluster in small area
ESCALATE=threat increasing
MULTI=different det types same area

JSON:"""

        return wrapGemmaPrompt(content)
    }

    // ==================== COMPACT USER EXPLANATION PROMPT ====================

    /**
     * Compact user-friendly explanation prompt - ~250 tokens
     */
    fun compactUserExplanationPrompt(
        detection: Detection,
        level: PromptTemplates.ExplanationLevel = PromptTemplates.ExplanationLevel.SIMPLE
    ): String {
        val levelInstr = when (level) {
            PromptTemplates.ExplanationLevel.SIMPLE -> "simple words,short sentences,analogies"
            PromptTemplates.ExplanationLevel.STANDARD -> "clear language,brief tech terms ok"
            PromptTemplates.ExplanationLevel.TECHNICAL -> "include tech details,protocols,mechanisms"
        }

        val content = """$ABBREVIATION_LEGEND

Explain det to user($levelInstr). Respond:
HEADLINE:5 words max
HAPPENING:1-2 sentences
MATTERS:why care
DO:
1.action
2.action
3.action
URGENCY:LOW|MED|HIGH|IMMEDIATE

DET:
${detection.deviceType.displayName}
${detection.protocol.displayName}
${detection.threatLevel.displayName}(${detection.threatScore}/100)
${detection.signalStrength.displayName}"""

        return wrapGemmaPrompt(content)
    }

    // ==================== COMPACT BLE PROMPT ====================

    /**
     * Compact BLE analysis prompt - ~350 tokens
     */
    fun compactBlePrompt(
        detection: Detection,
        analysis: BleAnalysisData
    ): String {
        val trackerInfo = if (analysis.isTrackerDevice) {
            "follow=${analysis.isFollowingUser},locs=${analysis.distinctLocationCount},dur=${analysis.durationMinutes}min,susp=${analysis.suspicionScore}/100,possess=${analysis.isPossessionSignal}"
        } else ""

        val spamInfo = if (analysis.isBleSpam) {
            "spam=${analysis.spamType},events=${analysis.spamEventsCount},rate=${String.format("%.1f", analysis.spamEventsPerSecond)}/s"
        } else ""

        val content = """$ABBREVIATION_LEGEND

BLE dev analysis. Respond JSON:
{"is_threat":true/false,"dev_type":"${analysis.deviceCategory.displayName}","conf":0-100,"fp_pct":0-100,"explain":"1-2 sentences","action":"what to do"}

BLE_DATA:
name=${sanitize(analysis.deviceName) ?: "unknown"}
mac=${sanitize(analysis.macAddress)}
cat=${analysis.deviceCategory.displayName}
sig=${analysis.rssi}dBm
adv_rate=${String.format("%.1f", analysis.advertisingRate)}pps
connect=${analysis.isConnectable}
${analysis.estimatedDistanceMeters?.let { "dist=${String.format("%.1f", it)}m" } ?: ""}
${if (trackerInfo.isNotEmpty()) "TRACKER:$trackerInfo" else ""}
${if (spamInfo.isNotEmpty()) "SPAM:$spamInfo" else ""}
fp_pct=${String.format("%.0f", analysis.falsePositiveLikelihood)}%
consumer=${analysis.isLikelyConsumerDevice}
passing=${analysis.isPassingBy}

RULES:fp_pct>50=likely benign BLE dev

JSON:"""

        return wrapGemmaPrompt(content)
    }

    // ==================== HELPER FUNCTIONS ====================

    /**
     * Build compact enriched data section.
     */
    private fun buildCompactEnrichedSection(data: EnrichedDetectorData): String {
        return when (data) {
            is EnrichedDetectorData.Cellular -> {
                val a = data.analysis
                "CELL:imsi=${a.imsiCatcherScore}%,radio=${a.currentEncryption.displayName},move=${a.movementType.displayName},trust=${a.cellTrustScore}%,fp=${String.format("%.0f", a.falsePositiveLikelihood)}%"
            }
            is EnrichedDetectorData.Gnss -> {
                val a = data.analysis
                "GNSS:spoof=${String.format("%.0f", a.spoofingLikelihood)}%,jam=${String.format("%.0f", a.jammingLikelihood)}%,geom=${String.format("%.0f", a.geometryScore * 100)}%,fp=${String.format("%.0f", a.falsePositiveLikelihood)}%"
            }
            is EnrichedDetectorData.Ultrasonic -> {
                val a = data.analysis
                "SONIC:kind=${a.signalType.displayName},track=${String.format("%.0f", a.trackingLikelihood)}%,follow=${a.followingUser},fp=${String.format("%.0f", a.falsePositiveLikelihood)}%"
            }
            is EnrichedDetectorData.WifiFollowing -> {
                val a = data.analysis
                "WIFI:follow=${String.format("%.0f", a.followingConfidence)}%,seen=${a.sightingCount}x${a.distinctLocations}loc,path=${String.format("%.0f", a.pathCorrelation * 100)}%,fp=${String.format("%.0f", a.falsePositiveLikelihood)}%"
            }
            is EnrichedDetectorData.Satellite -> {
                "SAT:type=${data.detectorType},${data.riskIndicators.take(2).joinToString(",")}"
            }
            is EnrichedDetectorData.Ble -> {
                val a = data.analysis
                "BLE:cat=${a.deviceCategory.displayName},sig=${a.rssi}dBm,adv=${String.format("%.1f", a.advertisingRate)}pps" +
                    (if (a.isTrackerDevice) ",follow=${a.isFollowingUser},susp=${a.suspicionScore}" else "") +
                    (if (a.isBleSpam) ",spam=${a.spamType}" else "") +
                    ",fp=${String.format("%.0f", a.falsePositiveLikelihood)}%"
            }
            is EnrichedDetectorData.WifiSsidMatch -> {
                "WIFI_SSID:ssid=${sanitize(data.ssid, 32).ifEmpty { "(hidden)" }},ch=${data.channel},sig=${data.rssiDbm}dBm,band=${data.frequencyBand},oui=${sanitize(data.ouiVendor, 32).ifEmpty { "unk" }},aps=${data.nearbyApCount},method=${data.detectionMethodName}"
            }
            is EnrichedDetectorData.RfEnvironment -> {
                "RF:type=${data.anomalyType},score=${data.rfThreatScore},nets=${data.totalNetworks},hidden=${data.hiddenNetworkCount},fp=${String.format("%.0f", data.falsePositiveLikelihood)}%"
            }
            is EnrichedDetectorData.TpmsFollowing -> data.analysis.toCompactSection()
            is EnrichedDetectorData.Shannon -> {
                val a = data.anomaly
                "SDM:type=${a.type.name},sev=${a.severity.name},conf=${String.format("%.0f", a.confidence * 100)}%"
            }
        }
    }

    /**
     * Estimate false positive likelihood for a detection (same rules as the rule-based text).
     */
    private fun estimateFalsePositiveLikelihood(
        detection: Detection,
        enrichedData: EnrichedDetectorData?
    ): Int = DescriptionGenerator.estimateFalsePositiveLikelihood(detection, enrichedData)
}

/**
 * Mode for prompt generation.
 */
enum class PromptMode(val displayName: String, val description: String) {
    VERBOSE("Verbose", "Full detailed prompts for maximum quality (~1500+ tokens)"),
    COMPACT("Compact", "Compressed prompts for faster inference (~400 tokens)"),
    AUTO("Auto", "Automatically select based on model and settings")
}
