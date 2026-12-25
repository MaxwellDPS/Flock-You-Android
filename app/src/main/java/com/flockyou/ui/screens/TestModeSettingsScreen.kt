@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import com.flockyou.ui.components.headingSemantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.testmode.TestModeConfig
import com.flockyou.testmode.TestModeStatus
import com.flockyou.testmode.TestScenario
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SliderRow
import com.flockyou.ui.components.SwitchRow
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import kotlinx.coroutines.delay

private const val CONTENT_TYPE_GROUP = "group"
private const val CONTENT_TYPE_BANNER = "banner"
private const val CONTENT_TYPE_HEADER = "header"
private const val CONTENT_TYPE_SCENARIO = "scenario"

/** Data emission interval bounds, in seconds (the slider has one stop per second). */
private val EMISSION_INTERVAL_SECONDS = 1..10

/**
 * Test mode: enable simulated detections, run scenarios, record / replay scan captures.
 *
 * Every manifest-13 row is shown in both modes (the page is a developer page): enable switch, active banner,
 * running scenario (name, detections, duration), scenario cards (name, description, protocols, threat,
 * running), data emission interval (saved on release), simulate signal variation, show banner, and the
 * capture / replay section. Advanced mode adds a Technical details section with every config and status field.
 */
@Composable
fun TestModeSettingsScreen(
    viewModel: TestModeSettingsViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit
) {
    val config by viewModel.config.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val scenarios = viewModel.scenarios

    Scaffold(
        topBar = {
            FlockTopBar(
                title = "Test mode",
                onBack = onNavigateBack,
                actions = {
                    if (config.enabled) {
                        IconButton(onClick = { viewModel.disableTestMode() }) {
                            Icon(
                                Icons.Filled.Stop,
                                contentDescription = "Stop test mode",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
        ) {
            item(key = "toggle", contentType = CONTENT_TYPE_GROUP) {
                SettingsGroup {
                    SwitchRow(
                        title = "Enable test mode",
                        subtitle = "Simulate surveillance devices for testing",
                        icon = Icons.Filled.Science,
                        checked = config.enabled,
                        onCheckedChange = { enabled ->
                            if (enabled) viewModel.enableTestMode() else viewModel.disableTestMode()
                        }
                    )
                }
            }

            if (config.enabled) {
                item(key = "banner", contentType = CONTENT_TYPE_BANNER) { TestModeActiveBanner() }
            }

            if (status.isActive && status.activeScenarioId != null) {
                item(key = "status", contentType = CONTENT_TYPE_BANNER) {
                    TestModeStatusCard(status = status, onStop = { viewModel.stopScenario() })
                }
            }

            item(key = "scenarios_header", contentType = CONTENT_TYPE_HEADER) {
                SectionHeader(title = "Test scenarios")
            }

            items(
                items = scenarios,
                key = { scenario -> "scenario_${scenario.id}" },
                contentType = { CONTENT_TYPE_SCENARIO }
            ) { scenario ->
                ScenarioCard(
                    scenario = scenario,
                    isActive = status.activeScenarioId == scenario.id,
                    isEnabled = config.enabled,
                    onClick = { viewModel.startScenario(scenario.id) }
                )
            }

            // Replay capture: a recorded scan session as a test source, next to the scenarios
            item(key = "capture", contentType = CONTENT_TYPE_GROUP) { ScanCaptureSection() }

            item(key = "simulation", contentType = CONTENT_TYPE_GROUP) {
                TestModeSimulationSettings(config = config, onConfigChange = { viewModel.updateConfig(it) })
            }

            item(key = "technical", contentType = CONTENT_TYPE_GROUP) {
                TechnicalDetailsSection(visibleInSimpleMode = false) {
                    RawFieldsSection(obj = config, title = "Test mode configuration")
                    RawFieldsSection(obj = status, title = "Test mode status")
                }
            }
        }
    }
}

/** "Test mode active" banner; also shown on the Developer page, and on Home unless its switch is off. */
@Composable
internal fun TestModeActiveBanner(modifier: Modifier = Modifier) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(FlockTheme.spacing.lg),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Filled.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(FlockTheme.sizes.iconMd)
            )
            Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
            Text(
                "Test mode active: detections are simulated",
                color = MaterialTheme.colorScheme.onErrorContainer,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScenarioCard(
    scenario: TestScenario,
    isActive: Boolean,
    isEnabled: Boolean,
    onClick: () -> Unit
) {
    // One node: name, description, protocols, threat level and "Running"; the action says what a tap does.
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                if (isActive) stateDescription = "Running"
                if (isEnabled) {
                    onClick(label = "start scenario") {
                        onClick.invoke()
                        true
                    }
                }
            },
        onClick = onClick,
        enabled = isEnabled,
        shape = FlockTheme.shapes.md,
        colors = if (isActive) {
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
        } else {
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(FlockTheme.spacing.lg),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(scenario.name, style = MaterialTheme.typography.titleSmall)
                    if (isActive) {
                        Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                        Icon(
                            Icons.Filled.PlayArrow,
                            contentDescription = "Running",
                            modifier = Modifier.size(FlockTheme.sizes.iconSm),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Text(
                    scenario.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    scenario.protocols.joinToString(", ") { it.name },
                    style = FlockTheme.typography.dataSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
            ThreatBadge(threatLevel = scenario.threatLevel, compact = true)
        }
    }
}

@Composable
private fun TestModeSimulationSettings(
    config: TestModeConfig,
    onConfigChange: (TestModeConfig) -> Unit
) {
    val seconds = (config.dataEmissionIntervalMs / 1000L).toInt()
        .coerceIn(EMISSION_INTERVAL_SECONDS.first, EMISSION_INTERVAL_SECONDS.last)
    SettingsGroup(title = "Simulation settings") {
        // Local thumb state inside SliderRow; the config is written once when the drag ends.
        SliderRow(
            title = "Data emission interval",
            subtitle = "How often simulated scan data is emitted",
            value = seconds,
            onValueChangeFinished = { onConfigChange(config.copy(dataEmissionIntervalMs = it * 1000L)) },
            valueRange = EMISSION_INTERVAL_SECONDS,
            valueLabel = { if (it == 1) "1 second" else "$it seconds" }
        )
        SettingsDivider()
        SwitchRow(
            title = "Simulate signal variation",
            subtitle = "Add realistic RSSI fluctuations",
            checked = config.simulateSignalVariation,
            onCheckedChange = { onConfigChange(config.copy(simulateSignalVariation = it)) }
        )
        SettingsDivider()
        SwitchRow(
            title = "Show test mode banner",
            subtitle = "Say on Home that detections are simulated",
            checked = config.showTestModeBanner,
            onCheckedChange = { onConfigChange(config.copy(showTestModeBanner = it)) }
        )
    }
}

@Composable
private fun TestModeStatusCard(
    status: TestModeStatus,
    onStop: () -> Unit
) {
    // Ticks once a second only while this card is composed (a scenario is running).
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(status.startTime) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    val durationSeconds = status.startTime?.let { ((now - it) / 1000).coerceAtLeast(0) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
    ) {
        Column(modifier = Modifier.padding(FlockTheme.spacing.lg)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Active scenario",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.headingSemantics()
                )
                TextButton(
                    onClick = onStop,
                    modifier = Modifier.semantics { contentDescription = "Stop scenario" }
                ) { Text("Stop") }
            }
            Text(status.activeScenarioName ?: "Unknown", style = MaterialTheme.typography.bodyMedium)
            KeyValueRow(label = "Detections", value = status.detectionCount.toString(), copyable = false)
            KeyValueRow(
                label = "Duration",
                value = durationSeconds?.let { "${it}s" },
                copyable = false
            )
            status.lastError?.let { error ->
                Text(
                    "Last error: $error",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

// region Previews

@Preview(name = "Test mode - banner and status")
@Composable
private fun TestModeCardsPreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = false) {
            Column(
                modifier = Modifier.padding(FlockTheme.spacing.lg),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
            ) {
                TestModeActiveBanner()
                TestModeStatusCard(
                    status = TestModeStatus(
                        isActive = true,
                        activeScenarioId = "tracker_following",
                        activeScenarioName = "Tracker Following",
                        startTime = System.currentTimeMillis() - 42_000L,
                        detectionCount = 3
                    ),
                    onStop = {}
                )
                ScenarioCard(TestScenario.TrackerFollowing, isActive = true, isEnabled = true, onClick = {})
                TestModeSimulationSettings(config = TestModeConfig(enabled = true), onConfigChange = {})
            }
        }
    }
}

// endregion
