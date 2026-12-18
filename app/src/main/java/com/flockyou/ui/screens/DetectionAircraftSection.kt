package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.flockyou.adsb.detect.AircraftDetectionText
import com.flockyou.adsb.detect.AircraftSnapshot
import com.flockyou.data.model.Detection
import com.flockyou.ui.components.CollapsibleSection
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.theme.FlockTheme

/**
 * "Aircraft" section of a surveillance-aircraft detection (design card "surveillance aircraft
 * detection"): what the aircraft broadcast and what the user's list says, then the honesty
 * notes (ADS-B can be faked; an orbit was judged against the phone's own position).
 */
/** Demo traffic is stored as test data (AdsbDetections): its addresses are made up. */
private fun isDemoAircraft(detection: Detection): Boolean = detection.matchedPatterns?.contains("[TEST_MODE]") == true

@Composable
internal fun DetectionAircraftSection(detection: Detection, modifier: Modifier = Modifier) {
    val snapshot = remember(detection.rawData) { AircraftSnapshot.fromRawData(detection.rawData) }
    val rows = remember(detection.rawData, detection.macAddress) { AircraftDetectionText.rows(detection, snapshot) }
    val notes = remember(detection.detectionMethod) { AircraftDetectionText.notes(detection) }
    CollapsibleSection(
        title = "Aircraft",
        icon = Icons.Default.Flight,
        defaultExpanded = true,
        persistKey = "detection_aircraft",
        modifier = modifier
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            rows.forEach { AircraftRow(it) }
            // The airframe this address belongs to (bundled US registry); made-up demo traffic has none
            val icaoHex = snapshot?.icaoHex
            if (icaoHex != null && !isDemoAircraft(detection)) {
                val airframe by com.flockyou.ui.screens.settings.rememberAirframe(icaoHex)
                com.flockyou.ui.screens.settings.AirframeSection(airframe, Modifier.padding(vertical = FlockTheme.spacing.sm))
            }
            notes.forEach { note ->
                AircraftNote(
                    text = note,
                    orbit = note == AircraftDetectionText.JUDGED_AGAINST_YOUR_POSITION
                )
            }
            if (snapshot != null) {
                TechnicalDetailsSection(
                    title = "Aircraft technical details",
                    visibleInSimpleMode = false,
                    initiallyExpanded = false,
                    modifier = Modifier.padding(top = FlockTheme.spacing.sm)
                ) {
                    RawFieldsSection(obj = snapshot, title = "All aircraft fields", initiallyExpanded = false)
                }
            }
        }
    }
}

@Composable
private fun AircraftRow(row: AircraftDetectionText.Row) {
    // Label and value read as one item; both sides wrap at large font scales
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = FlockTheme.spacing.xs)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = row.label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(2f)
        )
        Column(modifier = Modifier.weight(3f), horizontalAlignment = Alignment.End) {
            Text(
                text = row.value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.End
            )
            row.secondary?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.End
                )
            }
        }
    }
}

@Composable
private fun AircraftNote(text: String, orbit: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = FlockTheme.spacing.sm)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            imageVector = if (orbit) Icons.Default.LocationOn else Icons.Default.Info,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(FlockTheme.sizes.iconSm)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
