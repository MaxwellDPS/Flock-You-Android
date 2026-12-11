package com.flockyou.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.navigation.compose.hiltViewModel
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.scanner.probes.ACTIVE_CONFIRM_NOT_ACKNOWLEDGED_MEANING
import com.flockyou.scanner.probes.ActiveConfirmOutcome
import com.flockyou.scanner.probes.ProbeCatalog
import com.flockyou.ui.screens.ActiveConfirmUiState
import com.flockyou.ui.screens.ActiveConfirmViewModel
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import com.flockyou.ui.theme.tintedContainer

/**
 * WiFi presence check ("active confirm") UI: the banner and the action. New screens wire
 * these two entry points; search for "active-confirm wiring".
 *
 * Neither composable decides anything: both show what the scanning service reported
 * (`ActiveConfirmControlRepository.status`), and the action only writes a request.
 */

const val ACTIVE_CONFIRM_ACTION_LABEL = "Check if this device is present (sends one WiFi frame)"

/**
 * Banner for the top of a screen that offers the presence check. Shows itself for exactly
 * as long as the scanning service reports its gate open, and draws nothing otherwise, so it
 * can be placed unconditionally.
 */
@Composable
fun ActiveProbeBanner(modifier: Modifier = Modifier) {
    // Builds without monitor mode never create the view model or open its store
    if (!OemFeatureFlags.WIFI_MONITOR_ENABLED) return
    val viewModel: ActiveConfirmViewModel = hiltViewModel()
    val visible by viewModel.bannerVisible.collectAsStateWithLifecycle()
    ActiveProbeBanner(visible = visible, modifier = modifier)
}

/** Stateless form of the banner, for previews and for a screen that already holds the state. */
@Composable
fun ActiveProbeBanner(visible: Boolean, modifier: Modifier = Modifier) {
    if (!visible) return
    Surface(
        // One merged node, so the banner is announced once as a whole (not title and body separately)
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        color = FlockTheme.colors.statusWarning.tintedContainer(strong = true),
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = FlockTheme.shapes.md
    ) {
        Row(
            modifier = Modifier.padding(FlockTheme.spacing.md),
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = null,
                modifier = Modifier.size(FlockTheme.sizes.iconMd)
            )
            Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)) {
                Text("Active confirm is on", style = MaterialTheme.typography.titleSmall)
                Text(
                    "This phone can send a WiFi frame to another device when you ask it to. " +
                        "Nothing is sent by itself. Switch active probes off when you are done.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

/**
 * The action for one detection: banner, button, confirmation and result. Draws nothing
 * unless [detection] is a WiFi detection and the service says the feature could be used,
 * so it can be placed unconditionally in a detection detail.
 */
@Composable
fun ActiveConfirmSection(detection: Detection, modifier: Modifier = Modifier) {
    if (!OemFeatureFlags.WIFI_MONITOR_ENABLED) return
    if (detection.protocol != DetectionProtocol.WIFI) return
    val viewModel: ActiveConfirmViewModel = hiltViewModel()
    val snapshot by viewModel.snapshot.collectAsStateWithLifecycle()
    val state = snapshot.stateFor(detection.id)
    ActiveConfirmSection(
        state = state,
        onCheck = { viewModel.check(detection.id) },
        onDismissResult = { viewModel.dismissResult(detection.id) },
        modifier = modifier
    )
}

/** Stateless form of the action. [onCheck] must only ever be the user's confirmed tap. */
@Composable
fun ActiveConfirmSection(
    state: ActiveConfirmUiState,
    onCheck: () -> Unit,
    onDismissResult: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (state is ActiveConfirmUiState.Hidden) return
    var confirming by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.xs),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        // The gate is open in every state but Unavailable
        ActiveProbeBanner(visible = state !is ActiveConfirmUiState.Unavailable)

        when (state) {
            is ActiveConfirmUiState.Ready -> OutlinedButton(
                onClick = { confirming = true },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Sensors, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
                Text(ACTIVE_CONFIRM_ACTION_LABEL, modifier = Modifier.padding(start = FlockTheme.spacing.sm))
            }
            is ActiveConfirmUiState.Unavailable -> {
                OutlinedButton(onClick = {}, enabled = false, modifier = Modifier.fillMaxWidth()) {
                    Text(ACTIVE_CONFIRM_ACTION_LABEL)
                }
                Text(
                    "Not available: ${state.reason}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            is ActiveConfirmUiState.Checking -> Row(
                modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(modifier = Modifier.size(FlockTheme.sizes.iconMd))
                Text("Sending one WiFi frame and waiting for the answer", style = MaterialTheme.typography.bodyMedium)
            }
            is ActiveConfirmUiState.Result -> Column(
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    when (state.outcome) {
                        ActiveConfirmOutcome.ACKNOWLEDGED -> StatusChip("Acknowledged", StatusTone.ACTIVE)
                        ActiveConfirmOutcome.NOT_ACKNOWLEDGED -> StatusChip("Not acknowledged", StatusTone.INACTIVE)
                        ActiveConfirmOutcome.COULD_NOT_SEND -> StatusChip("Could not send", StatusTone.WARNING)
                    }
                    TextButton(
                        onClick = onDismissResult,
                        // Outside the button's own clickable, so this label is the one spoken
                        modifier = Modifier
                            .padding(start = FlockTheme.spacing.sm)
                            .semantics { onClick(label = "Dismiss the result") { onDismissResult(); true } }
                    ) {
                        Text("Done")
                    }
                }
                Text(
                    text = when (state.outcome) {
                        ActiveConfirmOutcome.ACKNOWLEDGED ->
                            "The device acknowledged the frame: it is powered and in range right now."
                        ActiveConfirmOutcome.NOT_ACKNOWLEDGED ->
                            state.detail ?: ACTIVE_CONFIRM_NOT_ACKNOWLEDGED_MEANING
                        ActiveConfirmOutcome.COULD_NOT_SEND -> state.detail ?: "The frame could not be sent."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            ActiveConfirmUiState.Hidden -> {}
        }
    }

    if (confirming) {
        ConfirmDialog(
            title = "Send one WiFi frame?",
            message = "This phone will send a single WiFi frame to this device and report whether it " +
                "acknowledged it. " + (ProbeCatalog.WIFI_PRESENCE_CHECK.consentWarning ?: ""),
            confirmLabel = "Send one frame",
            onConfirm = {
                confirming = false
                onCheck()
            },
            onDismiss = { confirming = false },
            icon = Icons.Default.Sensors
        )
    }
}

@Preview(name = "Active confirm - ready")
@Composable
private fun ActiveConfirmReadyPreview() {
    FlockYouTheme { ActiveConfirmSection(ActiveConfirmUiState.Ready, {}, {}) }
}

@Preview(name = "Active confirm - result, light, large font", fontScale = 1.5f)
@Composable
private fun ActiveConfirmResultPreview() {
    FlockYouTheme(darkTheme = false) {
        ActiveConfirmSection(ActiveConfirmUiState.Result(ActiveConfirmOutcome.NOT_ACKNOWLEDGED, null), {}, {})
    }
}

@Preview(name = "Active confirm - unavailable")
@Composable
private fun ActiveConfirmUnavailablePreview() {
    FlockYouTheme {
        ActiveConfirmSection(
            ActiveConfirmUiState.Unavailable("Current location is outside the authorized area"), {}, {}
        )
    }
}
