@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.flockyou.ui.screens

import com.flockyou.ui.theme.FlockTheme
import androidx.compose.animation.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.flockyou.monitoring.GnssSatelliteMonitor
import com.flockyou.monitoring.GnssSatelliteMonitor.*
import com.flockyou.monitoring.SatelliteDetectionHeuristics
import com.flockyou.monitoring.SatelliteMonitor
import com.flockyou.monitoring.SatelliteMonitor.*
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*

/**
 * Card showing API support status and Android version requirements
 */
@Composable
internal fun SatelliteApiSupportCard(
    state: SatelliteConnectionState?,
    isScanning: Boolean
) {
    val apiLevel = android.os.Build.VERSION.SDK_INT

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Api,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Android API Support",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // API Level
            ApiSupportRow(
                feature = "Device API Level",
                value = "API $apiLevel (Android ${getAndroidVersionName(apiLevel)})",
                supported = true
            )

            Spacer(modifier = Modifier.height(8.dp))

            // SatelliteManager (API 31+)
            ApiSupportRow(
                feature = "SatelliteManager",
                value = if (apiLevel >= 31) "Available (API 31+)" else "Requires API 31+",
                supported = apiLevel >= 31
            )

            // CellInfoNr NRARFCN (API 29+)
            ApiSupportRow(
                feature = "CellInfoNr (NRARFCN)",
                value = if (apiLevel >= 29) "Available (API 29+)" else "Requires API 29+",
                supported = apiLevel >= 29
            )

            // TelephonyCallback (API 31+)
            ApiSupportRow(
                feature = "TelephonyCallback",
                value = if (apiLevel >= 31) "Available (API 31+)" else "Requires API 31+",
                supported = apiLevel >= 31
            )

            // Satellite Modem State
            if (state != null) {
                ApiSupportRow(
                    feature = "Satellite Modem Detected",
                    value = if (state.satelliteManagerSupported) "Yes" else "No",
                    supported = state.satelliteManagerSupported
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            Divider()
            Spacer(modifier = Modifier.height(8.dp))

            // Data collection status
            Text(
                text = "Data Collection Status",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))

            val dataPoints = listOf(
                "Connection State" to (state?.isConnected != null),
                "Signal Strength" to (state?.signalStrength != null),
                "Network Name" to (state?.networkName != null),
                "Operator Name" to (state?.operatorName != null),
                "Frequency" to (state?.frequency != null),
                "NRARFCN" to (state?.nrarfcn != null),
                "Modem State" to (state != null && state.modemState != SatelliteMonitor.SatelliteModemState.UNKNOWN),
                "NTN Signal" to (state?.ntnSignalStrength != null)
            )

            dataPoints.forEach { (name, available) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 1.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = name,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    if (available) FlockTheme.colors.statusActive else FlockTheme.colors.statusInactive
                                )
                        )
                        Text(
                            text = if (available) "Available" else "N/A",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (available) FlockTheme.colors.statusActive else FlockTheme.colors.statusInactive
                        )
                    }
                }
            }

            if (!isScanning) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = FlockTheme.colors.statusDisabled.copy(alpha = 0.1f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Start scanning to collect satellite data",
                        modifier = Modifier.padding(8.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = FlockTheme.colors.statusDisabled
                    )
                }
            }
        }
    }
}

@Composable
private fun ApiSupportRow(
    feature: String,
    value: String,
    supported: Boolean
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = feature,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = if (supported) Icons.Default.CheckCircle else Icons.Default.Cancel,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = if (supported) FlockTheme.colors.statusActive else FlockTheme.colors.statusInactive
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelSmall,
                color = if (supported) FlockTheme.colors.statusActive else FlockTheme.colors.statusInactive
            )
        }
    }
}

private fun getAndroidVersionName(apiLevel: Int): String {
    return when (apiLevel) {
        26 -> "8.0 Oreo"
        27 -> "8.1 Oreo"
        28 -> "9 Pie"
        29 -> "10"
        30 -> "11"
        31 -> "12"
        32 -> "12L"
        33 -> "13"
        34 -> "14"
        35 -> "15"
        else -> if (apiLevel > 35) "$apiLevel+" else "$apiLevel"
    }
}

@Composable
internal fun SatelliteDeviceSupportCard() {
    Card(
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.PhoneAndroid,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Device Support",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = "T-Mobile Starlink (T-Satellite)",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "60+ compatible devices including Samsung Galaxy S24/S25, " +
                    "iPhone 14+, Google Pixel 8+, and most flagship phones.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "Skylo Emergency SOS",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Pixel 9, Pixel 9 Pro, Pixel 9 Pro XL, Pixel 9 Pro Fold, " +
                    "Pixel 10 series, Pixel Watch 4.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "Apple Emergency SOS (Globalstar)",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "iPhone 14, 15, 16 series, Apple Watch Ultra.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun SatelliteDetectionInfoCard() {
    Card(
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "About Satellite Monitoring",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = "This module monitors satellite connectivity for potential surveillance activity:",
                style = MaterialTheme.typography.bodyMedium
            )

            Spacer(modifier = Modifier.height(8.dp))

            val items = listOf(
                "Detects unexpected satellite connections",
                "Monitors for forced satellite handoffs",
                "Identifies unknown NTN networks",
                "Alerts on satellite in covered areas",
                "Checks for NTN parameter anomalies"
            )

            items.forEach { item ->
                Text(
                    text = "• $item",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
