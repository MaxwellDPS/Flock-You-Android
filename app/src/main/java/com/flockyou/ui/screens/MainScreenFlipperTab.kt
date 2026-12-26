package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.flockyou.ui.components.SectionHeader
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

/** How to install or update Flock Bridge on the Flipper ([FlipperFapInstallHelp]); needs no connection. */
@Composable
internal fun FlipperFapInstallCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            SectionHeader(title = "Install or update Flock Bridge", icon = Icons.Filled.Download)
            FlipperFapInstallHelp()
        }
    }
}
