package com.flockyou.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import com.flockyou.scanner.flipper.FlipperClient
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.color
import com.flockyou.ui.components.rememberPulse
import com.flockyou.ui.components.rememberReducedMotion
import com.flockyou.ui.theme.FlockTheme

/*
 * The "Flipper Zero" connection card of the RF sensor screen (Rf.dc.html): status dot, one plain-language line
 * ("Connected over USB"), a supporting line (battery, scan interval, overall state) and the action of the moment
 * (Manage / Disconnect / Connect / Cancel). The link details (state, RSSI bars, reconnect timing) are in the
 * screen's Technical details (RfSensorTechnical.kt).
 */

/** "USB" / "Bluetooth" for a connection type. */
internal fun flipperLinkWord(type: FlipperClient.ConnectionType): String = when (type) {
    FlipperClient.ConnectionType.USB -> "USB"
    FlipperClient.ConnectionType.BLUETOOTH -> "Bluetooth"
    else -> type.name.lowercase().replaceFirstChar { it.uppercase() }
}

/** The headline of the card, plain language. Pure, for tests. */
internal fun flipperConnectionHeadline(flipper: FlipperUiState): String {
    val reconnect = flipper.autoReconnectState
    return when {
        reconnect.isReconnecting -> "Reconnecting (${reconnect.attemptNumber} of ${reconnect.maxAttempts})"
        flipper.connectionState == FlipperConnectionState.READY ->
            "Connected over ${flipperLinkWord(flipper.connectionType)}"
        flipper.connectionState == FlipperConnectionState.ERROR -> "Connection problem"
        flipper.connectionState == FlipperConnectionState.DISCONNECTED -> "Not connected"
        else -> flipperConnectionStatusText(flipper)
    }
}

/** Sentence-case overall state ([flipperStatusLevel]) for the supporting line. Pure, for tests. */
internal fun flipperStatusSentence(level: FlipperStatusLevel, flipper: FlipperUiState): String = when (level) {
    FlipperStatusLevel.CONNECTION_ERROR -> flipper.lastError ?: "Connection error"
    FlipperStatusLevel.DISCONNECTED -> "Connect by USB or Bluetooth to scan sub-GHz bands"
    FlipperStatusLevel.CONNECTING -> flipperConnectionStatusText(flipper)
    FlipperStatusLevel.SCAN_ERROR -> "Scan error: ${flipper.lastError.orEmpty()}"
    FlipperStatusLevel.LOW_BATTERY -> "Low battery"
    FlipperStatusLevel.PAUSED -> "Scanning paused"
    FlipperStatusLevel.ACTIVE -> "All systems active"
}

/** Supporting line: battery, sub-GHz scan interval, active loops, detections, overall state. Pure, for tests. */
internal fun flipperConnectionSupporting(flipper: FlipperUiState): String {
    val level = flipperStatusLevel(flipper)
    if (flipper.connectionState != FlipperConnectionState.READY) return flipperStatusSentence(level, flipper)
    val scheduler = flipper.scanSchedulerStatus
    return listOfNotNull(
        flipper.status?.batteryPercent?.let { "battery $it%" },
        "scan every ${scheduler.subGhzScanIntervalSeconds} s",
        "${flipperActiveLoopCount(flipper)} of 3 scans on",
        "${flipper.detectionCount} detections",
        flipperStatusSentence(level, flipper).lowercase()
    ).joinToString(" · ").replaceFirstChar { it.uppercase() }
}

/**
 * The connection card. [onManage] (Flipper settings) is offered while connected when non-null; otherwise the card
 * offers Disconnect.
 */
@Composable
internal fun RfFlipperConnectionCard(
    flipper: FlipperUiState,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onCancelAutoReconnect: () -> Unit,
    onManage: (() -> Unit)?
) {
    val reconnect = flipper.autoReconnectState
    val level = flipperStatusLevel(flipper)
    val tone = if (reconnect.isReconnecting) StatusTone.WARNING else level.tone
    // Pulse only while reconnecting; read only in graphicsLayer, so the card does not recompose per frame.
    val pulse = rememberPulse(active = reconnect.isReconnecting, periodMillis = 1600)
    val reducedMotion = rememberReducedMotion()
    val ready = flipper.connectionState == FlipperConnectionState.READY
    val headline = flipperConnectionHeadline(flipper)
    val supporting = flipperConnectionSupporting(flipper)

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(FlockTheme.spacing.lg),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
        ) {
            Box(
                modifier = Modifier
                    .size(FlockTheme.sizes.statusDot)
                    .graphicsLayer {
                        if (reconnect.isReconnecting && !reducedMotion) alpha = 0.3f + 0.7f * pulse.value
                    }
                    .clip(FlockTheme.shapes.full)
                    .background(tone.color())
                    // The dot's colour is spoken through the headline below.
                    .clearAndSetSemantics { }
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
            ) {
                // The headline changes only with the connection state, so it is a polite live region: TalkBack
                // announces "Flipper Zero: Connected over USB" / "Not connected" once. The supporting line (battery,
                // detection count) changes per tick and is not live.
                Text(
                    text = headline,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.clearAndSetSemantics {
                        contentDescription = "Flipper Zero: $headline"
                        liveRegion = LiveRegionMode.Polite
                    }
                )
                Text(
                    text = supporting,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            when {
                reconnect.isReconnecting -> CardAction("Cancel", onCancelAutoReconnect)
                ready && onManage != null -> CardAction("Manage", onManage)
                ready -> CardAction("Disconnect", onDisconnect)
                flipper.connectionState == FlipperConnectionState.DISCONNECTED ||
                    flipper.connectionState == FlipperConnectionState.ERROR -> CardAction("Connect", onConnect)
                else -> CircularProgressIndicator(modifier = Modifier.size(FlockTheme.sizes.iconMd))
            }
        }
    }
}

@Composable
private fun CardAction(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget)) {
        Text(label)
    }
}
