package com.flockyou.ai.correlation

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionAddress
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel

/**
 * Broadband jamming: jamming indicators from receivers that have nothing in common, close
 * together in time. Pure.
 *
 * Each indicator alone has ordinary causes (a noisy power supply next to the Flipper, WiFi
 * networks dropping out in a lift, satellites lost under a roof). Two or three of them at
 * once, on different radios in different bands, is what one wideband interference source
 * produces. The bands:
 *  - SUB_GHZ: a jamming report of the Flipper Zero (raised noise floor on several
 *    frequencies, or a held carrier);
 *  - WIFI: a jamming report from the WiFi side (nearby networks knocked out together, or the
 *    2.4 GHz energy sweep of a sniffer board);
 *  - GNSS: satellite signals jammed.
 *
 * Supporting, never a band of their own: sudden loss of satellite signals, and a cellular
 * drop to 2G (a jammed 4G/5G band leaves the phone on 2G). The app has no "cellular service
 * lost" detection, so cellular outage itself is not part of the rule.
 */
internal object BroadbandJammingRule {

    enum class Band(val label: String) {
        SUB_GHZ("sub-GHz (Flipper Zero)"),
        WIFI("WiFi bands"),
        GNSS("satellite navigation")
    }

    /** Evidence of different bands must be present within this time of each other. */
    const val MAX_GAP_MS = 5 * 60_000L
    const val MIN_BANDS = 2
    const val ID_PREFIX = "jamming"

    data class Finding(
        val bands: List<Band>,
        /** The most recent jamming detection of each band, in band order. */
        val members: List<Detection>,
        val supporting: List<Detection>,
        val spanMs: Long,
        val level: ThreatLevel,
        val score: Float
    )

    /** The band [detection] is jamming evidence for, or null. */
    fun bandOf(detection: Detection): Band? = when {
        detection.detectionMethod == DetectionMethod.GNSS_JAMMING ||
            detection.deviceType == DeviceType.GNSS_JAMMER -> Band.GNSS
        detection.detectionMethod != DetectionMethod.RF_JAMMER -> null
        detection.detectionSource == DetectionSource.FLIPPER_SUBGHZ -> Band.SUB_GHZ
        // The USB sniffer board's held sub-GHz carrier (row "esp-rf-<frequency in Hz>"); its
        // 2.4 GHz sweep row is "esp-rf-2400" (EspSnifferSubsystem.reportEspRfInterference)
        isBoardSubGhzRow(detection.macAddress) -> Band.SUB_GHZ
        else -> Band.WIFI
    }

    private const val BOARD_SWEEP_ROW = DetectionAddress.BOARD_RF_ROW_PREFIX + "2400"

    private fun isBoardSubGhzRow(address: String?): Boolean =
        address != null && address.startsWith(DetectionAddress.BOARD_RF_ROW_PREFIX, ignoreCase = true) &&
            !address.equals(BOARD_SWEEP_ROW, ignoreCase = true)

    fun isSupporting(detection: Detection): Boolean =
        detection.detectionMethod == DetectionMethod.GNSS_SIGNAL_LOSS ||
            detection.detectionMethod == DetectionMethod.CELL_ENCRYPTION_DOWNGRADE

    /**
     * @param detections the detections of the analysis window (test-mode rows are the
     *   caller's concern, as for every other correlation)
     */
    fun evaluate(detections: List<Detection>): Finding? {
        // Per band, the evidence seen last
        val newest = detections
            .mapNotNull { d -> bandOf(d)?.let { it to d } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, list) -> list.maxByOrNull { CorrelationTiming.lastSeenAt(it) }!! }
        if (newest.size < MIN_BANDS) return null

        // Drop the band that is furthest from the others in time until the rest fit
        var kept = newest.toSortedMap()
        while (kept.size >= MIN_BANDS && CorrelationTiming.presenceSpanMs(kept.values.toList()) > MAX_GAP_MS) {
            val oldest = kept.minByOrNull { CorrelationTiming.lastSeenAt(it.value) }!!.key
            kept = kept.filterKeys { it != oldest }.toSortedMap()
        }
        if (kept.size < MIN_BANDS) return null

        val members = kept.values.toList()
        val span = CorrelationTiming.presenceSpanMs(members)
        val earliest = members.minOf { it.timestamp } - MAX_GAP_MS
        val latest = members.maxOf { CorrelationTiming.lastSeenAt(it) } + MAX_GAP_MS
        val supporting = detections.filter {
            isSupporting(it) && bandOf(it) == null &&
                CorrelationTiming.lastSeenAt(it) >= earliest && it.timestamp <= latest
        }

        // Two unrelated receivers agreeing: HIGH. All three: CRITICAL. Never below a member.
        val byCount = if (kept.size >= 3) ThreatLevel.CRITICAL else ThreatLevel.HIGH
        val strongestMember = members.maxByOrNull { it.threatLevel.severity }!!.threatLevel
        val level = if (strongestMember.severity > byCount.severity) strongestMember else byCount
        val score = ((if (kept.size >= 3) 0.9f else 0.7f) + 0.05f * supporting.size.coerceAtMost(2))
            .coerceAtMost(0.95f)

        return Finding(kept.keys.toList(), members, supporting, span, level, score)
    }

    /** The finding as a correlated threat, or nothing. */
    fun correlate(detections: List<Detection>): List<CorrelatedThreat> {
        val finding = evaluate(detections) ?: return emptyList()
        val all = finding.members + finding.supporting
        return listOf(
            CorrelatedThreat(
                // The bands identify the finding, so it stays one card (and one alert) while
                // the rows behind it are re-sighted
                id = stableCorrelationId(ID_PREFIX, finding.bands.map { it.name }),
                detections = all,
                correlationType = CorrelationType.BROADBAND_JAMMING,
                correlationScore = finding.score,
                timeWindow = finding.spanMs,
                spatialProximity = null,
                analysis = analysisText(finding),
                combinedThreatLevel = finding.level,
                recommendations = listOf(
                    "Radio links around you may not work: do not rely on wireless alarms, trackers, remote keys or navigation here",
                    "Check that a vehicle really locked; a jammed remote key leaves it open",
                    "Move away and see whether the indicators stop; if they follow you the source is with you or your vehicle",
                    "A fault in equipment nearby can produce the same readings"
                )
            )
        )
    }

    fun analysisText(finding: Finding): String = buildString {
        append("Jamming indicators on ${finding.bands.size} independent receivers")
        append(if (finding.spanMs < 60_000L) " at the same time: " else " within ${finding.spanMs / 60_000L + 1} minutes: ")
        append(finding.bands.joinToString(", ") { it.label })
        append(". Each alone has ordinary causes; together they fit one wideband interference source.")
        if (finding.supporting.isNotEmpty()) {
            append(" Also seen: ")
            append(finding.supporting.map { it.detectionMethod.displayName }.distinct().joinToString(", "))
            append(".")
        }
        append(" The app cannot locate the source or tell a jammer from faulty equipment.")
    }
}
