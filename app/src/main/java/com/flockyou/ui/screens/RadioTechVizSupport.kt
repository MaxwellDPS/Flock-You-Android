package com.flockyou.ui.screens

import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.TECH_NOT_AVAILABLE
import com.flockyou.ui.components.viz.TechBand
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechFlag
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone

/*
 * Small helpers shared by the GNSS, satellite, ultrasonic, RF and Flipper technical models (pure, no Compose).
 */

/** The text a key/value row shows for [value]: the value, or the dash KeyValueRow draws for a missing one. */
internal fun radioTechText(value: String?): String = value?.takeIf { it.isNotBlank() } ?: TECH_NOT_AVAILABLE

/** Technical-panel tone of a status chip tone (the word next to it carries the meaning). */
internal fun StatusTone.radioTechTone(): TechTone = when (this) {
    StatusTone.ACTIVE -> TechTone.GOOD
    StatusTone.WARNING, StatusTone.PAUSED -> TechTone.MEDIUM
    StatusTone.ERROR -> TechTone.HIGH
    StatusTone.INFO -> TechTone.INFO
    StatusTone.DISABLED, StatusTone.INACTIVE -> TechTone.NEUTRAL
}

/** A tile for an optional value ("—" when missing). */
internal fun radioStat(label: String, value: String?, tone: TechTone = TechTone.NEUTRAL) =
    TechStat(label, radioTechText(value), if (value.isNullOrBlank()) TechTone.NEUTRAL else tone)

/**
 * A yes/no fact that may be unknown: a flag chip when known, else a "—" tile. Returned as a block list so a caller
 * can splice it in.
 */
internal fun radioOptionalFlag(label: String, on: Boolean?, onTone: TechTone = TechTone.HIGH): TechBlock =
    if (on == null) TechBlock.Stats(listOf(TechStat(label, TECH_NOT_AVAILABLE))) else TechBlock.Flags(listOf(TechFlag(label, on, onTone)))

/**
 * A gauge for an optional dBm reading on [bands]; a "—" tile when [dbm] is missing. [valueText] is the exact text
 * the old row showed.
 */
internal fun radioDbmGauge(label: String, dbm: Number?, valueText: String?, bands: List<TechBand>): TechBlock =
    if (dbm == null || valueText == null) {
        TechBlock.Stats(listOf(TechStat(label, radioTechText(valueText))))
    } else {
        TechBlock.Gauge(label, dbm.toFloat(), bands.first().from, bands.last().to, valueText, bands)
    }

/** Drops empty tile and flag blocks so a group never draws an empty row. */
internal fun List<TechBlock>.withoutEmptyBlocks(): List<TechBlock> = filterNot {
    (it is TechBlock.Stats && it.items.isEmpty()) || (it is TechBlock.Flags && it.items.isEmpty())
}
