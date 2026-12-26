package com.flockyou.detection

import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel

/**
 * Threat score helpers.
 *
 * Each detector sets the level and score of what it reports (per-pattern constant scores for BLE
 * and WiFi signatures, the IMSI-catcher score for cellular, the monitor's anomaly confidence or
 * type base score for GNSS, RF, ultrasonic and WiFi anomalies, a severity base plus context
 * bonuses for satellite). [reconcile] then keeps the score inside the band of the level on every
 * write. [getImpactFactor] is used for display and by the alert-precision policy only.
 *
 * Severity thresholds are calibrated to prevent false high-severity alerts:
 * - CRITICAL (90-100): Confirmed active threat, immediate action needed
 * - HIGH (70-89): High probability threat, investigate immediately
 * - MEDIUM (50-69): Moderate concern, monitor closely
 * - LOW (30-49): Possible concern, log and watch
 * - INFO (0-29): Notable but not threatening
 */
object ThreatScoring {

    // ============================================================================
    // Impact Factors by Device Type
    // ============================================================================

    /**
     * Get the impact factor for a device type.
     * Delegates to the single authoritative source in ImpactFactors.
     */
    fun getImpactFactor(deviceType: DeviceType): Double {
        return ImpactFactors.get(deviceType)
    }

    /** Added to a detection's confidence by an independent confirming indicator (known-camera boost). */
    object ConfidenceAdjustments {
        const val MULTIPLE_CONFIRMING_INDICATORS = 0.2
    }

    /** Fixed scores of findings that carry no evidence of their own. */
    object BaseLikelihoods {
        const val BLUETOOTH_BEACON_RETAIL = 15    // Common in stores, not targeted
    }

    /**
     * Convert final score to severity level.
     *
     * Thresholds are calibrated to ensure severity matches actual threat probability:
     * - CRITICAL (90-100): Confirmed active threat, immediate action needed
     * - HIGH (70-89): High probability threat, investigate immediately
     * - MEDIUM (50-69): Moderate concern, monitor closely
     * - LOW (30-49): Possible concern, log and watch
     * - INFO (0-29): Notable but not threatening
     */
    fun scoreToSeverity(score: Int): ThreatLevel = when {
        score >= 90 -> ThreatLevel.CRITICAL
        score >= 70 -> ThreatLevel.HIGH
        score >= 50 -> ThreatLevel.MEDIUM
        score >= 30 -> ThreatLevel.LOW
        else -> ThreatLevel.INFO
    }

    // ============================================================================
    // Level / score consistency (one rule for every stored or alerted detection)
    // ============================================================================

    /** Scores that belong to [level] in the table of [scoreToSeverity]. */
    fun scoreBand(level: ThreatLevel): IntRange = when (level) {
        ThreatLevel.CRITICAL -> 90..100
        ThreatLevel.HIGH -> 70..89
        ThreatLevel.MEDIUM -> 50..69
        ThreatLevel.LOW -> 30..49
        ThreatLevel.INFO -> 0..29
    }

    /**
     * The rule: a detection's threat LEVEL is authoritative, and its score is kept inside the
     * band of that level.
     *
     * Why the level and not the score: the level is the judgement every alert decision is
     * made on (notification toggles, subsystem "alert on HIGH/CRITICAL", popups, automation
     * minimum level). Several sources set it deliberately below what a raw type score says,
     * e.g. RogueWifiMonitor derives it from its confidence in the evidence while the score is
     * the anomaly type's base score, and KnownCameraProximity caps a dataset boost at HIGH.
     * Deriving the level from the score instead would turn those MEDIUM rows (shown as
     * "85 / MEDIUM" in the v0.0.5 test drive) into HIGH alerts without any new evidence.
     * Clamping the score changes no alert and no level; it only stops the score shown next
     * to a level from contradicting it.
     */
    fun alignScore(score: Int, level: ThreatLevel): Int {
        val band = scoreBand(level)
        return score.coerceIn(band.first, band.last)
    }

    /**
     * [detection] with its score moved into its level's band (see [alignScore]). Applied by the
     * repositories on every write (insert, escalation, update) and by the alert path, so a
     * stored or alerted detection never shows a score from another level's band.
     */
    fun reconcile(detection: com.flockyou.data.model.Detection): com.flockyou.data.model.Detection {
        val aligned = alignScore(detection.threatScore, detection.threatLevel)
        return if (aligned == detection.threatScore) detection else detection.copy(threatScore = aligned)
    }
}
