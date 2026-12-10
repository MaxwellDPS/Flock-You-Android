package com.flockyou.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.theme.*

/**
 * Gradient colours for a threat level: (top, middle). Both come from the level's accent token; the header
 * fades them into the surface.
 */
@Composable
private fun ThreatLevel.toGradientColors(): Pair<Color, Color> = toColor().let { Pair(it, it) }

/**
 * Get threat context text based on threat level and device type.
 */
private fun getThreatContextText(threatLevel: ThreatLevel, deviceType: DeviceType): String {
    val severityText = when (threatLevel) {
        ThreatLevel.CRITICAL -> "Critical severity"
        ThreatLevel.HIGH -> "High severity"
        ThreatLevel.MEDIUM -> "Medium severity"
        ThreatLevel.LOW -> "Low severity"
        ThreatLevel.INFO -> "Informational"
    }

    val deviceContext = when {
        deviceType in listOf(
            DeviceType.STINGRAY_IMSI,
            DeviceType.CELLEBRITE_FORENSICS,
            DeviceType.GRAYKEY_DEVICE
        ) -> "cell interception device detected"
        deviceType in listOf(
            DeviceType.FLOCK_SAFETY_CAMERA,
            DeviceType.LICENSE_PLATE_READER,
            DeviceType.PENGUIN_SURVEILLANCE,
            DeviceType.PIGVISION_SYSTEM
        ) -> "surveillance camera detected"
        deviceType in listOf(
            DeviceType.RAVEN_GUNSHOT_DETECTOR,
            DeviceType.SHOTSPOTTER,
            DeviceType.ULTRASONIC_BEACON
        ) -> "acoustic sensor detected"
        deviceType in listOf(
            DeviceType.AIRTAG,
            DeviceType.TILE_TRACKER,
            DeviceType.SAMSUNG_SMARTTAG,
            DeviceType.GENERIC_BLE_TRACKER,
            DeviceType.TRACKING_DEVICE
        ) -> "tracking device detected"
        deviceType in listOf(
            DeviceType.FLIPPER_ZERO,
            DeviceType.FLIPPER_ZERO_SPAM,
            DeviceType.WIFI_PINEAPPLE,
            DeviceType.HACKRF_SDR
        ) -> "hacking tool detected"
        deviceType in listOf(
            DeviceType.DRONE,
            DeviceType.HIDDEN_CAMERA,
            DeviceType.SMART_GLASSES,
            DeviceType.HIDDEN_TRANSMITTER
        ) -> "covert surveillance detected"
        deviceType in listOf(
            DeviceType.GNSS_SPOOFER,
            DeviceType.GNSS_JAMMER,
            DeviceType.RF_JAMMER
        ) -> "signal manipulation detected"
        deviceType in listOf(
            DeviceType.RING_DOORBELL,
            DeviceType.NEST_CAMERA,
            DeviceType.WYZE_CAMERA,
            DeviceType.ARLO_CAMERA
        ) -> "smart home camera nearby"
        deviceType == DeviceType.ROGUE_AP -> "rogue access point detected"
        deviceType == DeviceType.MAN_IN_MIDDLE -> "network attack detected"
        else -> "surveillance device detected"
    }

    return "$severityText - $deviceContext"
}

/**
 * Full-width gradient header for the detection info page displaying threat information.
 *
 * Features:
 * - Gradient background based on threat level (red for critical/high, orange for medium, green for low/info)
 * - Large threat badge with icon matching the device type
 * - Threat score prominently displayed (e.g., "85/100")
 * - Threat context text describing the severity and device type
 * - Pulsing animation for active critical detections
 * - Device type name and emoji
 *
 * @param threatLevel The severity level of the threat
 * @param threatScore The calculated threat score (0-100)
 * @param deviceType The type of detected device
 * @param isActive Whether the detection is currently active (enables pulsing animation for critical threats)
 * @param modifier Modifier for the composable
 */
