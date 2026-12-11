package com.flockyou.ui.components

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.flockyou.ui.theme.FlockFonts
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flockyou.ui.theme.*
import java.text.SimpleDateFormat
import java.util.*

/**
 * Animated scanning radar effect.
 *
 * Three expanding rings, drawn in a single draw lambda: the sweep value is read only in the draw
 * phase, so a frame is a redraw, never a relayout or recomposition. The animation runs only while
 * [isScanning] and stops entirely (no coroutine, no frames) when idle or with reduced motion.
 *
 * Decorative: it has no semantics. The scanning state is spoken by the status text next to it.
 */
@Composable
fun ScanningRadar(
    isScanning: Boolean,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary
) {
    // One 1500 ms linear cycle; the three rings are phase-shifted by a third of it.
    val sweep = rememberSweepDegrees(active = isScanning, periodMillis = RADAR_RING_PERIOD_MS)

    Box(
        modifier = modifier
            .clearAndSetSemantics { }
            .drawBehind {
                if (!isScanning) return@drawBehind
                val strokePx = 2.dp.toPx()
                val maxRadius = size.minDimension / 2f
                val phase = sweep.value / 360f
                repeat(RADAR_RING_COUNT) { index ->
                    val p = (phase + index.toFloat() / RADAR_RING_COUNT) % 1f
                    val ringScale = 0.3f + 0.7f * p
                    val ringAlpha = 0.5f * (1f - p)
                    // Stroke is inset like Modifier.border so the outermost ring stays in bounds.
                    val radius = (maxRadius * ringScale - strokePx / 2f).coerceAtLeast(0f)
                    drawCircle(
                        color = color.copy(alpha = ringAlpha),
                        radius = radius,
                        center = center,
                        style = Stroke(width = strokePx)
                    )
                }
            },
        contentAlignment = Alignment.Center
    ) {
        // Center dot
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(CircleShape)
                .background(if (isScanning) color else FlockTheme.colors.statusInactive)
        )
    }
}

private const val RADAR_RING_COUNT = 3
private const val RADAR_RING_PERIOD_MS = 1500

/**
 * Status card showing scanning status
 */
