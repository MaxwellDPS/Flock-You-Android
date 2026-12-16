package com.flockyou.ui.components

import com.flockyou.ui.components.viz.TechBand
import com.flockyou.ui.components.viz.TechTone

/*
 * Shared pieces of the diagnostics technical panels (service health, sensor diagnostics, Home, AI settings): status
 * tones as tech tones and the band scales those panels use that TechBands does not have. Pure.
 */

/** A status chip tone as the matching technical-panel tone (running = good, error = high, warning / paused = medium). */
internal fun StatusTone.asTechTone(): TechTone = when (this) {
    StatusTone.ACTIVE -> TechTone.GOOD
    StatusTone.ERROR -> TechTone.HIGH
    StatusTone.WARNING, StatusTone.PAUSED -> TechTone.MEDIUM
    StatusTone.INFO -> TechTone.INFO
    StatusTone.DISABLED, StatusTone.INACTIVE -> TechTone.NEUTRAL
}

internal object DiagBands {
    /** A 0-100 success rate: below 80 % failing, 80-95 % shaky, above healthy (the old warning cut was 80 %). */
    val successRate: List<TechBand> = listOf(
        TechBand(0f, 80f, TechTone.HIGH, "Failing"),
        TechBand(80f, 95f, TechTone.MEDIUM, "Shaky"),
        TechBand(95f, 100f, TechTone.GOOD, "Healthy")
    )

    /** Threading health score 0-100 (the dashboard's cuts: under 60 poor, under 80 fair). */
    val healthScore: List<TechBand> = listOf(
        TechBand(0f, 60f, TechTone.HIGH, "Poor"),
        TechBand(60f, 80f, TechTone.MEDIUM, "Fair"),
        TechBand(80f, 100f, TechTone.GOOD, "Healthy")
    )

    /** Share of a memory limit in use, 0-100. */
    val memoryUse: List<TechBand> = listOf(
        TechBand(0f, 70f, TechTone.GOOD, "OK"),
        TechBand(70f, 90f, TechTone.MEDIUM, "High"),
        TechBand(90f, 100f, TechTone.HIGH, "Near limit")
    )

    /** Battery charge 0-100. */
    val battery: List<TechBand> = listOf(
        TechBand(0f, 15f, TechTone.HIGH, "Low"),
        TechBand(15f, 40f, TechTone.MEDIUM, "Fair"),
        TechBand(40f, 100f, TechTone.GOOD, "Good")
    )

    /** Download progress 0-100. */
    val progress: List<TechBand> = listOf(
        TechBand(0f, 100f, TechTone.INFO, "In progress"),
        TechBand(100f, 100f, TechTone.GOOD, "Done")
    )
}

/** Percent of [part] in [whole], 0 when [whole] is 0. */
internal fun percentOf(part: Number, whole: Number): Float {
    val w = whole.toDouble()
    return if (w <= 0.0) 0f else (part.toDouble() / w * 100.0).toFloat().coerceIn(0f, 100f)
}
