package com.flockyou.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.flockyou.data.model.ThreatLevel
import com.flockyou.integrity.IntegrityCategory
import com.flockyou.integrity.IntegrityEvent
import com.flockyou.integrity.IntegrityFinding
import com.flockyou.integrity.IntegritySettingsLauncher
import com.flockyou.integrity.SettingsTarget
import com.flockyou.integrity.worstSeverity
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.toColor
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
    val state by viewModel.uiState.collectAsState()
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
                            modifier = Modifier.padding(end = 16.dp).size(20.dp),
                            strokeWidth = 2.dp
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
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item { SummaryCard(state) }

            if (!state.fullPackageVisibility) {
                item {
                    NoteCard(
                        "Partial app audit: this build cannot list every installed app, so only apps holding " +
                            "accessibility, notification or device-admin access were checked."
                    )
                }
            }

            for (category in IntegrityCategory.values()) {
                val inCategory = state.findings.filter { it.category == category }
                item(key = "header_${category.name}") { SectionHeader(title = category.displayName) }
                if (category == IntegrityCategory.MIC_CAMERA) {
                    item(key = "mic_camera") {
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
                    item(key = "usb_toggle") {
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
                    item(key = "empty_${category.name}") { NoteCard(emptyText(category, state)) }
                } else {
                    items(inCategory, key = { it.id }) { finding ->
                        FindingCard(
                            finding = finding,
                            onOpenSettings = { openSettings(finding.settingsTarget, finding.packageName) },
                            actionLabel = "Dismiss",
                            onAction = { viewModel.dismiss(finding) }
                        )
                    }
                }
            }

            item(key = "notifications") {
                SectionHeader(title = "Alerts")
                Spacer(Modifier.height(8.dp))
                ToggleCard(
                    title = "Notify me",
                    subtitle = "Post a notification for microphone, camera and USB events rated Medium or higher.",
                    checked = state.settings.notificationsEnabled,
                    onCheckedChange = viewModel::setNotificationsEnabled
                )
            }

            if (state.preinstalled.isNotEmpty()) {
                item(key = "preinstalled_header") {
                    ExpandableHeader(
                        title = "Preinstalled apps with special access (${state.preinstalled.size})",
                        expanded = showPreinstalled,
                        onToggle = { showPreinstalled = !showPreinstalled }
                    )
                }
                if (showPreinstalled) {
                    items(state.preinstalled, key = { "pre_" + it.id }) { finding ->
                        FindingCard(
                            finding = finding,
                            onOpenSettings = { openSettings(finding.settingsTarget, finding.packageName) },
                            actionLabel = null,
                            onAction = {}
                        )
                    }
                }
            }

            if (state.dismissed.isNotEmpty()) {
                item(key = "dismissed_header") {
                    ExpandableHeader(
                        title = "Dismissed (${state.dismissed.size})",
                        expanded = showDismissed,
                        onToggle = { showDismissed = !showDismissed }
                    )
                }
                if (showDismissed) {
                    items(state.dismissed, key = { "dis_" + it.id }) { finding ->
                        FindingCard(
                            finding = finding,
                            onOpenSettings = { openSettings(finding.settingsTarget, finding.packageName) },
                            actionLabel = "Restore",
                            onAction = { viewModel.restore(finding) }
                        )
                    }
                }
            }

            item(key = "footer") {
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
    val color = worst?.toColor() ?: MaterialTheme.colorScheme.primary
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.12f))
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                text = when {
                    state.lastScanMs == null -> "Checking this phone..."
                    state.findings.isEmpty() -> "Nothing needs your attention"
                    state.findings.size == 1 -> "1 finding to review"
                    else -> "${state.findings.size} findings to review"
                },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            if (worst != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Most serious: ${worst.displayName}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = color
                )
            }
            state.lastScanMs?.let {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Last checked ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it))}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SeverityChip(severity: ThreatLevel) {
    val color = severity.toColor()
    Box(
        modifier = Modifier
            .background(color.copy(alpha = 0.18f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp)
    ) {
        Text(
            text = severity.displayName.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = color
        )
    }
}

@Composable
private fun FindingCard(
    finding: IntegrityFinding,
    onOpenSettings: () -> Unit,
    actionLabel: String?,
    onAction: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SeverityChip(finding.severity)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = finding.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
            }
            finding.packageName?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(text = finding.explanation, style = MaterialTheme.typography.bodyMedium)
            if (finding.evidence.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                finding.evidence.forEach { line ->
                    Row(Modifier.padding(vertical = 1.dp)) {
                        Box(
                            Modifier
                                .padding(top = 7.dp, end = 8.dp)
                                .size(5.dp)
                                .background(MaterialTheme.colorScheme.onSurfaceVariant, CircleShape)
                        )
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "What to do",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold
            )
            Text(text = finding.advice, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpenSettings) { Text("Open settings") }
                if (actionLabel != null) {
                    TextButton(onClick = onAction) { Text(actionLabel) }
                }
            }
        }
    }
}

@Composable
private fun ToggleCard(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
}

@Composable
private fun NoteCard(text: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp)
        )
    }
}

@Composable
private fun ExpandableHeader(title: String, expanded: Boolean, onToggle: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        SectionHeader(title = title)
        Icon(
            imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
            contentDescription = if (expanded) "Collapse" else "Expand",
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
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        text = "Recent activity",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(8.dp))
                    // Microphone, camera and USB plug-in events share one log, newest first
                    state.events.take(MAX_EVENTS_SHOWN).forEach { EventRow(it) }
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onOpenPrivacy) { Text("Privacy settings") }
                        TextButton(onClick = onClear) { Text("Clear") }
                    }
                }
            }
        }
    }
}

private const val MAX_EVENTS_SHOWN = 15

@Composable
private fun EventRow(event: IntegrityEvent) {
    Column(Modifier.padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SeverityChip(event.severity)
            Spacer(Modifier.width(8.dp))
            Text(
                text = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(event.timestampMs)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(text = event.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        Text(
            text = event.detail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
