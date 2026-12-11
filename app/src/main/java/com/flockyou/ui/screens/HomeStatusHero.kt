package com.flockyou.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.ScanStatus
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.color
import com.flockyou.ui.components.oneLine
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.toContainerColor
import com.flockyou.ui.components.toIcon
import com.flockyou.ui.components.toOnContainerColor
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import kotlinx.coroutines.delay

// ==================== PURE HELPERS (unit tested in HomeSensorGridTest) ====================

/** Kind of a needs-attention system item; decides the icon. */
enum class HomeSystemItemKind { SCAN_ERROR, RECENT_ERRORS, MICROPHONE, DATABASE, BATTERY, SHANNON, HIGH_ACTIVITY, LAST_DETECTION }

/** One short plain-language row in the hero about the app itself (not a detection). */
@Immutable
data class HomeSystemItem(
    val key: String,
    val kind: HomeSystemItemKind,
    val text: String,
    val tone: StatusTone
)

/** Battery-adaptive mode ids that reduce scanning (see BatteryAdaptiveMode). */
private val LIMITING_BATTERY_MODES = setOf("battery_saver", "minimal")

/**
 * The hero's system rows (manifest 1 + 15c): scan error, recent errors (count + first message),
 * microphone foreground refused, database unavailable, battery mode when it limits scanning,
 * the Shannon modem diagnostics status when it is not running normally, high-activity devices
 * and the latest detection. Pure so it can be tested.
 */
internal fun homeSystemItems(state: HomeUiState): List<HomeSystemItem> = buildList {
    (state.scanStatus as? ScanStatus.Error)?.let {
        add(
            HomeSystemItem(
                "scan_error", HomeSystemItemKind.SCAN_ERROR,
                "Scanning stopped with an error: ${it.message}", StatusTone.ERROR
            )
        )
    }
    if (state.recentErrors.isNotEmpty()) {
        val first = state.recentErrors.first()
        val count = homePlural(state.recentErrors.size, "recent error", "recent errors")
        add(
            HomeSystemItem(
                "recent_errors", HomeSystemItemKind.RECENT_ERRORS,
                "$count · ${first.subsystem}: ${first.message}",
                if (state.recentErrors.any { !it.recoverable }) StatusTone.ERROR else StatusTone.WARNING
            )
        )
    }
    if (!state.serviceFlags.databaseAvailable) {
        add(
            HomeSystemItem(
                "database", HomeSystemItemKind.DATABASE,
                "Detection history can't be opened, so new detections are not being saved",
                StatusTone.ERROR
            )
        )
    }
    if (state.serviceFlags.microphoneForegroundRefused) {
        add(
            HomeSystemItem(
                "microphone", HomeSystemItemKind.MICROPHONE,
                "Android blocked microphone use in the background, so ultrasonic detection is off",
                StatusTone.WARNING
            )
        )
    }
    state.batteryState?.let { battery ->
        if (battery.modeId in LIMITING_BATTERY_MODES) {
            val name = battery.modeName.ifBlank { battery.modeId }
            val charging = if (battery.isCharging) ", charging" else ""
            add(
                HomeSystemItem(
                    "battery", HomeSystemItemKind.BATTERY,
                    "Battery mode $name (${battery.batteryPercent}%$charging) is scanning less often",
                    StatusTone.WARNING
                )
            )
        }
    }
    val shannon = state.shannonDiagStatus
    if (shannon is SubsystemStatus.Error || shannon is SubsystemStatus.PermissionDenied ||
        shannon is SubsystemStatus.Paused
    ) {
        val p = shannon.presentation()
        add(HomeSystemItem("shannon", HomeSystemItemKind.SHANNON, "Modem diagnostics: ${p.oneLine()}", p.tone))
    }
    val busy = state.serviceFlags.highActivityDevices
    if (busy.isNotEmpty()) {
        add(
            HomeSystemItem(
                "high_activity", HomeSystemItemKind.HIGH_ACTIVITY,
                "${homePlural(busy.size, "very active device", "very active devices")} nearby: " +
                    busy.take(3).joinToString(", ") + if (busy.size > 3) ", ..." else "",
                StatusTone.INFO
            )
        )
    }
    state.lastDetection?.let { d ->
        val name = d.deviceName?.takeIf { it.isNotBlank() }
        add(
            HomeSystemItem(
                "last_detection", HomeSystemItemKind.LAST_DETECTION,
                "Latest: ${d.deviceType.displayName}" + (name?.let { " · $it" } ?: ""),
                StatusTone.INFO
            )
        )
    }
}

/** Headline of the hero: "N things need your attention" or the calm "Nothing needs your attention". */
internal fun homeHeadline(needsAttentionTotal: Int): String = when {
    needsAttentionTotal <= 0 -> "Nothing needs your attention"
    needsAttentionTotal == 1 -> "1 thing needs your attention"
    else -> "$needsAttentionTotal things need your attention"
}

