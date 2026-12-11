package com.flockyou.ui.screens.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.R
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.ScanSettings
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.detection.handler.LearnedSignature
import com.flockyou.detection.handler.LearnedSignatureStore
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.service.ScanConfig
import com.flockyou.service.ScanStatistics
import com.flockyou.ui.components.ExpandableSection
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.excludingKeys
import com.flockyou.ui.components.flattenRawFields
import com.flockyou.ui.screens.MainViewModel
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// region Detection breakdown (the part of the debug export no screen showed)

/** Counts of the detections by type / protocol / method / level, and their time span (manifest 13). */
@Immutable
data class DetectionBreakdown(
    val total: Int,
    val byDeviceType: List<Pair<String, Int>>,
    val byProtocol: List<Pair<String, Int>>,
    val byMethod: List<Pair<String, Int>>,
    /** Most severe first (ordered by `ThreatLevel.severity`). */
    val byThreatLevel: List<Pair<String, Int>>,
    val oldestTimestamp: Long?,
    val newestTimestamp: Long?,
    val spanMinutes: Long?,
    /** Detections per minute over the span; null when the span is under a minute. */
    val ratePerMinute: Double?
)

/** Pure; the same grouping as the debug export (`MainViewModelDebug.kt`). Run it off the main thread. */
internal fun computeDetectionBreakdown(detections: List<Detection>): DetectionBreakdown {
    fun <K> countBy(key: (Detection) -> K): List<Pair<String, Int>> =
        detections.groupingBy(key).eachCount().entries
            .sortedByDescending { it.value }
            .map { it.key.toString() to it.value }

    val byLevel = detections.groupingBy { it.threatLevel }.eachCount().entries
        .sortedByDescending { it.key.severity }
        .map { it.key.name to it.value }
    val oldest = detections.minOfOrNull { it.timestamp }
    val newest = detections.maxOfOrNull { it.timestamp }
    val span = if (oldest != null && newest != null) (newest - oldest) / 60_000L else null
    return DetectionBreakdown(
        total = detections.size,
        byDeviceType = countBy { it.deviceType },
        byProtocol = countBy { it.protocol },
        byMethod = countBy { it.detectionMethod },
        byThreatLevel = byLevel,
        oldestTimestamp = oldest,
        newestTimestamp = newest,
        spanMinutes = span,
        ratePerMinute = if (span != null && span > 0) detections.size.toDouble() / span else null
    )
}

/**
 * Breakdown of [MainViewModel.uiState]'s detections, rebuilt on [Dispatchers.Default] only when the list
 * instance changes (never in composition).
 */
internal fun detectionBreakdownFlow(mainViewModel: MainViewModel): Flow<DetectionBreakdown> =
    mainViewModel.uiState
        .map { it.detections }
        .distinctUntilChanged { old, new -> old === new }
        .map { computeDetectionBreakdown(it) }
        .flowOn(Dispatchers.Default)

// endregion

// region Learned signatures

/** One learned signature plus any field that has no bespoke row (never dropped). */
@Immutable
data class LearnedSignatureRow(
    val signature: LearnedSignature,
    val extraFields: List<RawField>
)

private val LEARNED_SIGNATURE_KNOWN_KEYS = setOf(
    "id", "name", "protocol", "macPrefix", "serviceUuids", "manufacturerIds", "ssid",
    "learnedAt", "notes", "macIsRandomized"
)

/**
 * The learned signatures persisted by the scanning process (`LearnedSignatureStore`, a multi-process
 * DataStore), newest first. Read on [Dispatchers.IO]; an unreadable store yields an empty list.
 */
internal suspend fun loadLearnedSignatureRows(context: Context): List<LearnedSignatureRow> =
    withContext(Dispatchers.IO) {
        val loaded = try {
            LearnedSignatureStore(context.applicationContext).load()
        } catch (e: Exception) {
            emptyList()
        }
        loaded.sortedByDescending { it.learnedAt }.map { signature ->
            LearnedSignatureRow(
                signature = signature,
                extraFields = flattenRawFields(signature).excludingKeys(LEARNED_SIGNATURE_KNOWN_KEYS)
            )
        }
    }

