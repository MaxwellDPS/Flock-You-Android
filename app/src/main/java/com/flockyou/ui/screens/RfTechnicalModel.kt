package com.flockyou.ui.screens

import com.flockyou.ui.components.asTechTone
import com.flockyou.scanner.flipper.FlipperClient
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.scanner.flipper.ScanSchedulerStatus
import com.flockyou.service.RfSignalAnalyzer
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.flattenRawFields
import com.flockyou.ui.components.sensor.diagnosticsTime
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
 * Rows and advanced-mode visual groups of the RF screen's technical data (RfSensorTechnical.kt, RfFlaggedSignals.kt):
 * the Flipper link, the sub-GHz scanner, the Wi-Fi based radio environment, and a flagged anomaly or drone. Pure;
 * simple mode draws the rows, advanced mode the groups, and a unit test checks that every row is in the groups.
 */

/** Sub-GHz RSSI read the way [subGhzActivityWord] words it: quiet below -80 dBm, busy above -60 dBm. */
private val SUB_GHZ_BANDS: List<TechBand> = listOf(
    TechBand(-110f, -80f, TechTone.NEUTRAL, "Quiet"),
    TechBand(-80f, -60f, TechTone.INFO, "Normal"),
    TechBand(-60f, -30f, TechTone.MEDIUM, "Busy")
)

/** Flipper battery percent; low at [FLIPPER_LOW_BATTERY_PERCENT] and under. */
private val BATTERY_BANDS: List<TechBand> = listOf(
    TechBand(0f, FLIPPER_LOW_BATTERY_PERCENT.toFloat(), TechTone.HIGH, "Low"),
    TechBand(FLIPPER_LOW_BATTERY_PERCENT.toFloat(), 50f, TechTone.MEDIUM, "Half"),
    TechBand(50f, 100f, TechTone.GOOD, "Good")
)

private fun yesNo(value: Boolean) = if (value) "Yes" else "No"

internal fun rfMhz(hz: Long?): String? = hz?.let { String.format(Locale.US, "%.2f MHz", it / 1_000_000.0) }

private fun subGhzGauge(label: String, rssi: Int?, text: String?): TechBlock = radioDbmGauge(label, rssi, text, SUB_GHZ_BANDS)

// region Flipper link

/** Inputs of the Flipper rows, without the view model holder (so tests can build them). */
internal data class RfFlipperTechInput(
    val flipper: FlipperUiState,
    val isInstalling: Boolean,
    val installProgress: String?,
    val subGhz: SubGhzActivity
)

/** True when the "Bluetooth link" row draws signal bars (else it says it only applies to Bluetooth). */
internal fun rfFlipperShowsLinkBars(flipper: FlipperUiState): Boolean =
    flipper.connectionType == FlipperClient.ConnectionType.BLUETOOTH && flipper.connectionState == FlipperConnectionState.READY

internal const val RF_BLUETOOTH_LINK_ONLY = "Only for a Bluetooth connection"

