package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material3.Divider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flockyou.service.ScanStatistics
import com.flockyou.service.WifiIdleStatusText
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.delay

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
        ThrottleRow("Not made (device idle)", scanStats.wifiIdleSkippedScans.toString())
        WifiIdleNotice(scanStats = scanStats)
    }
}

/**
 * Device-idle (deep doze) state of WiFi scanning. The system refuses WiFi scans from every
 * app while the device is idle; that is a pause, not an error, so it is shown in the caution
 * tone with the time since the last successful scan. Once idle has ended (the usual moment
 * anyone can look at this screen) it says how long scanning was paused.
 */
@Composable
internal fun WifiIdleNotice(scanStats: ScanStatistics) {
    val relevant = scanStats.wifiDeviceIdleSinceMs != null ||
        (scanStats.wifiLastIdleEndMs != null && scanStats.wifiLastIdlePaused)
    if (!relevant) return

    // Elapsed times are shown, so keep the clock moving while the notice is on screen
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    val notice = WifiIdleStatusText.notice(
        idleSinceMs = scanStats.wifiDeviceIdleSinceMs,
        privilegedScan = scanStats.wifiIdlePrivilegedScan,
        lastIdleEndMs = scanStats.wifiLastIdleEndMs,
        lastIdleDurationMs = scanStats.wifiLastIdleDurationMs,
        lastIdlePaused = scanStats.wifiLastIdlePaused,
        lastSuccessMs = scanStats.lastWifiSuccessTime,
        nowMs = nowMs
    ) ?: return

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
        when (notice.kind) {
            WifiIdleStatusText.NoticeKind.PAUSED ->
                StatusChip(label = "Paused", tone = StatusTone.DISABLED, icon = Icons.Default.PauseCircle)
            WifiIdleStatusText.NoticeKind.SCANNING_PRIVILEGED ->
                StatusChip(label = "Scanning", tone = StatusTone.ACTIVE, icon = Icons.Default.CheckCircle)
            WifiIdleStatusText.NoticeKind.RESUMED ->
                StatusChip(label = "Resumed", tone = StatusTone.INFO, icon = Icons.Default.CheckCircle)
        }
        Text(
            text = notice.title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = notice.detail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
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
