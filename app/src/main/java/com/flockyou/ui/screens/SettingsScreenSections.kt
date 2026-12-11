package com.flockyou.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.PrivacySettings
import com.flockyou.network.OrbotHelper
import com.flockyou.network.TorConnectionStatus
import com.flockyou.network.geo.IpCountryDatabase
import kotlinx.coroutines.launch
import java.util.*

@Composable
fun NetworkPrivacySection(viewModel: MainViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val networkSettings by viewModel.networkSettings.collectAsState()
    val isOrbotInstalled by viewModel.isOrbotInstalled.collectAsState()
    val isOrbotRunning by viewModel.isOrbotRunning.collectAsState()
    val torConnectionStatus by viewModel.torConnectionStatus.collectAsState()
    val isTorTesting by viewModel.isTorTesting.collectAsState()

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.VpnLock,
                    contentDescription = null,
                    tint = if (networkSettings.useTorProxy && isOrbotRunning)
                        MaterialTheme.colorScheme.primary
                    else
                        MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Route Traffic via Tor",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = when {
                            !isOrbotInstalled -> "Orbot not installed"
                            !isOrbotRunning -> "Orbot not running"
                            networkSettings.useTorProxy -> "All network requests use Tor"
                            else -> "Direct connection"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = networkSettings.useTorProxy,
                    onCheckedChange = { enabled ->
                        scope.launch {
                            viewModel.setUseTorProxy(enabled)
                            viewModel.clearTorStatus()
                        }
                    },
                    enabled = isOrbotInstalled
                )
            }

            if (!isOrbotInstalled) {
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedButton(
                    onClick = {
                        val intent = Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse(OrbotHelper.ORBOT_FDROID_URL)
                        ).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Download, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Install Orbot")
                }
            } else if (networkSettings.useTorProxy && !isOrbotRunning) {
                Spacer(modifier = Modifier.height(12.dp))
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Orbot is not running. Network requests will use direct connection.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        viewModel.launchOrbot()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Launch Orbot")
                }
            } else if (networkSettings.useTorProxy && isOrbotRunning) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Connected via Tor (${networkSettings.torProxyHost}:${networkSettings.torProxyPort})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                // Tor Exit IP Badge
                torConnectionStatus?.let { status ->
                    Spacer(modifier = Modifier.height(12.dp))
                    TorExitBadge(status = status)
                }

                // Test Connection Button
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedButton(
                    onClick = { viewModel.testTorConnection() },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isTorTesting
                ) {
                    if (isTorTesting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Testing...")
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Test Connection")
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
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
private fun TorExitCountryDatabase(database: IpCountryDatabase) {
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
    Spacer(modifier = Modifier.height(4.dp))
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
        Spacer(modifier = Modifier.height(4.dp))
        Text(text = it, style = MaterialTheme.typography.bodySmall)
    }
    Spacer(modifier = Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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

@Composable
private fun TorExitBadge(status: TorConnectionStatus) {
    val backgroundColor = when {
        status.isTor -> MaterialTheme.colorScheme.primaryContainer
        status.isConnected -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.errorContainer
    }
    val contentColor = when {
        status.isTor -> MaterialTheme.colorScheme.onPrimaryContainer
        status.isConnected -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onErrorContainer
    }
    val icon = when {
        status.isTor -> Icons.Default.Shield
        status.isConnected -> Icons.Default.Warning
        else -> Icons.Default.Error
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = backgroundColor),
        shape = RoundedCornerShape(8.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = when {
                        status.isTor -> "Tor Connected"
                        status.isConnected -> "Connected (Not Tor)"
                        else -> "Connection Failed"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = contentColor
                )
            }

            if (status.exitIp != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Language,
                        contentDescription = null,
                        tint = contentColor.copy(alpha = 0.7f),
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Exit IP: ${status.exitIp}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = contentColor
                    )
                }

                if (status.country != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Public,
                            contentDescription = null,
                            tint = contentColor.copy(alpha = 0.7f),
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "${status.country} (${status.countryCode})",
                            style = MaterialTheme.typography.bodySmall,
                            color = contentColor
                        )
                    }
                }
            }

            if (status.error != null && !status.isTor) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = status.error,
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor.copy(alpha = 0.7f)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutomationBroadcastSection(viewModel: MainViewModel) {
    val broadcastSettings by viewModel.broadcastSettings.collectAsState()
    var showDetails by remember { mutableStateOf(false) }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Share,
                    contentDescription = null,
                    tint = if (broadcastSettings.enabled)
                        MaterialTheme.colorScheme.primary
                    else
                        MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Automation Broadcasts",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = if (broadcastSettings.enabled)
                            "Broadcasting to Tasker, Automate, etc."
                        else
                            "Send intents to automation apps",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = broadcastSettings.enabled,
                    onCheckedChange = { enabled ->
                        viewModel.setBroadcastEnabled(enabled)
                    }
                )
            }

            if (broadcastSettings.enabled) {
                Spacer(modifier = Modifier.height(12.dp))
                Divider()
                Spacer(modifier = Modifier.height(12.dp))

                // Expand/collapse details
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showDetails = !showDetails },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Configure broadcast events",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Icon(
                        imageVector = if (showDetails) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                }

                if (showDetails) {
                    Spacer(modifier = Modifier.height(12.dp))

                    // Event toggles
                    BroadcastToggle(
                        label = "Device Detections",
                        description = "BLE/WiFi surveillance devices",
                        checked = broadcastSettings.broadcastOnDetection,
                        onCheckedChange = { viewModel.setBroadcastOnDetection(it) }
                    )
                    BroadcastToggle(
                        label = "Cellular Anomalies",
                        description = "IMSI catcher detection",
                        checked = broadcastSettings.broadcastOnCellularAnomaly,
                        onCheckedChange = { viewModel.setBroadcastOnCellular(it) }
                    )
                    BroadcastToggle(
                        label = "Satellite Anomalies",
                        description = "NTN/satellite threats",
                        checked = broadcastSettings.broadcastOnSatelliteAnomaly,
                        onCheckedChange = { viewModel.setBroadcastOnSatellite(it) }
                    )
                    BroadcastToggle(
                        label = "WiFi Anomalies",
                        description = "Evil twins, deauth attacks",
                        checked = broadcastSettings.broadcastOnWifiAnomaly,
                        onCheckedChange = { viewModel.setBroadcastOnWifi(it) }
                    )
                    BroadcastToggle(
                        label = "RF Anomalies",
                        description = "Jammers, drones, surveillance",
                        checked = broadcastSettings.broadcastOnRfAnomaly,
                        onCheckedChange = { viewModel.setBroadcastOnRf(it) }
                    )
                    BroadcastToggle(
                        label = "Ultrasonic Beacons",
                        description = "Audio tracking beacons",
                        checked = broadcastSettings.broadcastOnUltrasonic,
                        onCheckedChange = { viewModel.setBroadcastOnUltrasonic(it) }
                    )

                    Spacer(modifier = Modifier.height(8.dp))
                    Divider()
                    Spacer(modifier = Modifier.height(8.dp))

                    // Include location toggle
                    BroadcastToggle(
                        label = "Include Location",
                        description = "Add GPS coordinates to broadcasts",
                        checked = broadcastSettings.includeLocation,
                        onCheckedChange = { viewModel.setBroadcastIncludeLocation(it) }
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    // Minimum threat level dropdown
                    Text(
                        text = "Minimum Threat Level",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(4.dp))

                    val levels = listOf("INFO", "LOW", "MEDIUM", "HIGH", "CRITICAL")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        levels.forEach { level ->
                            FilterChip(
                                selected = broadcastSettings.minThreatLevel == level,
                                onClick = { viewModel.setBroadcastMinThreatLevel(level) },
                                label = { Text(level, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // Optional single receiving app (otherwise any installed app can listen)
                    com.flockyou.ui.components.settings.BroadcastTargetPackageField(
                        currentTarget = broadcastSettings.targetPackage,
                        includeLocation = broadcastSettings.includeLocation,
                        onSave = { viewModel.broadcastSettingsRepository.setTargetPackage(it) }
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    // Intent action info
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        )
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = "Intent Actions:",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "com.flockyou.DETECTION\ncom.flockyou.CELLULAR_ANOMALY\ncom.flockyou.SATELLITE_ANOMALY\ncom.flockyou.WIFI_ANOMALY\ncom.flockyou.RF_ANOMALY\ncom.flockyou.ULTRASONIC",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BroadcastToggle(
    label: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = description,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

/**
 * Danger Zone Section - Groups all destructive settings visually
 * with warning styling and summary of active dangerous settings
 */
@Composable
fun DangerZoneSection(
    privacySettings: PrivacySettings,
    onNavigateToPrivacy: () -> Unit,
    onNavigateToNuke: () -> Unit
) {
    // Count active dangerous settings for the summary
    val activeDangerousSettings = mutableListOf<String>()
    if (privacySettings.ephemeralModeEnabled) activeDangerousSettings.add("Ephemeral Mode")
    if (privacySettings.autoPurgeOnScreenLock) activeDangerousSettings.add("Auto-Purge on Lock")

    Column(modifier = Modifier.fillMaxWidth()) {
        // Danger Zone Header with warning styling
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f)
            ),
            shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp, bottomStart = 0.dp, bottomEnd = 0.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(28.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "DANGER ZONE",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error
                    )
                    Text(
                        text = "Settings that can permanently delete your data",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        }

        // Active Dangerous Settings Summary Card (if any active)
        if (activeDangerousSettings.isNotEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.1f)
                ),
                shape = RoundedCornerShape(0.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.NotificationsActive,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Active Dangerous Settings:",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    activeDangerousSettings.forEach { setting ->
                        Row(
                            modifier = Modifier.padding(start = 26.dp, top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.FiberManualRecord,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(8.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = setting,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        }

        // Privacy & Data Settings Card
        DangerousSettingCard(
            icon = Icons.Default.PrivacyTip,
            title = "Privacy & Data",
            subtitle = "Ephemeral mode, data retention, quick wipe",
            consequenceText = "Can immediately delete all detection history",
            onClick = onNavigateToPrivacy,
            isLast = !OemFeatureFlags.NUKE_ENABLED
        )

        // Emergency Wipe Settings Card (absent when the build compiles the nuke feature out)
        if (OemFeatureFlags.NUKE_ENABLED) {
            Spacer(modifier = Modifier.height(1.dp))

            DangerousSettingCard(
                icon = Icons.Default.DeleteForever,
                title = "Emergency Wipe",
                subtitle = "Auto-nuke triggers, duress PIN, dead man's switch",
                consequenceText = "Can automatically wipe data based on triggers",
                onClick = onNavigateToNuke,
                isLast = true
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DangerousSettingCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    consequenceText: String,
    onClick: () -> Unit,
    isLast: Boolean = false
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.15f)
        ),
        shape = if (isLast) {
            RoundedCornerShape(topStart = 0.dp, topEnd = 0.dp, bottomStart = 12.dp, bottomEnd = 12.dp)
        } else {
            RoundedCornerShape(0.dp)
        }
    ) {
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
                Spacer(modifier = Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.error
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
                )
            }
            // Consequence statement
            Spacer(modifier = Modifier.height(8.dp))
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.1f)
                )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = consequenceText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}
