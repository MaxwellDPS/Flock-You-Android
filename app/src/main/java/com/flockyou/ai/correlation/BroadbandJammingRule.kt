package com.flockyou.ai.correlation

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionAddress
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.ThreatLevel

/**
 * Jamming on several radios at once: one correlated finding ([CorrelationType.BROADBAND_JAMMING])
 * from jamming evidence of receivers that have nothing in common. Pure.
 *
 * Each indicator alone has ordinary causes (a noisy power supply next to the Flipper, WiFi
 * networks dropping out in a lift, satellites lost under a roof). Several of them at once, on
 * different radios, is what one wideband interference source produces; jamming 4G/5G so that
 * phones fall back to 2G is also how some cell-site simulators are operated.
 *
 * This is the single rule for that finding. It merges two earlier rules: the RF one (sub-GHz,
 * WiFi and GNSS jamming as independent bands) and the GNSS one (GnssJammingCorroboration: a
 * GNSS interference episode corroborated by any other radio, including the cellular 2G
 * fallback). A set of stored detections yields at most one finding.
 *
 * Bands (direct jamming evidence of one receiver):
 *  - SUB_GHZ: a Flipper Zero jamming report (raised noise floor on several frequencies, or a
 *    held carrier once it is HIGH: [isFlipperSubGhzBand]) or the USB sniffer board's held
 *    sub-GHz carrier;
 *  - WIFI: a jamming report from the WiFi side (nearby networks knocked out together, the
 *    board's 2.4 GHz energy sweep), or a WiFi channel held by RTS/CTS reservations at flood
 *    rate (the HIGH "WiFi channel jamming" row);
 *  - GNSS: GNSS_JAMMING, i.e. a loss the GNSS monitor graded as jamming itself (receiver gain
 *    fell, or the device was not moving). Its row's last-seen time is kept current while the
 *    episode lasts (GnssSatelliteMonitor.interferenceEpisode).
 *
 * Supporting (never a band of their own; they make a finding together with one band):
 *  - GNSS_SIGNAL_LOSS: the GNSS monitor grades a loss as this exactly when it found no
 *    interference evidence (gain unchanged = something blocked the sky) or could not tell;
 *  - the phone pushed down to 2G (CELL_ENCRYPTION_DOWNGRADE, SDM_FORCED_2G_DETECTED) and
 *    neighbour cells disappearing (CELL_NEIGHBOUR_COLLAPSE): the effect of a jammed 4G/5G
 *    band, but also of ordinary network behaviour;
 *  - long WiFi channel reservations below flood rate (MEDIUM row: effect not measured).
 *
 * The app has no "cellular service lost" detection, so a cellular outage is not an input.
 */
internal object BroadbandJammingRule {

    enum class Band(val label: String) {
        SUB_GHZ("sub-GHz (Flipper Zero / sniffer board)"),
        WIFI("WiFi bands"),
        GNSS("satellite navigation")
    }

    enum class Support(val label: String) {
        GNSS_LOSS("sudden loss of satellite signals"),
        CELLULAR("phone pushed down to 2G or neighbour cells gone"),
        WIFI_RESERVATIONS("long WiFi channel reservations")
    }

    /**
     * Evidence must be present within this time of each other (presence spans, see
     * [CorrelationTiming.presenceSpanMs]). Both earlier rules used 5 minutes.
     */
    const val MAX_GAP_MS = 5 * 60_000L
    const val ID_PREFIX = "jamming"

    data class Finding(
        val bands: List<Band>,
        /** The most recent detection of each band, in band order. */
        val members: List<Detection>,
        val supports: List<Support>,
        val supporting: List<Detection>,
        val spanMs: Long,
        val level: ThreatLevel,
        val score: Float
    )

    private const val BOARD_SWEEP_ROW = DetectionAddress.BOARD_RF_ROW_PREFIX + "2400"

    private fun isBoardSubGhzRow(address: String?): Boolean =
        address != null && address.startsWith(DetectionAddress.BOARD_RF_ROW_PREFIX, ignoreCase = true) &&
            !address.equals(BOARD_SWEEP_ROW, ignoreCase = true)