/** Calm sentence: "N low-risk devices seen today". */
internal fun homeCalmSentence(counts: SeverityCounts): String {
    val low = counts.low + counts.info
    return if (low == 0) "No devices of note seen today." else
        "${homePlural(low, "low-risk device", "low-risk devices")} seen today."
}

/** One severity chip of the hero ("1 HIGH", "14 LOW today"). */
@Immutable
data class HomeSeverityChip(val level: ThreatLevel, val text: String)

/** Non-zero severity counts of today, most severe first; the last one carries "today". */
internal fun homeSeverityChips(counts: SeverityCounts): List<HomeSeverityChip> {
    val chips = listOf(
        ThreatLevel.CRITICAL to counts.critical,
        ThreatLevel.HIGH to counts.high,
        ThreatLevel.MEDIUM to counts.medium,
        ThreatLevel.LOW to counts.low,
        ThreatLevel.INFO to counts.info
    ).filter { it.second > 0 }
    return chips.mapIndexed { i, (level, n) ->
        HomeSeverityChip(level, "$n ${level.name}" + if (i == chips.lastIndex) " today" else "")
    }
}

/** "last pass 3 s ago" / "last pass 2 min ago" / "last pass 1 h ago" / "no pass yet". */
internal fun lastPassLabel(lastPassAt: Long?, now: Long): String {
    if (lastPassAt == null || lastPassAt <= 0L) return "no pass yet"
    val seconds = ((now - lastPassAt) / 1000L).coerceAtLeast(0L)
    return when {
        seconds < 60 -> "last pass $seconds s ago"
        seconds < 3600 -> "last pass ${seconds / 60} min ago"
        else -> "last pass ${seconds / 3600} h ago"
    }
}

/**
 * Spoken state of the hero's scan toggle (a Switch-role control): "Starting" / "Stopping" while
 * the service changes state, otherwise "Scanning" or "Stopped" from [isScanning]. Pure.
 */
internal fun heroScanStateText(status: ScanStatus, isScanning: Boolean): String = when (status) {
    is ScanStatus.Starting -> "Starting"
    is ScanStatus.Stopping -> "Stopping"
    else -> if (isScanning) "Scanning" else "Stopped"
}

/** TalkBack action of the scan toggle: "pause scanning" / "start scanning". Pure. */
internal fun heroScanActionLabel(isScanning: Boolean): String =
    if (isScanning) "pause scanning" else "start scanning"

// ==================== COMPOSABLES ====================

/**
 * Home status hero (designs/Main.dc.html): scan status line, headline, severity chips or the
 * calm sentence, the system rows of [homeSystemItems], and the two actions. The scan control
 * here is the only scan toggle on Home. No animations.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeStatusHero(
    state: HomeUiState,
    onReviewDetections: () -> Unit,
    onToggleScan: () -> Unit,
    modifier: Modifier = Modifier
) {
    val chips = remember(state.countsToday) { homeSeverityChips(state.countsToday) }
    val systemItems = remember(state) { homeSystemItems(state) }
    val statusWord = scanStatusWord(state.scanStatus)
    val calm = state.needsAttentionTotal <= 0

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.lg,
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Text(
                text = "Surveillance Detection System",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)) {
                Text(
                    text = statusWord,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = scanStatusTone(state.scanStatus).color(),
                    // Announced when the scan status really changes (not on the 1 s "last pass" tick).
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
                Text(
                    text = "· ${state.sensorsOn} of ${state.sensorsTotal} sensors on ·",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LastPassText(lastPassAt = state.lastPassAt)
            }
            Text(
                text = homeHeadline(state.needsAttentionTotal),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() }
            )
            if (calm) {
                Text(
                    text = homeCalmSentence(state.countsToday),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (chips.isNotEmpty() && !calm) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
                ) {
                    chips.forEach { SeverityCountChip(it) }
                }
            }
            Text(
                text = "${homePlural(state.totalCount, "detection", "detections")} stored · " +
                    "${state.highThreatCount} high threat",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            systemItems.forEach { HomeSystemItemRow(it) }
            Row(
                modifier = Modifier.padding(top = FlockTheme.spacing.xs),
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                Button(
                    onClick = onReviewDetections,
                    modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget)
                ) { Text("Review detections") }
                val scanEnabled = state.scanStatus !is ScanStatus.Stopping
                val scanState = heroScanStateText(state.scanStatus, state.isScanning)
                val scanAction = heroScanActionLabel(state.isScanning)
                OutlinedButton(
                    onClick = onToggleScan,
                    enabled = scanEnabled,
                    // The only scan control on Home: spoken as a switch, "Scan, Scanning, Switch".
                    // Outer semantics win over the button's own role.
                    modifier = Modifier
                        .heightIn(min = FlockTheme.sizes.touchTarget)
                        .semantics {
                            role = Role.Switch
                            contentDescription = "Scan"
                            stateDescription = scanState
                            toggleableState = ToggleableState(state.isScanning)
                            if (scanEnabled) {
                                onClick(label = scanAction) { onToggleScan(); true }
                            }
                        }
                ) { Text(if (state.isScanning) "Pause" else "Start") }
            }
        }
    }
}

private fun scanStatusTone(status: ScanStatus): StatusTone = when (status) {
    is ScanStatus.Active -> StatusTone.ACTIVE
    is ScanStatus.Starting, is ScanStatus.Stopping -> StatusTone.INFO
    is ScanStatus.Error -> StatusTone.ERROR
    is ScanStatus.Idle -> StatusTone.INACTIVE
}

/**
 * "last pass N s ago", isolated so only this text recomposes. Ticks once per second, and only
 * while the screen is at least STARTED and this item is composed (the LazyColumn disposes it
 * when scrolled away).
 */