@Composable
fun ThreatHeader(
    threatLevel: ThreatLevel,
    threatScore: Int,
    deviceType: DeviceType,
    isActive: Boolean,
    modifier: Modifier = Modifier
) {
    val (primaryColor, secondaryColor) = threatLevel.toGradientColors()
    val textColor = threatLevel.toTextColor()
    val pulseMillis = FlockTheme.motion.pulse
    // Same condition as before (active CRITICAL), compared by severity rather than identity/ordinal.
    val isCritical = threatLevel.severity >= ThreatLevel.CRITICAL.severity
    val shouldPulse = isActive && isCritical

    // Pulse (0..1) only while an active critical threat is shown; idle otherwise (no frames).
    // One full cycle = out and back, each half lasting pulseMillis, as before.
    // Read only in graphicsLayer / drawBehind lambdas.
    val pulse = rememberPulse(active = shouldPulse, periodMillis = pulseMillis * 2)
    val surfaceColor = MaterialTheme.colorScheme.surface

    val contextText = getThreatContextText(threatLevel, deviceType)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .drawBehind {
                val effectiveAlpha = if (shouldPulse) pulseAlphaOf(pulse.value) else 1f
                drawRect(
                    Brush.verticalGradient(
                        colors = listOf(
                            primaryColor.copy(alpha = 0.4f * effectiveAlpha),
                            secondaryColor.copy(alpha = 0.2f * effectiveAlpha),
                            surfaceColor.copy(alpha = 0.95f)
                        )
                    )
                )
            }
            .semantics {
                contentDescription = "Threat header showing ${threatLevel.displayName} threat level with score $threatScore out of 100 for ${deviceType.displayName}"
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Device type emoji and name row
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Text(
                    text = deviceType.emoji,
                    fontSize = 24.sp
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = deviceType.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Large threat badge with icon
            ThreatBadgeLarge(
                threatLevel = threatLevel,
                deviceType = deviceType,
                isActive = isActive,
                shouldPulse = shouldPulse,
                pulse = pulse,
                primaryColor = primaryColor
            )

            Spacer(modifier = Modifier.height(16.dp))

            // Threat score display
            ThreatScoreDisplay(
                threatScore = threatScore,
                primaryColor = textColor,
                shouldPulse = shouldPulse,
                pulse = pulse
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Threat context text
            Text(
                text = contextText,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = textColor,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() }
            )

            // Active indicator for critical threats
            if (isActive && isCritical) {
                Spacer(modifier = Modifier.height(8.dp))
                ActiveThreatIndicator(
                    pulse = pulse,
                    primaryColor = textColor
                )
            }
        }
    }
}

/**
 * Large threat badge with device icon and threat level text.
 */
@Composable
private fun ThreatBadgeLarge(
    threatLevel: ThreatLevel,
    deviceType: DeviceType,
    isActive: Boolean,
    shouldPulse: Boolean,
    pulse: State<Float>,
    primaryColor: Color
) {
    val icon = deviceType.toIcon()

    Surface(
        modifier = Modifier
            .size(80.dp)
            // Scale in the layer phase: no relayout per frame.
            .graphicsLayer {
                val scale = if (shouldPulse) pulseScaleOf(pulse.value) else 1f
                scaleX = scale
                scaleY = scale
            },
        shape = CircleShape,
        color = primaryColor.copy(alpha = 0.2f),
        shadowElevation = if (isActive) 8.dp else 4.dp
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxSize()
        ) {
            // Inner circle with icon
            Surface(
                modifier = Modifier.size(60.dp),
                shape = CircleShape,
                color = primaryColor.copy(alpha = 0.3f)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.fillMaxSize()
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = primaryColor,
                        modifier = Modifier.size(32.dp)
                    )
                }
            }
        }
    }

    Spacer(modifier = Modifier.height(8.dp))

    // Severity badge: same glyph + label + container as everywhere else
    ThreatBadge(threatLevel = threatLevel)
}

