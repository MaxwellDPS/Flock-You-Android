package com.flockyou.ui.screens

import com.flockyou.ui.components.asTechTone
import com.flockyou.ai.EnrichedDetectorData
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomaly
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssEnvironmentStatus
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssMeasurementData
import com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.enrichedTechGroups
import com.flockyou.ui.components.viz.TechBand
import com.flockyou.ui.components.viz.TechBands
import com.flockyou.ui.components.viz.TechBar
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechFlag
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone
import java.util.Locale

/*
 * Advanced-mode visual groups of the GNSS "Technical details" sections (GnssSensorTechnical.kt). Pure, so a unit
 * test checks that every row the key/value lists show (simple mode still draws those) is shown here too.
 */

internal const val GNSS_TECH_TIME_PATTERN = "yyyy-MM-dd HH:mm:ss"

private const val NS_PER_MS = 1_000_000.0

/** Dilution of precision: lower is better. Usual reading bands (1 ideal, 2-5 good, over 10 poor). */
private val DOP_BANDS: List<TechBand> = listOf(
    TechBand(0f, 1f, TechTone.SIGNAL_EXCELLENT, "Ideal"),
    TechBand(1f, 2f, TechTone.SIGNAL_GOOD, "Excellent"),
    TechBand(2f, 5f, TechTone.SIGNAL_MEDIUM, "Good"),
    TechBand(5f, 10f, TechTone.SIGNAL_WEAK, "Moderate"),
    TechBand(10f, 20f, TechTone.SIGNAL_VERY_WEAK, "Poor")
)

private fun Float?.fmt1(): String? = this?.let { String.format(Locale.US, "%.1f", it) }

private fun yesNo(value: Boolean): String = if (value) "Yes" else "No"

private fun availability(value: Boolean): String = if (value) "Available" else "Not available"

private fun dopBlock(label: String, dop: Float?): TechBlock =
    if (dop == null) {
        TechBlock.Stats(listOf(radioStat(label, null)))
    } else {
        TechBlock.Gauge(label, dop, DOP_BANDS.first().from, DOP_BANDS.last().to, dop.fmt1()!!, DOP_BANDS)
    }

internal fun cn0Gauge(label: String, cn0: Double, text: String) =
    TechBlock.Gauge(label, cn0.toFloat(), TechBands.cn0.first().from, TechBands.cn0.last().to, text, TechBands.cn0)

// region Summary

/** Rows of the GNSS summary as the key/value list shows them (simple mode). `null` value: drawn as a dash. */
internal fun gnssSummaryRows(status: GnssEnvironmentStatus): List<Pair<String, String?>> = listOf(
    "Avg C/N0" to String.format(Locale.US, "%.1f dB-Hz", status.averageCn0DbHz),
    "Raw measurements available" to yesNo(status.hasRawMeasurements),
    "HDOP" to status.hdop.fmt1(),
    "VDOP" to status.vdop.fmt1(),
    "PDOP" to status.pdop.fmt1(),
    "Fix accuracy" to status.fixAccuracyMeters?.let { "${it.fmt1()} m" },
    "Spoofing risk" to status.spoofingRiskLevel.name,
    "Jamming detected" to yesNo(status.jammingDetected),
    "Status time" to UiTimeFormat.format(status.timestamp, GNSS_TECH_TIME_PATTERN)
)

