@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens.settings

import androidx.compose.ui.semantics.semantics
import com.flockyou.ui.components.headingSemantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhonelinkLock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.BroadcastSettings
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.rawFieldsOf
import com.flockyou.ui.screens.AutomationBroadcastSection
import com.flockyou.ui.screens.SettingsViewModel
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/**
 * Alerts > Automation: intent broadcasts for Tasker / Automate.
 *
 * The switches, minimum level and receiving app are the existing [AutomationBroadcastSection]
 * (which already lists every stored [BroadcastSettings] field in advanced mode). This page adds
 * an explainer and, in advanced mode, a "Technical details" section with the intent actions and
 * extras the broadcasts carry.
 */
@Composable
fun AutomationSettingsScreen(onNavigateBack: () -> Unit) {
    val viewModel = hiltViewModel<SettingsViewModel>()
    val advanced = LocalAdvancedMode.current
    // The technical details need the settings; the section above collects them on its own.
    val broadcastSettings: BroadcastSettings? = if (advanced) {
        viewModel.broadcastSettings.collectAsStateWithLifecycle().value
    } else {
        null
    }

    Scaffold(
        topBar = { FlockTopBar(title = "Automation", onBack = onNavigateBack) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
        ) {
            item(key = "explainer", contentType = "explainer") { AutomationExplainer() }
            item(key = "broadcasts", contentType = "group") {
                AutomationBroadcastSection(viewModel = viewModel)
            }
            if (broadcastSettings != null) {
                item(key = "technical", contentType = "technical") {
                    AutomationTechnicalDetails(broadcastSettings)
                }
            }
        }
    }
}

/** Intent actions, in the order of the switches on the page. */
internal val AUTOMATION_ACTIONS: List<Pair<String, String>> = listOf(
    BroadcastSettings.ACTION_DETECTION to "Device detections",
    BroadcastSettings.ACTION_CELLULAR_ANOMALY to "Cellular anomalies",
    BroadcastSettings.ACTION_SATELLITE_ANOMALY to "Satellite anomalies",
    BroadcastSettings.ACTION_WIFI_ANOMALY to "Wi-Fi anomalies",
    BroadcastSettings.ACTION_RF_ANOMALY to "RF anomalies",
    BroadcastSettings.ACTION_ULTRASONIC to "Ultrasonic beacons",
    BroadcastSettings.ACTION_GNSS_ANOMALY to "GPS anomalies"
) + if (OemFeatureFlags.SHANNON_DIAG_ENABLED) {
    listOf(BroadcastSettings.ACTION_SHANNON_SDM_ANOMALY to "Modem diagnostics (cellular switch)")
} else {
    emptyList()
}

/** Every extra key a broadcast may carry. */
internal val AUTOMATION_EXTRAS: List<String> = listOf(
    BroadcastSettings.EXTRA_DETECTION_ID,
    BroadcastSettings.EXTRA_DEVICE_TYPE,
    BroadcastSettings.EXTRA_DEVICE_NAME,
    BroadcastSettings.EXTRA_MAC_ADDRESS,
    BroadcastSettings.EXTRA_SSID,
    BroadcastSettings.EXTRA_THREAT_LEVEL,
    BroadcastSettings.EXTRA_THREAT_SCORE,
    BroadcastSettings.EXTRA_PROTOCOL,
    BroadcastSettings.EXTRA_DETECTION_METHOD,
    BroadcastSettings.EXTRA_SIGNAL_STRENGTH,
    BroadcastSettings.EXTRA_RSSI,
    BroadcastSettings.EXTRA_LATITUDE,
    BroadcastSettings.EXTRA_LONGITUDE,
    BroadcastSettings.EXTRA_TIMESTAMP,
    BroadcastSettings.EXTRA_MANUFACTURER,
    BroadcastSettings.EXTRA_ANOMALY_TYPE,
    BroadcastSettings.EXTRA_ANOMALY_DESCRIPTION
)

// Built once, not in composition.
private val AUTOMATION_ACTION_FIELDS =
    rawFieldsOf(*AUTOMATION_ACTIONS.map { (action, label) -> label to action }.toTypedArray())
private val AUTOMATION_EXTRA_FIELDS =
    rawFieldsOf(*AUTOMATION_EXTRAS.mapIndexed { i, key -> "extra[$i]" to key }.toTypedArray())

@Composable
private fun AutomationExplainer() {
    SettingsGroup {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(FlockTheme.spacing.lg),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = Icons.Filled.PhonelinkLock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(end = FlockTheme.spacing.md)
            )
            Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)) {
                Text(
                    text = "Let automation apps react to detections",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.headingSemantics()
                )
                Text(
                    text = "Flock You can send an Android broadcast intent when it finds something, " +
                        "so apps like Tasker or Automate can run a task. Broadcasts never leave this " +
                        "phone. Set a receiving app below to deliver them to that app only; without " +
                        "one, any installed app can listen.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                AUTOMATION_ACTIONS.forEach { (action, label) ->
                    Column(
                        modifier = Modifier
                            .padding(top = FlockTheme.spacing.xxs)
                            .semantics(mergeDescendants = true) {}
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = action,
                            style = FlockTheme.typography.dataSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AutomationTechnicalDetails(settings: BroadcastSettings) {
    TechnicalDetailsSection(visibleInSimpleMode = false) { _ ->
        KeyValueRow(label = "targetPackage", value = settings.targetPackage.ifBlank { null })
        KeyValueRow(
            label = "Delivery",
            value = settings.targetPackageOrNull?.let { "explicit ($it)" } ?: "implicit (any installed app)"
        )
        RawFieldsSection(
            fields = AUTOMATION_ACTION_FIELDS,
            title = "Intent actions"
        )
        RawFieldsSection(
            fields = AUTOMATION_EXTRA_FIELDS,
            title = "Intent extras"
        )
    }
}

// region Previews

@Preview(name = "Automation explainer")
@Composable
private fun AutomationExplainerPreview() {
    FlockYouTheme { AutomationExplainer() }
}

@Preview(name = "Automation technical details - advanced")
@Composable
private fun AutomationTechnicalDetailsPreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = true) {
            AutomationTechnicalDetails(BroadcastSettings(enabled = true, targetPackage = "net.dinglisch.android.taskerm"))
        }
    }
}

// endregion