/**
 * Header of the learned-signatures list.
 *
 * [learningModeEnabled] is the scanning service's learning-mode switch
 * (`ScanningServiceState.learningModeEnabled`, which lives in the `:scanning` process). Pass the IPC-backed
 * flow (e.g. `ScanningServiceConnection` / `SettingsViewModel.learningModeEnabled`); it is collected here, so
 * only while this header is composed. `null` (no flow, or no status received yet) renders
 * "Not reported by the scanning service".
 */
@Composable
internal fun LearnedSignaturesHeader(
    count: Int?,
    onReload: () -> Unit,
    learningModeEnabled: Flow<Boolean?>? = null
) {
    val learningMode: Boolean? = if (learningModeEnabled != null) {
        val state by learningModeEnabled.collectAsStateWithLifecycle(initialValue = null)
        state
    } else {
        null
    }
    LearnedSignaturesHeaderContent(count = count, onReload = onReload, learningMode = learningMode)
}

@Composable
private fun LearnedSignaturesHeaderContent(count: Int?, onReload: () -> Unit, learningMode: Boolean?) {
    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)) {
        SectionHeader(
            title = if (count == null) "Learned signatures" else "Learned signatures ($count)",
            action = {
                TextButton(
                    onClick = onReload,
                    modifier = Modifier.semantics { contentDescription = "Reload learned signatures" }
                ) { Text("Reload") }
            }
        )
        KeyValueRow(
            label = "Learning mode",
            value = when (learningMode) {
                true -> "On"
                false -> "Off"
                null -> "Not reported by the scanning service"
            },
            mono = false,
            copyable = false
        )
        Text(
            text = when (count) {
                null -> "Loading the saved signatures…"
                0 -> "No learned signatures are saved."
                else -> "Saved by the scanning service. Each one is matched against every scan."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun LearnedSignatureCard(row: LearnedSignatureRow, modifier: Modifier = Modifier) {
    val signature = row.signature
    val dateFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.sm)) {
            Text(
                text = signature.name ?: "Unnamed device",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() }
            )
            KeyValueRow(label = "id", value = signature.id)
            KeyValueRow(label = "name", value = signature.name)
            KeyValueRow(label = "protocol", value = signature.protocol.name)
            KeyValueRow(label = "macPrefix", value = signature.macPrefix)
            KeyValueRow(label = "macIsRandomized", value = signature.macIsRandomized.toString())
            KeyValueRow(label = "ssid", value = signature.ssid)
            KeyValueRow(
                label = "serviceUuids",
                value = signature.serviceUuids.joinToString("\n").ifEmpty { "[]" }
            )
            KeyValueRow(
                label = "manufacturerIds",
                value = signature.manufacturerIds.joinToString(", ") { "0x%04X (%d)".format(Locale.US, it, it) }
                    .ifEmpty { "[]" }
            )
            KeyValueRow(
                label = "learnedAt",
                value = if (signature.learnedAt > 0) {
                    "${dateFormat.format(Date(signature.learnedAt))} (${signature.learnedAt})"
                } else {
                    signature.learnedAt.toString()
                }
            )
            KeyValueRow(label = "notes", value = signature.notes, mono = false)
            if (row.extraFields.isNotEmpty()) {
                RawFieldsSection(fields = row.extraFields, title = "Other fields")
            }
        }
    }
}

// endregion

// region Technical details

/** Facts about the build and device; the debug export header (manifest 13). */
@Immutable
data class DeveloperBuildInfo(
    val appVersion: String,
    val device: String,
    val android: String,
    val apiLevel: Int
) {
    companion object {
        fun current(appVersion: String) = DeveloperBuildInfo(
            appVersion = appVersion,
            device = "${Build.MANUFACTURER} ${Build.MODEL}",
            android = Build.VERSION.RELEASE ?: "unknown",
            apiLevel = Build.VERSION.SDK_INT
        )
    }
}

