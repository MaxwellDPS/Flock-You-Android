package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.color
import com.flockyou.ui.theme.FlockTheme

// The Flipper section's empty state (disconnected) and the Flock Bridge FAP install card. The section itself is
// assembled in FlipperSensorTab.kt.

/**
 * Disconnected empty state. Its copy depends on [hasEverConnected] (first-time setup vs. reconnect), with
 * the setup guide and troubleshooting actions; see [FlipperDisconnectedCardEnhanced].
 */
@Composable
internal fun FlipperDisconnectedSection(
    hasEverConnected: Boolean,
    onConnect: () -> Unit,
    onShowSetupWizard: () -> Unit,
    onTroubleshooting: () -> Unit
) {
    FlipperDisconnectedCardEnhanced(
        hasEverConnected = hasEverConnected,
        onConnect = onConnect,
        onShowSetupWizard = onShowSetupWizard,
        onLearnMore = onShowSetupWizard,
        onTroubleshooting = onTroubleshooting
    )
}

/**
 * Install or update the Flock Bridge FAP on the Flipper, with the install progress. The button needs a ready
 * connection ([canInstall]); progress and the last result stay visible while they exist.
 */
@Composable
internal fun FlipperFapInstallCard(
    isInstalling: Boolean,
    installProgress: String?,
    canInstall: Boolean,
    onInstall: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            SectionHeader(title = "Flock Bridge app", icon = Icons.Filled.Download)
            Text(
                text = "Install or update the Flock Bridge FAP on your Flipper Zero to enable communication.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (isInstalling) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {}
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(FlockTheme.sizes.iconMd))
                    Spacer(Modifier.width(FlockTheme.spacing.md))
                    Text(
                        text = installProgress ?: "Installing...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            } else {
                Button(
                    onClick = onInstall,
                    enabled = canInstall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = FlockTheme.sizes.touchTarget)
                ) {
                    Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
                    Spacer(Modifier.width(FlockTheme.spacing.sm))
                    Text("Install FAP to Flipper")
                }
                if (installProgress != null) {
                    val ok = installProgress.contains("complete", ignoreCase = true)
                    Text(
                        text = installProgress,
                        style = MaterialTheme.typography.bodySmall,
                        color = (if (ok) StatusTone.ACTIVE else StatusTone.ERROR).color(),
                        // The install result appears once after an install: announce it.
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
            }
        }
    }
}
