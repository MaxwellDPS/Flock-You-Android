package com.flockyou.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.flockyou.R
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.toColor
import com.flockyou.ui.components.toContainerColor
import com.flockyou.ui.components.toIcon
import com.flockyou.ui.components.toTextColor
import com.flockyou.ui.theme.DesignTokens
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

// Fixed sizes from Alert.dc.html (component dimensions, not spacing).
private val AlertTileSize = 96.dp
private val AlertTileIconSize = 56.dp
private val SilencePillHeight = 40.dp
private val PrimaryPillHeight = 56.dp

/** Overline letter spacing (1px at 14px in the design). */
private val OverlineTracking = 0.07.em

/** Clock text ("14:02"), the full time ("Dec 10, 2026, 14:02:11") and ISO-8601, formatted once per timestamp. */
private data class AlertTimes(val clock: String, val full: String, val iso: String)

private fun alertTimes(timestamp: Long): AlertTimes {
    val zoned = Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault())
    return AlertTimes(
        clock = DateTimeFormatter.ofPattern("HH:mm").format(zoned),
        full = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM).format(zoned),
        iso = Instant.ofEpochMilli(timestamp).toString()
    )
}

/**
 * The full-screen emergency alert (docs/ui-rework/designs/Alert.dc.html). Stateless: the activity
 * owns sound, vibration and the silenced flag.
 *
 * Nothing on this screen animates: a new alert replaces [content] in place. The actions are
 * pinned below the scrolling middle so they are always reachable. Advanced mode adds a
 * Technical details section with every value and every raw intent extra ([rawExtras]).
 */
@Composable
fun EmergencyAlertScreen(
    content: EmergencyAlertContent,
    rawExtras: Map<String, Any?>,
    silenced: Boolean,
    onSilence: () -> Unit,
    onOpenDetection: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val spacing = FlockTheme.spacing
    val times = remember(content.timestamp) { alertTimes(content.timestamp) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = spacing.xl, vertical = spacing.lg),
            verticalArrangement = Arrangement.spacedBy(spacing.lg)
        ) {
            AlertTopRow(clock = times.clock, silenced = silenced, onSilence = onSilence)

            BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val viewport = maxHeight
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                ) {
                    // At least the viewport tall, so short content is centred and long content scrolls
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = viewport)
                            .padding(vertical = spacing.sm),
                        verticalArrangement = Arrangement.spacedBy(spacing.lg, Alignment.CenterVertically)
                    ) {
                        AlertBody(content = content, times = times, rawExtras = rawExtras, silenced = silenced)
                    }
                }
            }

            AlertActions(onOpenDetection = onOpenDetection, onDismiss = onDismiss)
        }
    }
}

/** Spoken state of the Silence pill: "Silenced" or "Not silenced". Pure. */
internal fun silenceStateDescription(silenced: Boolean): String = if (silenced) "Silenced" else "Not silenced"

