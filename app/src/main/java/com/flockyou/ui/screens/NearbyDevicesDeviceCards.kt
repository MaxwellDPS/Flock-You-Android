package com.flockyou.ui.screens

// Shared Nearby helpers: RSSI colour and wording. The device row itself is NearbyDeviceRow.kt.
// The ultrasonic ("Audio") content that used to live here moved to the Ultrasonic sensor screen
// (UltrasonicDetectionScreen.kt), the GNSS and Sat content to the Satellite sensor screen.

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import com.flockyou.ui.theme.FlockTheme

/** Icon tint for a seen device, by RSSI band (fy-signal-* tokens). */
@Composable
@ReadOnlyComposable
internal fun rssiToColor(rssi: Int): Color {
    val colors = FlockTheme.colors
    return when {
        rssi >= -50 -> colors.signalExcellent
        rssi >= -60 -> colors.signalGood
        rssi >= -70 -> colors.signalMedium
        rssi >= -80 -> colors.signalWeak
        else -> colors.signalVeryWeak
    }
}

/** Plain-language wording of a seen device's RSSI. */
internal fun rssiToDescription(rssi: Int): String {
    return when {
        rssi >= -50 -> "Excellent, very close"
        rssi >= -60 -> "Good"
        rssi >= -70 -> "Medium"
        rssi >= -80 -> "Weak"
        else -> "Very weak, far away"
    }
}