/** Flipper link rows (the "Bluetooth link" bars row excluded); the reconnect rows only in advanced mode. */
internal fun rfFlipperLinkRows(input: RfFlipperTechInput, advanced: Boolean): List<Pair<String, String?>> {
    val flipper = input.flipper
    val ready = flipper.connectionState == FlipperConnectionState.READY
    val reconnect = flipper.autoReconnectState
    val scheduler = flipper.scanSchedulerStatus
    val status = flipper.status
    return buildList {
        add("Link" to "${flipper.connectionType.name} · ${flipper.connectionState.name}")
        add("Status" to flipperStatusText(flipperStatusLevel(flipper), flipper))
        add("Link RSSI" to flipper.connectionRssi?.let { "$it dBm" })
        add(
            "FAP" to when {
                input.isInstalling -> "installing · ${input.installProgress.orEmpty()}"
                ready -> "Flock Bridge · running"
                flipper.connectionState == FlipperConnectionState.LAUNCHING_FAP -> "launching"
                else -> input.installProgress ?: "not running"
            }
        )
        add(
            "WIPS" to "${if (scheduler.wipsEnabled) "on" else "off"} · ${flipper.wipsAlertCount} alerts" +
                (status?.let { " (device ${it.wipsAlertCount})" } ?: "")
        )
        add("Raw captures (sub-GHz)" to status?.subGhzDetectionCount?.toString())
        add("Active scans" to if (ready) "${flipperActiveLoopCount(flipper)} of 3" else null)
        add("Detections" to flipper.detectionCount.toString())
        add("Battery" to status?.batteryPercent?.let { "$it%" })
        add("Protocol version" to status?.protocolVersion?.toString())
        add("Last error" to flipper.lastError)
        if (advanced) {
            add("Auto-reconnecting" to if (reconnect.isReconnecting) "Yes" else "No")
            add("Reconnect attempt" to "${reconnect.attemptNumber} of ${reconnect.maxAttempts}")
            add("Last reconnect attempt" to diagnosticsTime(reconnect.lastAttemptTimestamp))
            add("Next attempt delay" to "${reconnect.nextAttemptDelayMs} ms")
        }
    }
}

private fun flipperLinkGroups(input: RfFlipperTechInput): List<TechGroup> {
    val flipper = input.flipper
    val rows = rfFlipperLinkRows(input, advanced = true).toMap()
    fun stat(label: String, tone: TechTone = TechTone.NEUTRAL) = radioStat(label, rows[label], tone)
    val battery = flipper.status?.batteryPercent
    return listOf(
        TechGroup(
            "Is the Flipper connected?",
            buildList {
                add(TechBlock.Stats(listOf(stat("Link"), stat("Status"))))
                if (rfFlipperShowsLinkBars(flipper)) {
                    add(radioDbmGauge("Link RSSI", flipper.connectionRssi, rows["Link RSSI"], TechBands.rssi))
                } else {
                    add(TechBlock.Stats(listOf(stat("Link RSSI"))))
                    add(TechBlock.Note("Bluetooth link", RF_BLUETOOTH_LINK_ONLY))
                }
                add(
                    if (battery == null) {
                        TechBlock.Stats(listOf(stat("Battery")))
                    } else {
                        TechBlock.Gauge("Battery", battery.toFloat(), 0f, 100f, rows["Battery"].orEmpty(), BATTERY_BANDS)
                    }
                )
                flipper.lastError?.takeIf { it.isNotBlank() }?.let { add(TechBlock.Note("Last error", it, TechTone.HIGH)) }
                    ?: add(TechBlock.Stats(listOf(stat("Last error"))))
            }
        ),
        TechGroup(
            "What it is running",
            listOf(
                TechBlock.Stats(
                    listOf(
                        stat("FAP"),
                        stat("Active scans"),
                        stat("WIPS", if (flipper.wipsAlertCount > 0) TechTone.HIGH else TechTone.NEUTRAL),
                        stat("Detections"),
                        stat("Raw captures (sub-GHz)"),
                        stat("Protocol version")
                    )
                )
            )
        ),
        TechGroup(
            "Reconnecting",
            listOf(
                TechBlock.Flags(listOf(TechFlag("Auto-reconnecting", flipper.autoReconnectState.isReconnecting, TechTone.MEDIUM))),
                TechBlock.Stats(listOf(stat("Reconnect attempt"), stat("Last reconnect attempt"), stat("Next attempt delay")))
            )
        )
    )
}

// endregion

// region Sub-GHz scanner

/** One per-band row (advanced): label "315 MHz", null value before the first reading. */
internal fun rfSubGhzBandRows(activity: SubGhzActivity): List<Pair<String, String?>> = activity.bands.map { band ->
    "${band.centerMhz} MHz" to if (band.samples == 0L) {
        null
    } else {
        "last ${band.lastRssi} dBm · peak ${band.peakRssi} dBm · floor ${band.floorRssi} dBm · " +
            "${band.samples} readings · ${subGhzActivityWord(band)}"
    }
}