/**
 * Prominent threat score display.
 */
@Composable
private fun ThreatScoreDisplay(
    threatScore: Int,
    primaryColor: Color,
    shouldPulse: Boolean,
    pulse: State<Float>
) {

    Row(
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.Center
    ) {
        Text(
            text = "$threatScore",
            style = MaterialTheme.typography.displayMedium,
            fontWeight = FontWeight.Bold,
            color = primaryColor,
            modifier = Modifier.graphicsLayer {
                alpha = if (shouldPulse) pulseAlphaOf(pulse.value) else 1f
            }
        )
        Text(
            text = "/100",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = FlockTheme.spacing.sm)
        )
    }

    Text(
        text = "Threat Score",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/**
 * Active threat indicator with pulsing dot.
 */
@Composable
private fun ActiveThreatIndicator(
    pulse: State<Float>,
    primaryColor: Color
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        // Pulsing dot
        Box(
            modifier = Modifier
                .size(8.dp)
                .drawBehind {
                    drawCircle(primaryColor.copy(alpha = pulseAlphaOf(pulse.value)))
                }
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = "ACTIVE THREAT",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            // Only the dot pulses; the label stays at full contrast.
            color = primaryColor,
            letterSpacing = 1.sp
        )
    }
}

/** Pulse 0..1 -> alpha 1..0.7 (rest state, incl. reduced motion, is full opacity). */
private fun pulseAlphaOf(pulse: Float): Float = 1f - 0.3f * pulse

/** Pulse 0..1 -> scale 1..1.05. */
private fun pulseScaleOf(pulse: Float): Float = 1f + 0.05f * pulse

// ==================== PREVIEWS ====================

@Preview(showBackground = true, backgroundColor = 0xFF0D1117)
@Composable
private fun ThreatHeaderCriticalActivePreview() {
    FlockYouTheme {
        ThreatHeader(
            threatLevel = ThreatLevel.CRITICAL,
            threatScore = 95,
            deviceType = DeviceType.STINGRAY_IMSI,
            isActive = true
        )
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0D1117)
@Composable
private fun ThreatHeaderHighPreview() {
    FlockYouTheme {
        ThreatHeader(
            threatLevel = ThreatLevel.HIGH,
            threatScore = 78,
            deviceType = DeviceType.FLOCK_SAFETY_CAMERA,
            isActive = true
        )
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0D1117)
@Composable
private fun ThreatHeaderMediumPreview() {
    FlockYouTheme {
        ThreatHeader(
            threatLevel = ThreatLevel.MEDIUM,
            threatScore = 55,
            deviceType = DeviceType.HIDDEN_CAMERA,
            isActive = false
        )
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0D1117)
@Composable
private fun ThreatHeaderLowPreview() {
    FlockYouTheme {
        ThreatHeader(
            threatLevel = ThreatLevel.LOW,
            threatScore = 35,
            deviceType = DeviceType.RING_DOORBELL,
            isActive = true
        )
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0D1117)
@Composable
private fun ThreatHeaderInfoPreview() {
    FlockYouTheme {
        ThreatHeader(
            threatLevel = ThreatLevel.INFO,
            threatScore = 15,
            deviceType = DeviceType.BLUETOOTH_BEACON,
            isActive = false
        )
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0D1117)
@Composable
private fun ThreatHeaderFlipperZeroPreview() {
    FlockYouTheme {
        ThreatHeader(
            threatLevel = ThreatLevel.HIGH,
            threatScore = 72,
            deviceType = DeviceType.FLIPPER_ZERO_SPAM,
            isActive = true
        )
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0D1117)
@Composable
private fun ThreatHeaderTrackerPreview() {
    FlockYouTheme {
        ThreatHeader(
            threatLevel = ThreatLevel.MEDIUM,
            threatScore = 60,
            deviceType = DeviceType.AIRTAG,
            isActive = true
        )
    }
}
