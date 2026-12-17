package com.flockyou.adsb.detect

import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.ThreatScoring
import com.flockyou.detection.config.DetectionConstants.Adsb

/** The surveillance-aircraft signals, each with its own settings toggle (RfPattern.AIRCRAFT_*). */
enum class AircraftSignal { WATCH_LIST, LE_REGISTRY, ORBIT, SPEED_ENFORCEMENT, EMERGENCY_SQUAWK }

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
    /** On the built-in list of aircraft registered to law-enforcement agencies. */
    val leRegistry: LeRegistryHit? = null,
    val speedEnforcement: SpeedEnforcementFinding? = null,
) {
    val isEmpty: Boolean
        get() = watchList == null && orbit == null && emergency == null && leRegistry == null && speedEnforcement == null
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
 * | Signal                                                | Level  |
 * |-------------------------------------------------------|--------|
 * | on a list marked surveillance                         | HIGH   |
 * | on another list                                       | MEDIUM |
 * | registered to a law-enforcement agency (built-in)     | MEDIUM |
 * | orbiting over the phone                               | MEDIUM |
 * | speed-enforcement pattern near the phone              | MEDIUM |
 * | on any list and orbiting or speed pattern             | HIGH   |
 * | law-enforcement registration and orbit or speed pattern | HIGH |
 * | emergency squawk 7500 / 7600 / 7700                   | INFO   |
 *
 * One weak indicator is not a high score: an orbit, a speed pattern or a registration alone
 * stays MEDIUM. CRITICAL is never given: every signal comes from an unauthenticated broadcast
 * (the address and the positions alike), so even together they are an indication. An
 * emergency squawk is information only: alone it is INFO (never an alert), and next to another
 * signal it changes nothing but the stored text.
 *
 * When several combinations apply, the highest score wins (earlier in [candidates] on a tie).
 * A combination that rests on an unverified watch list is capped like every unverified pack.
 */
object SurveillanceAircraftScoring {

    private class Candidate(val method: DetectionMethod, val score: Int, val fromUnverifiedList: Boolean)

    fun assess(signals: AircraftSignals): AircraftVerdict? {
        val best = candidates(signals)
            .map { c ->
                val score = if (c.fromUnverifiedList) {
                    com.flockyou.data.sigpack.SignaturePackPolicy.effectiveScore(c.score, verified = false)
                } else c.score
                c.method to score
            }
            .maxByOrNull { it.second } ?: return null
        return AircraftVerdict(best.first, best.second, ThreatScoring.scoreToSeverity(best.second), signals)
    }

    private fun candidates(signals: AircraftSignals): List<Candidate> = buildList {
        val list = signals.watchList
        val le = signals.leRegistry
        val orbit = signals.orbit
        val speed = signals.speedEnforcement
        val unverified = list != null && !list.verified
        if (list != null) {
            if (orbit != null) add(Candidate(DetectionMethod.ADSB_WATCH_LIST_ORBIT, Adsb.SCORE_WATCH_LIST_AND_ORBIT, unverified))
            if (speed != null) {
                add(Candidate(DetectionMethod.ADSB_WATCH_LIST_SPEED_ENFORCEMENT, Adsb.SCORE_WATCH_LIST_AND_SPEED_ENFORCEMENT, unverified))
            }
        }
        if (le != null) {
            if (speed != null) {
                add(Candidate(DetectionMethod.ADSB_LE_REGISTRY_SPEED_ENFORCEMENT, Adsb.SCORE_LE_REGISTRY_AND_SPEED_ENFORCEMENT, false))
            }
            if (orbit != null) add(Candidate(DetectionMethod.ADSB_LE_REGISTRY_ORBIT, Adsb.SCORE_LE_REGISTRY_AND_ORBIT, false))
        }
        if (list != null) {
            add(
                Candidate(
                    DetectionMethod.ADSB_WATCH_LIST,
                    if (list.surveillance) Adsb.SCORE_WATCH_LIST_SURVEILLANCE else Adsb.SCORE_WATCH_LIST_OTHER,
                    unverified
                )
            )
        }
        if (le != null) add(Candidate(DetectionMethod.ADSB_LE_REGISTRY, Adsb.SCORE_LE_REGISTRY, false))
        // The speed pattern is the more specific description of a flight that also orbits
        if (speed != null) add(Candidate(DetectionMethod.ADSB_SPEED_ENFORCEMENT, Adsb.SCORE_SPEED_ENFORCEMENT, false))
        if (orbit != null) add(Candidate(DetectionMethod.ADSB_ORBIT, Adsb.SCORE_ORBIT, false))
        if (signals.emergency != null) add(Candidate(DetectionMethod.ADSB_EMERGENCY_SQUAWK, Adsb.SCORE_EMERGENCY_SQUAWK, false))
    }

    /** The lines stored in matchedPatterns, most important first. [storeDistances] false drops the orbit numbers. */
    fun patternLines(signals: AircraftSignals, storeDistances: Boolean): List<String> = buildList {
        signals.watchList?.let { add(it.text) }
        signals.leRegistry?.let { add(it.text) }
        signals.orbit?.let {
            add(
                "$ORBIT_HEADLINE: " + if (storeDistances) it.detail else "${it.lapsText()}, $DISTANCES_NOT_STORED"
            )
        }
        // No distance from the phone in it: kept as is whether or not locations are stored
        signals.speedEnforcement?.let { add("$SPEED_ENFORCEMENT_HEADLINE: ${it.detail}") }
        signals.emergency?.let { add("$EMERGENCY_HEADLINE ${it.text}") }
    }

    const val ORBIT_HEADLINE = "Circled over your position"
    const val SPEED_ENFORCEMENT_HEADLINE = "Flying a speed-enforcement pattern over the road"
    const val EMERGENCY_HEADLINE = "Transponder emergency code"
    const val DISTANCES_NOT_STORED = "distances not stored (location storage is off)"
}
