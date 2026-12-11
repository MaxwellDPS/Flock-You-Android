package com.flockyou.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import com.flockyou.ui.components.headingSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.flockyou.integrity.IntegrityCategory
import com.flockyou.integrity.IntegrityEvent
import com.flockyou.integrity.IntegrityFinding
import com.flockyou.integrity.IntegritySettingsLauncher
import com.flockyou.integrity.SettingsTarget
import com.flockyou.integrity.worstSeverity
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.FindingCard
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsSwitchRow
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.components.toContainerColor
import com.flockyou.ui.components.toOnContainerColor
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.tintedContainer
import java.text.DateFormat
import java.util.Date

/**
 * Device Integrity: checks of the user's own phone. Findings carry a severity, a
 * plain-language explanation and a link to the system settings page where the user can act.
 * The screen never changes a system setting itself.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceIntegrityScreen(
    onNavigateBack: () -> Unit,
    viewModel: DeviceIntegrityViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // Scan when the screen appears and again on return from a system settings page
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.scan()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var showDismissed by rememberSaveable { mutableStateOf(false) }
    var showPreinstalled by rememberSaveable { mutableStateOf(false) }
    // Grouped once per findings change, not per recomposition
    val findingsByCategory = remember(state.findings) { state.findings.groupBy { it.category } }

    val openSettings: (SettingsTarget, String?) -> Unit = { target, pkg ->
        IntegritySettingsLauncher.open(context, target, pkg)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Device Integrity") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (state.scanning) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .padding(end = FlockTheme.spacing.lg)
                                .size(FlockTheme.sizes.iconMd)
                                .semantics { contentDescription = "Checking this phone" },
                            strokeWidth = 2.dp // indicator stroke, not layout spacing
                        )
                    } else {
                        IconButton(onClick = { viewModel.scan() }) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Scan again")
                        }
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
        ) {
            item(key = "device_137", contentType = "device_137") { SummaryCard(state) }

            if (!state.fullPackageVisibility) {
                item(key = "device_140", contentType = "device_140") {
                    NoteCard(
                        "Partial app audit: this build cannot list every installed app, so only apps holding " +
                            "accessibility, notification or device-admin access were checked."
                    )
                }
            }

            for (category in IntegrityCategory.values()) {
                val inCategory = findingsByCategory[category].orEmpty()
                item(key = "header_${category.name}", contentType = "header_${category.name}") { SectionHeader(title = category.displayName) }
                if (category == IntegrityCategory.MIC_CAMERA) {
                    item(key = "mic_camera", contentType = "mic_camera") {
                        MicCameraSection(
                            state = state,
                            onToggleMonitor = viewModel::setMicCameraMonitorEnabled,
                            onClear = viewModel::clearEvents,
                            onOpenPrivacy = { openSettings(SettingsTarget.PRIVACY, null) }
                        )
                    }
                    continue
                }
                if (category == IntegrityCategory.USB) {
                    item(key = "usb_toggle", contentType = "usb_toggle") {
                        ToggleCard(
                            title = "Check USB when something is plugged in",
                            subtitle = "Alerts on a data connection while locked, USB debugging with a host " +
                                "connected, and keyboard-type devices.",
                            checked = state.settings.usbAlertsEnabled,
                            onCheckedChange = viewModel::setUsbAlertsEnabled
                        )
                    }
                }
                if (inCategory.isEmpty()) {
                    item(key = "empty_${category.name}", contentType = "empty_${category.name}") { NoteCard(emptyText(category, state)) }
                } else {
                    items(inCategory, key = { it.id }, contentType = { "finding" }) { finding ->
                        IntegrityFindingCard(
                            finding = finding,
                            onOpenSettings = { openSettings(finding.settingsTarget, finding.packageName) },
                            actionLabel = "Dismiss",
                            onAction = { viewModel.dismiss(finding) }
                        )
                    }
                }
            }

            item(key = "notifications", contentType = "notifications") {
                SectionHeader(title = "Alerts")
                ToggleCard(
                    title = "Notify me",
                    subtitle = "Post a notification for microphone, camera and USB events rated Medium or higher.",
                    checked = state.settings.notificationsEnabled,
                    onCheckedChange = viewModel::setNotificationsEnabled
                )
            }

            if (state.preinstalled.isNotEmpty()) {
                item(key = "preinstalled_header", contentType = "preinstalled_header") {
                    ExpandableHeader(
                        title = "Preinstalled apps with special access (${state.preinstalled.size})",
                        expanded = showPreinstalled,
                        onToggle = { showPreinstalled = !showPreinstalled }
                    )
                }
                if (showPreinstalled) {
                    items(state.preinstalled, key = { "pre_" + it.id }, contentType = { "finding" }) { finding ->
                        IntegrityFindingCard(
                            finding = finding,
                            onOpenSettings = { openSettings(finding.settingsTarget, finding.packageName) },
                            actionLabel = null,
                            onAction = {}
                        )
                    }
                }
            }

            if (state.dismissed.isNotEmpty()) {
                item(key = "dismissed_header", contentType = "dismissed_header") {
                    ExpandableHeader(
                        title = "Dismissed (${state.dismissed.size})",
                        expanded = showDismissed,
                        onToggle = { showDismissed = !showDismissed }
                    )
                }
                if (showDismissed) {
                    items(state.dismissed, key = { "dis_" + it.id }, contentType = { "finding" }) { finding ->
                        IntegrityFindingCard(
                            finding = finding,
                            onOpenSettings = { openSettings(finding.settingsTarget, finding.packageName) },
                            actionLabel = "Restore",
                            onAction = { viewModel.restore(finding) }
                        )
                    }
                }
            }

            item(key = "footer", contentType = "footer") {
                Text(
                    text = "All checks run on this phone. Nothing about your apps or settings leaves the device, " +
                        "and this screen never changes a system setting: it only opens the page where you can.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun emptyText(category: IntegrityCategory, state: DeviceIntegrityUiState): String = when (category) {
    IntegrityCategory.MONITORING_APPS ->
        if (state.lastScanMs == null) "Scanning installed apps..."
        else "No app looks like a monitoring app. ${state.scannedPackages} apps checked."
    IntegrityCategory.USB -> "Nothing risky about the USB state right now."
    IntegrityCategory.CELLULAR_2G -> state.twoGStatus?.summary ?: "Checking..."
    IntegrityCategory.MIC_CAMERA -> ""
}

@Composable
private fun SummaryCard(state: DeviceIntegrityUiState) {
    val worst = state.findings.worstSeverity()
    val container = worst?.toContainerColor() ?: MaterialTheme.colorScheme.primary.tintedContainer()
    val content = worst?.toOnContainerColor() ?: MaterialTheme.colorScheme.onSurface
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.lg,
        colors = CardDefaults.cardColors(containerColor = container)
    ) {
        // One node, announced politely when the verdict changes (check finished, new finding)
        Column(
            modifier = Modifier
                .padding(FlockTheme.spacing.lg)
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
        ) {
            Text(
                modifier = Modifier.headingSemantics(),
                text = when {
                    state.lastScanMs == null -> "Checking this phone..."
                    state.findings.isEmpty() -> "Nothing needs your attention"
                    state.findings.size == 1 -> "1 finding to review"
                    else -> "${state.findings.size} findings to review"
                },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = content
            )
            if (worst != null) {
                // Glyph + word via the badge: the severity is not carried by the card colour alone.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    Text(
                        text = "Most serious:",
                        style = MaterialTheme.typography.bodyMedium,
                        color = content
                    )
                    ThreatBadge(threatLevel = worst)
                }
            }
            state.lastScanMs?.let {
                val timeFormat = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
                Text(
                    text = "Last checked ${timeFormat.format(Date(it))}",
                    style = MaterialTheme.typography.bodySmall,
                    color = content
                )
            }
        }
    }
}

@Composable
private fun IntegrityFindingCard(
    finding: IntegrityFinding,
    onOpenSettings: () -> Unit,
    actionLabel: String?,
    onAction: () -> Unit
) {
    FindingCard(
        threatLevel = finding.severity,
        title = finding.title,
        subtitle = finding.packageName
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
            Text(
                text = finding.explanation,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (finding.evidence.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)) {
                    finding.evidence.forEach { line ->
                        Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                            Text(
                                text = "\u2022",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = line,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
            Column {
                Text(
                    modifier = Modifier.headingSemantics(),
                    text = "What to do",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = finding.advice,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                OutlinedButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.semantics { contentDescription = "Open settings for ${finding.title}" }
                ) { Text("Open settings") }
                if (actionLabel != null) {
                    TextButton(
                        onClick = onAction,
                        modifier = Modifier.semantics { contentDescription = "$actionLabel ${finding.title}" }
                    ) { Text(actionLabel) }
                }
            }
        }
    }
}

@Composable
private fun ToggleCard(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    SettingsGroup {
        SettingsSwitchRow(
            title = title,
            subtitle = subtitle,
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
private fun NoteCard(text: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(FlockTheme.spacing.lg)
        )
    }
}

@Composable
private fun ExpandableHeader(title: String, expanded: Boolean, onToggle: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.touchTarget)
            .clickable(
                onClickLabel = if (expanded) "Collapse" else "Expand",
                role = Role.Button,
                onClick = onToggle
            )
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        SectionHeader(title = title, modifier = Modifier.weight(1f))
        Icon(
            imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun MicCameraSection(
    state: DeviceIntegrityUiState,
    onToggleMonitor: (Boolean) -> Unit,
    onClear: () -> Unit,
    onOpenPrivacy: () -> Unit
) {
    var confirmClear by remember { mutableStateOf(false) }
    if (confirmClear) {
        ConfirmDialog(
            title = "Clear recent activity?",
            message = "Removes the recorded microphone, camera and USB events from this list. " +
                "Findings and detections already in history stay.",
            confirmLabel = "Clear",
            onConfirm = {
                confirmClear = false
                onClear()
            },
            onDismiss = { confirmClear = false },
            destructive = true
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)) {
        ToggleCard(
            title = "Watch microphone and camera use",
            subtitle = if (state.micCameraAttribution) {
                "Runs while scanning is on. Names the app that starts using the microphone or camera."
            } else {
                "Runs while scanning is on. Android does not tell ordinary apps which app is using the " +
                    "microphone or camera, so events here say when, not who. Use while the phone is locked or " +
                    "the screen is off is flagged."
            },
            checked = state.settings.micCameraMonitorEnabled,
            onCheckedChange = onToggleMonitor
        )
        if (state.events.isEmpty()) {
            NoteCard(
                if (state.settings.micCameraMonitorEnabled) "No microphone, camera or USB events recorded yet."
                else "Monitoring is off."
            )
        } else {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = FlockTheme.shapes.md,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(FlockTheme.spacing.lg),
                    verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
                ) {
                    Text(
                        modifier = Modifier.headingSemantics(),
                        text = "Recent activity",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    // Microphone, camera and USB plug-in events share one log, newest first
                    state.events.take(MAX_EVENTS_SHOWN).forEach { EventRow(it) }
                    if (state.events.size > MAX_EVENTS_SHOWN) {
                        Text(
                            text = "Showing the latest $MAX_EVENTS_SHOWN of ${state.events.size} events.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                        OutlinedButton(onClick = onOpenPrivacy) { Text("System privacy settings") }
                        TextButton(
                            onClick = { confirmClear = true },
                            modifier = Modifier.semantics { contentDescription = "Clear recent activity" }
                        ) { Text("Clear") }
                    }
                }
            }
        }
    }
}

private const val MAX_EVENTS_SHOWN = 15

@Composable
private fun EventRow(event: IntegrityEvent) {
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    Column(
        modifier = Modifier.semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            ThreatBadge(threatLevel = event.severity, compact = true)
            Text(
                text = dateFormat.format(Date(event.timestampMs)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
        }
        Text(
            text = event.title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = event.detail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
