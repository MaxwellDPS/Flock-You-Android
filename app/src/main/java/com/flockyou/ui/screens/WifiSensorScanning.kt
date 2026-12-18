package com.flockyou.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.flockyou.service.ScanStatistics
import com.flockyou.service.SubsystemStatus
import com.flockyou.service.WifiIdleStatusText
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.color
import com.flockyou.ui.components.presentation
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.delay
import com.flockyou.scanner.esp.EspSnifferStatus

/*
 * The "Scanning" card of the Wi-Fi sensor screen (Wifi.dc.html): one status line with a coloured dot, a
 * plain-language sentence (deep-idle pause, privileged idle scanning, resumed, scanning, not scanning, errors) and,
 * when the OEM flag WIFI_MONITOR_ENABLED is on, the "Raw frame capture" (monitor mode) row with its On / Off badge,
 * the live monitor status (Off / Capturing / Error) and a link to the switch in Settings > Protection > Wi-Fi.
 * Every throttle counter stays in the screen's Technical details (WifiThrottleStatusSection).
 */

/** How often the "last scan N ago" text is refreshed while the card is on screen. */
private const val SCAN_CLOCK_TICK_MS = 5_000L

/** Plain-language state of Wi-Fi scanning shown by [WifiScanningCard]. */
@Immutable
internal data class WifiScanningText(val tone: StatusTone, val title: String, val detail: String)

/**
 * Pure: the status line and sentence of the Scanning card.
 *
 * [SubsystemStatus.Paused] and a device-idle period without the privileged path both read "Paused while your
 * phone is in deep idle"; the paused reason is appended in advanced mode.
 */
internal fun wifiScanningText(
    status: SubsystemStatus,
    isScanning: Boolean,
    stats: ScanStatistics,
    networks: Int?,
    nowMs: Long,
    advanced: Boolean
): WifiScanningText {
    val lastScan = WifiIdleStatusText.lastScanLabel(stats.lastWifiSuccessTime, nowMs)
    val seen = networks?.let { " · $it networks" }.orEmpty()
    val idle = stats.wifiDeviceIdleSinceMs != null
    val paused = status as? SubsystemStatus.Paused
    return when {
        paused != null || (idle && !stats.wifiIdlePrivilegedScan) -> WifiScanningText(
            tone = StatusTone.PAUSED,
            title = "Paused while your phone is in deep idle",
            detail = "Android limits Wi-Fi scans in deep idle. Scanning resumes when you pick the phone up. " +
                "$lastScan$seen." + if (advanced && paused != null) " Reason: ${paused.reason}" else ""
        )
        idle -> WifiScanningText(
            tone = StatusTone.ACTIVE,
            title = "Scanning in deep idle",
            detail = "This build can keep scanning while the phone sleeps. $lastScan$seen."
        )
        !isScanning && status is SubsystemStatus.Idle -> WifiScanningText(
            tone = StatusTone.INACTIVE,
            title = "Not scanning",
            detail = "Start scanning to watch the Wi-Fi networks around you."
        )
        status is SubsystemStatus.Active || (isScanning && status is SubsystemStatus.Idle) -> {
            val throttled = stats.wifiScanThrottleEnabled == true && !stats.wifiThrottleBypassActive
            val pace = if (stats.wifiScanIntervalMs > 0L) {
                "Every ${wifiScanIntervalLabel(stats.wifiScanIntervalMs)}. "
            } else {
                ""
            }
            WifiScanningText(
                tone = StatusTone.ACTIVE,
                title = "Scanning",
                detail = pace + "$lastScan$seen." +
                    if (throttled) " Android allows 4 scans every 2 minutes on this build." else ""
            )
        }
        else -> status.presentation().let { p ->
            WifiScanningText(
                tone = p.tone,
                title = p.label,
                detail = p.detail?.takeIf { it.isNotBlank() } ?: lastScan
            )
        }
    }
}

/**
 * Scanning card: status dot + title, sentence, the [environment] summary (environment text, open / hidden networks,
 * possible evil twins; see wifiEnvironmentSummary), the "scanning was paused for N" note after a deep-idle pause, and
 * the monitor-mode row ([monitorModeAvailable] = OEM flag; [monitorModeOn] = the user's switch, null while unknown;
 * [monitorStatus] = the live Wi-Fi monitor subsystem status, MainViewModel.hardwareState.wifiMonitorStatus;
 * [onOpenMonitorSettings] opens Settings > Protection > Wi-Fi, where the switch lives).
 */