@Composable
private fun AlertTopRow(clock: String, silenced: Boolean, onSilence: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        Text(
            text = "${stringResource(R.string.app_name)} · $clock",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        // Material buttons already pad the 40dp pill to a 48dp touch target. Spoken "Silence alarm, Not silenced" and,
        // once tapped, "Silence alarm, Silenced" (politely announced: a real state change).
        val silenceState = silenceStateDescription(silenced)
        OutlinedButton(
            onClick = onSilence,
            enabled = !silenced,
            shape = FlockTheme.shapes.full,
            modifier = Modifier
                .height(SilencePillHeight)
                .semantics {
                    contentDescription = "Silence alarm"
                    stateDescription = silenceState
                    liveRegion = LiveRegionMode.Polite
                }
        ) {
            Text(text = if (silenced) "Silenced" else "Silence", style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun AlertBody(
    content: EmergencyAlertContent,
    times: AlertTimes,
    rawExtras: Map<String, Any?>,
    silenced: Boolean
) {
    val advanced = LocalAdvancedMode.current
    val level = content.threatLevel
    val headline = content.headline.ifBlank { content.deviceType }

    AlertTile(level)

    Text(
        text = "${level.displayName.uppercase()} · ALERT",
        style = MaterialTheme.typography.labelLarge.copy(letterSpacing = OverlineTracking),
        fontWeight = FontWeight.Bold,
        color = level.toTextColor()
    )

    Text(
        text = headline,
        style = MaterialTheme.typography.headlineLarge,
        fontWeight = FontWeight.Normal,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.semantics { heading() }
    )

    if (!content.deviceType.equals(headline, ignoreCase = true)) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            shape = FlockTheme.shapes.sm
        ) {
            Text(
                text = content.deviceType,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = FlockTheme.spacing.md, vertical = FlockTheme.spacing.xs)
            )
        }
    }

    Text(
        text = content.message,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    AlertDataCard(content = content, times = times, copyable = advanced)

    Text(
        text = content.title,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    TechnicalDetailsSection(visibleInSimpleMode = false) {
        AlertTechnicalRows(content = content, times = times, silenced = silenced)
        RawFieldsSection(map = rawExtras, title = "All intent extras")
    }
}

/** The 96dp severity tile with a static halo, drawn once (no animation). */
@Composable
private fun AlertTile(level: ThreatLevel) {
    val halo = FlockTheme.spacing.sm
    val haloColor = level.toColor().copy(alpha = FlockTheme.opacity.tint)
    val radius = DesignTokens.Radius.xl.dp
    Box(
        modifier = Modifier
            .padding(halo)
            .size(AlertTileSize)
            .drawBehind {
                val h = halo.toPx()
                drawRoundRect(
                    color = haloColor,
                    topLeft = Offset(-h, -h),
                    size = Size(size.width + 2 * h, size.height + 2 * h),
                    cornerRadius = CornerRadius(radius.toPx() + h)
                )
            }
            .clip(FlockTheme.shapes.xl)
            .background(level.toContainerColor()),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = level.toIcon(),
            contentDescription = "${level.displayName} alert",
            tint = level.toTextColor(),
            modifier = Modifier.size(AlertTileIconSize)
        )
    }
}

@Composable
private fun AlertDataCard(content: EmergencyAlertContent, times: AlertTimes, copyable: Boolean) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = FlockTheme.shapes.md,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.sm)) {
            content.fields.forEach { (label, value) ->
                KeyValueRow(label = label, value = value, mono = true, copyable = copyable)
            }
            content.signalLabel?.let { KeyValueRow(label = "Signal", value = it, mono = true, copyable = copyable) }
            content.threatScore?.let { score ->
                KeyValueRow(
                    label = "Threat score",
                    value = "$score / 100",
                    mono = false,
                    copyable = copyable,
                    emphasis = content.threatLevel.toTextColor()
                )
            }
            KeyValueRow(label = "Time", value = times.full, mono = false, copyable = copyable)
        }
    }
}

/** Every value of the alert, raw, for advanced mode. */
@Composable
private fun AlertTechnicalRows(content: EmergencyAlertContent, times: AlertTimes, silenced: Boolean) {
    KeyValueRow(label = "Detection id", value = content.detectionId)
    KeyValueRow(label = "Device type (raw)", value = content.rawDeviceType)
    KeyValueRow(label = "Protocol", value = content.protocol)
    KeyValueRow(label = "Detection method", value = content.detectionMethod)
    KeyValueRow(label = "Threat level", value = content.threatLevel.name)
    KeyValueRow(label = "Threat score", value = content.threatScore?.toString())
    KeyValueRow(label = "RSSI", value = content.rssi?.let { "$it dBm" })
    KeyValueRow(label = "Signal", value = content.signalLabel)
    KeyValueRow(label = "Headline", value = content.headline)
    KeyValueRow(label = "Device type", value = content.deviceType)
    content.fields.forEach { (label, value) -> KeyValueRow(label = "Field", value = "$label=$value") }
    KeyValueRow(label = "Title extra", value = content.title)
    KeyValueRow(label = "Message extra", value = content.message, mono = false)
    KeyValueRow(label = "Timestamp", value = times.iso)
    KeyValueRow(label = "Timestamp (epoch ms)", value = content.timestamp.toString())
    KeyValueRow(label = "Play sound", value = content.playSound.toString())
    KeyValueRow(label = "Vibrate", value = content.vibrate.toString())
    KeyValueRow(label = "Silenced", value = silenced.toString())
    if (content.allFields.isNotEmpty()) {
        Text(
            text = "Identity (all fields)",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(top = FlockTheme.spacing.sm)
                .semantics { heading() }
        )
        content.allFields.forEach { (label, value) -> KeyValueRow(label = label, value = value) }
    }
}

