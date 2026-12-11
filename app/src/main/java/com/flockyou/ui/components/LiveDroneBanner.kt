package com.flockyou.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.remoteid.LiveDroneBannerText
import com.flockyou.ui.theme.FlockTheme

/**
 * Banner shown across the top of the app while a drone's Remote ID is being received.
 *
 * State-only: the host ([com.flockyou.ui.navigation.MainTabsScaffold]) supplies the text and
 * decides when it is shown. It pads the status bar itself, so the host must consume the status
 * bar insets for the content below it.
 *
 * @param onOpen opens the Drones map; null when the map is compiled out (the banner then only informs)
 */
@Composable
fun LiveDroneBanner(
    text: LiveDroneBannerText,
    onOpen: (() -> Unit)?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val threat = FlockTheme.colors.threat(ThreatLevel.HIGH)
    val container = if (text.alerting) threat.container else MaterialTheme.colorScheme.tertiaryContainer
    val content = if (text.alerting) threat.onContainer else MaterialTheme.colorScheme.onTertiaryContainer
    Surface(modifier = modifier.fillMaxWidth(), color = container, contentColor = content) {
        Row(
            modifier = Modifier
                .windowInsetsPadding(WindowInsets.statusBars)
                .heightIn(min = FlockTheme.sizes.touchTarget),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = FlockTheme.sizes.touchTarget)
                    .then(
                        if (onOpen != null) {
                            Modifier.clickable(role = Role.Button, onClickLabel = "Open the drones map", onClick = onOpen)
                        } else {
                            Modifier
                        }
                    )
                    .semantics(mergeDescendants = true) {
                        contentDescription = text.spoken
                        liveRegion = LiveRegionMode.Polite
                    }
                    .padding(horizontal = FlockTheme.spacing.md, vertical = FlockTheme.spacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (text.alerting) Icons.Default.Warning else Icons.Default.Flight,
                    contentDescription = null,
                    modifier = Modifier.size(FlockTheme.sizes.iconMd)
                )
                Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                Column(modifier = Modifier.weight(1f).clearAndSetSemantics { }) {
                    Text(text = text.title, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                    if (text.detail.isNotEmpty()) {
                        Text(
                            text = text.detail,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (onOpen != null) {
                    Icon(
                        imageVector = Icons.Default.ChevronRight,
                        contentDescription = null,
                        modifier = Modifier.size(FlockTheme.sizes.iconSm)
                    )
                }
            }
            IconButton(onClick = onDismiss) {
                Icon(imageVector = Icons.Default.Close, contentDescription = "Hide the drone banner")
            }
        }
    }
}
