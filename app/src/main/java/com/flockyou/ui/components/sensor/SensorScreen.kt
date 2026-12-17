package com.flockyou.ui.components.sensor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.accessibleToggleable
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.components.onOffStateDescription
import com.flockyou.ui.components.toColor
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/** One tab of a sensor screen. [badge] is an optional count (e.g. open anomalies). */
@Immutable
data class SensorTab(val id: String, val label: String, val icon: ImageVector, val badge: Int? = null)

/**
 * The status pill next to the title, e.g. ("Scanning", ACTIVE) or ("Paused", PAUSED).
 *
 * [detail] is spoken after the label but not drawn in the pill: the [SubsystemStatus.Paused][com.flockyou.service.SubsystemStatus.Paused]
 * reason ("device idle"), an error message, or the Shannon diag status. The screen still shows it in its own status
 * line; the pill stays as drawn.
 */
@Immutable
data class SensorHeaderStatus(val label: String, val tone: StatusTone, val detail: String? = null)

/**
 * Spoken text of the header status pill: "Status: Scanning", "Status: Paused, device idle". The label is always
 * spoken (so "Paused" is never colour-only); a blank [SensorHeaderStatus.detail] is left out. Pure, for tests.
 */
internal fun sensorHeaderStatusDescription(status: SensorHeaderStatus): String {
    val label = status.label.trim().ifEmpty { "Unknown" }
    val detail = status.detail?.trim()?.takeIf { it.isNotEmpty() && !it.equals(label, ignoreCase = true) }
    return if (detail == null) "Status: $label" else "Status: $label, $detail"
}

/** Spoken label of a sensor tab: "Anomalies", or "Anomalies, 2" when it has a badge. Pure, for tests. */
internal fun sensorTabDescription(tab: SensorTab): String {
    val badge = tab.badge
    return if (badge != null && badge > 0) "${tab.label}, $badge" else tab.label
}

/**
 * The shared scaffold of every sensor screen (Cellular, Wi-Fi, Bluetooth LE, Satellite + GNSS, Ultrasonic, RF).
 *
 * - [FlockTopBar] with back, [title], optional protocol [hue] square, a status pill coloured by [status]'s tone,
 *   caller [actions], and an On/Off [Switch] when [enabled] is non-null.
 * - A [PrimaryScrollableTabRow] when [tabs] is non-empty.
 * - One [LazyColumn] with token padding; build it with [sensorSection] / [sensorSectionHeader] so every item has a
 *   stable key and a content type.
 * - With tabs, each tab has its own saved [LazyListState] (kept per tab id in a saveable state holder), so switching
 *   tabs restores that tab's scroll position. Without tabs, [listState] is used.
 * - [overlay] is drawn above the list (e.g. a FAB or a snackbar host aligned in the box).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SensorScreen(
    title: String,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    status: SensorHeaderStatus? = null,
    enabled: Boolean? = null,
    onEnabledChange: ((Boolean) -> Unit)? = null,
    hue: Color? = null,
    tabs: List<SensorTab> = emptyList(),
    selectedTabId: String? = null,
    onTabSelected: (String) -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    overlay: @Composable BoxScope.() -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column {
                FlockTopBar(
                    title = title,
                    onBack = onNavigateBack,
                    hue = hue,
                    scrollBehavior = scrollBehavior,
                    actions = {
                        if (status != null) {
                            // One node with the label and the (undrawn) detail, e.g. the Paused reason.
                            val statusDescription = remember(status) { sensorHeaderStatusDescription(status) }
                            StatusChip(
                                label = status.label,
                                tone = status.tone,
                                modifier = Modifier
                                    .padding(end = FlockTheme.spacing.xs)
                                    .clearAndSetSemantics { contentDescription = statusDescription }
                            )
                        }
                        actions()
                        if (enabled != null) {
                            SensorEnabledSwitch(title = title, enabled = enabled, onEnabledChange = onEnabledChange)
                        }
                    }
                )
                if (tabs.isNotEmpty()) {
                    SensorTabRow(tabs = tabs, selectedTabId = selectedTabId, onTabSelected = onTabSelected)
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (tabs.isEmpty()) {
                SensorList(state = listState, content = content)
            } else {
                val tabId = selectedTabId ?: tabs.first().id
                val holder = rememberSaveableStateHolder()
                holder.SaveableStateProvider(key = tabId) {
                    val tabListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
                    SensorList(state = tabListState, content = content)
                }
            }
            overlay()
        }
    }
}

@Composable
private fun SensorList(state: LazyListState, content: LazyListScope.() -> Unit) {
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = FlockTheme.spacing.lg,
            end = FlockTheme.spacing.lg,
            top = FlockTheme.spacing.sm,
            bottom = FlockTheme.spacing.xxl
        ),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
        content = content
    )
}

/**
 * The header On/Off switch: the whole row (state word + switch) is one toggleable node, read as
 * "<title> detection, On, Switch"; the inner Switch has no handler of its own.
 */