@Composable
fun StatusCard(
    isScanning: Boolean,
    totalDetections: Int,
    highThreatCount: Int,
    onToggleScan: () -> Unit,
    modifier: Modifier = Modifier,
    scanStatus: com.flockyou.service.ScanStatus = com.flockyou.service.ScanStatus.Idle,
    bleStatus: com.flockyou.service.SubsystemStatus = com.flockyou.service.SubsystemStatus.Idle,
    wifiStatus: com.flockyou.service.SubsystemStatus = com.flockyou.service.SubsystemStatus.Idle,
    locationStatus: com.flockyou.service.SubsystemStatus = com.flockyou.service.SubsystemStatus.Idle,
    cellularStatus: com.flockyou.service.SubsystemStatus = com.flockyou.service.SubsystemStatus.Idle,
    satelliteStatus: com.flockyou.service.SubsystemStatus = com.flockyou.service.SubsystemStatus.Idle,
    recentErrors: List<com.flockyou.service.ScanError> = emptyList(),
    onClearErrors: () -> Unit = {}
) {
    var showErrorDetails by remember { mutableStateOf(false) }

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // The status word is the spoken form of the radar; announced politely when the scan state changes.
                Column(
                    modifier = Modifier.semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                    }
                ) {
                    Text(
                        text = when (scanStatus) {
                            is com.flockyou.service.ScanStatus.Idle -> "IDLE"
                            is com.flockyou.service.ScanStatus.Starting -> "STARTING..."
                            is com.flockyou.service.ScanStatus.Active -> "SCANNING"
                            is com.flockyou.service.ScanStatus.Stopping -> "STOPPING..."
                            is com.flockyou.service.ScanStatus.Error -> "ERROR"
                        },
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FlockFonts.Mono,
                        color = when (scanStatus) {
                            is com.flockyou.service.ScanStatus.Active -> MaterialTheme.colorScheme.primary
                            is com.flockyou.service.ScanStatus.Error -> MaterialTheme.colorScheme.error
                            is com.flockyou.service.ScanStatus.Starting,
                            is com.flockyou.service.ScanStatus.Stopping -> MaterialTheme.colorScheme.tertiary
                            else -> FlockTheme.colors.statusInactive
                        }
                    )
                    Text(
                        text = "Surveillance Detection System",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Box(
                    modifier = Modifier.size(80.dp),
                    contentAlignment = Alignment.Center
                ) {
                    ScanningRadar(isScanning = isScanning)
                }
            }

            // Subsystem status indicators
            if (isScanning) {
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SubsystemIndicator(
                        name = "BLE",
                        status = bleStatus,
                        modifier = Modifier.weight(1f)
                    )
                    SubsystemIndicator(
                        name = "WiFi",
                        status = wifiStatus,
                        modifier = Modifier.weight(1f)
                    )
                    SubsystemIndicator(
                        name = "GPS",
                        status = locationStatus,
                        modifier = Modifier.weight(1f)
                    )
                    SubsystemIndicator(
                        name = "Cell",
                        status = cellularStatus,
                        modifier = Modifier.weight(1f)
                    )
                    SubsystemIndicator(
                        name = "Sat",
                        status = satelliteStatus,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Error banner
            if (recentErrors.isNotEmpty()) {
                Spacer(modifier = Modifier.height(12.dp))
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .accessibleClickable(onClickLabel = if (showErrorDetails) "hide error details" else "show error details") {
                            showErrorDetails = !showErrorDetails
                        }
                        .expandableSemantics(showErrorDetails),
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.errorContainer
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${recentErrors.size} recent error${if (recentErrors.size > 1) "s" else ""}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                text = recentErrors.firstOrNull()?.message ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Icon(
                            imageVector = if (showErrorDetails) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }

                // Expandable error details
                AnimatedVisibility(visible = showErrorDetails) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                    ) {
                        recentErrors.take(5).forEach { error ->
                            ErrorLogItem(error = error)
                            Spacer(modifier = Modifier.height(4.dp))
                        }
                        TextButton(
                            onClick = onClearErrors,
                            modifier = Modifier.align(Alignment.End)
                        ) {
                            Text("Clear Errors")
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                StatItem(
                    label = "TOTAL",
                    value = totalDetections.toString(),
                    color = MaterialTheme.colorScheme.primary
                )
                StatItem(
                    label = "HIGH THREAT",
                    value = highThreatCount.toString(),
                    color = com.flockyou.data.model.ThreatLevel.HIGH.toTextColor()
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Button(
                onClick = onToggleScan,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isScanning)
                        MaterialTheme.colorScheme.error
                    else
                        MaterialTheme.colorScheme.primary
                )
            ) {
                Icon(
                    imageVector = if (isScanning) Icons.Default.Stop else Icons.Default.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isScanning) "STOP SCANNING" else "START SCANNING",
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
fun SubsystemIndicator(
    name: String,
    status: com.flockyou.service.SubsystemStatus,
    modifier: Modifier = Modifier
) {
    // Colour, label and detail come from the shared mapping (SubsystemStatusPresentation.kt /
    // StatusTone.color()) so every surface draws a state, including Paused, the same way.
    val presentation = status.presentation()
    val color = presentation.tone.color()
    val spoken = subsystemIndicatorDescription(name, presentation)
    val icon = when (status) {
        is com.flockyou.service.SubsystemStatus.Active -> Icons.Default.CheckCircle
        is com.flockyou.service.SubsystemStatus.Idle -> Icons.Default.RadioButtonUnchecked
        is com.flockyou.service.SubsystemStatus.Disabled -> Icons.Default.Block
        is com.flockyou.service.SubsystemStatus.Error -> Icons.Default.Error
        is com.flockyou.service.SubsystemStatus.PermissionDenied -> Icons.Default.Lock
        is com.flockyou.service.SubsystemStatus.Paused -> Icons.Default.PauseCircle
    }

    // One node: "Wi-Fi: Paused, device idle". The icon and tone colour only reinforce the spoken state.
    Surface(
        modifier = modifier.clearAndSetSemantics { contentDescription = spoken },
        shape = RoundedCornerShape(8.dp),
        color = color.copy(alpha = 0.15f)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = name,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = color
            )
        }
    }
}

@Composable
fun ErrorLogItem(
    error: com.flockyou.service.ScanError,
    modifier: Modifier = Modifier
) {
    val dateFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { },
        shape = RoundedCornerShape(4.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
    ) {
        Row(
            modifier = Modifier.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = dateFormat.format(Date(error.timestamp)),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FlockFonts.Mono,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = if (error.recoverable)
                    MaterialTheme.colorScheme.tertiary.copy(alpha = 0.2f)
                else
                    MaterialTheme.colorScheme.error.copy(alpha = 0.2f)
            ) {
                Text(
                    text = error.subsystem,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (error.recoverable)
                        MaterialTheme.colorScheme.tertiary
                    else
                        MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = error.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
fun StatItem(
    label: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.semantics(mergeDescendants = true) { },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            fontFamily = FlockFonts.Mono,
            color = color
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Spoken form of a [SubsystemIndicator]: "<name>: <label>[, <detail>]", e.g. "WiFi: Paused, device idle" or
 * "Cell: Error, modem busy (code 3)". Pure, covered by CoreComponentSemanticsTest.
 */
internal fun subsystemIndicatorDescription(name: String, presentation: SubsystemStatusPresentation): String =
    "$name: ${presentation.spoken()}"
