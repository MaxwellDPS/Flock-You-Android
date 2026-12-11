package com.flockyou.ui.screens

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.config.NetworkConfig
import com.flockyou.data.OuiSettings
import com.flockyou.data.OuiUpdateInterval
import com.flockyou.data.OuiUpdatePolicy
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsRow
import com.flockyou.ui.components.SliderRow
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.SwitchRow
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * OUI (manufacturer prefix) database settings, on the shared settings rows.
 *
 * Every field of manifest 13 stays visible: entry count, last updated / never updated, last error,
 * update-in-progress, automatic updates, update interval (slider over the interval presets, saved on
 * release) and Wi-Fi only. Interval and Wi-Fi only are always shown and disabled while automatic
 * updates are off, so nothing disappears when the switch flips.
 *
 * Automatic updates are opt-in. The rows that lead to a network request name the host contacted
 * ([downloadHost], from NetworkConfig.OUI_DATABASE_URL, which an OEM build can override).
 */
@Composable
fun OuiDatabaseSection(
    ouiSettings: OuiSettings,
    isUpdating: Boolean,
    onAutoUpdateToggle: (Boolean) -> Unit,
    onIntervalChange: (Int) -> Unit,
    onWifiOnlyToggle: (Boolean) -> Unit,
    onManualUpdate: () -> Unit,
    modifier: Modifier = Modifier,
    downloadHost: String = OuiUpdatePolicy.downloadHost(NetworkConfig.OUI_DATABASE_URL)
) {
    val dateFormat = remember { SimpleDateFormat("MMM dd, yyyy HH:mm", Locale.getDefault()) }
    val intervals = remember { OuiUpdateInterval.entries.toList() }
    val matchedIndex = intervals.indexOfFirst { it.hours == ouiSettings.updateIntervalHours }
    val failed = !ouiSettings.lastUpdateSuccess

    SettingsGroup(modifier = modifier, title = "OUI database") {
        // Static rows are merged: title, subtitle and the status chip text are read together.
        SettingsRow(
            modifier = Modifier.semantics(mergeDescendants = true) {},
            title = "IEEE OUI database",
            subtitle = "${ouiSettings.totalEntries.formatWithCommas()} manufacturers",
            icon = if (failed) Icons.Default.Error else Icons.Default.CheckCircle,
            trailing = {
                StatusChip(
                    label = if (failed) "Update failed" else "OK",
                    tone = if (failed) StatusTone.ERROR else StatusTone.ACTIVE
                )
            }
        )
        SettingsDivider()
        SettingsRow(
            modifier = Modifier.semantics(mergeDescendants = true) {},
            title = "Last updated",
            subtitle = when {
                ouiSettings.lastUpdateTimestamp > 0 -> buildString {
                    append(dateFormat.format(Date(ouiSettings.lastUpdateTimestamp)))
                    if (ouiSettings.lastUpdateFromBundled) append(" (bundled list)")
                }
                else -> "Never updated. The bundled list is used; Update now downloads a newer one."
            },
            icon = Icons.Default.History
        )
        if (failed && ouiSettings.lastUpdateError != null) {
            Text(
                text = "Error: ${ouiSettings.lastUpdateError}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .padding(horizontal = FlockTheme.spacing.lg)
                    .padding(bottom = FlockTheme.spacing.md)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        SettingsDivider()
        SettingsRow(
            title = if (isUpdating) "Updating…" else "Update now",
            subtitle = if (isUpdating) {
                "Downloading the IEEE manufacturer list from $downloadHost"
            } else {
                "Connects to $downloadHost and downloads the latest list (~3 MB)"
            },
            icon = Icons.Default.Refresh,
            enabled = !isUpdating,
            onClick = onManualUpdate,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            trailing = if (isUpdating) {
                {
                    CircularProgressIndicator(
                        modifier = Modifier.size(FlockTheme.sizes.iconSm),
                        strokeWidth = FlockTheme.spacing.xxs
                    )
                }
            } else {
                null
            }
        )
        SettingsDivider()
        SwitchRow(
            title = "Automatic updates",
            subtitle = "Off by default. When on, the app connects to $downloadHost over the network " +
                "on its own schedule to download the list. When off, it never does; the bundled list is used",
            icon = Icons.Default.Autorenew,
            checked = ouiSettings.autoUpdateEnabled,
            onCheckedChange = onAutoUpdateToggle
        )
        SettingsDivider()
        // A stored interval that is no preset is shown as is; the thumb then rests on Weekly.
        SliderRow(
            title = "Update interval",
            subtitle = when {
                matchedIndex < 0 -> "Currently every ${ouiSettings.updateIntervalHours} hours"
                !ouiSettings.autoUpdateEnabled -> "Turn on automatic updates to use"
                else -> null
            },
            value = if (matchedIndex >= 0) matchedIndex else intervals.indexOf(OuiUpdateInterval.WEEKLY),
            onValueChangeFinished = { index ->
                intervals.getOrNull(index)?.let { onIntervalChange(it.hours) }
            },
            valueRange = 0..intervals.lastIndex,
            enabled = ouiSettings.autoUpdateEnabled,
            valueLabel = { index -> intervals.getOrNull(index)?.displayName ?: "" }
        )
        SettingsDivider()
        SwitchRow(
            title = "Wi-Fi only",
            subtitle = "Download updates only on Wi-Fi (~3 MB)",
            icon = Icons.Default.Wifi,
            checked = ouiSettings.useWifiOnly,
            onCheckedChange = onWifiOnlyToggle,
            enabled = ouiSettings.autoUpdateEnabled
        )
    }
}

private fun Int.formatWithCommas(): String = String.format(Locale.US, "%,d", this)

// region Previews

@Preview(name = "OUI database - ok")
@Composable
private fun OuiDatabaseSectionPreview() {
    FlockYouTheme {
        OuiDatabaseSection(
            ouiSettings = OuiSettings(totalEntries = 38_412, lastUpdateTimestamp = 1_733_000_000_000L),
            isUpdating = false,
            onAutoUpdateToggle = {},
            onIntervalChange = {},
            onWifiOnlyToggle = {},
            onManualUpdate = {}
        )
    }
}

@Preview(name = "OUI database - error, updating")
@Composable
private fun OuiDatabaseSectionErrorPreview() {
    FlockYouTheme(darkTheme = false) {
        OuiDatabaseSection(
            ouiSettings = OuiSettings(
                totalEntries = 0,
                lastUpdateSuccess = false,
                lastUpdateError = "Network unavailable",
                autoUpdateEnabled = false
            ),
            isUpdating = true,
            onAutoUpdateToggle = {},
            onIntervalChange = {},
            onWifiOnlyToggle = {},
            onManualUpdate = {}
        )
    }
}

// endregion