/** Every OEM feature flag with its state, in the order of [OemFeatureFlags.toDebugString]. */
internal fun oemFeatureFlagRows(): List<Pair<String, Boolean>> = listOf(
    "Flipper Zero" to OemFeatureFlags.FLIPPER_ZERO_ENABLED,
    "Ultrasonic detection" to OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED,
    "Android Auto" to OemFeatureFlags.ANDROID_AUTO_ENABLED,
    "Nuke" to OemFeatureFlags.NUKE_ENABLED,
    "AI" to OemFeatureFlags.AI_ENABLED,
    "Tor" to OemFeatureFlags.TOR_ENABLED,
    "Map" to OemFeatureFlags.MAP_ENABLED,
    "Shannon diagnostics" to OemFeatureFlags.SHANNON_DIAG_ENABLED,
    "Wi-Fi monitor mode" to OemFeatureFlags.WIFI_MONITOR_ENABLED,
    "ESP32 USB sniffer" to OemFeatureFlags.ESP32_SNIFFER_ENABLED,
    "Direct boot capture" to OemFeatureFlags.DIRECT_BOOT_SCAN_ENABLED
)

/**
 * The advanced-only "Technical details" section of the Developer page: an [ExpandableSection] whose
 * [content] is composed only while it is expanded, so the flows the caller collects in [content]
 * (scan settings, scan statistics, live scan configuration, detection breakdown) are collected only then.
 * The caller collects them and passes plain values to [DeveloperTechnicalContent]; no ViewModel or
 * StateFlow is passed down here.
 */
@Composable
internal fun DeveloperTechnicalDetails(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    ExpandableSection(
        title = "Technical details",
        expanded = expanded,
        onExpandedChange = onExpandedChange,
        modifier = modifier,
        subtitle = "Build, privilege mode, feature flags, scan configuration, detection counts",
        icon = Icons.Filled.Code
    ) {
        content()
    }
}

/** Stateless body of [DeveloperTechnicalDetails]. */
@Composable
internal fun DeveloperTechnicalContent(
    buildInfo: DeveloperBuildInfo,
    advancedMode: Boolean,
    privilegeMode: PrivilegeMode,
    scanSettings: ScanSettings,
    scanStats: ScanStatistics,
    breakdown: DetectionBreakdown?,
    liveScanConfig: ScanConfig? = null
) {
    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)) {
        SubHeading("Build and device")
        KeyValueRow(label = "App version", value = buildInfo.appVersion)
        KeyValueRow(label = "Device", value = buildInfo.device)
        KeyValueRow(label = "Android", value = "${buildInfo.android} (API ${buildInfo.apiLevel})")
        KeyValueRow(label = "Advanced mode", value = advancedMode.toString())

        SubHeading("Privilege mode")
        KeyValueRow(label = "Mode", value = privilegeModeName(privilegeMode))
        KeyValueRow(label = "Details", value = privilegeMode.toString())
        RawFieldsSection(obj = privilegeMode, title = "Privilege mode fields")

        SubHeading("OEM feature flags")
        oemFeatureFlagRows().forEach { (name, enabled) ->
            KeyValueRow(label = name, value = if (enabled) "Enabled" else "Disabled", copyable = false)
        }

        SubHeading("Scan configuration")
        if (liveScanConfig != null) {
            // Every ScanConfig field (bleCooldown, aggressiveBleMode, enableCellular...), as the
            // scanning service is using it right now.
            RawFieldsSection(obj = liveScanConfig, title = "Scan configuration (live)")
        } else {
            Text(
                text = "The scanning service has not reported its live configuration yet (it is sent " +
                    "while the service is running). The saved settings it starts from are below.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        RawFieldsSection(obj = scanSettings, title = "Scan configuration (saved)")
        RawFieldsSection(obj = scanStats, title = "Scan statistics")

        SubHeading("Detection breakdown")
        DetectionBreakdownRows(breakdown)
    }
}

@Composable
private fun DetectionBreakdownRows(breakdown: DetectionBreakdown?) {
    if (breakdown == null) {
        Text(
            "Counting detections…",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }
    val dateFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }
    KeyValueRow(label = "Total", value = breakdown.total.toString())
    if (breakdown.total == 0) return
    BreakdownGroup("By device type", breakdown.byDeviceType)
    BreakdownGroup("By protocol", breakdown.byProtocol)
    BreakdownGroup("By detection method", breakdown.byMethod)
    BreakdownGroup("By threat level", breakdown.byThreatLevel)
    KeyValueRow(label = "Oldest", value = breakdown.oldestTimestamp?.let { dateFormat.format(Date(it)) })
    KeyValueRow(label = "Newest", value = breakdown.newestTimestamp?.let { dateFormat.format(Date(it)) })
    KeyValueRow(label = "Span", value = breakdown.spanMinutes?.let { "$it minutes" })
    KeyValueRow(
        label = "Rate",
        value = breakdown.ratePerMinute?.let { String.format(Locale.US, "%.1f detections/min", it) }
    )
}

@Composable
private fun BreakdownGroup(title: String, counts: List<Pair<String, Int>>) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(top = FlockTheme.spacing.sm)
            .semantics { heading() }
    )
    counts.forEach { (key, count) -> KeyValueRow(label = key, value = count.toString()) }
}