    /** The band [detection] is direct jamming evidence for, or null. */
    fun bandOf(detection: Detection): Band? = when (detection.detectionMethod) {
        DetectionMethod.GNSS_JAMMING ->
            if (detection.protocol == DetectionProtocol.GNSS) Band.GNSS else null
        DetectionMethod.RF_JAMMER -> when {
            detection.detectionSource == DetectionSource.FLIPPER_SUBGHZ ->
                if (isFlipperSubGhzBand(detection)) Band.SUB_GHZ else null
            // The sniffer board's held sub-GHz carrier (row "esp-rf-<frequency in Hz>"); its
            // 2.4 GHz sweep row is "esp-rf-2400" (EspSnifferSubsystem.reportEspRfInterference)
            isBoardSubGhzRow(detection.macAddress) -> Band.SUB_GHZ
            else -> Band.WIFI
        }
        DetectionMethod.WIFI_CHANNEL_RESERVATION_FLOOD ->
            if (detection.threatLevel.severity >= ThreatLevel.HIGH.severity) Band.WIFI else null
        else -> null
    }

    /**
     * A Flipper jamming row is band evidence when it is broadband by itself: the raised noise
     * floor (three or more hop frequencies, MEDIUM from 20 s on), or a held carrier that has
     * become HIGH (held on three or more frequencies, or kept up for a minute:
     * scanner/flipper/SubGhzHeldCarrier.kt). Detection-lowering for the correlation, on
     * purpose: one carrier on one frequency (MEDIUM) is what a nearby handheld radio or wireless
     * headset produces, and counting it as a jammed band let it make a HIGH cross-radio finding
     * with any WiFi or GNSS hiccup. A real jammer reaches HIGH within a rotation of the hop list
     * (broadband) or a minute (narrowband) and counts from then on. The start-up floor report
     * (LOW, no baseline yet) does not count either.
     */
    private fun isFlipperSubGhzBand(detection: Detection): Boolean =
        if (com.flockyou.scanner.flipper.SubGhzFloorJamming.isFloorRow(detection.macAddress)) {
            detection.threatLevel.severity >= ThreatLevel.MEDIUM.severity
        } else {
            detection.threatLevel.severity >= ThreatLevel.HIGH.severity
        }

    /** What [detection] supports, or null. Never set for a detection that is a band. */
    fun supportOf(detection: Detection): Support? = when (detection.detectionMethod) {
        DetectionMethod.GNSS_SIGNAL_LOSS -> Support.GNSS_LOSS
        DetectionMethod.CELL_ENCRYPTION_DOWNGRADE, DetectionMethod.SDM_FORCED_2G_DETECTED,
        DetectionMethod.CELL_NEIGHBOUR_COLLAPSE -> Support.CELLULAR
        DetectionMethod.WIFI_CHANNEL_RESERVATION_FLOOD ->
            if (bandOf(detection) == null) Support.WIFI_RESERVATIONS else null
        else -> null
    }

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
        if (newest.isEmpty()) return null

        // Drop the band that is furthest from the others in time until the rest fit
        var kept = newest.toSortedMap()
        while (kept.size >= 2 && CorrelationTiming.presenceSpanMs(kept.values.toList()) > MAX_GAP_MS) {
            val oldest = kept.minByOrNull { CorrelationTiming.lastSeenAt(it.value) }!!.key
            kept = kept.filterKeys { it != oldest }.toSortedMap()
        }
        val members = kept.values.toList()

        // Supporting rows present within the window of a member
        val supporting = detections.filter { s ->
            supportOf(s) != null && members.any { m -> CorrelationTiming.presenceSpanMs(listOf(m, s)) <= MAX_GAP_MS }
        }
        val supports = supporting.mapNotNull { supportOf(it) }.distinct().sorted()

        // A finding needs two bands, or one band with supporting evidence. The second case is
        // the GNSS rule's (an ungraded GNSS loss or a 2G fallback next to a jamming report);
        // kept because it errs toward reporting and never lowers a member.
        if (kept.size < 2 && supports.isEmpty()) return null

