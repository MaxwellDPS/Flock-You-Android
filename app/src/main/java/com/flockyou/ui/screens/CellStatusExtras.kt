package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import com.flockyou.service.CellTrust
import com.flockyou.service.CellularMonitor
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.theme.FlockTheme
import java.util.Locale

/**
 * The current-cell fields the old Home tab's CellularStatusCard showed and the cellular tab card
 * did not: LAC / TAC, the untrusted-cell note ([CellTrust.untrustedNote]) and the roaming flag.
 *
 * In advanced mode a "Technical details" section (expanded by default) adds the numeric trust score, the cell
 * location and a [RawFieldsSection] over every [CellularMonitor.CellStatus] field, so no field is left out.
 */
@Composable
internal fun CellStatusExtras(cellStatus: CellularMonitor.CellStatus, modifier: Modifier = Modifier) {
    val untrustedNote = if (cellStatus.isTrustedCell) null else CellTrust.untrustedNote(cellStatus.trustScore)
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        if (cellStatus.lac != null || cellStatus.tac != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)) {
                cellStatus.lac?.let { CellExtraField("LAC", it.toString()) }
                cellStatus.tac?.let { CellExtraField("TAC", it.toString()) }
            }
        }
        if (untrustedNote != null) {
            Surface(shape = FlockTheme.shapes.sm, color = MaterialTheme.colorScheme.tertiaryContainer) {
                Row(
                    modifier = Modifier.padding(FlockTheme.spacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    Icon(
                        imageVector = Icons.Default.NewReleases,
                        contentDescription = null,
                        modifier = Modifier.size(FlockTheme.sizes.iconXs),
                        tint = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                    Text(
                        text = untrustedNote,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
            }
        }
        if (cellStatus.isRoaming) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
            ) {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    modifier = Modifier.size(FlockTheme.sizes.iconXs),
                    tint = MaterialTheme.colorScheme.error
                )
                Text(
                    text = "Roaming",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
        TechnicalDetailsSection(visibleInSimpleMode = false) { advanced ->
            if (advanced) {
                KeyValueRow(label = "Trust score", value = "${cellStatus.trustScore} / 100")
                KeyValueRow(label = "Trusted cell", value = if (cellStatus.isTrustedCell) "Yes" else "No")
                KeyValueRow(label = "Latitude", value = cellStatus.latitude?.let { String.format(Locale.US, "%.6f", it) })
                KeyValueRow(label = "Longitude", value = cellStatus.longitude?.let { String.format(Locale.US, "%.6f", it) })
                RawFieldsSection(
                    obj = cellStatus,
                    excludeKeys = setOf("trustScore", "isTrustedCell", "latitude", "longitude")
                )
            }
        }
    }
}

@Composable
private fun CellExtraField(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
    }
}