/** Advanced: spoofing / jamming verdict, signal on the C/N0 bands, fix geometry on DOP bands. */
internal fun gnssSummaryTechGroups(status: GnssEnvironmentStatus): List<TechGroup> = listOf(
    TechGroup(
        "Is the receiver being spoofed or jammed?",
        listOf(
            TechBlock.Stats(
                listOf(TechStat("Spoofing risk", status.spoofingRiskLevel.name, status.spoofingRiskLevel.tone().asTechTone()))
            ),
            TechBlock.Flags(listOf(TechFlag("Jamming detected", status.jammingDetected, TechTone.HIGH)))
        )
    ),
    TechGroup(
        "Signal",
        listOf(
            cn0Gauge("Avg C/N0", status.averageCn0DbHz, String.format(Locale.US, "%.1f dB-Hz", status.averageCn0DbHz)),
            TechBlock.Flags(listOf(TechFlag("Raw measurements available", status.hasRawMeasurements, TechTone.GOOD)))
        )
    ),
    TechGroup(
        "Fix",
        listOf(
            dopBlock("HDOP", status.hdop),
            dopBlock("VDOP", status.vdop),
            dopBlock("PDOP", status.pdop),
            TechBlock.Stats(
                listOf(
                    radioStat("Fix accuracy", status.fixAccuracyMeters?.let { "${it.fmt1()} m" }),
                    TechStat("Status time", UiTimeFormat.format(status.timestamp, GNSS_TECH_TIME_PATTERN))
                )
            )
        )
    )
)

// endregion

// region Satellites

/** Advanced: satellites per constellation, bar length the mean C/N0. Shown above the per-satellite table. */
internal fun gnssConstellationTechGroups(status: GnssEnvironmentStatus?, satellites: List<SatelliteInfo>): List<TechGroup> {
    val stats = gnssConstellationStats(status, satellites)
    if (stats.isEmpty()) return emptyList()
    val bars = stats.map { stat ->
        val cn0 = stat.avgCn0DbHz?.let { String.format(Locale.US, "%.1f dB-Hz", it) } ?: "no C/N0"
        TechBar(
            stat.constellation.displayName,
            (stat.avgCn0DbHz ?: 0.0).toFloat(),
            "$cn0 · ${stat.count} sats (${stat.inFix} in fix)"
        )
    }
    return listOf(
        TechGroup(
            "Constellations",
            listOf(
                TechBlock.Distribution(
                    "Average C/N0 per constellation",
                    bars,
                    bars.joinToString("\n") { "${it.label}: ${it.valueText}" }
                )
            )
        )
    )
}

// endregion

// region Raw measurements

internal fun gnssMultipathCount(measurements: GnssMeasurementData): Int = measurements.multipathIndicators.count { it == 1 }

/** Rows of the raw measurements list (simple mode). */
internal fun gnssMeasurementRows(measurements: GnssMeasurementData): List<Pair<String, String?>> = listOf(
    "Measurements" to measurements.measurementCount.toString(),
    "Pseudorange" to availability(measurements.hasPseudorange),
    "Carrier phase" to availability(measurements.hasCarrierPhase),
    "Doppler" to availability(measurements.hasDoppler),
    "Clock bias" to measurements.clockBiasNs?.let { String.format(Locale.US, "%.2f ms", it / NS_PER_MS) },
    "Clock drift" to measurements.clockDriftNsPerSec?.let { String.format(Locale.US, "%.2f ns/s", it) },
    "Clock discontinuities" to measurements.clockDiscontinuityCount?.toString(),
    "Multipath satellites" to
        if (measurements.multipathIndicators.isEmpty()) null else gnssMultipathCount(measurements).toString(),
    "Measurements time" to UiTimeFormat.format(measurements.timestamp, GNSS_TECH_TIME_PATTERN)
)

/** Advanced: what the chipset exposes, the receiver clock, and multipath. */
internal fun gnssMeasurementTechGroups(measurements: GnssMeasurementData): List<TechGroup> {
    val rows = gnssMeasurementRows(measurements).toMap()
    val multipath = gnssMultipathCount(measurements)
    val discontinuities = measurements.clockDiscontinuityCount ?: 0
    fun support(label: String, on: Boolean) =
        TechStat(label, availability(on), if (on) TechTone.GOOD else TechTone.NEUTRAL)
    return listOf(
        TechGroup(
            "What the chipset reports",
            listOf(
                TechBlock.Stats(
                    listOf(
                        TechStat("Measurements", measurements.measurementCount.toString()),
                        support("Pseudorange", measurements.hasPseudorange),
                        support("Carrier phase", measurements.hasCarrierPhase),
                        support("Doppler", measurements.hasDoppler)
                    )
                )
            )
        ),
        TechGroup(
            "Receiver clock",
            listOf(
                TechBlock.Stats(
                    listOf(
                        radioStat("Clock bias", rows["Clock bias"]),
                        radioStat("Clock drift", rows["Clock drift"]),
                        radioStat(
                            "Clock discontinuities",
                            rows["Clock discontinuities"],
                            if (discontinuities > 0) TechTone.MEDIUM else TechTone.NEUTRAL
                        )
                    )
                )
            )
        ),
        TechGroup(
            "Reflections",
            listOf(
                TechBlock.Stats(
                    listOf(
                        radioStat("Multipath satellites", rows["Multipath satellites"], if (multipath > 0) TechTone.MEDIUM else TechTone.NEUTRAL),
                        TechStat("Measurements time", rows["Measurements time"].orEmpty())
                    )
                )
            )
        )
    )
}