@Composable
private fun AlertActions(onOpenDetection: () -> Unit, onDismiss: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        Button(
            onClick = onOpenDetection,
            shape = FlockTheme.shapes.full,
            modifier = Modifier
                .fillMaxWidth()
                .height(PrimaryPillHeight)
        ) {
            Text(text = "Open detection", style = MaterialTheme.typography.titleMedium)
        }
        TextButton(
            onClick = onDismiss,
            shape = FlockTheme.shapes.full,
            modifier = Modifier
                .fillMaxWidth()
                .height(FlockTheme.sizes.touchTarget)
        ) {
            Text(text = "Dismiss", style = MaterialTheme.typography.labelLarge)
        }
    }
}

// region Previews

private val previewContent = EmergencyAlertContent(
    title = EMERGENCY_ALERT_TITLE,
    message = "A Cellebrite UFED was detected very close to you. These kits copy the contents of a phone that is plugged into them.",
    deviceType = "Cellebrite UFED",
    threatLevel = ThreatLevel.CRITICAL,
    timestamp = 1_765_375_320_000L,
    detectionId = "3f2b9c1e-7a4d-4e2b-9c11-0d5e6f7a8b9c",
    headline = "Phone-extraction kit",
    fields = listOf("SSID" to "UFED-4PC-0192"),
    rssi = -42,
    signalLabel = "-42 dBm (Excellent)",
    threatScore = 96,
    protocol = "WIFI",
    detectionMethod = "SSID_PATTERN",
    rawDeviceType = "CELLEBRITE_FORENSICS",
    playSound = true,
    vibrate = true
)

private val previewExtras: Map<String, Any?> = mapOf(
    EmergencyAlertActivity.EXTRA_TITLE to previewContent.title,
    EmergencyAlertActivity.EXTRA_DETECTION_ID to previewContent.detectionId,
    EmergencyAlertActivity.EXTRA_THREAT_LEVEL to previewContent.threatLevel.name,
    EmergencyAlertActivity.EXTRA_RSSI to previewContent.rssi,
    EmergencyAlertActivity.EXTRA_FIELD_LABELS to arrayOf("SSID"),
    EmergencyAlertActivity.EXTRA_FIELD_VALUES to arrayOf("UFED-4PC-0192")
)

@Composable
private fun EmergencyAlertPreview(advanced: Boolean, silenced: Boolean = false) {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = advanced) {
            EmergencyAlertScreen(
                content = previewContent,
                rawExtras = previewExtras,
                silenced = silenced,
                onSilence = {},
                onOpenDetection = {},
                onDismiss = {}
            )
        }
    }
}

@Preview(name = "Alert - simple", widthDp = 390, heightDp = 844)
@Composable
private fun EmergencyAlertSimplePreview() = EmergencyAlertPreview(advanced = false)

@Preview(name = "Alert - advanced", widthDp = 390, heightDp = 844)
@Composable
private fun EmergencyAlertAdvancedPreview() = EmergencyAlertPreview(advanced = true, silenced = true)

@Preview(name = "Alert - landscape", widthDp = 844, heightDp = 390)
@Composable
private fun EmergencyAlertLandscapePreview() = EmergencyAlertPreview(advanced = false)

@Preview(name = "Alert - font scale 2", widthDp = 390, heightDp = 844, fontScale = 2f)
@Composable
private fun EmergencyAlertLargeFontPreview() = EmergencyAlertPreview(advanced = false)

// endregion
