package com.flockyou.ui.screens

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionAddress
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.OwnDeviceMatcher
import com.flockyou.detection.ImpactFactors
import com.flockyou.ui.components.SCORE_BASIS_NOTE
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.detectionIdentityFields
import com.flockyou.ui.components.impactFactorBandDescription
import com.flockyou.ui.components.measuredDbm
import com.flockyou.ui.components.scoreBasisLine
import com.flockyou.ui.components.signalReading
import com.flockyou.ui.components.viz.TechBands
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechChip
import com.flockyou.ui.components.viz.TechContribution
import com.flockyou.ui.components.viz.TechFlag
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone
import java.util.Locale

/*
 * The detection detail screen's "Technical details" as visual groups (score on its level bands, signal on its
 * protocol's dBm bands, the sighting span, classification tiles, identifiers). Pure, so it is unit tested against
 * detectionRawTechnicalFields: every row that list holds is shown here too.
 */

/** Signed confidence adjustment of the signal heuristic, in percent points (see [heuristicSignalConfidence]). */
internal fun heuristicSignalConfidenceDelta(detection: Detection): Int =
    parsePercentDelta(heuristicSignalConfidence(detection).second)

/** Signed confidence adjustment of the persistence heuristic, in percent points (see [heuristicPersistence]). */
internal fun heuristicPersistenceDelta(seenCount: Int): Int = parsePercentDelta(heuristicPersistence(seenCount).second)

/** "+10%" -> 10, "-20%" -> -20, "±0%" -> 0. */
private fun parsePercentDelta(text: String): Int =
    text.replace("±", "").replace("%", "").replace("+", "").trim().toIntOrNull() ?: 0

/** "4m 37s", "2h 05m", "3d 4h" between two epoch-millisecond times; "same moment" when equal. */
internal fun sightingSpanText(firstMs: Long, lastMs: Long): String {
    val seconds = ((lastMs - firstMs) / 1000).coerceAtLeast(0)
    if (seconds == 0L) return "same moment"
    val d = seconds / 86_400
    val h = (seconds % 86_400) / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return when {
        d > 0 -> "${d}d ${h}h"
        h > 0 -> "%dh %02dm".format(Locale.US, h, m)
        m > 0 -> "%dm %02ds".format(Locale.US, m, s)
        else -> "${s}s"
    }
}

internal fun ThreatLevel.techTone(): TechTone = when (this) {
    ThreatLevel.CRITICAL -> TechTone.CRITICAL
    ThreatLevel.HIGH -> TechTone.HIGH
    ThreatLevel.MEDIUM -> TechTone.MEDIUM
    ThreatLevel.LOW -> TechTone.LOW
    ThreatLevel.INFO -> TechTone.INFO
}

/**
 * Groups of the detail screen's technical panel.
 *
 * Matched patterns are not in here: [com.flockyou.ui.components.MatchedPatternsBlock] draws them, readable, right
 * after these groups, and the raw frame and every column follow it.
 *
 * @param ouiVendor vendor resolved from the MAC prefix, or null when not resolved
 * @param ownDevice value of the "Own device" fact ([ownDeviceLabel])
 */