@Composable
private fun LastPassText(lastPassAt: Long?) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(System.currentTimeMillis(), lastPassAt, lifecycle) {
        if (lastPassAt == null) return@produceState
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = System.currentTimeMillis()
                delay(1_000L)
            }
        }
    }
    Text(
        text = lastPassLabel(lastPassAt, now),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** ThreatBadge semantics with a count: glyph + "1 HIGH" on the level's container colour. */
@Composable
private fun SeverityCountChip(chip: HomeSeverityChip) {
    val content = chip.level.toOnContainerColor()
    Row(
        modifier = Modifier
            .background(chip.level.toContainerColor(), FlockTheme.shapes.xs)
            .padding(horizontal = FlockTheme.spacing.sm, vertical = FlockTheme.spacing.xs)
            .semantics(mergeDescendants = true) { contentDescription = "${chip.text}, ${chip.level.name} severity" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        Icon(
            imageVector = chip.level.toIcon(),
            contentDescription = null,
            tint = content,
            modifier = Modifier.size(FlockTheme.sizes.iconSm)
        )
        Text(
            text = chip.text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (chip.level.severity >= ThreatLevel.HIGH.severity) FontWeight.Bold else FontWeight.SemiBold,
            color = content
        )
    }
}

private fun HomeSystemItemKind.icon(): ImageVector = when (this) {
    HomeSystemItemKind.SCAN_ERROR, HomeSystemItemKind.RECENT_ERRORS -> Icons.Default.ErrorOutline
    HomeSystemItemKind.MICROPHONE -> Icons.Default.MicOff
    HomeSystemItemKind.DATABASE -> Icons.Default.Storage
    HomeSystemItemKind.BATTERY -> Icons.Default.BatteryAlert
    HomeSystemItemKind.SHANNON -> Icons.Default.Memory
    HomeSystemItemKind.HIGH_ACTIVITY -> Icons.Default.Speed
    HomeSystemItemKind.LAST_DETECTION -> Icons.Default.History
}

@Composable
private fun HomeSystemItemRow(item: HomeSystemItem) {
    val tint = when (item.tone) {
        StatusTone.ERROR, StatusTone.WARNING, StatusTone.PAUSED -> item.tone.color()
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        Icon(
            imageVector = if (item.tone == StatusTone.ERROR && item.kind == HomeSystemItemKind.SHANNON) {
                Icons.Default.Warning
            } else {
                item.kind.icon()
            },
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(FlockTheme.sizes.iconSm)
        )
        Text(
            text = item.text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
    }
}

// ==================== PREVIEWS ====================

@Composable
private fun HeroPreview(state: HomeUiState) {
    ProvideAdvancedMode(advancedMode = false) {
        Column(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.background)
                .padding(FlockTheme.spacing.lg)
        ) {
            HomeStatusHero(state = state, onReviewDetections = {}, onToggleScan = {})
        }
    }
}

@Preview(name = "Home hero - alert, dark", widthDp = 390)
@Composable
private fun HomeHeroAlertDarkPreview() {
    FlockYouTheme { HeroPreview(previewAlertHomeState) }
}

@Preview(name = "Home hero - alert, light", widthDp = 390)
@Composable
private fun HomeHeroAlertLightPreview() {
    FlockYouTheme(darkTheme = false) { HeroPreview(previewAlertHomeState) }
}

@Preview(name = "Home hero - calm, dark", widthDp = 390)
@Composable
private fun HomeHeroCalmDarkPreview() {
    FlockYouTheme { HeroPreview(previewCalmHomeState) }
}

@Preview(name = "Home hero - calm, light", widthDp = 390)
@Composable
private fun HomeHeroCalmLightPreview() {
    FlockYouTheme(darkTheme = false) { HeroPreview(previewCalmHomeState) }
}
