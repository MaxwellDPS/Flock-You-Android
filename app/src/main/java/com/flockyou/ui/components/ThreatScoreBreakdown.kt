package com.flockyou.ui.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.flockyou.data.model.Detection
import com.flockyou.detection.ImpactFactors
import java.util.Locale

/**
 * Note shown wherever the score is explained. Stored threat scores are per-protocol constants or anomaly scores
 * clamped into their level's band; they are not computed as likelihood × impact × confidence.
 */
const val SCORE_BASIS_NOTE: String =
    "The score is the value the detector stored for this finding, kept within its threat level's band. " +
        "The impact factor is context about the device type, not a term of the score."

/** Plain description of an impact factor (detection/ImpactFactors.kt bands). */
internal fun impactFactorBandDescription(impactFactor: Double): String = when {
    impactFactor >= 2.0 -> "Can intercept communications"
    impactFactor >= 1.5 -> "Stalking or tracking risk"
    impactFactor >= 1.0 -> "Known surveillance equipment"
    impactFactor >= 0.7 -> "Consumer device"
    else -> "Infrastructure"
}

/** "stored score 78 (HIGH band) · device impact ×2.0", the Detail design's "Score basis" line. */
internal fun scoreBasisLine(detection: Detection): String =
    "stored score ${detection.threatScore} (${detection.threatLevel.name} band) · device impact ×" +
        String.format(Locale.US, "%.1f", ImpactFactors.get(detection.deviceType))

