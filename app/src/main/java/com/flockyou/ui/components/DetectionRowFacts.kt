package com.flockyou.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.util.CopyText

// The headline, kind line and advanced fact grid of a detection row (DetectionRow.kt).
//
// The row used to lead with the device type, show the raw enum name, and pack every identity
// value and score into dotted monospace lines that ellipsized mid-value; an SSID was never shown
// unless advanced mode was on, and then only inside that blob. Now the thing's own name leads,
// and advanced values are laid out as labelled cells.

/** One labelled value of the advanced grid. [wide] cells take the whole row (addresses, keys). */
@Immutable
data class DetectionRowFact(
    val label: String,
    val value: String,
    val monospace: Boolean = false,
    val wide: Boolean = false
)

/**
 * The detection's own name, when it has one worth leading with: the Wi-Fi network name (SSID),
 * the name a Bluetooth device advertises, or the cellular / satellite network. Null otherwise
 * (RF, GNSS, ultrasonic, hidden networks, placeholders). Pure.
 */
internal fun detectionRowName(detection: Detection): String? {
    fun String?.real(): String? = this?.trim()?.takeUnless { it.isEmpty() || CopyText.isPlaceholder(it) }
    val ssid = detection.ssid.real()
    val name = detection.deviceName.real()
    val found = when (detection.protocol) {
        DetectionProtocol.WIFI -> ssid
        DetectionProtocol.BLUETOOTH_LE -> name ?: ssid
        DetectionProtocol.CELLULAR, DetectionProtocol.SATELLITE -> ssid
        else -> null
    }
    return found?.takeUnless { it.equals(detection.deviceType.displayName, ignoreCase = true) }
}

/** "Wi-Fi", or the aircraft prefix for ADS-B rows: the protocol word of a row. */
internal fun detectionRowProtocolLabel(detection: Detection): String =
    if (com.flockyou.adsb.detect.AircraftDetectionText.isAircraft(detection)) {
        com.flockyou.adsb.detect.AircraftDetectionText.META_PREFIX
    } else detection.protocol.displayName

/**
 * The line under the headline. With a name in the headline: "<device type> · <protocol>", so the
 * type is still said. Without one (the type is the headline): "<protocol> · <how it was detected>".
 */
internal fun detectionRowKindLine(detection: Detection, name: String?): String =
    if (name != null) "${detection.deviceType.displayName} · ${detectionRowProtocolLabel(detection)}"
    else "${detectionRowProtocolLabel(detection)} · ${detection.detectionMethod.displayName}"

/**
 * Identity cells of the advanced grid: every primary identity value (MAC address, source key,
 * cell id, ...) except the one already in the headline. Built from the detection, so it is
 * available without the detection being passed to the row.
 */
internal fun detectionRowIdentityFacts(detection: Detection, headline: String): List<DetectionRowFact> =
    detectionIdentityFields(detection)
        .filter { it.primary && it.value != headline }
        .map { DetectionRowFact(it.label, it.value, monospace = it.monospace, wide = true) }

private const val FACT_TIME_PATTERN = "MMM dd HH:mm"

/** Every value the advanced row shows, as labelled cells. Pure. */
internal fun detectionRowFacts(model: DetectionRowModel): List<DetectionRowFact> = buildList {
    addAll(model.identityFacts)
    add(DetectionRowFact("Signal", model.signalShortLabel, monospace = true))
    add(DetectionRowFact("Score", "${model.threatScore}/100", monospace = true))
    add(DetectionRowFact("Method", model.detectionMethodName))
    add(DetectionRowFact("First seen", UiTimeFormat.format(model.firstSeen, FACT_TIME_PATTERN)))
    if (model.lastSeen > model.firstSeen) {
        add(DetectionRowFact("Last seen", UiTimeFormat.format(model.lastSeen, FACT_TIME_PATTERN)))
    }
    model.fpScore?.let { add(DetectionRowFact("False positive", "${(it.coerceIn(0f, 1f) * 100).toInt()}%", monospace = true)) }
    add(DetectionRowFact("Analysis", model.enrichmentLabel))
    model.analysisActivityLabel?.let { add(DetectionRowFact("Activity", it)) }
    if (model.isActive) add(DetectionRowFact("State", "Active now"))
    model.fpCategory?.takeIf { it.isNotBlank() }?.let { add(DetectionRowFact("Category", humanizeConstants(it))) }
}

/** What TalkBack reads for the grid: "Signal -61 dBm, Score 72/100, ...". Pure. */
internal fun detectionRowFactsSpoken(facts: List<DetectionRowFact>): String =
    facts.joinToString(", ") { "${it.label} ${it.value}" }

/**
 * The advanced grid: wide cells on their own line, the rest two to a line. Each cell is a small
 * muted label over its value; only addresses and numbers are monospace. Decorative for TalkBack:
 * the row description speaks the same values ([detectionRowFactsSpoken]).
 */
@Composable
internal fun DetectionRowFactGrid(facts: List<DetectionRowFact>, modifier: Modifier = Modifier) {
    val spacing = FlockTheme.spacing
    val wide = facts.filter { it.wide }
    val pairs = facts.filterNot { it.wide }.chunked(2)
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
        wide.forEach { FactCell(it, Modifier.fillMaxWidth()) }
        pairs.forEach { pair ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.md)) {
                pair.forEach { FactCell(it, Modifier.weight(1f)) }
                if (pair.size == 1) Column(modifier = Modifier.weight(1f)) {}
            }
        }
    }
}

@Composable
private fun FactCell(fact: DetectionRowFact, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(
            text = fact.label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = fact.value,
            style = if (fact.monospace) FlockTheme.typography.dataSmall else MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = if (fact.wide) 2 else 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
