package com.flockyou.ui.components.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * Detection category enum representing the seven detection protocols
 */
enum class DetectionCategory {
    CELLULAR,
    SATELLITE,
    BLE,
    WIFI,
    GNSS,
    RF,
    AUDIO
}

/**
 * Get the appropriate Material icon for the detection category
 */
fun DetectionCategory.toIcon(): ImageVector = when (this) {
    DetectionCategory.CELLULAR -> Icons.Default.CellTower
    DetectionCategory.SATELLITE -> Icons.Default.SatelliteAlt
    DetectionCategory.BLE -> Icons.Default.Bluetooth
    DetectionCategory.WIFI -> Icons.Default.Wifi
    DetectionCategory.GNSS -> Icons.Default.GpsFixed
    DetectionCategory.RF -> Icons.Default.Radio
    DetectionCategory.AUDIO -> Icons.Default.Mic
}

// ==================== Previews ====================

