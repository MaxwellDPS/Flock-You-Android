package com.flockyou.service

import com.flockyou.ai.FalsePositiveAnalyzer
import com.flockyou.data.AlertDecision
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.OwnDeviceMatcher
import com.flockyou.detection.ImpactFactors

/**
 * Alert precision: which detections are pushed as a heads-up alert and which are posted
 * quietly (still a notification, still stored and shown in the app, but no sound, vibration,
 * heads-up or popup).
 *
 * This changes how an alert is delivered, never whether a detection is made, stored, scored or
 * shown, and never its level. It runs after [com.flockyou.data.AlertPolicy] (the user's own
 * notification settings) and can only make a loud alert quiet.
 *
 * Why: in the v0.0.5 test drive a TOLL READER SSID-pattern match (MEDIUM, impact 0.6) that the
 * app's own quick false-positive check rated at 40% posted a heads-up "surveillance device"
 * alert, and Android marked the app as "recently noisy". Users who are pushed alerts for
 * toll gantries and fleet routers learn to ignore the app, including its real alerts.
 *
 * What is never made quiet (alerts exactly as before):
 *  - CRITICAL, whatever the device type
 *  - every behavioural detection and every protocol without a stable device identity, as
 *    defined by [OwnDeviceMatcher.isBehavioural]: following trackers, evil twin, deauth,
 *    karma, rogue AP, surveillance van, spam, MITM, IMSI catchers and all cellular, satellite,
 *    GNSS, RF and ultrasonic findings
 *  - device types with impact >= [HIGH_IMPACT_MIN] (interception, forensics, trackers,
 *    hacking tools, GNSS/RF jammers): a false positive there is cheap, a missed alert is not
 *
 * What is made quiet:
 *  - infrastructure device types (impact <= [LOW_IMPACT_MAX]: toll readers, traffic sensors,
 *    speed / red-light cameras, fleet vehicles): the impact table itself says "not an attack"
 *  - other device-identity matches the app rates as likely false positives: quick FP score
 *    >= [FalsePositiveAnalyzer.MEDIUM_CONFIDENCE_FP_THRESHOLD] (0.6, "likely FP") at any level
 *    below CRITICAL, or >= [FalsePositiveAnalyzer.LOW_CONFIDENCE_FP_THRESHOLD] (0.4, "possibly
 *    FP") at MEDIUM or below. Scores >= 0.8 are already not alerted at all by the processor.
 *  - a lone identity match (detection method SSID_PATTERN or MAC_PREFIX, first sighting)
 *    with FP >= 0.4 at HIGH as well: one name or OUI match is the weakest evidence the app
 *    has, and the WiFi review of the test drive found those rows behind most noisy alerts.
 *    A second sighting or any behavioural method makes it loud again.
 *  - LOW and INFO levels: the app itself rates these as weak; they are listed and posted,
 *    not pushed. (High-impact types and behavioural findings are excluded above, so a LOW
 *    tracker, forensics or cellular finding still alerts as before.)
 *  - ordinary radio traffic heard by a Flipper ("RF Anomaly" rows at LOW or INFO,
 *    [isRoutineRadioSignal]): remotes, weather sensors, meters, undecoded carriers, infrared.
 *    They counted as behavioural because the RF protocol has no device identity, so with LOW
 *    alerts switched on every neighbour's key fob rang like a tracker. Still loud: the same type
 *    at MEDIUM or above (a repeated rolling code, a transmitter met at several places), and
 *    every jamming finding, which has a type of its own.
 *
 * The FP score used is the quick rule-based check made just before the alert; the background
 * worker's later (LLM) score does not exist yet at that moment. Without any FP score only the
 * impact rule applies.
 */
object AlertPrecisionPolicy {

    const val LOW_IMPACT_MAX = 0.6
    const val HIGH_IMPACT_MIN = 1.5

    data class Verdict(val quiet: Boolean, val reason: String)

    fun assess(detection: Detection, fpScore: Float?): Verdict {
        val level = detection.threatLevel
        if (level == ThreatLevel.CRITICAL) return Verdict(false, "critical")
        if (isRoutineRadioSignal(detection)) return Verdict(true, "routine radio signal ${level.name}")
        if (OwnDeviceMatcher.isBehavioural(detection)) return Verdict(false, "behavioural detection")
        val impact = ImpactFactors.get(detection.deviceType)
        if (impact >= HIGH_IMPACT_MIN) return Verdict(false, "high-impact device type")
        if (impact <= LOW_IMPACT_MAX) {
            return Verdict(true, "infrastructure device type (impact $impact)")
        }
        if (level.severity <= ThreatLevel.LOW.severity) {
            return Verdict(true, "low level ${level.name}")
        }
        if (fpScore != null) {
            if (fpScore >= FalsePositiveAnalyzer.LOW_CONFIDENCE_FP_THRESHOLD && isLoneIdentityMatch(detection)) {
                return Verdict(true, "single identity match (FP ${(fpScore * 100).toInt()}%)")
            }
            if (fpScore >= FalsePositiveAnalyzer.MEDIUM_CONFIDENCE_FP_THRESHOLD) {
                return Verdict(true, "likely false positive (FP ${(fpScore * 100).toInt()}%)")
            }
            if (fpScore >= FalsePositiveAnalyzer.LOW_CONFIDENCE_FP_THRESHOLD &&
                level.severity <= ThreatLevel.MEDIUM.severity
            ) {
                return Verdict(true, "possible false positive at ${level.name} (FP ${(fpScore * 100).toInt()}%)")
            }
        }
        return Verdict(false, "default")
    }

    private fun isRoutineRadioSignal(detection: Detection): Boolean =
        detection.deviceType == DeviceType.RF_ANOMALY && detection.threatLevel.severity <= ThreatLevel.LOW.severity

    /** One SSID or OUI match seen once: no behaviour, no repetition behind it. */
    fun isLoneIdentityMatch(detection: Detection): Boolean =
        detection.seenCount <= 1 && detection.detectionMethod in LONE_IDENTITY_METHODS

    private val LONE_IDENTITY_METHODS = setOf(DetectionMethod.SSID_PATTERN, DetectionMethod.MAC_PREFIX)

    /** [decision] made quiet when [verdict] says so; otherwise unchanged. */
    fun apply(decision: AlertDecision, verdict: Verdict): AlertDecision {
        if (!verdict.quiet || !decision.notify || decision.silent) return decision
        return decision.copy(silent = true, vibrate = false, popup = false, reason = "quiet: ${verdict.reason}")
    }
}
