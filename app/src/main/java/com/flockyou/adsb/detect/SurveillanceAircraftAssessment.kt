package com.flockyou.adsb.detect

import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.ThreatScoring
import com.flockyou.detection.config.DetectionConstants.Adsb

/** The three surveillance-aircraft signals, each with its own settings toggle (RfPattern.AIRCRAFT_*). */
enum class AircraftSignal { WATCH_LIST, ORBIT, EMERGENCY_SQUAWK }

/** Transponder codes reserved for emergencies (ICAO Annex 10 Vol IV, 2.1.4.2). */
enum class EmergencySquawk(val code: String, val meaning: String) {
    UNLAWFUL_INTERFERENCE("7500", "unlawful interference"),
    RADIO_FAILURE("7600", "radio failure"),
    GENERAL_EMERGENCY("7700", "general emergency");

    /** "7700 (general emergency)". */
    val text: String get() = "$code ($meaning)"

    companion object {
        fun of(squawk: String?): EmergencySquawk? = squawk?.trim()?.let { s -> values().firstOrNull { it.code == s } }
    }
}

/** What was found about one aircraft. Each null signal was not found (or its toggle is off). */
data class AircraftSignals(
    val watchList: WatchListHit? = null,
    val orbit: OrbitFinding? = null,
    val emergency: EmergencySquawk? = null,
) {
    val isEmpty: Boolean get() = watchList == null && orbit == null && emergency == null
}

/** The rating of an aircraft's signals: one detection method, score and level. */
data class AircraftVerdict(
    val method: DetectionMethod,
    val score: Int,
    val level: ThreatLevel,
    val signals: AircraftSignals,
)

/**
 * Rates the signals of one aircraft (docs/ADSB_RECEIVER.md, "Surveillance aircraft"):
 *
 * | Signal                               | Level  |
 * |--------------------------------------|--------|
 * | on a list marked surveillance        | HIGH   |
 * | on another list                      | MEDIUM |
 * | orbiting over the phone              | MEDIUM |
 * | on any list and orbiting             | HIGH   |
 * | emergency squawk 7500 / 7600 / 7700  | INFO   |
 *
 * One weak indicator is not a high score: an orbit alone stays MEDIUM. CRITICAL is never
 * given: both signals come from an unauthenticated broadcast, so even together they are an
 * indication. An emergency squawk is information only: alone it is INFO (never an alert), and
 * next to another signal it changes nothing but the stored text.
 */
object SurveillanceAircraftScoring {

    fun assess(signals: AircraftSignals): AircraftVerdict? {
        val list = signals.watchList
        val orbit = signals.orbit
        val (method, score) = when {
            list != null && orbit != null -> DetectionMethod.ADSB_WATCH_LIST_ORBIT to Adsb.SCORE_WATCH_LIST_AND_ORBIT
            list != null -> DetectionMethod.ADSB_WATCH_LIST to
                if (list.surveillance) Adsb.SCORE_WATCH_LIST_SURVEILLANCE else Adsb.SCORE_WATCH_LIST_OTHER
            orbit != null -> DetectionMethod.ADSB_ORBIT to Adsb.SCORE_ORBIT
            signals.emergency != null -> DetectionMethod.ADSB_EMERGENCY_SQUAWK to Adsb.SCORE_EMERGENCY_SQUAWK
            else -> return null
        }
        // An unverified list can never push past HIGH (same cap as every unverified pack)
        val capped = if (list != null && !list.verified) {
            com.flockyou.data.sigpack.SignaturePackPolicy.effectiveScore(score, verified = false)
        } else score
        return AircraftVerdict(method, capped, ThreatScoring.scoreToSeverity(capped), signals)
    }

    /** The lines stored in matchedPatterns, most important first. [storeDistances] false drops the orbit numbers. */
    fun patternLines(signals: AircraftSignals, storeDistances: Boolean): List<String> = buildList {
        signals.watchList?.let { add(it.text) }
        signals.orbit?.let {
            add(
                "$ORBIT_HEADLINE: " + if (storeDistances) it.detail else "${it.lapsText()}, $DISTANCES_NOT_STORED"
            )
        }
        signals.emergency?.let { add("$EMERGENCY_HEADLINE ${it.text}") }
    }

    const val ORBIT_HEADLINE = "Circled over your position"
    const val EMERGENCY_HEADLINE = "Transponder emergency code"
    const val DISTANCES_NOT_STORED = "distances not stored (location storage is off)"
}