@Composable
internal fun WifiScanningCard(
    status: SubsystemStatus,
    isScanning: Boolean,
    scanStats: ScanStatistics,
    networks: Int?,
    environment: String?,
    monitorModeAvailable: Boolean,
    monitorModeOn: Boolean?,
    monitorStatus: SubsystemStatus = SubsystemStatus.Idle,
    onOpenMonitorSettings: () -> Unit = {},
    espRawCapture: EspRawCaptureText? = null
) {
    val advanced = LocalAdvancedMode.current
    // "Last scan N ago" is relative: keep the clock moving while the card is on screen (text only, no animation)
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(SCAN_CLOCK_TICK_MS)
            nowMs = System.currentTimeMillis()
        }
    }
    val text = remember(status, isScanning, scanStats, networks, nowMs, advanced) {
        wifiScanningText(status, isScanning, scanStats, networks, nowMs, advanced)
    }
    val resumed = remember(scanStats, nowMs) {
        WifiIdleStatusText.notice(
            idleSinceMs = scanStats.wifiDeviceIdleSinceMs,
            privilegedScan = scanStats.wifiIdlePrivilegedScan,
            lastIdleEndMs = scanStats.wifiLastIdleEndMs,
            lastIdleDurationMs = scanStats.wifiLastIdleDurationMs,
            lastIdlePaused = scanStats.wifiLastIdlePaused,
            lastSuccessMs = scanStats.lastWifiSuccessTime,
            nowMs = nowMs
        )?.takeIf { it.kind == WifiIdleStatusText.NoticeKind.RESUMED }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Row(
                modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                Box(
                    modifier = Modifier
                        .size(FlockTheme.spacing.sm)
                        .clip(CircleShape)
                        .background(text.tone.color())
                )
                Text(
                    text = text.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Text(
                text = text.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (environment != null) {
                Text(
                    text = environment,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            if (resumed != null) {
                Text(
                    text = "${resumed.title}. ${resumed.detail}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (monitorModeAvailable) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                WifiMonitorModeRow(
                    on = monitorModeOn,
                    status = monitorStatus,
                    advanced = advanced,
                    onOpenSettings = onOpenMonitorSettings
                )
            }
            if (espRawCapture != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                EspRawCaptureRow(espRawCapture)
            }
        }
    }
}

/** Raw WiFi capture by USB sniffer boards, for the Scanning card. Pure data. */
@Immutable
internal data class EspRawCaptureText(val boards: Int, val detail: String)

/**
 * Pure: the "USB sniffer board" row. Null when no board is capturing WiFi. The phone's own monitor mode (the row
 * above) is separate: a board feeds the same raw-frame analysis while that row says Off.
 */
internal fun espRawCaptureText(status: EspSnifferStatus): EspRawCaptureText? {
    val boards = status.boards.filter { it.capturing && it.capturesWifi }
    if (boards.isEmpty()) return null
    val f24 = boards.sumOf { it.wifiFrames24 }
    val f5 = boards.sumOf { it.wifiFrames5 }
    val other = boards.sumOf { it.wifiFramesOtherBand }
    val parts = buildList {
        add("2.4 GHz ${"%,d".format(f24)}")
        add("5 GHz ${"%,d".format(f5)}")
        if (other > 0) add("other ${"%,d".format(other)}")
    }
    return EspRawCaptureText(boards.size, "Frames received: " + parts.joinToString(" · "))
}

@Composable
private fun EspRawCaptureRow(text: EspRawCaptureText) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.touchTarget)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (text.boards == 1) "Raw frame capture · USB sniffer board" else "Raw frame capture · ${text.boards} USB sniffer boards",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = text.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        StatusChip(label = "Capturing", tone = StatusTone.ACTIVE)
    }
}

/** Live state of the Wi-Fi monitor for the monitor-mode row. Pure. */
@Immutable
internal data class WifiMonitorLiveText(val label: String, val tone: StatusTone, val spoken: String)

/**
 * Pure: the live monitor status next to the switch. Idle "Off", Active "Capturing", Error "Error: <message>" (with
 * the code in advanced mode); any other status (Paused in device idle, Disabled, permission) uses its presentation.
 */
internal fun wifiMonitorLiveText(status: SubsystemStatus, advanced: Boolean): WifiMonitorLiveText = when (status) {
    is SubsystemStatus.Idle -> WifiMonitorLiveText("Off", StatusTone.INACTIVE, "off")
    is SubsystemStatus.Active -> WifiMonitorLiveText("Capturing", StatusTone.ACTIVE, "capturing")
    is SubsystemStatus.Error -> {
        val message = status.message.ifBlank { "Unknown problem" }
        val text = if (advanced) "Error: $message (code ${status.code})" else "Error: $message"
        WifiMonitorLiveText(text, StatusTone.ERROR, text)
    }
    else -> status.presentation().let { p ->
        val text = if (p.detail.isNullOrBlank()) p.label else "${p.label}: ${p.detail}"
        WifiMonitorLiveText(text, p.tone, text)
    }
}

/**
 * "Raw frame capture" (monitor mode, OEM build only): the user's switch (On / Off badge), the live monitor status
 * and a link to the switch in Settings > Protection > Wi-Fi.
 */
@Composable
private fun WifiMonitorModeRow(
    on: Boolean?,
    status: SubsystemStatus,
    advanced: Boolean,
    onOpenSettings: () -> Unit
) {
    val label = when (on) {
        true -> "ON"
        false -> "OFF"
        null -> "–"
    }
    val live = remember(status, advanced) { wifiMonitorLiveText(status, advanced) }
    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = FlockTheme.sizes.touchTarget)
                .semantics(mergeDescendants = true) {
                    contentDescription = "Raw frame capture, monitor mode: switch " + when (on) {
                        true -> "on"
                        false -> "off"
                        null -> "unknown"
                    } + ", now ${live.spoken}"
                    liveRegion = LiveRegionMode.Polite
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Raw frame capture",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Monitor mode · OEM build · Runs while Wi-Fi is not connected, until you turn Wi-Fi on",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            StatusChip(label = label, tone = if (on == true) StatusTone.ACTIVE else StatusTone.INACTIVE)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                Text(
                    text = "Now",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                StatusChip(label = live.label, tone = live.tone)
            }
            TextButton(
                onClick = onOpenSettings,
                modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget)
            ) {
                Text("Change in Settings")
            }
        }
    }
}