        // Severity ladder:
        //  - two or more bands: HIGH (two unrelated receivers agree; both earlier rules);
        //  - one band with supporting evidence: HIGH when that band is GNSS (the GNSS monitor
        //    already graded the loss as jamming) or the support comes from two kinds of
        //    evidence; MEDIUM otherwise (GNSS rule);
        //  - never above HIGH by itself. The RF rule made three bands CRITICAL without a
        //    stated reason; the GNSS rule wrote one: the finding says "something is jamming
        //    here", not who or why. That written reason is followed. Three bands still
        //    score higher.
        //  - never below the strongest member: the correlation only ever raises.
        val byEvidence = when {
            kept.size >= 2 -> ThreatLevel.HIGH
            Band.GNSS in kept.keys || supports.size >= 2 -> ThreatLevel.HIGH
            else -> ThreatLevel.MEDIUM
        }
        val strongestMember = members.maxByOrNull { it.threatLevel.severity }!!.threatLevel
        val level = if (strongestMember.severity > byEvidence.severity) strongestMember else byEvidence

        val base = when (kept.size) {
            1 -> 0.5f
            2 -> 0.7f
            else -> 0.9f
        }
        val score = (base + 0.05f * supports.size.coerceAtMost(2)).coerceAtMost(0.95f)
        val span = CorrelationTiming.presenceSpanMs(members + supporting)

        return Finding(kept.keys.toList(), members, supports, supporting, span, level, score)
    }

    /** The finding as a correlated threat, or nothing. At most one per call. */
    fun correlate(detections: List<Detection>): List<CorrelatedThreat> {
        val finding = evaluate(detections) ?: return emptyList()
        val all = finding.members + finding.supporting
        val gnss = finding.members.firstOrNull { bandOf(it) == Band.GNSS }
        return listOf(
            CorrelatedThreat(
                // The kinds of evidence identify the finding, so it stays one card (and one
                // alert) while the rows behind it are re-sighted; more evidence is a new one
                id = stableCorrelationId(ID_PREFIX, finding.bands.map { it.name } + finding.supports.map { it.name }),
                detections = all,
                correlationType = CorrelationType.BROADBAND_JAMMING,
                correlationScore = finding.score,
                timeWindow = finding.spanMs,
                spatialProximity = null,
                analysis = analysisText(finding),
                combinedThreatLevel = finding.level,
                recommendations = listOf(
                    "Radio links around you may not work: do not rely on wireless alarms, trackers, remote keys, mobile data or navigation here",
                    "Check that a vehicle really locked; a jammed remote key leaves it open",
                    "Move away and see whether the indicators stop together; if they follow you the source is with you or your vehicle",
                    "Note the time and place if it happens here again",
                    "A fault in equipment nearby can produce the same readings"
                ),
                metadata = CorrelationMetadata(
                    gnssJammingScore = gnss?.let { it.threatScore / 100f },
                    domainCount = all.map { it.protocol }.distinct().size,
                    confidenceFactors = finding.bands.map { "Jamming evidence: ${it.label}" } +
                        finding.supports.map { "Supporting: ${it.label}" }
                )
            )
        )
    }

    fun analysisText(finding: Finding): String = buildString {
        if (finding.bands.size >= 2) {
            append("Jamming indicators on ${finding.bands.size} independent receivers")
        } else {
            append("A jamming indicator (${finding.bands.single().label}) together with other radio trouble")
        }
        append(if (finding.spanMs < 60_000L) " at the same time" else " within ${finding.spanMs / 60_000L + 1} minutes")
        append(": ")
        append(finding.bands.joinToString(", ") { it.label })
        if (finding.supports.isNotEmpty()) {
            append("; also ")
            append(finding.supports.joinToString(", ") { it.label })
        }
        append(". Each alone has ordinary causes (a tunnel blocks satellites but does not jam other radios); ")
        append("together they fit one interference source nearby.")
        append(" The app cannot locate the source or tell a jammer from faulty equipment.")
    }
}