/** Sub-GHz scanner rows; per band rows are [rfSubGhzBandRows]. */
@Suppress("UNUSED_PARAMETER")
internal fun rfSubGhzRows(activity: SubGhzActivity, scheduler: ScanSchedulerStatus): List<Pair<String, String?>> {
    val latest = activity.latest
    return listOf(
        "RSSI floor" to activity.floor?.let { "${it.floorRssi} dBm @${it.centerMhz}" },
        "Peak" to activity.peak?.let { "${rfMhz(it.peakFrequencyHz)} · ${it.peakRssi} dBm" },
        "Preset (bandwidth)" to latest?.presetName,
        "Current frequency" to latest?.let { "${rfMhz(it.currentFrequency)} · ${it.currentRssi} dBm" },
        "Jamming at frequency" to latest?.let { if (it.jammingDetected) "Yes" else "No" },
        // The firmware's own hop table position (no range is configurable from the phone)
        "Hop list" to latest?.let { "frequency ${it.frequencyIndex + 1} of ${it.totalFrequencies}" },
        "Last reading" to diagnosticsTime(activity.latestAtMs)
    )
}

internal const val RF_SUB_GHZ_STATUS_NONE = "none received yet"

private fun subGhzGroups(activity: SubGhzActivity, scheduler: ScanSchedulerStatus): List<TechGroup> {
    val rows = rfSubGhzRows(activity, scheduler).toMap()
    val latest = activity.latest
    return listOf(
        TechGroup(
            "Sub-GHz: how busy is the air?",
            buildList {
                add(subGhzGauge("RSSI floor", activity.floor?.floorRssi, rows["RSSI floor"]))
                add(subGhzGauge("Peak", activity.peak?.peakRssi, rows["Peak"]))
                add(subGhzGauge("Current frequency", latest?.currentRssi, rows["Current frequency"]))
                add(radioOptionalFlag("Jamming at frequency", latest?.jammingDetected, TechTone.HIGH))
                add(
                    TechBlock.Stats(
                        listOf(
                            radioStat("Preset (bandwidth)", rows["Preset (bandwidth)"]),
                            radioStat("Hop list", rows["Hop list"]),
                            radioStat("Last reading", rows["Last reading"])
                        )
                    )
                )
                if (latest == null) add(TechBlock.Stats(listOf(TechStat("Sub-GHz scanner status", RF_SUB_GHZ_STATUS_NONE))))
            }
        ),
        TechGroup(
            "Sub-GHz bands",
            rfSubGhzBandRows(activity).zip(activity.bands).map { (row, band) ->
                subGhzGauge(row.first, band.lastRssi, row.second)
            }
        )
    )
}

// endregion

// region Radio environment

/** Radio environment rows (the band bars are [rfBandDistribution]). */
internal fun rfEnvironmentRows(rfStatus: RfSignalAnalyzer.RfEnvironmentStatus): List<Pair<String, String?>> = listOf(
    "RF noise level" to rfStatus.noiseLevel.displayName,
    "Channel congestion" to rfStatus.channelCongestion.displayName,
    "Total networks" to rfStatus.totalNetworks.toString(),
    "Average signal" to "${rfStatus.averageSignalStrength} dBm",
    "Surveillance cameras" to rfStatus.surveillanceCameras.toString(),
    "Drones detected" to rfStatus.dronesDetected.toString(),
    "Jammer suspected" to yesNo(rfStatus.jammerSuspected),
    "Environment risk" to rfStatus.environmentRisk.displayName,
    "Last scan" to UiTimeFormat.format(rfStatus.lastScanTime, RF_TIME_PATTERN)
)

/** Networks per Wi-Fi band: (label, count), as the band bars draw them. */
internal fun rfBandCounts(rfStatus: RfSignalAnalyzer.RfEnvironmentStatus): List<Pair<String, Int>> = listOf(
    "2.4 GHz" to rfStatus.band24GHz,
    "5 GHz" to rfStatus.band5GHz,
    "6 GHz" to rfStatus.band6GHz
)

