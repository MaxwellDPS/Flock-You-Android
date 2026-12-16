package com.flockyou.ui.components.viz

import androidx.compose.runtime.Immutable

/*
 * Pure model of an advanced-mode "technical" panel: groups of visual blocks (gauges on banded scales, flag chips,
 * stat tiles, chains, distributions) instead of a flat key/value list. No Android imports, so builders can be unit
 * tested.
 *
 * Every block can flatten itself back to label/value pairs ([TechBlock.entries]). Tests use that to prove a
 * visual panel shows every value the old key/value list showed (advanced mode is a superset, see
 * docs/ui-rework/advanced-data-manifest.md).
 */

/** Colour role of a band, chip or value. Renderers map it to a design-system token; the word always goes with it. */
enum class TechTone {
    CRITICAL, HIGH, MEDIUM, LOW, INFO,
    /** Benign / reassuring (e.g. "likely normal handoff" set). */
    GOOD,
    NEUTRAL,
    SIGNAL_EXCELLENT, SIGNAL_GOOD, SIGNAL_MEDIUM, SIGNAL_WEAK, SIGNAL_VERY_WEAK
}

/** One segment of a gauge's scale, [from] inclusive to [to] exclusive (the last band includes its end). */
@Immutable
data class TechBand(val from: Float, val to: Float, val tone: TechTone, val label: String)

@Immutable
data class TechStat(val label: String, val value: String, val tone: TechTone = TechTone.NEUTRAL)

/**
 * A yes/no fact. When [on], the chip is drawn in [onTone]: a threat tone when "yes" is the worrying answer, [TechTone.GOOD] when it is reassuring.
 */
@Immutable
data class TechFlag(val label: String, val on: Boolean, val onTone: TechTone = TechTone.HIGH)

@Immutable
data class TechChip(val text: String, val tone: TechTone = TechTone.NEUTRAL)

/** A signed adjustment in percent points, drawn as a bar either side of zero. */
@Immutable
data class TechContribution(val label: String, val deltaPercent: Int, val valueText: String, val note: String)

@Immutable
data class TechBar(val label: String, val value: Float, val valueText: String)

@Immutable
sealed interface TechBlock {
    /** Label/value pairs this block shows, in the old key/value wording. */
    fun entries(): List<Pair<String, String>>

    /** [value] placed on the [min]..[max] scale made of [bands]. [valueText] is the exact value as text. */
    @Immutable
    data class Gauge(
        val label: String,
        val value: Float,
        val min: Float,
        val max: Float,
        val valueText: String,
        val bands: List<TechBand>,
        val caption: String? = null
    ) : TechBlock {
        val band: TechBand? get() = bandOf(value, bands)
        override fun entries() = listOf(label to valueText)
    }

    /** Big-number tiles. */
    @Immutable
    data class Stats(val items: List<TechStat>) : TechBlock {
        override fun entries() = items.map { it.label to it.value }
    }

    /** Yes/no facts as chips; the set ones stand out, the unset ones are muted. */
    @Immutable
    data class Flags(val items: List<TechFlag>) : TechBlock {
        override fun entries() = items.map { it.label to if (it.on) "Yes" else "No" }
    }

    /** Ordered steps, e.g. an encryption downgrade NR -> LTE -> GSM. The last step carries [tone]. */
    @Immutable
    data class Chain(val label: String, val steps: List<String>, val tone: TechTone = TechTone.NEUTRAL) : TechBlock {
        override fun entries() = listOf(label to if (steps.isEmpty()) "none" else steps.joinToString(" -> "))
    }

    /** A set of tokens (UUIDs, constellations, pattern ids). [entryText] overrides the flattened value. */
    @Immutable
    data class Chips(
        val label: String,
        val items: List<TechChip>,
        val mono: Boolean = false,
        val entryText: String? = null
    ) : TechBlock {
        override fun entries() =
            listOf(label to (entryText ?: if (items.isEmpty()) "none" else items.joinToString("\n") { it.text }))
    }

    /** Signed adjustments either side of zero, scaled to +/- [range] percent points. */
    @Immutable
    data class Contributions(val items: List<TechContribution>, val range: Int = 20) : TechBlock {
        override fun entries() = items.map { it.label to it.valueText }
    }

    /** Horizontal bars relative to the largest value (band split, channel or OUI counts). */
    @Immutable
    data class Distribution(val label: String, val bars: List<TechBar>, val entryText: String) : TechBlock {
        override fun entries() = listOf(label to entryText)
    }

    /** A first/last span: two ends and the time between them. */
    @Immutable
    data class Span(
        val startLabel: String,
        val start: String,
        val endLabel: String,
        val end: String,
        val middle: String
    ) : TechBlock {
        override fun entries() = listOf(startLabel to start, endLabel to end)
    }

    /** Prose: a description, guidance or a method explanation. */
    @Immutable
    data class Note(val label: String, val text: String?, val tone: TechTone = TechTone.NEUTRAL) : TechBlock {
        override fun entries() = listOf(label to text.orEmpty())
    }

