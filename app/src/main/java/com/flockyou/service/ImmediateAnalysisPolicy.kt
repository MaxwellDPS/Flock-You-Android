package com.flockyou.service

import com.flockyou.data.model.Detection
import com.flockyou.data.model.ThreatLevel

/**
 * Which stored detections get their own analysis job the moment they are stored.
 *
 * Every new detection used to enqueue one. On a two-hour drive (2026-12-17, Pixel 9 Pro XL)
 * 2,157 detections were stored, 2,120 of them LOW or INFO (passing Find My devices, beacons),
 * and each job reads the whole detection table and may run the on-device model for about ten
 * seconds. The one HIGH cellular detection of that drive still read "AI analysis not run yet"
 * 70 minutes later, behind that queue.
 *
 * Now only MEDIUM and above are analysed at once. LOW and INFO rows keep the rule-based result
 * they are stored with and are picked up by the periodic runs, which take the highest threat
 * level first (`BackgroundAnalysisWorker.Selection.selectDetectionsForAnalysis`). A row that
 * escalates to MEDIUM or above goes through the same call again and is then analysed at once.
 *
 * Nothing about detection, storage, scoring or alerting depends on this.
 */
internal object ImmediateAnalysisPolicy {
    val MIN_LEVEL: ThreatLevel = ThreatLevel.MEDIUM

    fun wantsImmediateAnalysis(detection: Detection): Boolean =
        detection.threatLevel.severity >= MIN_LEVEL.severity || detection.confirmedThreat
}
