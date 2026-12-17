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
 * Four sources. Three come from other detectors' stored results or history, one from this
 * monitor's own terrestrial record:
 *  (a) a cellular anomaly of a kind that means interference with terrestrial service
 *      (downgrade, catcher score, neighbour collapse, reject / barring; see
 *      ForcedSatelliteEvidenceSource), not marked false positive by the user, FIRST seen within
 *      [LOOKBACK_MS] before the attach and no later than the last poll that still saw this
 *      subscription off satellite (a row first seen after that may be about the satellite
 *      cell itself);
 *  (b) GNSS or RF jamming reported shortly before (or just after) the attach;
 *  (c) a usable terrestrial signal lost abruptly shortly before the attach
 *      ([TerrestrialBaseline.Assessment.abruptLoss]);
 *  (d) terrestrial service was working here recently: trusted terrestrial cells within
 *      [PLACE_RADIUS_METERS] of here that the cellular detector saw within [LOOKBACK_MS]
 *      before the attach. Having been here before is not enough.
 *
 * The ladder (one level per connection, raised when more signs agree):
 *  - 1 sign: LOW; MEDIUM when it is jamming, itself evidence of interference. An abrupt loss
 *    alone stays LOW (a tunnel, a lift, a tower going down look the same).
 *  - 2 signs: HIGH.
 *  - 3 or 4 signs: CRITICAL.
 * An ordinary drive out of coverage fades gradually (no (c)), produces no interference-type
 * cellular finding (no (a)) and no jamming (no (b)), so at most (d) holds: LOW.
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
     * @property cellularAnomalies recent interference-type cellular detections
     * @property jamming recent GNSS / RF jamming detections
     * @property trustedCellsNearby trusted terrestrial cells recorded near the current
     *   position and seen shortly before the attach; null when unknown (no position, or no
     *   cellular trust data)
     * @property abruptLoss the monitor's own record: a usable terrestrial signal lost abruptly
     *   before the attach ([Event.firstSeenMs] = the loss)
     */
    data class Evidence(
        val cellularAnomalies: List<Event> = emptyList(),
        val jamming: List<Event> = emptyList(),
        val trustedCellsNearby: Int? = null,
        val abruptLoss: Event? = null
    )

    data class Finding(
        /** The cellular anomaly closest before the attach, if any. */
        val cellular: Event?,
        /** The jamming report closest to the attach, if any. */
        val jamming: Event?,
        val trustedCellsNearby: Int,
        /** The abrupt loss of a usable terrestrial signal, if any. */
        val abruptLoss: Event? = null
    ) {
        /** How many of the four sources agree (1-4). */
        val agreeing: Int
            get() = listOf(cellular != null, jamming != null, abruptLoss != null, trustedCellsNearby > 0).count { it }

        val severity: AnomalySeverity
            get() = when {
                agreeing >= 3 -> AnomalySeverity.CRITICAL
                agreeing == 2 -> AnomalySeverity.HIGH
                jamming != null -> AnomalySeverity.MEDIUM
                else -> AnomalySeverity.LOW
            }
    }

    /**
     * @param cellularUntilMs latest first-seen time of a cellular anomaly that still counts:
     *   the last poll that saw the subscription off satellite (default: the attach)
     * @return null when none of the sources has anything for this attach
     */
    fun assess(attachMs: Long, evidence: Evidence, cellularUntilMs: Long = attachMs): Finding? {
        val from = attachMs - LOOKBACK_MS
        val until = minOf(cellularUntilMs, attachMs)
        // First seen in the window: a row first stored long ago and merely refreshed in the
        // window says nothing new about this attach
        val cellular = evidence.cellularAnomalies
            .filter { it.firstSeenMs in from..until }
            .maxByOrNull { it.firstSeenMs }
        val jamming = evidence.jamming
            .filter { it.firstSeenMs <= attachMs + JAMMING_GRACE_MS && it.lastSeenMs >= from }
            .maxByOrNull { it.lastSeenMs }
        val trusted = (evidence.trustedCellsNearby ?: 0).coerceAtLeast(0)
        val abrupt = evidence.abruptLoss?.takeIf { it.firstSeenMs in from..attachMs }
        if (cellular == null && jamming == null && trusted == 0 && abrupt == null) return null
        return Finding(cellular, jamming, trusted, abrupt)
    }

    fun anomaly(state: SatelliteConnectionState, finding: Finding, attachMs: Long, nowMs: Long): SatelliteAnomaly {
        val network = state.networkName?.takeIf { it.isNotBlank() } ?: state.connectionType.name
        val signs = buildList {
            finding.cellular?.let {
                add("a cellular anomaly ${ago(attachMs - it.firstSeenMs)} (${it.label})")
            }
            finding.jamming?.let {
                val timing = when {
                    it.firstSeenMs > attachMs -> "${(it.firstSeenMs - attachMs) / 1000} s after the switch"
                    it.lastSeenMs >= attachMs -> "still present at the switch"
                    else -> ago(attachMs - it.lastSeenMs)
                }
                add("jamming reported $timing (${it.label})")
            }
            finding.abruptLoss?.let {
                add("${it.label} ${ago(attachMs - it.firstSeenMs)}")
            }
            if (finding.trustedCellsNearby > 0) {
                val cells = if (finding.trustedCellsNearby == 1) "1 mobile cell" else "${finding.trustedCellsNearby} mobile cells"
                add(
                    "$cells this phone has used repeatedly within ${PLACE_RADIUS_METERS.toInt()} m of here, " +
                        "seen in the last ${LOOKBACK_MS / 60_000} min"
                )
            }
        }
        return SatelliteAnomaly(
            type = SatelliteAnomalyType.FORCED_TO_SATELLITE,
            severity = finding.severity,
            timestamp = nowMs,
            description = "Switched to satellite ($network) with ${finding.agreeing} of 4 signs that terrestrial " +
                "service was disrupted rather than absent: " + signs.joinToString("; "),
            technicalDetails = buildMap<String, Any> {
                put(SatelliteAnomalyKeys.FORCED_SIGNS, finding.agreeing)
                put("satelliteNetwork", network)
                put("connectionType", state.connectionType.name)
                put(SatelliteAnomalyKeys.PLATFORM_CONFIRMED, state.platformConfirmed)
                finding.cellular?.let { put(SatelliteAnomalyKeys.FORCED_CELLULAR, it.label) }
                finding.jamming?.let { put(SatelliteAnomalyKeys.FORCED_JAMMING, it.label) }
                finding.abruptLoss?.let { put(SatelliteAnomalyKeys.FORCED_ABRUPT_LOSS, it.label) }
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
