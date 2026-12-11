package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.monitoring.ScannerThreadingMonitor
import com.flockyou.service.DetectorHealthStatus
import com.flockyou.service.UltrasonicDetector
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.components.accessibleClickable
import com.flockyou.ui.components.color
import com.flockyou.ui.components.expandableSemantics
import com.flockyou.ui.components.severityStripe
import com.flockyou.ui.components.toColor
import com.flockyou.ui.components.sensor.SensorDiagnosticsSection
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.flow.StateFlow

// The Beacons heard list and the screen's Technical details of the Ultrasonic sensor screen
// (design Ultrasonic.dc.html).

/**
 * "Beacons heard": one card, one row per beacon (severity stripe, what it probably is, frequency · how long ·
 * source, severity badge). Tapping a row opens its details in place: where it was heard, first / last detected,
 * amplitude, count, environment, the known signature and the matching anomaly; rows start collapsed in both modes and advanced mode
 * adds every raw field of the beacon, signature and anomaly. Rows are keyed by frequency.
 */
@Composable
internal fun UltrasonicBeaconsCard(rows: List<UltrasonicBeaconRow>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column {
            rows.forEachIndexed { index, row ->
                key(row.beacon.frequency) {
                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    UltrasonicBeaconRowItem(row)
                }
            }
        }
    }
}

