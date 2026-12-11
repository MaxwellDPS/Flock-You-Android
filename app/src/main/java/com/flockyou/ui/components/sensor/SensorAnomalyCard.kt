package com.flockyou.ui.components.sensor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.CheckCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.FindingCard
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.flattenRawFields
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

private const val MINUTE_MS = 60_000L
private const val HOUR_MS = 60 * MINUTE_MS
private const val DAY_MS = 24 * HOUR_MS

/**
 * Short relative time for anomaly cards: "Just now", "4 min ago", "3 h ago", "2 d ago", and an absolute date for
 * anything older than a week or in the future. Pure, for tests.
 */
internal fun sensorRelativeTime(timestamp: Long, now: Long): String {
    val delta = now - timestamp
    return when {
        delta < 0 -> UiTimeFormat.format(timestamp, "MMM d, HH:mm")
        delta < MINUTE_MS -> "Just now"
        delta < HOUR_MS -> "${delta / MINUTE_MS} min ago"
        delta < DAY_MS -> "${delta / HOUR_MS} h ago"
        delta < 7 * DAY_MS -> "${delta / DAY_MS} d ago"
        else -> UiTimeFormat.format(timestamp, "MMM d, HH:mm")
    }
}

/**
 * The anomaly card every sensor screen uses (cellular, Wi-Fi, RF, ultrasonic, GNSS, satellite).
 *
 * Simple mode: [icon] tile, [title], optional [subtitle], [ThreatBadge][com.flockyou.ui.components.ThreatBadge] for
 * [severity], relative time, [confidence], [description] and [recommendations].
 *
 * A "Technical details" section (collapsed in simple mode, expanded by default in advanced mode) shows
 * [contributingFactors], [technicalText], every [technicalDetails] entry as a [KeyValueRow] (nested values
 * flattened, nulls kept), and, in advanced mode, every field of [rawObject] last through [RawFieldsSection], so no
 * field of the source anomaly is lost.
 *
 * [onOpenDetection] adds an "Open detection" button.
 */
@Composable
fun SensorAnomalyCard(
    icon: ImageVector,
    title: String,
    severity: ThreatLevel,
    confidence: String?,
    timestamp: Long,
    description: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    recommendations: List<String> = emptyList(),
    contributingFactors: List<String> = emptyList(),
    technicalDetails: Map<String, Any?> = emptyMap(),
    technicalText: String? = null,
    rawObject: Any? = null,
    onOpenDetection: (() -> Unit)? = null
) {
    // Not ticking: the time is refreshed whenever the card recomposes with new data.
    val timeText = remember(timestamp) { sensorRelativeTime(timestamp, System.currentTimeMillis()) }
    val detailRows = remember(technicalDetails) {
        if (technicalDetails.isEmpty()) emptyList() else flattenRawFields(technicalDetails)
    }
    val hasTechnical = contributingFactors.isNotEmpty() || !technicalText.isNullOrBlank() ||
        detailRows.isNotEmpty() || rawObject != null

    FindingCard(
        threatLevel = severity,
        title = title,
        subtitle = subtitle,
        icon = icon,
        meta = timeText,
        modifier = modifier
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
            if (!confidence.isNullOrBlank()) {
                Text(
                    text = "Confidence: $confidence",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (recommendations.isNotEmpty()) {
                AnomalyRecommendations(recommendations)
            }
            if (hasTechnical) {
                TechnicalDetailsSection { advanced ->
                    if (contributingFactors.isNotEmpty()) {
                        AnomalySubheading("Contributing factors")
                        contributingFactors.forEach { factor -> AnomalyBullet(factor) }
                    }
                    if (!technicalText.isNullOrBlank()) {
                        AnomalySubheading("Details")
                        Text(
                            text = technicalText,
                            style = FlockTheme.typography.dataSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    detailRows.forEach { row -> KeyValueRow(label = row.key, value = row.value) }
                    if (advanced && rawObject != null) {
                        RawFieldsSection(obj = rawObject)
                    }
                }
            }
            if (onOpenDetection != null) {
                TextButton(
                    onClick = onOpenDetection,
                    modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget)
                ) {
                    Text("Open detection")
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier
                            .padding(start = FlockTheme.spacing.xs)
                            .size(FlockTheme.sizes.iconSm)
                    )
                }
            }
        }
    }
}

@Composable
private fun AnomalyRecommendations(recommendations: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)) {
        AnomalySubheading("What to do")
        recommendations.forEach { item ->
            Row(
                modifier = Modifier.semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                verticalAlignment = Alignment.Top
            ) {
                Icon(
                    imageVector = Icons.Filled.CheckCircleOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                )
                Text(
                    text = item,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun AnomalySubheading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(top = FlockTheme.spacing.xs)
            .headingSemantics()
    )
}

@Composable
private fun AnomalyBullet(text: String) {
    Text(
        text = "• $text",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurface
    )
}

// region Previews

private data class PreviewAnomaly(
    val type: String,
    val cellId: Long?,
    val previousCellId: Long?,
    val signalStrength: Int,
    val networkType: String,
    val previousNetworkType: String?
)

@Composable
private fun AnomalyGallery() {
    val now = System.currentTimeMillis()
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        SensorAnomalyCard(
            icon = Icons.Filled.CellTower,
            title = "Encryption downgrade",
            severity = ThreatLevel.HIGH,
            confidence = "High - Likely Threat",
            timestamp = now - 4 * MINUTE_MS,
            description = "Your phone was pushed from 5G to 2G while you were not moving.",
            subtitle = "Tower 48211",
            recommendations = listOf("Avoid sensitive calls until back on 4G or 5G.", "Turn on airplane mode briefly."),
            contributingFactors = listOf("Stationary", "New tower in a familiar area"),
            technicalDetails = linkedMapOf("mccMnc" to "310-260", "pci" to null, "bands" to listOf("n71", "b2")),
            technicalText = "5G NR -> GSM, RSRP -61 dBm",
            rawObject = PreviewAnomaly("ENCRYPTION_DOWNGRADE", 48211, 1_234_567_890_123, -61, "GSM", "NR"),
            onOpenDetection = {}
        )
        SensorAnomalyCard(
            icon = Icons.Filled.CellTower,
            title = "Cell tower change",
            severity = ThreatLevel.INFO,
            confidence = null,
            timestamp = now - 3 * HOUR_MS,
            description = "Your phone switched towers."
        )
    }
}

@Preview(name = "SensorAnomalyCard - dark", widthDp = 390)
@Composable
private fun AnomalyDarkPreview() {
    FlockYouTheme { AnomalyGallery() }
}

@Preview(name = "SensorAnomalyCard - light", widthDp = 390)
@Composable
private fun AnomalyLightPreview() {
    FlockYouTheme(darkTheme = false) { AnomalyGallery() }
}

@Preview(name = "SensorAnomalyCard - advanced", widthDp = 390, heightDp = 1200)
@Composable
private fun AnomalyAdvancedPreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = true) { AnomalyGallery() } }
}

@Preview(name = "SensorAnomalyCard - font scale 1.5", widthDp = 390, fontScale = 1.5f)
@Composable
private fun AnomalyLargeFontPreview() {
    FlockYouTheme { AnomalyGallery() }
}

// endregion