    /** Evidence lines (risk / false-positive indicators). */
    @Immutable
    data class Bullets(val label: String, val items: List<String>, val tone: TechTone = TechTone.NEUTRAL) : TechBlock {
        override fun entries() = listOf(label to if (items.isEmpty()) "none" else items.joinToString("\n"))
    }

    /** Exact identifiers that are best read as label/value (MAC, BSSID, IDs, Unix times). */
    @Immutable
    data class Fields(val rows: List<Pair<String, String?>>) : TechBlock {
        override fun entries() = rows.map { it.first to it.second.orEmpty() }
    }
}

/** A titled group of blocks inside a technical panel. */
@Immutable
data class TechGroup(val title: String, val blocks: List<TechBlock>) {
    fun entries(): List<Pair<String, String>> = blocks.flatMap { it.entries() }
}

/** Every label/value pair shown by [groups]. */
fun List<TechGroup>.entries(): List<Pair<String, String>> = flatMap { it.entries() }

/** The band [value] falls in; values outside the scale take the nearest end band. */
fun bandOf(value: Float, bands: List<TechBand>): TechBand? {
    if (bands.isEmpty()) return null
    if (value < bands.first().from) return bands.first()
    return bands.firstOrNull { value >= it.from && value < it.to } ?: bands.last()
}

// region Band presets

object TechBands {
    /** Threat score 0-100 on the app's level bands (scoreToThreatLevel). */
    val threatScore: List<TechBand> = listOf(
        TechBand(0f, 30f, TechTone.INFO, "INFO"),
        TechBand(30f, 50f, TechTone.LOW, "LOW"),
        TechBand(50f, 70f, TechTone.MEDIUM, "MEDIUM"),
        TechBand(70f, 90f, TechTone.HIGH, "HIGH"),
        TechBand(90f, 100f, TechTone.CRITICAL, "CRITICAL")
    )

    /** A 0-100 risk / likelihood where higher is worse. */
    val risk: List<TechBand> = listOf(
        TechBand(0f, 40f, TechTone.LOW, "Low"),
        TechBand(40f, 70f, TechTone.MEDIUM, "Elevated"),
        TechBand(70f, 100f, TechTone.HIGH, "High")
    )

    /** A 0-100 false-positive likelihood: higher means more likely harmless. */
    val falsePositive: List<TechBand> = listOf(
        TechBand(0f, 40f, TechTone.NEUTRAL, "Unlikely FP"),
        TechBand(40f, 70f, TechTone.MEDIUM, "Possible FP"),
        TechBand(70f, 100f, TechTone.GOOD, "Likely FP")
    )

    /** A 0-100 trust / match score where higher is better. */
    val trust: List<TechBand> = listOf(
        TechBand(0f, 40f, TechTone.HIGH, "Low"),
        TechBand(40f, 70f, TechTone.MEDIUM, "Fair"),
        TechBand(70f, 100f, TechTone.GOOD, "Good")
    )

    /** Wi-Fi / Bluetooth LE RSSI (rssiToSignalStrength). */
    val rssi: List<TechBand> = listOf(
        TechBand(-100f, -80f, TechTone.SIGNAL_VERY_WEAK, "Very weak"),
        TechBand(-80f, -70f, TechTone.SIGNAL_WEAK, "Weak"),
        TechBand(-70f, -60f, TechTone.SIGNAL_MEDIUM, "Medium"),
        TechBand(-60f, -50f, TechTone.SIGNAL_GOOD, "Good"),
        TechBand(-50f, -30f, TechTone.SIGNAL_EXCELLENT, "Excellent")
    )

    /** Cellular dBm (cellularDbmToSignalStrength). */
    val cellularDbm: List<TechBand> = listOf(
        TechBand(-125f, -110f, TechTone.SIGNAL_VERY_WEAK, "Very weak"),
        TechBand(-110f, -100f, TechTone.SIGNAL_WEAK, "Weak"),
        TechBand(-100f, -85f, TechTone.SIGNAL_MEDIUM, "Medium"),
        TechBand(-85f, -70f, TechTone.SIGNAL_GOOD, "Good"),
        TechBand(-70f, -50f, TechTone.SIGNAL_EXCELLENT, "Excellent")
    )

    /** GNSS carrier-to-noise density, dB-Hz. */
    val cn0: List<TechBand> = listOf(
        TechBand(0f, 20f, TechTone.SIGNAL_VERY_WEAK, "Unusable"),
        TechBand(20f, 30f, TechTone.SIGNAL_WEAK, "Weak"),
        TechBand(30f, 40f, TechTone.SIGNAL_MEDIUM, "Fair"),
        TechBand(40f, 50f, TechTone.SIGNAL_GOOD, "Strong"),
        TechBand(50f, 60f, TechTone.SIGNAL_EXCELLENT, "Very strong")
    )
}

// endregion
