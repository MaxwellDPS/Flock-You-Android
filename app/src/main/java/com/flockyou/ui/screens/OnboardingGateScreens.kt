package com.flockyou.ui.screens

import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.flockyou.ui.components.accessibleToggleable
import com.flockyou.ui.components.headingSemantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.flockyou.R
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.privilege.PrivilegeModeDetector
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.screens.onboarding.OnboardingStepLayout
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/*
 * Screens MainActivity shows around the navigation host: battery optimisation (in the onboarding
 * step template, see onboarding/OnboardingStepContent.kt), the privilege mode card and the Getting
 * Started dialog. The permission requests are in onboarding/OnboardingScreen.kt.
 */

/**
 * Battery optimisation step, in the onboarding step template: request the exemption ("Allow") or skip
 * ("Not now"). When the exemption is already granted, a single "Continue".
 */
@Composable
fun BatteryOptimizationScreen(
    isOptimizationDisabled: Boolean,
    onRequestDisable: () -> Unit,
    onSkip: () -> Unit
) {
    val technicalDetails: @Composable () -> Unit = {
        TechnicalDetailsSection(visibleInSimpleMode = false) {
            KeyValueRow(label = "Ignoring battery optimizations", value = isOptimizationDisabled.toString())
            KeyValueRow(label = "Request action", value = Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            KeyValueRow(label = "Current SDK", value = Build.VERSION.SDK_INT.toString())
            RawFieldsSection(
                map = mapOf(
                    "isIgnoringBatteryOptimizations" to isOptimizationDisabled,
                    "requestAction" to Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    "sdkInt" to Build.VERSION.SDK_INT
                )
            )
        }
    }
    if (isOptimizationDisabled) {
        OnboardingStepLayout(
            icon = Icons.Default.BatteryChargingFull,
            hue = MaterialTheme.colorScheme.primary,
            headline = "Keep scanning in the background",
            body = stringResource(R.string.battery_optimization_success),
            bullets = listOf("Battery optimization is disabled for Flock You."),
            primaryLabel = "Continue",
            onPrimary = onSkip
        ) {
            technicalDetails()
        }
    } else {
        OnboardingStepLayout(
            icon = Icons.Default.BatteryChargingFull,
            hue = MaterialTheme.colorScheme.primary,
            headline = "Keep scanning in the background",
            body = stringResource(R.string.battery_optimization_request),
            bullets = listOf(
                "Scans stay on this phone. Nothing is uploaded.",
                "Android asks you to confirm in a system dialog.",
                "You can change this later in Android settings."
            ),
            primaryLabel = "Allow",
            onPrimary = onRequestDisable,
            secondaryLabel = "Not now",
            onSecondary = onSkip
        ) {
            Row(
                modifier = Modifier.semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
            ) {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                )
                Text(
                    text = "Without this, surveillance devices may go undetected while your screen is off.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
            Text(
                text = "This is a sideloaded app setting that allows continuous background operation.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            technicalDetails()
        }
    }
}

/**
 * Composable showing the current privilege mode and capabilities.
 * This can be shown in settings or as a debug screen.
 */
@Composable
fun PrivilegeModeInfoCard(
    privilegeMode: PrivilegeMode,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = when (privilegeMode) {
                is PrivilegeMode.OEM -> MaterialTheme.colorScheme.primaryContainer
                is PrivilegeMode.System -> MaterialTheme.colorScheme.secondaryContainer
                is PrivilegeMode.Sideload -> MaterialTheme.colorScheme.surfaceVariant
            }
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = when (privilegeMode) {
                        is PrivilegeMode.OEM -> Icons.Default.VerifiedUser
                        is PrivilegeMode.System -> Icons.Default.AdminPanelSettings
                        is PrivilegeMode.Sideload -> Icons.Default.Security
                    },
                    contentDescription = null,
                    tint = when (privilegeMode) {
                        is PrivilegeMode.OEM -> MaterialTheme.colorScheme.primary
                        is PrivilegeMode.System -> MaterialTheme.colorScheme.secondary
                        is PrivilegeMode.Sideload -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = when (privilegeMode) {
                            is PrivilegeMode.OEM -> "OEM Mode"
                            is PrivilegeMode.System -> "System Mode"
                            is PrivilegeMode.Sideload -> "Standard Mode"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.headingSemantics()
                    )
                    Text(
                        text = PrivilegeModeDetector.getModeDescription(privilegeMode),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            Divider()
            Spacer(modifier = Modifier.height(12.dp))

            // Show capabilities
            val capabilities = PrivilegeModeDetector.getCapabilitiesSummary(privilegeMode)
            capabilities.forEach { (name, available) ->
                // The tick / cross is icon and colour only, so the row speaks "<name>: Available" / "Not available".
                val capabilityText = privilegeCapabilityDescription(name, available)
                Row(
                    modifier = Modifier
                        .clearAndSetSemantics { contentDescription = capabilityText }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (available) Icons.Default.CheckCircle else Icons.Default.Cancel,
                        contentDescription = null,
                        tint = if (available) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = name,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}

/**
 * Getting Started dialog shown after permissions are granted
 * Highlights key features and provides a "Don't show again" option
 */
@Composable
fun GettingStartedDialog(
    onDismiss: (dontShowAgain: Boolean) -> Unit
) {
    var dontShowAgain by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = { onDismiss(dontShowAgain) },
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Header icon
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.RocketLaunch,
                        contentDescription = null,
                        modifier = Modifier.size(36.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = "Getting Started",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.headingSemantics()
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = "Here's a quick overview of the main features",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(24.dp))

                // Feature highlights
                GettingStartedFeatureItem(
                    icon = Icons.Default.History,
                    title = "History Tab",
                    description = "Detections appear here when surveillance devices are found nearby"
                )

                Spacer(modifier = Modifier.height(12.dp))

                GettingStartedFeatureItem(
                    icon = Icons.Default.Map,
                    title = "Map View",
                    description = "See all detection locations plotted on an interactive map"
                )

                Spacer(modifier = Modifier.height(12.dp))

                GettingStartedFeatureItem(
                    icon = Icons.Default.MonitorHeart,
                    title = "Service Health",
                    description = "Check which detectors are active and troubleshoot issues"
                )

                Spacer(modifier = Modifier.height(24.dp))

                // Don't show again checkbox
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = FlockTheme.sizes.touchTarget)
                        .accessibleToggleable(checked = dontShowAgain, role = Role.Checkbox) { dontShowAgain = it },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // onCheckedChange = null: the row owns the toggle, so there is one focus target.
                    Checkbox(
                        checked = dontShowAgain,
                        onCheckedChange = null
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Don't show this again",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Action button
                Button(
                    onClick = { onDismiss(dontShowAgain) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Get Started")
                }
            }
        }
    }
}

@Composable
private fun GettingStartedFeatureItem(
    icon: ImageVector,
    title: String,
    description: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Spoken form of one privilege capability row: "Real MAC addresses: Available". Pure. */
internal fun privilegeCapabilityDescription(name: String, available: Boolean): String =
    "$name: ${if (available) "Available" else "Not available"}"

// region Previews

@Preview(name = "Battery step - request", widthDp = 390, heightDp = 844)
@Composable
private fun BatteryStepRequestPreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = false) {
            BatteryOptimizationScreen(isOptimizationDisabled = false, onRequestDisable = {}, onSkip = {})
        }
    }
}

@Preview(name = "Battery step - request, advanced", widthDp = 390, heightDp = 844)
@Composable
private fun BatteryStepAdvancedPreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = true) {
            BatteryOptimizationScreen(isOptimizationDisabled = false, onRequestDisable = {}, onSkip = {})
        }
    }
}

@Preview(name = "Battery step - already disabled", widthDp = 390, heightDp = 844)
@Composable
private fun BatteryStepDonePreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = false) {
            BatteryOptimizationScreen(isOptimizationDisabled = true, onRequestDisable = {}, onSkip = {})
        }
    }
}

// endregion
