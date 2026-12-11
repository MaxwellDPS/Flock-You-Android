@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens.settings

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.R
import com.flockyou.config.NetworkConfig
import com.flockyou.data.LockMethod
import com.flockyou.data.ProtectionPreset
import com.flockyou.service.ScanStatistics
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsNavRow
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.settings.SettingsFooter
import com.flockyou.ui.components.settings.SettingsSearchField
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.screens.OpenSourceLicensesDialog
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val TAG = "SettingsHubScreen"

/** Licence line of the About dialog (LICENSE: GNU GPL version 3 or later). */
private const val LICENCE_LINE = "GNU GPL version 3 or later"

/**
 * Settings root (Settings.dc.html): top bar, search field, then the Protection, Alerts,
 * Privacy and security, Devices and AI and System groups with live summaries, and the
 * footer. While the query is not blank the groups are replaced by [SettingsSearchResults].
 * In Advanced mode a "Technical details" section at the bottom shows the privilege mode,
 * build and feature flags, pattern counts, scan statistics and every hub input.
 *
 * Navigation goes only through [onNavigate]; compiled-out features have no row.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsHubScreen(
    onNavigateBack: () -> Unit,
    onNavigate: (Route) -> Unit,
    viewModel: SettingsHubViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val outcome by viewModel.searchOutcome.collectAsStateWithLifecycle()
    val privilege by viewModel.privilege.collectAsStateWithLifecycle()
    // Local text state so typing never waits on a flow round trip; the ViewModel keeps the
    // query in its SavedStateHandle and debounces the search.
    var text by rememberSaveable { mutableStateOf(viewModel.query.value) }
    var showAbout by rememberSaveable { mutableStateOf(false) }
    var showLicenses by rememberSaveable { mutableStateOf(false) }

    LifecycleResumeEffect(viewModel) {
        viewModel.refreshSystemState()
        onPauseOrDispose { }
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = { FlockTopBar(title = "Settings", onBack = onNavigateBack, scrollBehavior = scrollBehavior) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            SettingsSearchField(
                query = text,
                onQueryChange = {
                    text = it
                    viewModel.onQueryChange(it)
                },
                modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.xs)
            )
            if (text.isBlank()) {
                SettingsHubList(
                    state = state,
                    onNavigate = onNavigate,
                    onAbout = { showAbout = true },
                    technicalDetails = {
                        // Collected inside the lazy item, so the scan statistics flow is read only
                        // while the advanced section is composed, and only this item recomposes.
                        val scanStats by viewModel.scanStats.collectAsStateWithLifecycle()
                        HubTechnicalDetails(
                            state = state,
                            buildInfo = viewModel.buildInfo,
                            privilege = privilege,
                            patternCounts = viewModel.builtInPatternCounts,
                            scanStats = scanStats
                        )
                    }
                )
            } else {
                SettingsSearchResults(query = text, outcome = outcome, onNavigate = onNavigate)
            }
        }
    }

    if (showAbout) {
        AboutDialog(
            buildInfo = viewModel.buildInfo,
            privilege = privilege,
            onOpenLicenses = {
                showAbout = false
                showLicenses = true
            },
            onDismiss = { showAbout = false }
        )
    }
    if (showLicenses) {
        OpenSourceLicensesDialog(onDismiss = { showLicenses = false })
    }
}

/**
 * The groups, the advanced Technical details and the footer. Every lazy item has a key and a
 * content type; rows come ready from [SettingsHubState] (nothing filtered here).
 */
@Composable
private fun SettingsHubList(
    state: SettingsHubState,
    onNavigate: (Route) -> Unit,
    onAbout: () -> Unit,
    technicalDetails: @Composable () -> Unit
) {
    val advanced = LocalAdvancedMode.current
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = FlockTheme.spacing.lg,
            end = FlockTheme.spacing.lg,
            top = FlockTheme.spacing.sm,
            bottom = FlockTheme.spacing.xl
        ),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
    ) {
        items(
            items = state.groups,
            key = { "group_${it.id}" },
            contentType = { "settings_group" }
        ) { group ->
            HubGroup(group = group, onNavigate = onNavigate, onAbout = onAbout)
        }
        if (advanced) {
            item(key = "technical_details", contentType = "technical_details") { technicalDetails() }
        }
        item(key = "footer", contentType = "footer") { SettingsFooter(text = state.footer) }
    }
}