@Composable
private fun SensorEnabledSwitch(title: String, enabled: Boolean, onEnabledChange: ((Boolean) -> Unit)?) {
    val stateText = onOffStateDescription(enabled)
    Row(
        modifier = Modifier
            .heightIn(min = FlockTheme.sizes.touchTarget)
            .accessibleToggleable(checked = enabled, enabled = onEnabledChange != null) { onEnabledChange?.invoke(it) }
            .semantics {
                contentDescription = "$title detection"
                stateDescription = stateText
            }
            .padding(start = FlockTheme.spacing.xs, end = FlockTheme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        Text(
            text = stateText,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Switch(
            checked = enabled,
            onCheckedChange = null,
            enabled = onEnabledChange != null
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SensorTabRow(tabs: List<SensorTab>, selectedTabId: String?, onTabSelected: (String) -> Unit) {
    val selectedIndex = tabs.indexOfFirst { it.id == selectedTabId }.coerceAtLeast(0)
    PrimaryScrollableTabRow(
        selectedTabIndex = selectedIndex,
        containerColor = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
        edgePadding = FlockTheme.spacing.lg
    ) {
        // Material Tabs are Role.Tab selectables with a selected state, inside the row's selectableGroup.
        tabs.forEachIndexed { index, tab ->
            val selected = index == selectedIndex
            val tabDescription = sensorTabDescription(tab)
            Tab(
                selected = selected,
                onClick = { onTabSelected(tab.id) },
                selectedContentColor = MaterialTheme.colorScheme.primary,
                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .heightIn(min = FlockTheme.sizes.touchTarget)
                    .semantics { contentDescription = tabDescription },
                text = { Text(text = tab.label, maxLines = 1) },
                icon = {
                    val badge = tab.badge
                    if (badge != null && badge > 0) {
                        BadgedBox(badge = { Badge { Text(badge.toString()) } }) {
                            Icon(tab.icon, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
                        }
                    } else {
                        Icon(tab.icon, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
                    }
                }
            )
        }
    }
}

/** A list item of a sensor screen with a stable [key] and a [contentType]. */
fun LazyListScope.sensorSection(
    key: Any,
    contentType: Any = "sensor-section",
    content: @Composable LazyItemScope.() -> Unit
) {
    item(key = key, contentType = contentType, content = content)
}

/**
 * A section title in the list (titleSmall, onBackground, heading semantics), with an optional trailing text
 * [action] such as ("See all", onClick).
 */
fun LazyListScope.sensorSectionHeader(
    key: Any,
    title: String,
    action: Pair<String, () -> Unit>? = null
) {
    val actionLabel = action?.first
    val onAction = action?.second
    item(key = key, contentType = "sensor-section-header") {
        // The builder makes a new lambda on every pass; read it through a state so the row gets a stable lambda
        // and skips when only the lambda instance changed.
        val latestAction = rememberUpdatedState(onAction)
        val stableAction = remember { { latestAction.value?.invoke(); Unit } }
        SensorSectionHeaderRow(
            title = title,
            actionLabel = actionLabel,
            onAction = if (actionLabel != null && onAction != null) stableAction else null
        )
    }
}

/** A section title row; see [sensorSectionHeader]. [action] is an optional (label, onClick) text button. */
@Composable
internal fun SensorSectionHeaderRow(title: String, action: Pair<String, () -> Unit>?) {
    SensorSectionHeaderRow(title = title, actionLabel = action?.first, onAction = action?.second)
}

@Composable
private fun SensorSectionHeaderRow(title: String, actionLabel: String?, onAction: (() -> Unit)?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.touchTarget)
            .padding(top = FlockTheme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier
                .weight(1f)
                .headingSemantics()
        )
        if (actionLabel != null && onAction != null) {
            TextButton(
                onClick = onAction,
                modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget)
            ) {
                Text(actionLabel)
            }
        }
    }
}

// region Previews

private val previewTabs = listOf(
    SensorTab("now", "Now", Icons.Filled.CellTower),
    SensorTab("anomalies", "Anomalies", Icons.Filled.Warning, badge = 2),
    SensorTab("history", "History", Icons.Filled.History)
)

@Composable
private fun SensorScreenPreviewContent(withTabs: Boolean) {
    SensorScreen(
        title = "Cellular",
        onNavigateBack = {},
        status = SensorHeaderStatus("Scanning", StatusTone.ACTIVE),
        enabled = true,
        onEnabledChange = {},
        hue = DetectionProtocol.CELLULAR.toColor(),
        tabs = if (withTabs) previewTabs else emptyList(),
        selectedTabId = "now"
    ) {
        sensorSection(key = "banner") {
            SensorAlertBanner(
                level = ThreatLevel.HIGH,
                title = "HIGH · 1 open",
                body = "Possible cell-site simulator 4 min ago. Your phone is still on 2G.",
                actionLabel = "Open detection",
                onAction = {}
            )
        }
        sensorSection(key = "hero") {
            SensorHeroCard(
                badge = "2G",
                badgeTone = StatusTone.ERROR,
                headline = "GSM · T-Mobile",
                supporting = "Was 5G 4 min ago",
                fields = listOf(
                    "Signal" to "-61 dBm",
                    "Tower" to "48211 · new",
                    "MCC-MNC" to "310-260",
                    "Radio" to "2G (cipher unknown)"
                )
            )
        }
        sensorSectionHeader(key = "watch-header", title = "What this sensor watches", action = "Learn more" to {})
        sensorSection(key = "kv") {
            KeyValueRow(label = "Example", value = "value")
        }
    }
}

@Preview(name = "SensorScreen - dark", widthDp = 390, heightDp = 760)
@Composable
private fun SensorScreenDarkPreview() {
    FlockYouTheme { SensorScreenPreviewContent(withTabs = false) }
}

@Preview(name = "SensorScreen - light, tabs", widthDp = 390, heightDp = 760)
@Composable
private fun SensorScreenLightPreview() {
    FlockYouTheme(darkTheme = false) { SensorScreenPreviewContent(withTabs = true) }
}

@Preview(name = "SensorScreen - advanced, dark", widthDp = 390, heightDp = 760)
@Composable
private fun SensorScreenAdvancedPreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = true) { SensorScreenPreviewContent(withTabs = true) } }
}

@Preview(name = "SensorScreen - font scale 1.5", widthDp = 390, heightDp = 760, fontScale = 1.5f)
@Composable
private fun SensorScreenLargeFontPreview() {
    FlockYouTheme { SensorScreenPreviewContent(withTabs = true) }
}

// endregion
