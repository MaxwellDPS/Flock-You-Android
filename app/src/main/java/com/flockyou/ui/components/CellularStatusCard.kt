package com.flockyou.ui.components

import com.flockyou.ui.theme.FlockTheme
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flockyou.service.CellularMonitor

/**
 * Card displaying current cellular network status and any anomalies
 */
@Composable
fun CellularStatusCard(
    cellStatus: CellularMonitor.CellStatus?,
    anomalies: List<CellularMonitor.CellularAnomaly>,
    isMonitoring: Boolean,
    modifier: Modifier = Modifier
) {
    val hasAnomalies = anomalies.isNotEmpty()
    val hasCritical = remember(anomalies) {
        anomalies.any {
            it.severity.severity >= com.flockyou.data.model.ThreatLevel.CRITICAL.severity
        }
    }

    // Pulse for critical alerts: runs only while a critical anomaly is shown (and not with
    // reduced motion); read only in the draw phase so a frame is a redraw, not a recomposition.
    // 500 ms out + 500 ms back, as before.
    val pulse = rememberPulse(active = hasCritical, periodMillis = 1000)

    // Base colour still cross-fades between states; its targets are static (no per-frame input).
    val baseColor by animateColorAsState(
        targetValue = when {
            hasCritical -> MaterialTheme.colorScheme.errorContainer
            hasAnomalies -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f)
            else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
        },
        label = "cardColor"
    )
    val cardShape = CardDefaults.shape

    Card(
        modifier = modifier
            .fillMaxWidth()
            .drawBehind {
                // Pulse 0..1 -> alpha 1..0.3 for critical (full opacity at rest / reduced motion).
                val color = if (hasCritical) {
                    baseColor.copy(alpha = baseColor.alpha * (1f - 0.7f * pulse.value))
                } else {
                    baseColor
                }
                drawOutline(cardShape.createOutline(size, layoutDirection, this), color)
            },
        shape = cardShape,
        colors = CardDefaults.cardColors(
            containerColor = Color.Transparent,
            contentColor = LocalContentColor.current
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.CellTower,
                        contentDescription = null,
                        tint = if (hasCritical) MaterialTheme.colorScheme.error 
                               else MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Cellular Monitor",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                
                // Monitoring status indicator
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(
                                if (isMonitoring) FlockTheme.colors.statusActive else FlockTheme.colors.statusInactive
                            )
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (isMonitoring) "Active" else "Inactive",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            
            Spacer(modifier = Modifier.height(12.dp))
            
            if (cellStatus != null) {
                // Network info
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    // Network type and generation
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            NetworkGenerationBadge(cellStatus.networkGeneration)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = cellStatus.networkType,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                        Text(
                            text = cellStatus.operator ?: "Unknown Operator",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    
                    // Signal strength
                    Column(horizontalAlignment = Alignment.End) {
                        SignalBarsIndicator(bars = cellStatus.signalBars)
                        Text(
                            text = "${cellStatus.signalStrength} dBm",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                
                // Cell details (collapsible)
                Spacer(modifier = Modifier.height(8.dp))
                
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    CellDetail("Cell ID", cellStatus.cellId.take(12))
                    if (cellStatus.lac != null) {
                        CellDetail("LAC", cellStatus.lac.toString())
                    }
                    if (cellStatus.mcc != null) {
                        CellDetail("MCC", cellStatus.mcc)
                    }
                    if (cellStatus.mnc != null) {
                        CellDetail("MNC", cellStatus.mnc)
                    }
                }
                
                // Cell status
                val untrustedNote = com.flockyou.service.CellTrust.untrustedNote(cellStatus.trustScore)
                if (!cellStatus.isTrustedCell && untrustedNote != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f)
                    ) {
                        Row(
                            modifier = Modifier.padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.NewReleases,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.tertiary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = untrustedNote,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                    }
                }
                
                if (cellStatus.isRoaming) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "⚠️ Roaming",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            } else {
                Text(
                    text = if (isMonitoring) "Acquiring cell info..." else "Enable cellular monitoring in settings",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            
            // Anomalies section
            if (anomalies.isNotEmpty()) {
                Spacer(modifier = Modifier.height(12.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant)
                )
                Spacer(modifier = Modifier.height(8.dp))
                
                Text(
                    text = "⚠️ ANOMALIES DETECTED",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error
                )
                
                Spacer(modifier = Modifier.height(8.dp))
                
                anomalies.take(3).forEach { anomaly ->
                    AnomalyItem(anomaly = anomaly)
                    Spacer(modifier = Modifier.height(4.dp))
                }
                
                if (anomalies.size > 3) {
                    Text(
                        text = "+${anomalies.size - 3} more anomalies",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun NetworkGenerationBadge(generation: String) {
    val color = when (generation) {
        "5G" -> FlockTheme.colors.network5G
        "4G" -> FlockTheme.colors.network4G
        "3G" -> FlockTheme.colors.network3G
        "2G" -> FlockTheme.colors.network2G
        else -> FlockTheme.colors.statusInactive
    }
    
    Surface(
        shape = MaterialTheme.shapes.small,
        color = color.copy(alpha = 0.2f)
    ) {
        Text(
            text = generation,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = color,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun SignalBarsIndicator(bars: Int) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        (1..4).forEach { bar ->
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height((4 + bar * 3).dp)
                    .clip(MaterialTheme.shapes.extraSmall)
                    .background(
                        if (bar <= bars) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f)
                    )
            )
        }
    }
}

@Composable
private fun CellDetail(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
private fun AnomalyItem(anomaly: CellularMonitor.CellularAnomaly) {
    // Same severity scale as detection cards (was a private error / orange / blue / grey mapping).
    val color = FlockTheme.colors.threat(anomaly.severity).text
    
    var expanded by remember { mutableStateOf(false) }
    
    Surface(
        shape = MaterialTheme.shapes.small,
        color = color.copy(alpha = 0.15f),
        onClick = { expanded = !expanded }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = anomaly.type.emoji,
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = anomaly.type.displayName,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = color
                        )
                        // Confidence badge
                        Surface(
                            shape = MaterialTheme.shapes.extraSmall,
                            color = when (anomaly.confidence) {
                                CellularMonitor.AnomalyConfidence.CRITICAL -> MaterialTheme.colorScheme.error
                                CellularMonitor.AnomalyConfidence.HIGH -> FlockTheme.colors.threatHigh.accent
                                CellularMonitor.AnomalyConfidence.MEDIUM -> MaterialTheme.colorScheme.tertiary
                                else -> MaterialTheme.colorScheme.surfaceVariant
                            }.copy(alpha = 0.3f)
                        ) {
                            Text(
                                text = anomaly.confidence.displayName.substringBefore(" -"),
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = anomaly.description,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (expanded) Int.MAX_VALUE else 2
                    )
                }
                
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.outline
                )
            }
            
            // Expanded content - show contributing factors
            if (expanded && anomaly.contributingFactors.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = MaterialTheme.shapes.extraSmall,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Contributing Factors:",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold
                        )
                        anomaly.contributingFactors.forEach { factor ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "•",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = color
                                )
                                Text(
                                    text = factor,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        
                        if (anomaly.technicalDetails.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = anomaly.technicalDetails,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                }
            }
        }
    }
}