@Composable
private fun HubGroup(
    group: SettingsHubGroup,
    onNavigate: (Route) -> Unit,
    onAbout: () -> Unit
) {
    SettingsGroup(title = group.title) {
        group.rows.forEachIndexed { index, row ->
            if (index > 0) SettingsDivider()
            SettingsNavRow(
                title = row.title,
                subtitle = row.subtitle,
                flag = row.flag,
                onClick = { row.route?.let(onNavigate) ?: onAbout() }
            )
        }
    }
}

/** Advanced mode only: privilege mode, build, feature flags, pattern counts, scan statistics, raw inputs. */
@Composable
private fun HubTechnicalDetails(
    state: SettingsHubState,
    buildInfo: HubBuildInfo,
    privilege: HubPrivilegeInfo?,
    patternCounts: List<Pair<String, Int>>,
    scanStats: ScanStatistics
) {
    TechnicalDetailsSection(visibleInSimpleMode = false) {
        KeyValueRow(label = "Privilege mode", value = privilege?.summary)
        KeyValueRow(label = "Privilege detail", value = privilege?.detail, mono = false)
        privilege?.capabilities?.forEach { (name, available) ->
            KeyValueRow(label = name, value = if (available) "yes" else "no")
        }
        KeyValueRow(label = "Version name", value = buildInfo.versionName)
        KeyValueRow(label = "Version code", value = buildInfo.versionCode.toString())
        KeyValueRow(label = "Build flavor", value = buildInfo.flavor)
        KeyValueRow(label = "Build type", value = buildInfo.buildType)
        KeyValueRow(label = "Application id", value = buildInfo.applicationId)
        KeyValueRow(
            label = "Features enabled",
            value = buildInfo.enabledFeatures.joinToString(", ").ifEmpty { "none" },
            mono = false
        )
        KeyValueRow(
            label = "Features disabled",
            value = buildInfo.disabledFeatures.joinToString(", ").ifEmpty { "none" },
            mono = false
        )
        patternCounts.forEach { (label, count) -> KeyValueRow(label = label, value = count.toString()) }
        KeyValueRow(label = "Built-in patterns (total)", value = patternCounts.sumOf { it.second }.toString())
        HubScanStatistics(scanStats)
        RawFieldsSection(fields = state.rawFields, title = "Settings hub inputs")
    }
}

/** Scan statistics of the old Settings "Scan Statistics" block (collected by the caller only while shown). */
@Composable
private fun HubScanStatistics(stats: ScanStatistics) {
    val timeFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    Text(
        text = "Scan statistics",
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .padding(top = FlockTheme.spacing.sm)
            .headingSemantics()
    )
    KeyValueRow(label = "BLE devices seen", value = stats.bleDevicesSeen.toString())
    KeyValueRow(label = "WiFi networks seen", value = stats.wifiNetworksSeen.toString())
    KeyValueRow(label = "Total BLE scans", value = stats.totalBleScans.toString())
    KeyValueRow(label = "Total WiFi scans", value = stats.totalWifiScans.toString())
    KeyValueRow(label = "Successful WiFi scans", value = stats.successfulWifiScans.toString())
    KeyValueRow(
        label = "Throttled WiFi scans",
        value = stats.throttledWifiScans.toString(),
        emphasis = if (stats.throttledWifiScans > 0) MaterialTheme.colorScheme.error else null
    )
    KeyValueRow(label = "Last BLE success", value = stats.lastBleSuccessTime?.let { timeFormat.format(Date(it)) })
    KeyValueRow(label = "Last WiFi success", value = stats.lastWifiSuccessTime?.let { timeFormat.format(Date(it)) })
    RawFieldsSection(obj = stats, title = "Scan statistics (all fields)")
}

