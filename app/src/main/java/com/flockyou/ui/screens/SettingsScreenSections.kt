package com.flockyou.ui.screens

import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.components.expandableSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.foundation.selection.selectableGroup
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.QuestionMark
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.PrivacySettings
import com.flockyou.network.OrbotHelper
import com.flockyou.network.TorConnectionStatus
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsRow
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.SwitchRow
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

import com.flockyou.network.geo.IpCountryDatabase
import kotlinx.coroutines.launch
import java.util.*

/*
 * Settings sections shared by the old Settings screen (until it is replaced) and the new pages:
 * - NetworkPrivacySection: Tor / Orbot (Data and retention page)
 * - AutomationBroadcastSection: Tasker / Automate intents (Alerts > Automation page)
 * - DangerZoneSection: data-deleting settings and clear-data actions (Data and retention page)
 * All are built on SettingsGroup / SwitchRow / SettingsRow.
 */

@Composable
fun NetworkPrivacySection(viewModel: SettingsViewModel) {
    val context = LocalContext.current
    val networkSettings by viewModel.networkSettings.collectAsStateWithLifecycle()
    val isOrbotInstalled by viewModel.isOrbotInstalled.collectAsStateWithLifecycle()
    val isOrbotRunning by viewModel.isOrbotRunning.collectAsStateWithLifecycle()
    val torConnectionStatus by viewModel.torConnectionStatus.collectAsStateWithLifecycle()
    val isTorTesting by viewModel.isTorTesting.collectAsStateWithLifecycle()

    SettingsGroup(title = "Network") {
        SwitchRow(
            title = "Route traffic through Tor",
            subtitle = when {
                !isOrbotInstalled && networkSettings.useTorProxy -> "Orbot not installed: requests are blocked"
                !isOrbotInstalled -> "Orbot not installed"
                !isOrbotRunning && networkSettings.useTorProxy -> "Orbot not running: requests are blocked"
                !isOrbotRunning -> "Orbot not running"
                networkSettings.useTorProxy -> "All network requests use Tor"
                else -> "Direct connection"
            },
            icon = Icons.Default.VpnLock,
            checked = networkSettings.useTorProxy,
            // Switching off must stay possible after Orbot was removed
            enabled = isOrbotInstalled || networkSettings.useTorProxy,
            onCheckedChange = { enabled ->
                viewModel.setUseTorProxy(enabled)
                viewModel.clearTorStatus()
            }
        )

        when {
            !isOrbotInstalled -> {
                SettingsDivider()
                SettingsRow(
                    title = "Install Orbot",
                    subtitle = "Opens the Orbot page on F-Droid",
                    icon = Icons.Default.Download,
                    onClick = {
                        val intent = Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse(OrbotHelper.ORBOT_FDROID_URL)
                        ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                        context.startActivity(intent)
                    },
                    showChevron = true
                )
            }
            networkSettings.useTorProxy && !isOrbotRunning -> {
                SettingsDivider()
                SettingsInlineNote(
                    text = "Orbot is not running. Network requests are blocked until it runs or Tor is switched off.",
                    tone = SettingsNoteTone.ERROR
                )
                SettingsRow(
                    title = "Launch Orbot",
                    icon = Icons.Default.PlayArrow,
                    onClick = { viewModel.launchOrbot() },
                    showChevron = true
                )
            }
            networkSettings.useTorProxy && isOrbotRunning -> {
                SettingsDivider()
                SettingsRow(
                    modifier = Modifier.semantics(mergeDescendants = true) {},
                    title = "Connected via Tor",
                    subtitle = "${networkSettings.torProxyHost}:${networkSettings.torProxyPort}",
                    icon = Icons.Default.CheckCircle,
                    trailing = { StatusChip("Tor", StatusTone.ACTIVE) }
                )
                torConnectionStatus?.let { status ->
                    SettingsDivider()
                    TorExitStatus(status = status)
                }
                SettingsDivider()
                SettingsRow(
                    title = if (isTorTesting) "Testing..." else "Test connection",
                    icon = Icons.Default.Refresh,
                    enabled = !isTorTesting,
                    onClick = { viewModel.testTorConnection() },
                    trailing = {
                        if (isTorTesting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(FlockTheme.sizes.iconSm),
                                strokeWidth = FlockTheme.spacing.xxs
                            )
                        }
                    }
                )
                SettingsDivider()
                TorExitCountryDatabase(database = viewModel.torAwareHttpClient.ipCountryDatabase)
            }
        }
    }
}