internal fun detectionTechGroups(detection: Detection, ouiVendor: String?, ownDevice: String): List<TechGroup> {
    val d = detection
    val impact = ImpactFactors.get(d.deviceType)
    val reading = d.signalReading()
    val measured = d.measuredDbm()

    val score = TechGroup(
        "Threat score",
        listOf(
            TechBlock.Gauge(
                label = "Threat score",
                value = d.threatScore.toFloat(),
                min = 0f,
                max = 100f,
                valueText = "${d.threatScore}/100",
                bands = TechBands.threatScore,
                caption = SCORE_BASIS_NOTE
            ),
            TechBlock.Stats(
                listOf(
                    TechStat("Threat level", d.threatLevel.name, d.threatLevel.techTone()),
                    TechStat(
                        "Device impact",
                        String.format(Locale.US, "×%.1f", impact),
                        if (impact >= 1.8) TechTone.HIGH else if (impact >= 1.2) TechTone.MEDIUM else TechTone.NEUTRAL
                    )
                )
            ),
            TechBlock.Note("Device impact means", impactFactorBandDescription(impact)),
            TechBlock.Contributions(
                listOf(
                    heuristicSignalConfidence(d).let { (label, delta) ->
                        TechContribution(
                            label = "Signal confidence",
                            deltaPercent = heuristicSignalConfidenceDelta(d),
                            valueText = delta,
                            note = reading.valueText?.let { "$label signal at $it" } ?: "No signal measurement"
                        )
                    },
                    heuristicPersistence(d.seenCount).let { (label, delta, note) ->
                        TechContribution(
                            label = "Persistence",
                            deltaPercent = heuristicPersistenceDelta(d.seenCount),
                            valueText = delta,
                            note = "$label: $note"
                        )
                    }
                )
            ),
            TechBlock.Note("Score basis", scoreBasisLine(d)),
            TechBlock.Note("How it was detected", "${d.detectionMethod.displayName}. ${d.detectionMethod.description}")
        )
    )

    val signalBands = if (d.protocol == DetectionProtocol.CELLULAR) TechBands.cellularDbm else TechBands.rssi
    val categoryMismatch = reading.strength != d.signalStrength
    val signal = TechGroup(
        "Signal",
        buildList {
            if (measured != null) {
                add(
                    TechBlock.Gauge(
                        label = "RSSI",
                        value = d.rssi.toFloat(),
                        min = signalBands.first().from,
                        max = signalBands.last().to,
                        valueText = "${d.rssi} dBm",
                        bands = signalBands,
                        caption = if (d.protocol == DetectionProtocol.CELLULAR) "Cellular scale: levels sit far lower than Wi-Fi or Bluetooth." else null
                    )
                )
            } else {
                add(TechBlock.Note("Measurement", "This detection has no real signal measurement; the stored value is a placeholder."))
            }
            add(
                TechBlock.Stats(
                    listOfNotNull(
                        if (measured == null) TechStat("RSSI", "${d.rssi} dBm", TechTone.NEUTRAL) else null,
                        TechStat("Signal category", reading.strength.name),
                        TechStat(
                            "Signal strength (stored)",
                            d.signalStrength.name,
                            if (categoryMismatch) TechTone.MEDIUM else TechTone.NEUTRAL
                        )
                    )
                )
            )
            if (categoryMismatch) {
                add(
                    TechBlock.Note(
                        "Why two categories",
                        "The stored category was written at the first sighting; the live one follows the latest signal.",
                        TechTone.MEDIUM
                    )
                )
            }
        }
    )

    val firstSeen = UiTimeFormat.format(d.timestamp, SHARE_TIME_PATTERN)
    val lastSeen = UiTimeFormat.format(d.lastSeenTimestamp, SHARE_TIME_PATTERN)
    val sightings = TechGroup(
        "Sightings",
        listOf(
            TechBlock.Span(
                startLabel = "First seen",
                start = firstSeen,
                endLabel = "Last seen",
                end = lastSeen,
                middle = "${sightingSpanText(d.timestamp, d.lastSeenTimestamp)} · seen ${d.seenCount}×"
            ),
            TechBlock.Stats(listOf(TechStat("Seen count", d.seenCount.toString()))),
            TechBlock.Flags(listOf(TechFlag("Active now", d.isActive, TechTone.INFO))),
            TechBlock.Fields(
                listOf(
                    "First seen (Unix)" to d.timestamp.toString(),
                    "Last seen (Unix)" to d.lastSeenTimestamp.toString(),
                    "Raw coordinates" to
                        if (d.latitude == null && d.longitude == null) RAW_NULL
                        else "lat=${d.latitude}, lng=${d.longitude}"
                )
            )
        )
    )

    val mac = d.macAddress
    val isAddress = mac != null && DetectionAddress.isDeviceAddress(mac) && !DetectionAddress.isSyntheticKey(mac)
    val identity = TechGroup(
        "Identity",
        buildList {
            add(
                TechBlock.Stats(
                    listOf(
                        TechStat("Protocol", d.protocol.name),
                        TechStat("Method", d.detectionMethod.name),
                        TechStat("Device type", d.deviceType.name),
                        TechStat("Detection source", d.detectionSource.name)
                    )
                )
            )
            if (isAddress) {
                add(
                    TechBlock.Flags(
                        listOf(
                            TechFlag(
                                "Randomised (private) address",
                                OwnDeviceMatcher.isRandomizedMac(mac),
                                TechTone.INFO
                            )
                        )
                    )
                )
            }
            val uuids = d.serviceUuids?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            add(
                TechBlock.Chips(
                    label = "Service UUIDs",
                    items = uuids.map { TechChip(it) },
                    mono = true,
                    entryText = d.serviceUuids ?: RAW_NULL
                )
            )
            add(
                TechBlock.Fields(
                    detectionIdentityFields(d, includeInternal = true).map { it.label to it.value } +
                        listOf(
                            "OUI vendor" to (ouiVendor ?: ouiVendorFallback(d)),
                            "Own device" to ownDevice,
                            "Detection ID" to d.id
                        )
                )
            )
        }
    )

    return listOf(score, signal, sightings, identity)
}
