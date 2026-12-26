package com.flockyou.ai

import com.flockyou.data.model.Detection
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.profile.DeviceTypeProfileRegistry
import com.flockyou.privilege.PrivilegeMode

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
 */
object CompactPromptTemplates {

    // ==================== ABBREVIATION LEGEND ====================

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

    // ==================== COMPACT SUMMARY PROMPT ====================

    // ==================== COMPACT CELLULAR/IMSI PROMPT ====================

    // ==================== COMPACT GNSS PROMPT ====================

    // ==================== COMPACT ULTRASONIC PROMPT ====================

    // ==================== COMPACT WIFI FOLLOWING PROMPT ====================

    // ==================== COMPACT PATTERN RECOGNITION PROMPT ====================

    // ==================== COMPACT USER EXPLANATION PROMPT ====================

    // ==================== COMPACT BLE PROMPT ====================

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

