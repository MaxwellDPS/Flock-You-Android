package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.flockyou.data.model.Detection
import com.flockyou.detection.remoteid.RemoteIdSnapshot
import com.flockyou.ui.components.HexLine
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.MatchedPatternsBlock
import com.flockyou.ui.components.RawDataHexView
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.detectionIdentityFields
import com.flockyou.ui.components.formatRawDataHex
import com.flockyou.ui.components.signalReading
import com.flockyou.ui.components.splitMatchedPatterns
import com.flockyou.ui.theme.FlockTheme

/** Value written for a column that holds no value; the row is still drawn. */
internal const val RAW_NULL = "null"

/**
 * Every row of the raw technical section (manifest 3g plus the OUI vendor row of 3d), in display order. Pure, so
 * it can be computed off the composition and unit tested. Nothing is filtered: a column without a value gets a
 * [RAW_NULL] row, and every identity field from [detectionIdentityFields] is appended after the raw columns.
 *
 * @param ouiVendor vendor resolved from the MAC prefix (OUI database), or null when not resolved
 */
internal fun detectionRawTechnicalFields(detection: Detection, ouiVendor: String?): List<RawField> = buildList {
    add(RawField("Detection ID", detection.id))
    add(RawField("Protocol", detection.protocol.name))
    add(RawField("Method", detection.detectionMethod.name))
    add(RawField("Device type", detection.deviceType.name))
    add(RawField("Threat level", detection.threatLevel.name))
    add(RawField("Threat score", "${detection.threatScore}/100"))
    add(RawField("Score basis", com.flockyou.ui.components.scoreBasisLine(detection)))
    add(RawField("RSSI", "${detection.rssi} dBm"))
    add(RawField("Signal category", detection.signalReading().strength.name))
    add(RawField("Signal strength (stored)", detection.signalStrength.name))
    add(RawField("First seen (Unix)", detection.timestamp.toString()))
    add(RawField("First seen", UiTimeFormat.format(detection.timestamp, SHARE_TIME_PATTERN)))
    add(RawField("Last seen (Unix)", detection.lastSeenTimestamp.toString()))
    add(RawField("Last seen", UiTimeFormat.format(detection.lastSeenTimestamp, SHARE_TIME_PATTERN)))
    add(RawField("Seen count", detection.seenCount.toString()))
    add(RawField("Is active", detection.isActive.toString()))
    add(RawField("Service UUIDs", detection.serviceUuids ?: RAW_NULL))
    add(
        RawField(
            "Matched patterns",
            if (detection.matchedPatterns == null) RAW_NULL
            else splitMatchedPatterns(detection.matchedPatterns).joinToString("\n").ifEmpty { "[]" }
        )
    )
    add(
        RawField(
            "Raw coordinates",
            if (detection.latitude == null && detection.longitude == null) RAW_NULL
            else "lat=${detection.latitude}, lng=${detection.longitude}"
        )
    )
    add(RawField("Detection source", detection.detectionSource.name))
    add(RawField("OUI vendor", ouiVendor ?: ouiVendorFallback(detection)))
    detectionIdentityFields(detection, includeInternal = true).forEach { field -> add(RawField(field.label, field.value)) }
}

/**
 * True when [Detection.rawData] is drawn as a hex / ASCII frame: present, not blank, and not a Remote ID snapshot
 * that decodes (that one has its own section, manifest 15a). A `REMOTE_ID:` payload that does not decode is still
 * drawn, verbatim, so it is never lost.
 */
internal fun detectionShowsRawHex(detection: Detection): Boolean {
    val rawData = detection.rawData
    return !rawData.isNullOrBlank() && RemoteIdSnapshot.fromRawData(rawData) == null
}

/** The hex dump lines of [detection]'s raw data, or empty when [detectionShowsRawHex] is false. */
internal fun detectionRawHexLines(detection: Detection): List<HexLine> =
    if (detectionShowsRawHex(detection)) formatRawDataHex(detection.rawData.orEmpty()) else emptyList()

/**
 * "Raw technical data" (manifest 3g, 3d OUI vendor, 15a raw data): collapsed in simple mode, expanded by default in
 * advanced mode. Draws every [detectionRawTechnicalFields] row, the matched-pattern block, the raw data hex frame
 * (skipped for Remote ID) and finally every [Detection] column through [RawFieldsSection], nothing excluded.
 */
@Composable
internal fun DetectionRawTechnicalSection(
    detection: Detection,
    ouiVendor: String?,
    modifier: Modifier = Modifier
) {
    val fields = remember(detection, ouiVendor) { detectionRawTechnicalFields(detection, ouiVendor) }
    val showHex = remember(detection.rawData) { detectionShowsRawHex(detection) }

    TechnicalDetailsSection(
        modifier = modifier,
        title = "Raw technical data",
        badge = fields.size.toString(),
        initiallyExpanded = false
    ) {
        fields.forEach { field -> KeyValueRow(label = field.key, value = field.value) }

        MatchedPatternsBlock(
            matchedPatterns = detection.matchedPatterns,
            modifier = Modifier.padding(top = FlockTheme.spacing.sm)
        )

        val rawData = detection.rawData
        if (showHex && rawData != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = FlockTheme.spacing.sm),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
            ) {
                Text(
                    text = "Raw data",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() }
                )
                RawDataHexView(rawData = rawData)
            }
        }

        RawFieldsSection(
            obj = detection,
            title = "All detection fields",
            modifier = Modifier.padding(top = FlockTheme.spacing.sm)
        )
    }
}