// endregion

// region Anomaly analysis

/** Rows of the "Detector analysis" list as shown before the visual groups; [anomaly] has an analysis. */
internal fun gnssAnalysisRows(anomaly: GnssAnomaly): List<Pair<String, String?>> {
    val analysis = requireNotNull(anomaly.analysis)
    return listOf(
        "From anomaly" to "${anomaly.type.displayName} · ${anomaly.id}",
        "Anomaly time" to UiTimeFormat.format(anomaly.timestamp, GNSS_TECH_TIME_PATTERN),
        "Environment" to analysis.environmentType,
        "Environment confidence" to String.format(Locale.US, "%.2f", analysis.environmentConfidence),
        "Environment guidance" to analysis.environmentGuidance,
        "Spoofing likelihood" to String.format(Locale.US, "%.0f%%", analysis.spoofingLikelihood),
        "Jamming likelihood" to String.format(Locale.US, "%.0f%%", analysis.jammingLikelihood),
        "Cross-constellation consistent" to yesNo(analysis.crossConstellationConsistent),
        "False-positive likelihood" to String.format(Locale.US, "%.0f%%", analysis.falsePositiveLikelihood)
    )
}

/** Enriched-analysis groups re-used here for the fields that had no row (the folded dump still lists them all). */
private val ENRICHED_GNSS_GROUPS = setOf("Constellations", "Signal strength (C/N0)", "Receiver clock", "Fix and sky geometry")

/**
 * Advanced: which anomaly, spoofing and jamming likelihood on risk bands, could it be harmless, the environment, then
 * the constellation, C/N0, clock and geometry groups of the enriched-analysis panel.
 */
internal fun gnssAnalysisTechGroups(anomaly: GnssAnomaly): List<TechGroup> {
    val a = requireNotNull(anomaly.analysis)
    val rows = gnssAnalysisRows(anomaly).toMap()
    fun percentGauge(label: String, value: Float, bands: List<TechBand>) =
        TechBlock.Gauge(label, value, 0f, 100f, rows.getValue(label).orEmpty(), bands)
    return listOf(
        TechGroup(
            "Analysed anomaly",
            listOf(
                TechBlock.Fields(listOf("From anomaly" to rows["From anomaly"])),
                TechBlock.Stats(listOf(TechStat("Anomaly time", rows["Anomaly time"].orEmpty())))
            )
        ),
        TechGroup(
            "Is the receiver being spoofed or jammed?",
            listOf(
                percentGauge("Spoofing likelihood", a.spoofingLikelihood, TechBands.risk),
                percentGauge("Jamming likelihood", a.jammingLikelihood, TechBands.risk)
            )
        ),
        TechGroup(
            "Could it be harmless?",
            listOf(percentGauge("False-positive likelihood", a.falsePositiveLikelihood, TechBands.falsePositive))
        ),
        TechGroup(
            "Where you are",
            listOf(
                TechBlock.Stats(
                    listOf(
                        TechStat("Environment", a.environmentType),
                        TechStat("Environment confidence", rows["Environment confidence"].orEmpty())
                    )
                ),
                TechBlock.Note("Environment guidance", a.environmentGuidance)
            )
        )
    ) + enrichedTechGroups(EnrichedDetectorData.Gnss(a)).filter { it.title in ENRICHED_GNSS_GROUPS }
}

// endregion