/**
 * Import / remove row for the database that names the exit country. The lookup runs on the
 * phone ([IpCountryDatabase]); the app neither downloads nor ships the file.
 */
@Composable
private fun TorExitCountryDatabase(database: IpCountryDatabase) = Column(
    modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md)
) {
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf(database.info()) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                val result = database.importFrom(uri)
                info = database.info()
                message = result.fold(
                    onSuccess = { "Database imported." },
                    onFailure = { "Not imported: ${it.message ?: "the file could not be read"}" }
                )
                busy = false
            }
        }
    }

    Text(
        text = "Exit country",
        style = MaterialTheme.typography.titleSmall
    )
    Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
    val current = info
    Text(
        text = if (current == null) {
            "The country of the exit address is looked up on this phone, in a database file you " +
                "import. Nothing is sent. Get the free IPinfo Lite database (MMDB format) from " +
                "ipinfo.io/lite and pick the file here. Without it only the address is shown."
        } else {
            val built = if (current.buildEpochSeconds > 0) {
                java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(current.buildEpochSeconds * 1000))
            } else {
                "unknown date"
            }
            "Looked up on this phone; nothing is sent. Database: " +
                "${current.databaseType.ifBlank { "unnamed" }}, built $built, " +
                "${current.sizeBytes / (1024 * 1024)} MB. IP address data powered by IPinfo (ipinfo.io) " +
                "when the file is IPinfo Lite."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    message?.let {
        Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
        Text(text = it, style = MaterialTheme.typography.bodySmall)
    }
    Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
    Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        OutlinedButton(
            onClick = { picker.launch(arrayOf("*/*")) },
            enabled = !busy
        ) {
            Text(if (busy) "Importing..." else if (current == null) "Import database file" else "Replace file")
        }
        if (current != null) {
            TextButton(
                onClick = {
                    database.remove()
                    info = null
                    message = "Database removed."
                },
                enabled = !busy
            ) {
                Text("Remove")
            }
        }
    }
}