/**
 * About: app name, version name / code, flavor, build type, privilege mode and the licence
 * line, with the open-source notices and the source code link (opens the browser only).
 */
@Composable
private fun AboutDialog(
    buildInfo: HubBuildInfo,
    privilege: HubPrivilegeInfo?,
    onOpenLicenses: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.app_title_full), modifier = Modifier.headingSemantics()) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
            ) {
                Text(
                    text = stringResource(R.string.about_app_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                KeyValueRow(label = "Version", value = buildInfo.versionName)
                KeyValueRow(label = "Version code", value = buildInfo.versionCode.toString())
                KeyValueRow(label = "Build", value = "${flavorLabel(buildInfo.flavor)} · ${buildInfo.buildType}")
                KeyValueRow(label = "Privilege mode", value = privilege?.summary)
                KeyValueRow(label = "Licence", value = LICENCE_LINE, mono = false)
                TextButton(
                    onClick = onOpenLicenses,
                    modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget)
                ) { Text("Open-source notices") }
                TextButton(
                    onClick = {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(NetworkConfig.GITHUB_REPO_URL)))
                        } catch (e: ActivityNotFoundException) {
                            Log.w(TAG, "No browser to open the source code link", e)
                        }
                    },
                    modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget)
                ) { Text("Source code on GitHub") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

// region Previews

private val previewState: SettingsHubState = buildSettingsHubState(
    SettingsHubInputs(
        preset = ProtectionPreset.BALANCED,
        sensorSummaries = listOf(
            SensorSummary("ble", true, 20, 24),
            SensorSummary("wifi", true, 18, 20),
            SensorSummary("cellular", true, 9, 9),
            SensorSummary("gnss", false, 0, 8)
        ),
        builtInRuleCount = 312,
        customRuleCount = 2,
        appLockEnabled = true,
        lockMethod = LockMethod.PIN_OR_BIOMETRIC,
        nukeEnabled = true,
        retention = com.flockyou.data.RetentionPeriod.SEVEN_DAYS,
        batteryUnrestricted = true,
        startOnBoot = true,
        sensorsRunning = 6,
        sensorsPaused = 1,
        sensorsTotal = 7,
        versionName = "0.1.0",
        flavor = "oem"
    ),
    routeEnabled = { true }
)

@Composable
private fun HubPreviewContent(advanced: Boolean) {
    ProvideAdvancedMode(advancedMode = advanced) {
        Scaffold(topBar = { FlockTopBar(title = "Settings", onBack = {}) }) { padding ->
            Column(Modifier.padding(padding)) {
                SettingsSearchField(
                    query = "",
                    onQueryChange = {},
                    modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.xs)
                )
                SettingsHubList(
                    state = previewState,
                    onNavigate = {},
                    onAbout = {},
                    technicalDetails = {
                        TechnicalDetailsSection(visibleInSimpleMode = false) {
                            KeyValueRow(label = "Privilege mode", value = "OEM")
                            RawFieldsSection(fields = previewState.rawFields, title = "Settings hub inputs")
                        }
                    }
                )
            }
        }
    }
}

@Preview(name = "Settings hub - simple, dark", heightDp = 1400)
@Composable
private fun SettingsHubSimpleDarkPreview() {
    FlockYouTheme { HubPreviewContent(advanced = false) }
}

@Preview(name = "Settings hub - advanced, light", heightDp = 1800)
@Composable
private fun SettingsHubAdvancedLightPreview() {
    FlockYouTheme(darkTheme = false) { HubPreviewContent(advanced = true) }
}

@Preview(name = "Settings hub - font scale 1.5", fontScale = 1.5f, heightDp = 1400)
@Composable
private fun SettingsHubLargeFontPreview() {
    FlockYouTheme { HubPreviewContent(advanced = false) }
}

// endregion