internal const val RF_BAND_DISTRIBUTION = "Band distribution"
internal const val RF_NO_SCAN_YET = "No RF scan yet"

private fun environmentGroups(rfStatus: RfSignalAnalyzer.RfEnvironmentStatus): List<TechGroup> {
    val rows = rfEnvironmentRows(rfStatus).toMap()
    fun stat(label: String, tone: TechTone = TechTone.NEUTRAL) = TechStat(label, rows[label].orEmpty(), tone)
    val bars = rfBandCounts(rfStatus).map { (label, count) -> TechBar(label, count.toFloat(), "$count networks") }
    return listOf(
        TechGroup(
            "Is the Wi-Fi spectrum being interfered with?",
            listOf(
                TechBlock.Stats(
                    listOf(
                        stat("Environment risk", rfStatus.environmentRisk.tone().asTechTone()),
                        stat("RF noise level", rfStatus.noiseLevel.tone().asTechTone()),
                        stat("Channel congestion", rfStatus.channelCongestion.tone().asTechTone())
                    )
                ),
                TechBlock.Flags(listOf(TechFlag("Jammer suspected", rfStatus.jammerSuspected, TechTone.HIGH)))
            )
        ),
        TechGroup(
            "Networks around you (Wi-Fi scans)",
            listOf(
                TechBlock.Gauge(
                    "Average signal",
                    rfStatus.averageSignalStrength.toFloat(),
                    TechBands.rssi.first().from,
                    TechBands.rssi.last().to,
                    rows["Average signal"].orEmpty(),
                    TechBands.rssi
                ),
                TechBlock.Stats(
                    listOf(
                        stat("Total networks"),
                        stat("Surveillance cameras", if (rfStatus.surveillanceCameras > 0) TechTone.MEDIUM else TechTone.NEUTRAL),
                        stat("Drones detected", if (rfStatus.dronesDetected > 0) TechTone.MEDIUM else TechTone.NEUTRAL),
                        stat("Last scan")
                    )
                ),
                TechBlock.Distribution(
                    RF_BAND_DISTRIBUTION,
                    bars,
                    bars.joinToString(" · ") { "${it.label}: ${it.valueText}" }
                )
            )
        )
    )
}

// endregion

/**
 * Advanced groups of the RF screen's Technical details: the Flipper link and sub-GHz scanner (when the Flipper
 * feature is on), then the Wi-Fi radio environment, or a "no scan yet" tile before the first RF scan.
 */
internal fun rfScreenTechGroups(
    rfStatus: RfSignalAnalyzer.RfEnvironmentStatus?,
    flipper: RfFlipperTechInput?
): List<TechGroup> = buildList {
    if (flipper != null) {
        addAll(flipperLinkGroups(flipper))
        addAll(subGhzGroups(flipper.subGhz, flipper.flipper.scanSchedulerStatus))
    }
    if (rfStatus != null) {
        addAll(environmentGroups(rfStatus))
    } else {
        add(TechGroup("Radio environment (Wi-Fi scans)", listOf(TechBlock.Stats(listOf(TechStat("Radio environment", RF_NO_SCAN_YET))))))
    }
}

// region Flagged signals

/** The detail rows of a flagged anomaly (also the simple-mode rows). */
internal fun rfAnomalyDetailRows(anomaly: RfSignalAnalyzer.RfAnomaly) = flattenRawFields(
    linkedMapOf<String, Any?>(
        "Anomaly id" to anomaly.id,
        "Type" to anomaly.type.displayName,
        "Confidence" to anomaly.confidence.displayName,
        "Severity" to anomaly.severity.name,
        "Time" to UiTimeFormat.format(anomaly.timestamp, RF_DATE_TIME_PATTERN),
        "Location" to rfLocationText(anomaly.latitude, anomaly.longitude),
        "Hidden in simple mode" to if (anomaly.isAdvancedOnly) "Yes" else "No"
    )
)

