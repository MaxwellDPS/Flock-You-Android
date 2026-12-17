package com.flockyou.ai.correlation

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel

/**
 * GNSS interference seen together with jamming evidence on another radio.
 *
 * The GNSS monitor grades a loss of satellite signals by itself (receiver gain, whether the
 * device was moving). What it cannot know is whether other radios were hit at the same time.
 * A tunnel or a garage also takes the satellites away, but it does not produce a held
 * sub-GHz carrier, a Wi-Fi channel flooded with reservations or a phone pushed down to 2G.
 * Interference on several bands at once is what a broadband jammer produces, and jamming
 * 4G/5G to force phones onto 2G is how some cell-site simulators are operated.
 *
 * Inputs are stored detections only. The GNSS row covers its whole episode: while a reported
 * loss lasts, the scanning service keeps the row's last-seen time current (see
 * GnssSatelliteMonitor.interferenceEpisode), so "at the same time" is judged on presence
 * spans ([CorrelationTiming.presenceSpanMs]), not on the moment each was first reported.
 */
internal object GnssJammingCorroboration {

    /** Longest gap between the GNSS interference and the other evidence. */
    const val WINDOW_MS = 5 * 60_000L

    /** A loss or collapse of GNSS signals as GnssSatelliteMonitor reports it. */
    fun isGnssInterference(d: Detection): Boolean =
        d.protocol == DetectionProtocol.GNSS &&
            (d.detectionMethod == DetectionMethod.GNSS_JAMMING || d.detectionMethod == DetectionMethod.GNSS_SIGNAL_LOSS)

    /**
     * What a detection on another radio says about jamming, in words; null when it says
     * nothing about it.
     */
    fun otherBandEvidence(d: Detection): String? = when {
        d.protocol == DetectionProtocol.GNSS -> null
        d.deviceType == DeviceType.RF_JAMMER || d.detectionMethod == DetectionMethod.RF_JAMMER ->
            "Radio jamming indicator (${d.protocol.displayName})"
        d.detectionMethod == DetectionMethod.WIFI_CHANNEL_RESERVATION_FLOOD ->
            "Wi-Fi channel held by long reservations"
        d.detectionMethod == DetectionMethod.CELL_ENCRYPTION_DOWNGRADE ||
            d.detectionMethod == DetectionMethod.SDM_FORCED_2G_DETECTED ->
            "Phone pushed down to 2G (jamming 4G/5G forces this)"
        d.detectionMethod == DetectionMethod.CELL_NEIGHBOUR_COLLAPSE ->
            "Neighbour cells disappeared"
        else -> null
    }

    /**
     * One correlation per GNSS interference detection that has evidence on another radio
     * within [windowMs].
     *
     * Level: HIGH when the GNSS monitor itself graded the loss as jamming, or when two other
     * radios show evidence; MEDIUM for an ungraded loss with one other radio. Never CRITICAL:
     * the result says "something is jamming here", not who or why.
     */
    fun find(detections: List<Detection>, windowMs: Long = WINDOW_MS): List<CorrelatedThreat> {
        val gnssRows = detections.filter { isGnssInterference(it) }
        if (gnssRows.isEmpty()) return emptyList()
        val others = detections.mapNotNull { d -> otherBandEvidence(d)?.let { d to it } }
        if (others.isEmpty()) return emptyList()

        return gnssRows.mapNotNull { gnss ->
            val together = others.filter { (other, _) ->
                CorrelationTiming.presenceSpanMs(listOf(gnss, other)) <= windowMs
            }
            if (together.isEmpty()) return@mapNotNull null
            val members = listOf(gnss) + together.map { it.first }
            val otherProtocols = together.map { it.first.protocol }.distinct()
            val gradedAsJamming = gnss.detectionMethod == DetectionMethod.GNSS_JAMMING
            val level = if (gradedAsJamming || otherProtocols.size >= 2) ThreatLevel.HIGH else ThreatLevel.MEDIUM
            val span = CorrelationTiming.presenceSpanMs(members)
            val score = (0.5f + 0.15f * otherProtocols.size + (if (gradedAsJamming) 0.2f else 0f))
                .coerceIn(0f, 1f)
            val evidence = together.map { it.second }.distinct()
            CorrelatedThreat(
                id = stableCorrelationId("multi-band-jamming", members.map { it.id }),
                detections = members,
                correlationType = CorrelationType.MULTI_BAND_JAMMING,
                correlationScore = score,
                timeWindow = span,
                spatialProximity = null,
                analysis = buildString {
                    appendLine("## Interference on several radios at once")
                    appendLine()
                    appendLine(
                        if (gradedAsJamming) "Satellite signals are being jammed"
                        else "Satellite signals were lost suddenly"
                    )
                    appendLine("and, within ${span / 1000} s of that:")
                    evidence.forEach { appendLine("- $it") }
                    appendLine()
                    appendLine("A tunnel or building blocks the satellites but does not cause the other findings.")
                    appendLine("Several bands disturbed together point to a transmitter nearby.")
                },
                combinedThreatLevel = level,
                recommendations = listOf(
                    "Do not rely on the phone's position or on mobile data while this lasts",
                    "Move away and see whether satellites and network return together",
                    "Note the time and place if it happens here again"
                ),
                metadata = CorrelationMetadata(
                    gnssJammingScore = gnss.threatScore / 100f,
                    domainCount = otherProtocols.size + 1,
                    confidenceFactors = listOf(
                        if (gradedAsJamming) "GNSS loss graded as jamming by the GNSS monitor"
                        else "GNSS loss not graded as jamming by itself"
                    ) + evidence
                )
            )
        }
    }
}