@Composable
private fun UltrasonicBeaconRowItem(row: UltrasonicBeaconRow) {
    val advanced = LocalAdvancedMode.current
    val beacon = row.beacon
    var expanded by rememberSaveable { mutableStateOf(false) }
    val stripe = row.severity?.toColor() ?: ultrasonicSourceTone(beacon.possibleSource).color()
    val subtitle = remember(beacon.frequency, beacon.firstDetected, beacon.lastDetected, row.title, advanced) {
        buildList {
            add(if (advanced) formatHzWithKhz(beacon.frequency) else formatKhz(beacon.frequency))
            add(ultrasonicDuration(beacon.lastDetected - beacon.firstDetected))
            if (row.title != beacon.possibleSource) add(beacon.possibleSource)
        }.joinToString(" · ")
    }
    Column(modifier = Modifier.severityStripe(stripe, FlockTheme.sizes.severityStripe)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // Expander: one node reading the title, subtitle and badge, then "Expanded" / "Collapsed".
                .accessibleClickable(onClickLabel = if (expanded) "hide details" else "show details") {
                    expanded = !expanded
                }
                .expandableSemantics(expanded)
                .heightIn(min = FlockTheme.sizes.rowMinHeight)
                .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
            ) {
                Text(
                    text = row.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (advanced) {
                    Text(
                        text = "${formatDbfs(beacon.peakAmplitudeDb)} · ${beacon.detectionCount}x",
                        style = FlockTheme.typography.dataSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            row.severity?.let { ThreatBadge(threatLevel = it) }
            Icon(
                imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(FlockTheme.sizes.iconMd)
            )
        }
        if (expanded) {
            UltrasonicBeaconDetails(row = row, advanced = advanced)
        }
    }
}

@Composable
private fun UltrasonicBeaconDetails(row: UltrasonicBeaconRow, advanced: Boolean) {
    val beacon = row.beacon
    val signature = row.signature
    val anomaly = row.anomaly
    val whereHeard = ultrasonicLocationSummary(beacon.seenAtHomeLocation, beacon.seenAtOtherLocations)
    Column(
        modifier = Modifier.padding(
            start = FlockTheme.spacing.lg,
            end = FlockTheme.spacing.lg,
            bottom = FlockTheme.spacing.md
        ),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
    ) {
        if (whereHeard != null) {
            Text(
                text = whereHeard,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        KeyValueRow(label = "Frequency", value = formatHzWithKhz(beacon.frequency))
        KeyValueRow(label = "Peak amplitude", value = formatDbfs(beacon.peakAmplitudeDb))
        KeyValueRow(label = "Heard for", value = ultrasonicDuration(beacon.lastDetected - beacon.firstDetected))
        KeyValueRow(label = "First detected", value = ultrasonicDateTime(beacon.firstDetected))
        KeyValueRow(label = "Last detected", value = ultrasonicDateTime(beacon.lastDetected))
        KeyValueRow(label = "Detection count", value = beacon.detectionCount.toString())
        KeyValueRow(label = "Source", value = beacon.possibleSource, mono = false)
        KeyValueRow(label = "Location", value = formatLatLon5(beacon.latitude, beacon.longitude))
        KeyValueRow(label = "Environment", value = beacon.environmentalContext.displayName, mono = false)
        KeyValueRow(label = "Seen at home", value = yesNo(beacon.seenAtHomeLocation))
        KeyValueRow(label = "Other locations", value = beacon.seenAtOtherLocations.toString())
        KeyValueRow(label = "Anomaly reported", value = yesNo(beacon.anomalyReported))
        KeyValueRow(
            label = "History samples",
            value = "amp ${beacon.amplitudeHistory.size} · loc ${beacon.locationHistory.size} · " +
                "freq ${beacon.frequencyHistory.size}"
        )
        if (signature != null) {
            KeyValueRow(label = "Known signature", value = signature.name, mono = false)
            KeyValueRow(label = "Manufacturer", value = signature.manufacturer, mono = false)
            KeyValueRow(label = "Modulation", value = signature.modulationType.displayName, mono = false)
            KeyValueRow(label = "Signature threat", value = signature.threatLevel.name)
        }
        if (anomaly != null) {
            KeyValueRow(label = "Anomaly", value = anomaly.type.displayName, mono = false)
            KeyValueRow(label = "Anomaly severity", value = anomaly.severity.name)
            KeyValueRow(label = "Anomaly confidence", value = anomaly.confidence.displayName, mono = false)
            KeyValueRow(label = "Anomaly time", value = ultrasonicDateTime(anomaly.timestamp))
        }
        if (advanced) {
            RawFieldsSection(obj = beacon, title = "Beacon · all fields")
            if (signature != null) RawFieldsSection(obj = signature, title = "Signature · all fields")
        }
    }
}

/**
 * Screen-level Technical details, in the design's order first (sample rate, noise floor, peak), then every status
 * field, the analysis setup and the counts the debug export lists. One row, collapsed by default in both modes. Simple mode: the hint
 * "Advanced mode shows all"; advanced mode: an ADVANCED badge and every raw field.
 */
@Composable
internal fun UltrasonicTechnicalSection(
    status: UltrasonicDetector.UltrasonicStatus?,
    serviceScanning: Boolean,
    microphoneRefused: Boolean,
    lists: UltrasonicLists,
    rawCounts: UltrasonicRawCounts
) {
    val advancedMode = LocalAdvancedMode.current
    TechnicalDetailsSection(
        subtitle = if (advancedMode) null else "Advanced mode shows all",
        badge = if (advancedMode) "ADVANCED" else null
    ) { advanced ->
        KeyValueRow(label = "Sample rate", value = "44 100 Hz · FFT 4096")
        KeyValueRow(label = "Noise floor", value = status?.noiseFloorDb?.let { formatDbfs(it) })
        KeyValueRow(
            label = "Peak",
            value = status?.peakFrequency?.let { hz ->
                "$hz Hz" + (status?.peakAmplitudeDb?.let { " · ${formatDbfs(it)}" } ?: "")
            }
        )

        UltrasonicSubheading("Live")
        KeyValueRow(label = "Monitor", value = ultrasonicMonitorStateText(status, serviceScanning), mono = false)
        KeyValueRow(label = "Active beacons", value = status?.activeBeaconCount?.toString())
        KeyValueRow(label = "Peak frequency", value = status?.peakFrequency?.let { formatHzWithKhz(it) })
        KeyValueRow(label = "Peak amplitude", value = status?.peakAmplitudeDb?.let { formatDbfs(it) })
        KeyValueRow(label = "Activity detected", value = status?.ultrasonicActivityDetected?.let(::yesNo))
        KeyValueRow(label = "Detector scanning", value = status?.isScanning?.let(::yesNo))
        KeyValueRow(label = "Service scanning", value = yesNo(serviceScanning))
        KeyValueRow(label = "Microphone refused", value = yesNo(microphoneRefused))
        KeyValueRow(label = "Threat level", value = status?.threatLevel?.name)
        KeyValueRow(label = "Last scan", value = status?.lastScanTime?.let { ultrasonicDateTime(it) })

        UltrasonicSubheading("Analysis")
        KeyValueRow(label = "Band", value = "17.5–22 kHz")
        KeyValueRow(label = "Match tolerance", value = "±${UltrasonicDetector.FREQUENCY_TOLERANCE} Hz")

        UltrasonicSubheading("Counts")
        KeyValueRow(label = "Anomalies", value = "${rawCounts.anomalies} (${lists.anomalies.size} unique)")
        KeyValueRow(label = "Beacons", value = "${rawCounts.beacons} (${lists.beacons.size} frequencies)")
        KeyValueRow(label = "Events", value = "${rawCounts.events} (${lists.events.size} shown)")
        KeyValueRow(label = "Known signatures matched", value = lists.matchedSignatureCount.toString())
        KeyValueRow(label = "Heard in last 10 min", value = lists.spectrumHeardHz.size.toString())

        if (advanced) {
            if (status != null) RawFieldsSection(obj = status, title = "Status · all fields")
            val unmatched = remember(lists.unmatchedFrequencies) {
                lists.unmatchedFrequencies.map { RawField("$it Hz", "no known signature") }
            }
            if (unmatched.isNotEmpty()) RawFieldsSection(fields = unmatched, title = "Unmatched frequencies")
        }
    }
}

/** Sizes of the raw state lists before de-duplication, for the Technical details counts. */
@Immutable
internal data class UltrasonicRawCounts(val anomalies: Int, val beacons: Int, val events: Int)

/**
 * Advanced-only per-sensor slice of the service health dashboard: the ultrasonic detector's health and its
 * threading metrics. Collects [healthFlow] (MainViewModel.sensorHealthState) only while shown (advanced mode).
 */
@Composable
internal fun UltrasonicDiagnostics(healthFlow: StateFlow<SensorHealthUiState>) {
    if (!LocalAdvancedMode.current) return
    val health by healthFlow.collectAsStateWithLifecycle()
    SensorDiagnosticsSection(
        subsystemStatus = null,
        detectorHealth = health.detectorHealth[DetectorHealthStatus.DETECTOR_ULTRASONIC],
        scannerState = health.threadingScannerStates[ScannerThreadingMonitor.DETECTOR_ULTRASONIC]
    )
}

private fun yesNo(value: Boolean) = if (value) "Yes" else "No"

@Composable
private fun UltrasonicSubheading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(top = FlockTheme.spacing.sm)
            .semantics { heading() }
    )
}
