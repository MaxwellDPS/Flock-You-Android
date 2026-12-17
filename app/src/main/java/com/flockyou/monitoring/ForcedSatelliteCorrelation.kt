package com.flockyou.monitoring

import com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState

/**
 * Forced-to-satellite correlation. Pure: plain data in, a finding out.
 *
 * Nobody attacks a phone by impersonating a satellite. The coherent attack is to take the
 * terrestrial service away (jamming, or a cell that rejects the phone) so that it falls back
 * to satellite. Android shows an app nothing of the satellite link itself, so the question
 * asked here is about the moment of the attach: is there independent evidence that the
 * terrestrial service was disrupted rather than simply absent?
 *
 * Three sources, each from another detector's stored result or stored history:
 *  (a) a cellular anomaly reported shortly before the attach,
 *  (b) GNSS or RF jamming reported shortly before (or just after) the attach,
 *  (c) trusted terrestrial cells known at this place: the phone has repeatedly camped on a
 *      mobile cell within [PLACE_RADIUS_METERS] of here.
 *
 * Severity follows how many agree. One sign alone is weak (a tower outage, a basement, a
 * cellular anomaly with its own false-positive rate), so it is LOW, or MEDIUM when the sign
 * is jamming, which is itself evidence of interference. Two are HIGH, three CRITICAL.
 */
internal object ForcedSatelliteCorrelation {

    /** How long before the attach a cellular anomaly or jamming report still counts. */
    const val LOOKBACK_MS = 5 * 60_000L

    /**
     * Jamming first reported up to this long after the attach still counts: the GNSS and RF
     * detectors confirm an episode over several readings and may report later than the modem
     * gives up on terrestrial service. A cellular anomaly after the attach does not count: it
     * may be about the satellite cell itself.
     */
    const val JAMMING_GRACE_MS = 2 * 60_000L

    /** Same radius the cellular detector uses for "trusted cells near here". */
    const val PLACE_RADIUS_METERS = 500.0

    /** A stored detection of another detector: what it is called and when it was seen. */
    data class Event(val label: String, val firstSeenMs: Long, val lastSeenMs: Long = firstSeenMs)

    /**
     * @property cellularAnomalies recent cellular detections
     * @property jamming recent GNSS / RF jamming detections
     * @property trustedCellsNearby trusted terrestrial cells recorded near the current
     *   position; null when unknown (no position, or no cellular trust data)
     */
    data class Evidence(
        val cellularAnomalies: List<Event> = emptyList(),
        val jamming: List<Event> = emptyList(),
        val trustedCellsNearby: Int? = null
    )

    data class Finding(
        /** The cellular anomaly closest before the attach, if any. */
        val cellular: Event?,
        /** The jamming report closest to the attach, if any. */
        val jamming: Event?,
        val trustedCellsNearby: Int
    ) {
        /** How many of the three sources agree (1-3). */
        val agreeing: Int
            get() = listOf(cellular != null, jamming != null, trustedCellsNearby > 0).count { it }

        val severity: AnomalySeverity
            get() = when (agreeing) {
                3 -> AnomalySeverity.CRITICAL
                2 -> AnomalySeverity.HIGH
                else -> if (jamming != null) AnomalySeverity.MEDIUM else AnomalySeverity.LOW
            }
    }

    /** @return null when none of the three sources has anything for this attach */
    fun assess(attachMs: Long, evidence: Evidence): Finding? {
        val from = attachMs - LOOKBACK_MS
        val cellular = evidence.cellularAnomalies
            .filter { it.firstSeenMs in from..attachMs || it.lastSeenMs in from..attachMs }
            .maxByOrNull { if (it.lastSeenMs <= attachMs) it.lastSeenMs else it.firstSeenMs }
        val jamming = evidence.jamming
            .filter { it.firstSeenMs <= attachMs + JAMMING_GRACE_MS && it.lastSeenMs >= from }
            .maxByOrNull { it.lastSeenMs }
        val trusted = (evidence.trustedCellsNearby ?: 0).coerceAtLeast(0)
        if (cellular == null && jamming == null && trusted == 0) return null
        return Finding(cellular, jamming, trusted)
    }

    fun anomaly(state: SatelliteConnectionState, finding: Finding, attachMs: Long, nowMs: Long): SatelliteAnomaly {
        val network = state.networkName?.takeIf { it.isNotBlank() } ?: state.connectionType.name
        val signs = buildList {
            finding.cellular?.let {
                val seenAt = if (it.lastSeenMs <= attachMs) it.lastSeenMs else it.firstSeenMs
                add("a cellular anomaly ${ago(attachMs - seenAt)} (${it.label})")
            }
            finding.jamming?.let {
                val timing = when {
                    it.firstSeenMs > attachMs -> "${(it.firstSeenMs - attachMs) / 1000} s after the switch"
                    it.lastSeenMs >= attachMs -> "still present at the switch"
                    else -> ago(attachMs - it.lastSeenMs)
                }
                add("jamming reported $timing (${it.label})")
            }
            if (finding.trustedCellsNearby > 0) {
                val cells = if (finding.trustedCellsNearby == 1) "1 mobile cell" else "${finding.trustedCellsNearby} mobile cells"
                add("$cells this phone has used repeatedly within ${PLACE_RADIUS_METERS.toInt()} m of here")
            }
        }
        return SatelliteAnomaly(
            type = SatelliteAnomalyType.FORCED_TO_SATELLITE,
            severity = finding.severity,
            timestamp = nowMs,
            description = "Switched to satellite ($network) with ${finding.agreeing} of 3 signs that terrestrial " +
                "service was disrupted rather than absent: " + signs.joinToString("; "),
            technicalDetails = buildMap<String, Any> {
                put(SatelliteAnomalyKeys.FORCED_SIGNS, finding.agreeing)
                put("satelliteNetwork", network)
                put("connectionType", state.connectionType.name)
                put(SatelliteAnomalyKeys.PLATFORM_CONFIRMED, state.platformConfirmed)
                finding.cellular?.let { put(SatelliteAnomalyKeys.FORCED_CELLULAR, it.label) }
                finding.jamming?.let { put(SatelliteAnomalyKeys.FORCED_JAMMING, it.label) }
                put(SatelliteAnomalyKeys.FORCED_TRUSTED_CELLS, finding.trustedCellsNearby)
            },
            recommendations = listOf(
                "Blocking or jamming the mobile network is the way to push a phone onto satellite",
                "This compares the switch with what the other detectors reported; nothing about the satellite link itself is measured",
                "Moving a few hundred metres and checking whether mobile service returns is a useful test",
                "A mobile network outage at a place you know looks the same from the phone"
            )
        )
    }

    private fun ago(ms: Long): String {
        val seconds = (ms / 1000).coerceAtLeast(0L)
        return if (seconds < 120) "$seconds s before" else "${seconds / 60} min before"
    }
}
