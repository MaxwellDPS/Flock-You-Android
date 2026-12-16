package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.flockyou.service.ScanStatistics
import com.flockyou.service.WifiIdleStatusText
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.TechGroupView
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.color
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
 * The throttle rows as a visual group (advanced mode): the system throttle and pacing interval, and where the
 * requested scans went. Same labels and values as the simple rows (WifiTechGroupsTest).
 */
internal fun wifiThrottleGroup(stats: ScanStatistics): TechGroup {
    val throttleOn = stats.wifiScanThrottleEnabled == true && !stats.wifiThrottleBypassActive
    return TechGroup(
        "Is Android throttling the scans?",
        listOf(
            TechBlock.Stats(
                listOf(
                    TechStat(
                        "System throttle",
                        wifiThrottleLabel(stats.wifiScanThrottleEnabled, stats.wifiThrottleBypassActive),
                        if (throttleOn) TechTone.MEDIUM else TechTone.NEUTRAL
                    ),
                    TechStat("Scan interval", wifiScanIntervalLabel(stats.wifiScanIntervalMs))
                )
            ),
            TechBlock.Stats(
                listOf(
                    TechStat("Requested scans", stats.totalWifiScans.toString()),
                    radioTechCount("Throttled scans", stats.throttledWifiScans, TechTone.MEDIUM),
                    radioTechCount("Failed scans", stats.failedWifiScans, TechTone.HIGH),
                    TechStat("Not made (device idle)", stats.wifiIdleSkippedScans.toString())
                )
            )
        )
    )
}

/**
 * WiFi scan throttle details: throttle state, bypass, pacing interval, requested / throttled / failed /
 * idle-skipped scan counts, and the device-idle notice ([WifiIdleNotice]).
 *
 * Used by the Service Health "Live Scan Activity" card (with its leading divider) and the Wi-Fi sensor screen's
 * scan health card ([showDivider] = false, which draws its own heading). Advanced mode draws [wifiThrottleGroup].
 */
@Composable
internal fun WifiThrottleStatusSection(scanStats: ScanStatistics, showDivider: Boolean = true) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
    ) {
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(top = FlockTheme.spacing.md, bottom = FlockTheme.spacing.sm),
                color = MaterialTheme.colorScheme.outlineVariant
            )
        }
        // Advanced mode: the group below carries its own heading.
        if (showDivider && !LocalAdvancedMode.current) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                Icon(
                    imageVector = Icons.Filled.Speed,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                )
                Text(
                    text = "Wi-Fi scan throttle",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() }
                )
            }
        }
        if (LocalAdvancedMode.current) {
            val group = remember(scanStats) { wifiThrottleGroup(scanStats) }
            TechGroupView(group)
            WifiIdleNotice(scanStats = scanStats)
            return@Column
        }
        val throttle = wifiThrottleLabel(scanStats.wifiScanThrottleEnabled, scanStats.wifiThrottleBypassActive)
        KeyValueRow(
            label = "System throttle",
            value = throttle,
            emphasis = if (scanStats.wifiScanThrottleEnabled == true && !scanStats.wifiThrottleBypassActive) {
                StatusTone.WARNING.color()
            } else {
                null
            }
        )
        KeyValueRow(label = "Scan interval", value = wifiScanIntervalLabel(scanStats.wifiScanIntervalMs))
        KeyValueRow(label = "Requested scans", value = scanStats.totalWifiScans.toString())
        KeyValueRow(
            label = "Throttled scans",
            value = scanStats.throttledWifiScans.toString(),
            emphasis = if (scanStats.throttledWifiScans > 0) StatusTone.WARNING.color() else null
        )
        KeyValueRow(
            label = "Failed scans",
            value = scanStats.failedWifiScans.toString(),
            emphasis = if (scanStats.failedWifiScans > 0) StatusTone.ERROR.color() else null
        )
        KeyValueRow(label = "Not made (device idle)", value = scanStats.wifiIdleSkippedScans.toString())
        WifiIdleNotice(scanStats = scanStats)
    }
}

/**
 * Device-idle (deep doze) state of WiFi scanning. The system refuses WiFi scans from every
 * app while the device is idle; that is a pause, not an error, so it is shown in the paused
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

    // TalkBack: the state chip and title are one node with a polite live region, so a change of state (Paused in
    // device idle, scanning on the privileged path, resumed) is announced. The detail line carries the elapsed time
    // and updates every second, so it is kept out of the live region.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = FlockTheme.spacing.sm),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        Column(
            modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
        ) {
            when (notice.kind) {
                WifiIdleStatusText.NoticeKind.PAUSED ->
                    StatusChip(label = "Paused", tone = StatusTone.PAUSED, icon = Icons.Filled.PauseCircle)
                WifiIdleStatusText.NoticeKind.SCANNING_PRIVILEGED ->
                    StatusChip(label = "Scanning", tone = StatusTone.ACTIVE, icon = Icons.Filled.CheckCircle)
                WifiIdleStatusText.NoticeKind.RESUMED ->
                    StatusChip(label = "Resumed", tone = StatusTone.INFO, icon = Icons.Filled.CheckCircle)
            }
            Text(
                text = notice.title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Text(
            text = notice.detail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