/** Result of the last "Test connection": Tor / not Tor / failed, exit IP, country and error. */
@Composable
private fun TorExitStatus(status: TorConnectionStatus) {
    val (label, tone) = when {
        status.isTor -> "Tor connected" to StatusTone.ACTIVE
        status.isConnected -> "Connected (not Tor)" to StatusTone.WARNING
        else -> "Connection failed" to StatusTone.ERROR
    }
    // One node, announced politely when a connection test finishes.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        StatusChip(label = label, tone = tone)
        if (status.exitIp != null) {
            KeyValueRow(label = "Exit IP", value = status.exitIp)
            if (status.country != null) {
                KeyValueRow(label = "Country", value = "${status.country} (${status.countryCode})", mono = false)
            }
        }
        if (status.error != null && !status.isTor) {
            Text(
                text = status.error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AutomationBroadcastSection(viewModel: SettingsViewModel) {
    val broadcastSettings by viewModel.broadcastSettings.collectAsStateWithLifecycle()
    var showDetails by rememberSaveable { mutableStateOf(false) }
    val advanced = LocalAdvancedMode.current

    SettingsGroup(title = "Automation broadcasts") {
        SwitchRow(
            title = "Automation broadcasts",
            subtitle = if (broadcastSettings.enabled) {
                "Broadcasting to Tasker, Automate, etc."
            } else {
                "Send intents to automation apps"
            },
            icon = Icons.Default.Share,
            checked = broadcastSettings.enabled,
            onCheckedChange = { viewModel.setBroadcastEnabled(it) }
        )

        if (broadcastSettings.enabled) {
            SettingsDivider()
            SettingsRow(
                title = "Configure broadcast events",
                onClick = { showDetails = !showDetails },
                modifier = Modifier.expandableSemantics(showDetails),
                trailing = {
                    // Decorative: the row speaks "Expanded" / "Collapsed".
                    Icon(
                        imageVector = if (showDetails) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            )

            if (showDetails) {
                SettingsDivider()
                SwitchRow(
                    title = "Device detections",
                    subtitle = "BLE/WiFi surveillance devices",
                    checked = broadcastSettings.broadcastOnDetection,
                    onCheckedChange = { viewModel.setBroadcastOnDetection(it) }
                )
                SwitchRow(
                    title = "Cellular anomalies",
                    subtitle = "IMSI catcher detection",
                    checked = broadcastSettings.broadcastOnCellularAnomaly,
                    onCheckedChange = { viewModel.setBroadcastOnCellular(it) }
                )
                SwitchRow(
                    title = "Satellite anomalies",
                    subtitle = "NTN/satellite threats",
                    checked = broadcastSettings.broadcastOnSatelliteAnomaly,
                    onCheckedChange = { viewModel.setBroadcastOnSatellite(it) }
                )
                SwitchRow(
                    title = "WiFi anomalies",
                    subtitle = "Evil twins, deauth attacks",
                    checked = broadcastSettings.broadcastOnWifiAnomaly,
                    onCheckedChange = { viewModel.setBroadcastOnWifi(it) }
                )
                SwitchRow(
                    title = "RF anomalies",
                    subtitle = "Jammers, drones, surveillance",
                    checked = broadcastSettings.broadcastOnRfAnomaly,
                    onCheckedChange = { viewModel.setBroadcastOnRf(it) }
                )
                SwitchRow(
                    title = "Ultrasonic beacons",
                    subtitle = "Audio tracking beacons",
                    checked = broadcastSettings.broadcastOnUltrasonic,
                    onCheckedChange = { viewModel.setBroadcastOnUltrasonic(it) }
                )
                SwitchRow(
                    title = "GPS anomalies",
                    subtitle = "GPS spoofing and jamming",
                    checked = broadcastSettings.broadcastOnGnssAnomaly,
                    onCheckedChange = { viewModel.setBroadcastOnGnss(it) }
                )
                SettingsDivider()
                SwitchRow(
                    title = "Include location",
                    subtitle = "Add GPS coordinates to broadcasts",
                    icon = Icons.Default.LocationOn,
                    checked = broadcastSettings.includeLocation,
                    onCheckedChange = { viewModel.setBroadcastIncludeLocation(it) }
                )
                SettingsDivider()

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md),
                    verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    Text(
                        text = "Minimum threat level",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.headingSemantics()
                    )
                    FlowRow(
                        modifier = Modifier.selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
                    ) {
                        BROADCAST_LEVELS.forEach { level ->
                            FilterChip(
                                selected = broadcastSettings.minThreatLevel == level,
                                onClick = { viewModel.setBroadcastMinThreatLevel(level) },
                                label = { Text(level, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }

                    // Optional single receiving app (otherwise any installed app can listen)
                    com.flockyou.ui.components.settings.BroadcastTargetPackageField(
                        currentTarget = broadcastSettings.targetPackage,
                        includeLocation = broadcastSettings.includeLocation,
                        onSave = { viewModel.setBroadcastTargetPackage(it) }
                    )

                    Text(
                        text = "Intent actions",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.headingSemantics()
                    )
                    Text(
                        text = com.flockyou.ui.screens.settings.AUTOMATION_ACTIONS.joinToString("\n") { it.first },
                        style = FlockTheme.typography.dataSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (advanced) {
            // Every stored broadcast field, including ones without a row above
            SettingsDivider()
            Column(modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.sm)) {
                RawFieldsSection(obj = broadcastSettings, title = "Broadcast settings (all fields)")
            }
        }
    }
}

private val BROADCAST_LEVELS = listOf("INFO", "LOW", "MEDIUM", "HIGH", "CRITICAL")

/**
 * Data-deleting settings and clear-data actions.
 *
 * The first three parameters are the original signature (old Settings screen): a summary of the
 * active data-deleting settings plus links to the Privacy and Emergency wipe pages. The Data and
 * retention page passes the action callbacks instead and hides the links. Every clear action asks
 * first with [ConfirmDialog].
 *
 * @param onWipeAllData shows "Wipe all data now" when set (deletes every detection and service history)
 * @param onClearMemoryOnly shows "Clear memory-only detections" when set and ephemeral mode is on
 * @param onQuickWipeConfirmationChange shows the Quick Wipe tile confirmation switch when set
 */
@Composable
fun DangerZoneSection(
    privacySettings: PrivacySettings,
    onNavigateToPrivacy: () -> Unit,
    onNavigateToNuke: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = "Danger zone",
    showPrivacyLink: Boolean = true,
    showNukeLink: Boolean = true,
    onWipeAllData: (() -> Unit)? = null,
    onClearMemoryOnly: (() -> Unit)? = null,
    onQuickWipeConfirmationChange: ((Boolean) -> Unit)? = null
) {
    val activeDangerousSettings = remember(privacySettings) {
        buildList {
            if (privacySettings.ephemeralModeEnabled) add("Ephemeral mode")
            if (privacySettings.autoPurgeOnScreenLock) add("Auto-purge on screen lock")
        }
    }
    var confirmWipe by rememberSaveable { mutableStateOf(false) }
    var confirmClearMemory by rememberSaveable { mutableStateOf(false) }
    val nukeLink = showNukeLink && OemFeatureFlags.NUKE_ENABLED

    SettingsGroup(modifier = modifier, title = title) {
        SettingsInlineNote(
            text = "Settings and actions here can permanently delete your data.",
            tone = SettingsNoteTone.ERROR,
            icon = Icons.Default.Warning
        )

        if (activeDangerousSettings.isNotEmpty()) {
            SettingsDivider()
            SettingsRow(
                modifier = Modifier.semantics(mergeDescendants = true) {},
                title = "Active data-deleting settings",
                subtitle = activeDangerousSettings.joinToString(", "),
                icon = Icons.Default.NotificationsActive,
                trailing = { StatusChip("${activeDangerousSettings.size} on", StatusTone.WARNING) }
            )
        }

        if (onWipeAllData != null) {
            SettingsDivider()
            DestructiveRow(
                title = "Wipe all data now",
                subtitle = "Immediately delete all detection history",
                icon = Icons.Default.DeleteForever,
                onClick = { confirmWipe = true }
            )
        }

        if (onClearMemoryOnly != null && privacySettings.ephemeralModeEnabled) {
            SettingsDivider()
            DestructiveRow(
                title = "Clear memory-only detections",
                subtitle = "Delete the detections held in RAM by ephemeral mode",
                icon = Icons.Default.DeleteSweep,
                onClick = { confirmClearMemory = true }
            )
        }

        if (onQuickWipeConfirmationChange != null) {
            SettingsDivider()
            SwitchRow(
                title = "Require confirmation",
                subtitle = "Ask before wiping via Quick Settings tile",
                icon = Icons.Default.QuestionMark,
                checked = privacySettings.quickWipeRequiresConfirmation,
                onCheckedChange = onQuickWipeConfirmationChange
            )
            SettingsInlineNote(
                text = "Add \"Quick Wipe\" to your Quick Settings panel for one-tap data deletion."
            )
        }

        if (showPrivacyLink) {
            SettingsDivider()
            DestructiveRow(
                title = "Privacy & Data",
                subtitle = "Ephemeral mode, data retention, quick wipe. Can immediately delete all detection history.",
                icon = Icons.Default.PrivacyTip,
                onClick = onNavigateToPrivacy,
                showChevron = true
            )
        }

        if (nukeLink) {
            SettingsDivider()
            DestructiveRow(
                title = "Emergency Wipe",
                subtitle = "Auto-nuke triggers, duress PIN, dead man's switch. Can automatically wipe data based on triggers.",
                icon = Icons.Default.DeleteForever,
                onClick = onNavigateToNuke,
                showChevron = true
            )
        }
    }

    if (confirmWipe && onWipeAllData != null) {
        ConfirmDialog(
            title = "Wipe all data now?",
            message = WIPE_ALL_MESSAGE,
            confirmLabel = "Delete all data",
            onConfirm = {
                confirmWipe = false
                onWipeAllData()
            },
            onDismiss = { confirmWipe = false },
            destructive = true,
            icon = Icons.Default.DeleteForever
        )
    }

    if (confirmClearMemory && onClearMemoryOnly != null) {
        ConfirmDialog(
            title = "Clear memory-only detections?",
            message = "This deletes every detection ephemeral mode is holding in memory, in the app and in the " +
                "scanning service. It cannot be undone.",
            confirmLabel = "Clear",
            onConfirm = {
                confirmClearMemory = false
                onClearMemoryOnly()
            },
            onDismiss = { confirmClearMemory = false },
            destructive = true,
            icon = Icons.Default.DeleteSweep
        )
    }
}

private const val WIPE_ALL_MESSAGE =
    "This is irreversible. The following will be permanently deleted:\n" +
        "- All BLE device detections\n" +
        "- All WiFi network detections\n" +
        "- All cellular anomaly records\n" +
        "- All satellite connection logs\n" +
        "- All stored location data and saved places\n" +
        "- WiFi and RF anomaly records\n" +
        "- Your \"this is mine\" device list and watch-listed signatures\n" +
        "- Complete detection history\n" +
        "Settings, including the app lock, are kept."

/** A settings row whose title and icon use the error role, for data-deleting actions and links. */
@Composable
private fun DestructiveRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClick: () -> Unit,
    showChevron: Boolean = false
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = FlockTheme.sizes.rowMinHeight)
            .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(FlockTheme.sizes.iconMd)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.error
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (showChevron) {
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error
            )
        }
    }
}

/** Tone of a [SettingsInlineNote]. */
internal enum class SettingsNoteTone { INFO, WARNING, ERROR }

/**
 * One-line or short explanatory note inside a settings group (icon + bodySmall text), indented like a row.
 */
@Composable
internal fun SettingsInlineNote(
    text: String,
    modifier: Modifier = Modifier,
    tone: SettingsNoteTone = SettingsNoteTone.INFO,
    icon: ImageVector = when (tone) {
        SettingsNoteTone.INFO -> Icons.Default.Info
        SettingsNoteTone.WARNING, SettingsNoteTone.ERROR -> Icons.Default.Warning
    }
) {
    val color: Color = when (tone) {
        SettingsNoteTone.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
        SettingsNoteTone.WARNING -> FlockTheme.colors.statusWarning
        SettingsNoteTone.ERROR -> MaterialTheme.colorScheme.error
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.sm)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        // The tone is spoken ("Warning" / "Error"), so it is not conveyed by colour alone.
        Icon(
            imageVector = icon,
            contentDescription = when (tone) {
                SettingsNoteTone.INFO -> null
                SettingsNoteTone.WARNING -> "Warning"
                SettingsNoteTone.ERROR -> "Error"
            },
            tint = color,
            modifier = Modifier.size(FlockTheme.sizes.iconSm)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = if (tone == SettingsNoteTone.INFO) MaterialTheme.colorScheme.onSurfaceVariant else color,
            modifier = Modifier.weight(1f)
        )
    }
}

// ==================== PREVIEWS ====================

@Composable
private fun DangerZonePreviewContent() {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
    ) {
        DangerZoneSection(
            privacySettings = PrivacySettings(ephemeralModeEnabled = true, autoPurgeOnScreenLock = true),
            onNavigateToPrivacy = {},
            onNavigateToNuke = {},
            title = "Clear data",
            showPrivacyLink = false,
            showNukeLink = false,
            onWipeAllData = {},
            onClearMemoryOnly = {},
            onQuickWipeConfirmationChange = {}
        )
        DangerZoneSection(
            privacySettings = PrivacySettings(),
            onNavigateToPrivacy = {},
            onNavigateToNuke = {}
        )
        SettingsGroup(title = "Tor status") {
            TorExitStatus(
                TorConnectionStatus(
                    isConnected = true,
                    isTor = true,
                    exitIp = "185.220.101.1",
                    country = "Germany",
                    countryCode = "DE"
                )
            )
            SettingsDivider()
            TorExitStatus(
                TorConnectionStatus(
                    isConnected = false,
                    isTor = false,
                    exitIp = null,
                    country = null,
                    countryCode = null,
                    error = "Proxy refused the connection"
                )
            )
        }
    }
}

@Preview(name = "Danger zone + Tor status - dark")
@Composable
private fun DangerZoneDarkPreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = false) { DangerZonePreviewContent() } }
}

@Preview(name = "Danger zone + Tor status - light")
@Composable
private fun DangerZoneLightPreview() {
    FlockYouTheme(darkTheme = false) { ProvideAdvancedMode(advancedMode = false) { DangerZonePreviewContent() } }
}