@Composable
private fun SubHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(top = FlockTheme.spacing.md)
            .semantics { heading() }
    )
}

private fun privilegeModeName(mode: PrivilegeMode): String = when (mode) {
    is PrivilegeMode.Sideload -> "Sideload"
    is PrivilegeMode.System -> "System"
    is PrivilegeMode.OEM -> "OEM"
}

// endregion

// region Debug export

/** Shares [text] (the full debug export) as plain text; false when no app can receive it. */
internal fun shareDebugExportText(context: Context, text: String): Boolean {
    val shareIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.debug_export_subject))
        putExtra(Intent.EXTRA_TEXT, text)
    }
    return try {
        context.startActivity(Intent.createChooser(shareIntent, "Export debug info"))
        true
    } catch (e: ActivityNotFoundException) {
        false
    }
}

// endregion

// region Previews

private val previewBreakdown = DetectionBreakdown(
    total = 12,
    byDeviceType = listOf("AIRTAG" to 7, "FLOCK_SAFETY_CAMERA" to 5),
    byProtocol = listOf(DetectionProtocol.BLUETOOTH_LE.name to 7, DetectionProtocol.WIFI.name to 5),
    byMethod = listOf("BLE_SERVICE_UUID" to 7, "SSID_PATTERN" to 5),
    byThreatLevel = listOf("HIGH" to 7, "MEDIUM" to 5),
    oldestTimestamp = 1_733_000_000_000L,
    newestTimestamp = 1_733_003_600_000L,
    spanMinutes = 60,
    ratePerMinute = 0.2
)

@Preview(name = "Developer technical details", heightDp = 1600)
@Composable
private fun DeveloperTechnicalContentPreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = true) {
            Column(modifier = Modifier.padding(FlockTheme.spacing.lg)) {
                DeveloperTechnicalContent(
                    buildInfo = DeveloperBuildInfo("1.2.3 (45)", "Google Pixel 9 Pro", "15", 35),
                    advancedMode = true,
                    privilegeMode = PrivilegeMode.Sideload,
                    scanSettings = ScanSettings(),
                    scanStats = ScanStatistics(totalBleScans = 120, bleDevicesSeen = 34),
                    breakdown = previewBreakdown,
                    liveScanConfig = ScanConfig()
                )
            }
        }
    }
}

@Preview(name = "Learned signature")
@Composable
private fun LearnedSignatureCardPreview() {
    FlockYouTheme(darkTheme = false) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
        ) {
            LearnedSignaturesHeader(count = 1, onReload = {}, learningModeEnabled = flowOf(false))
            LearnedSignatureCard(
                LearnedSignatureRow(
                    signature = LearnedSignature(
                        id = "AA:BB:CC:DD:EE:FF",
                        name = "Tile",
                        protocol = DetectionProtocol.BLUETOOTH_LE,
                        macPrefix = "AA:BB:CC",
                        serviceUuids = listOf("0000feed-0000-1000-8000-00805f9b34fb"),
                        manufacturerIds = listOf(0x067C),
                        learnedAt = 1_733_000_000_000L
                    ),
                    extraFields = emptyList()
                )
            )
        }
    }
}

// endregion
