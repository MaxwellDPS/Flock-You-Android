package com.flockyou.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NetworkWifi
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.SignalCellularOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.data.model.SignalStrength
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/**
 * Intuitive signal indicator showing text label (Strong/Medium/Weak) with simple icon.
 * More user-friendly than technical dBm values.
 */
@Composable
fun SignalIndicator(
    signal: SignalReading,
    modifier: Modifier = Modifier
) {
    val signalStrength = signal.strength
    val color = signalStrength.toColor()

    // Human-readable signal label
    val signalLabel = when (signalStrength) {
        SignalStrength.EXCELLENT -> "Strong"
        SignalStrength.GOOD -> "Strong"
        SignalStrength.MEDIUM -> "Medium"
        SignalStrength.WEAK -> "Weak"
        SignalStrength.VERY_WEAK -> "Weak"
        // A value without a category (GNSS dB-Hz, audio dB) is shown as the value itself
        SignalStrength.UNKNOWN -> signal.valueText ?: "Unknown"
    }

    // Simple icon based on signal strength (using available material icons)
    val signalIcon = when (signalStrength) {
        SignalStrength.EXCELLENT, SignalStrength.GOOD -> Icons.Default.NetworkWifi
        SignalStrength.MEDIUM -> Icons.Default.SignalCellularAlt
        SignalStrength.WEAK, SignalStrength.VERY_WEAK -> Icons.Default.SignalCellularAlt
        SignalStrength.UNKNOWN -> Icons.Default.SignalCellularOff
    }

    // One description for icon + word: "Signal -44 dBm, Excellent", "Signal 38 dB-Hz", "Signal unknown".
    // The bar icon and its colour are decorative.
    val spoken = signalContentDescription(signal)

    Row(
        modifier = modifier.clearAndSetSemantics {
            contentDescription = spoken
        },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = signalIcon,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(FlockTheme.sizes.iconXs)
        )

        Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))

        Text(
            text = signalLabel,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = color
        )
    }
}

// ==================== PREVIEWS ====================

@Composable
private fun SignalIndicatorGallery() {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        SignalIndicator(signal = SignalReading("-44 dBm", SignalStrength.EXCELLENT))
        SignalIndicator(signal = SignalReading("-65 dBm", SignalStrength.MEDIUM))
        SignalIndicator(signal = SignalReading("-88 dBm", SignalStrength.VERY_WEAK))
        SignalIndicator(signal = SignalReading("38 dB-Hz", SignalStrength.UNKNOWN))
        SignalIndicator(signal = SignalReading.UNKNOWN)
    }
}

@Preview(name = "SignalIndicator - dark")
@Composable
private fun SignalIndicatorDarkPreview() {
    FlockYouTheme { SignalIndicatorGallery() }
}

@Preview(name = "SignalIndicator - light")
@Composable
private fun SignalIndicatorLightPreview() {
    FlockYouTheme(darkTheme = false) { SignalIndicatorGallery() }
}