/** Advanced: why it was flagged (factors, details), what it is, when and where. */
internal fun rfAnomalyTechGroups(anomaly: RfSignalAnalyzer.RfAnomaly): List<TechGroup> {
    val rows = rfAnomalyDetailRows(anomaly).associate { it.key to it.value }
    return listOf(
        TechGroup(
            "Why it was flagged",
            buildList {
                add(TechBlock.Bullets("Contributing factors", anomaly.contributingFactors, anomaly.severity.techTone()))
                if (anomaly.technicalDetails.isNotBlank()) add(TechBlock.Note("Details", anomaly.technicalDetails))
            }
        ),
        TechGroup(
            "What it is",
            listOf(
                TechBlock.Stats(
                    listOf(
                        TechStat("Type", rows["Type"].orEmpty()),
                        TechStat("Confidence", rows["Confidence"].orEmpty()),
                        TechStat("Severity", rows["Severity"].orEmpty(), anomaly.severity.techTone())
                    )
                ),
                TechBlock.Flags(listOf(TechFlag("Hidden in simple mode", anomaly.isAdvancedOnly, TechTone.INFO)))
            )
        ),
        TechGroup(
            "When and where",
            listOf(
                TechBlock.Stats(listOf(TechStat("Time", rows["Time"].orEmpty()))),
                TechBlock.Fields(listOf("Location" to rows["Location"], "Anomaly id" to rows["Anomaly id"]))
            )
        )
    )
}

/** The detail rows of a flagged drone (simple mode). `mono = false` for prose rows is up to the caller. */
internal fun rfDroneDetailRows(drone: RfSignalAnalyzer.DroneInfo): List<Pair<String, String?>> = listOf(
    "Manufacturer" to drone.manufacturer,
    "SSID" to drone.ssid,
    "Estimated distance" to drone.estimatedDistance,
    "BSSID" to drone.bssid,
    "First seen" to UiTimeFormat.format(drone.firstSeen, RF_TIME_PATTERN),
    "Last seen" to UiTimeFormat.format(drone.lastSeen, RF_TIME_PATTERN),
    "Times seen" to drone.seenCount.toString(),
    "Signal strength" to "${drone.rssi} dBm",
    "Location" to rfLocationText(drone.latitude, drone.longitude)
)

/** Advanced: how close (signal on the Wi-Fi RSSI bands, distance), how long it has been around, identifiers. */
internal fun rfDroneTechGroups(drone: RfSignalAnalyzer.DroneInfo): List<TechGroup> {
    val rows = rfDroneDetailRows(drone).toMap()
    return listOf(
        TechGroup(
            "How close is it?",
            listOf(
                TechBlock.Gauge(
                    "Signal strength",
                    drone.rssi.toFloat(),
                    TechBands.rssi.first().from,
                    TechBands.rssi.last().to,
                    rows["Signal strength"].orEmpty(),
                    TechBands.rssi
                ),
                TechBlock.Stats(
                    listOf(
                        TechStat("Estimated distance", drone.estimatedDistance),
                        TechStat("Manufacturer", drone.manufacturer)
                    )
                )
            )
        ),
        TechGroup(
            "How long it has been around",
            listOf(
                TechBlock.Span(
                    "First seen",
                    rows["First seen"].orEmpty(),
                    "Last seen",
                    rows["Last seen"].orEmpty(),
                    sightingSpanText(drone.firstSeen, drone.lastSeen)
                ),
                TechBlock.Stats(listOf(TechStat("Times seen", rows["Times seen"].orEmpty())))
            )
        ),
        TechGroup(
            "Identifiers",
            listOf(TechBlock.Fields(listOf("SSID" to rows["SSID"], "BSSID" to rows["BSSID"], "Location" to rows["Location"])))
        )
    )
}

// endregion
