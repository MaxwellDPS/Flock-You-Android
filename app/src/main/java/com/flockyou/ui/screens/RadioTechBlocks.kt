package com.flockyou.ui.screens

import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.TECH_NOT_AVAILABLE
import com.flockyou.ui.components.viz.TechBand
import com.flockyou.ui.components.viz.TechBands
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechFlag
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone

/*
 * Small pure helpers shared by the cellular, Wi-Fi, Bluetooth and TPMS technical panels (see
 * CellularTechModel.kt, WifiTechModel.kt, BluetoothTechModel.kt, TpmsTechModel.kt): signal gauges that fall back to
 * a tile when the value is missing, and band presets for the LTE / NR quality measurements.
 */

/** A tile value: [value], or the em dash a key/value row shows for a missing one. */
internal fun radioTechValue(value: String?): String = value?.takeIf { it.isNotBlank() } ?: TECH_NOT_AVAILABLE

/** LTE / NR RSRQ in dB (3GPP reporting range about -20 .. -3; -10 and better is good). */
internal val radioTechRsrqBands: List<TechBand> = listOf(
    TechBand(-20f, -15f, TechTone.SIGNAL_WEAK, "Poor"),
    TechBand(-15f, -10f, TechTone.SIGNAL_MEDIUM, "Fair"),
    TechBand(-10f, -3f, TechTone.SIGNAL_GOOD, "Good")
)

/** LTE / NR SINR in dB (below 0 the noise wins; 20 and above is excellent). */
internal val radioTechSinrBands: List<TechBand> = listOf(
    TechBand(-20f, 0f, TechTone.SIGNAL_VERY_WEAK, "Poor"),
    TechBand(0f, 13f, TechTone.SIGNAL_MEDIUM, "Fair"),
    TechBand(13f, 20f, TechTone.SIGNAL_GOOD, "Good"),
    TechBand(20f, 30f, TechTone.SIGNAL_EXCELLENT, "Excellent")
)

/** One measurement for [radioTechSignalBlocks]: [text] is the exact value text, [value] null when not reported. */
internal data class RadioTechReading(
    val label: String,
    val value: Int?,
    val text: String?,
    val bands: List<TechBand> = TechBands.cellularDbm
)

/**
 * A gauge per reported measurement, on its bands; measurements without a number go together into one tile block,
 * showing their text, or [missingText] (the em dash by default, or the screen's own "Unknown") when they have none.
 */
internal fun radioTechSignalBlocks(
    readings: List<RadioTechReading>,
    missingText: String = TECH_NOT_AVAILABLE
): List<TechBlock> {
    val gauges = readings.filter { it.value != null }.map { r ->
        TechBlock.Gauge(
            label = r.label,
            value = r.value!!.toFloat(),
            min = r.bands.first().from,
            max = r.bands.last().to,
            valueText = r.text ?: r.value.toString(),
            bands = r.bands
        )
    }
    val missing = readings.filter { it.value == null }.map { TechStat(it.label, it.text?.takeIf { t -> t.isNotBlank() } ?: missingText) }
    return if (missing.isEmpty()) gauges else gauges + TechBlock.Stats(missing)
}

/** A trust score 0-100 on the trust bands, e.g. "72 / 100". */
internal fun radioTechTrustGauge(label: String, score: Int, valueText: String): TechBlock.Gauge =
    TechBlock.Gauge(label, score.toFloat(), 0f, 100f, valueText, TechBands.trust)

/** A count tile, toned [tone] when above zero (a worrying count). */
internal fun radioTechCount(label: String, count: Int, tone: TechTone = TechTone.NEUTRAL): TechStat =
    TechStat(label, count.toString(), if (count > 0) tone else TechTone.NEUTRAL)

/** A yes/no fact whose "yes" is reassuring. */
internal fun radioTechGood(label: String, on: Boolean): TechFlag = TechFlag(label, on, TechTone.GOOD)

/** A yes/no fact that is neither good nor bad. */
internal fun radioTechInfo(label: String, on: Boolean): TechFlag = TechFlag(label, on, TechTone.INFO)

/** The tech tone of a subsystem status tone. */
internal fun StatusTone.radioTechTone(): TechTone = when (this) {
    StatusTone.ACTIVE -> TechTone.GOOD
    StatusTone.WARNING, StatusTone.PAUSED -> TechTone.MEDIUM
    StatusTone.ERROR -> TechTone.HIGH
    StatusTone.INFO -> TechTone.INFO
    StatusTone.DISABLED, StatusTone.INACTIVE -> TechTone.NEUTRAL
}
