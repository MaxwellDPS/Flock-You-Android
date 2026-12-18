package com.flockyou.service

import com.flockyou.data.AutoAnalyzeLevel
import com.flockyou.data.model.Detection

/**
 * Which stored detections get their own analysis job the moment they are stored.
 *
 * Every new detection used to enqueue one. On a two-hour drive (2026-12-17, Pixel 9 Pro XL)
 * 2,157 detections were stored, 2,120 of them LOW or INFO (passing Find My devices, beacons),
 * and each job reads the whole detection table and may run the on-device model for about ten
 * seconds. The one HIGH cellular detection of that drive still read "AI analysis not run yet"
 * 70 minutes later, behind that queue.
 *
 * The cut-off is the user's "Auto-analyze new detections" setting ([AutoAnalyzeLevel]); its
 * default, MEDIUM and above, is what was fixed here before. Rows below it keep the rule-based
 * result they are stored with and are picked up by the periodic runs, which take the highest
 * threat level first (`BackgroundAnalysisWorker.Selection.selectDetectionsForAnalysis`). A row
 * that escalates to the cut-off or above goes through the same call again and is then analysed
 * at once. A detection the user confirmed as a threat is analysed at once whatever its level,
 * unless the setting is Off.
 *
 * Nothing about detection, storage, scoring or alerting depends on this.
 */
internal object ImmediateAnalysisPolicy {
    fun wantsImmediateAnalysis(
        detection: Detection,
        level: AutoAnalyzeLevel = AutoAnalyzeLevel.DEFAULT
    ): Boolean {
        val minLevel = level.minLevel ?: return false
        return detection.threatLevel.severity >= minLevel.severity || detection.confirmedThreat
    }
}
