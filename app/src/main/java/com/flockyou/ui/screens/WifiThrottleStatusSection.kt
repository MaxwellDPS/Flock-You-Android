package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Divider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flockyou.service.ScanStatistics

/**
 * Human-readable state of the system WiFi scan throttle (4 scans / 2 min on Android 9+).
 * [enabled] is null when the service could not determine it.
 */
internal fun wifiThrottleLabel(enabled: Boolean?, bypassActive: Boolean): String = when {
    bypassActive -> "Off (bypassed by app)"
    enabled == true -> "On (4 scans / 2 min)"
    enabled == false -> "Off"
    else -> "Unknown"
}

/** Formats the WiFi scan pacing interval; 0 means the service has not reported one yet. */
internal fun wifiScanIntervalLabel(intervalMs: Long): String = when {
    intervalMs <= 0L -> "–"
    intervalMs % 1000L == 0L -> "${intervalMs / 1000L}s"
    else -> String.format(java.util.Locale.US, "%.1fs", intervalMs / 1000.0)
}

/**
 * WiFi scan throttle details for the Service Health "Live Scan Activity" card:
 * throttle state, bypass, pacing interval, and throttled / failed scan counts.
 */
@Composable
internal fun WifiThrottleStatusSection(scanStats: ScanStatistics) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Spacer(modifier = Modifier.height(12.dp))
        Divider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "WiFi Scan Throttle",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(4.dp))
        ThrottleRow(
            "System throttle",
            wifiThrottleLabel(scanStats.wifiScanThrottleEnabled, scanStats.wifiThrottleBypassActive)
        )
        ThrottleRow("Scan interval", wifiScanIntervalLabel(scanStats.wifiScanIntervalMs))
        ThrottleRow("Requested scans", scanStats.totalWifiScans.toString())
        ThrottleRow("Throttled scans", scanStats.throttledWifiScans.toString())
        ThrottleRow("Failed scans", scanStats.failedWifiScans.toString())
    }
}

@Composable
private fun ThrottleRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace
        )
    }
}
