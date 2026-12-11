package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.flockyou.monitoring.SatelliteMonitor
import com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider
import com.flockyou.ui.components.ExpandableSection
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.sensor.SensorExplainerCard
import com.flockyou.ui.theme.FlockTheme

/** "What this sensor watches" for Satellite + GNSS, with the list of checks. */
@Composable
internal fun SatelliteExplainer(title: String = "What this sensor watches") {
    SensorExplainerCard(
        title = title,
        body = "Unexpected switches to satellite networks, which can mean your mobile signal is being blocked, " +
            "and GPS spoofing or jamming that fakes or hides your position.",
        bullets = listOf(
            Icons.Filled.SatelliteAlt to "Detects unexpected satellite connections",
            Icons.Filled.SwapHoriz to "Monitors for forced satellite handoffs",
            Icons.Filled.Public to "Identifies unknown NTN networks",
            Icons.Filled.SignalCellularAlt to "Alerts on satellite use where the mobile network is good",
            Icons.Filled.Tune to "Checks for NTN parameter anomalies"
        )
    )
}

/**
 * Which phones support which satellite service (static), with this phone's own result. Collapsed in simple
 * mode, expanded in advanced mode.
 */
@Composable
internal fun SatelliteDeviceSupportSection(deviceSupported: Boolean, advanced: Boolean) {
    ExpandableSection(
        title = "Device support",
        initiallyExpanded = advanced,
        icon = Icons.Filled.PhoneAndroid,
        subtitle = if (deviceSupported) "This phone reports a satellite modem" else "No satellite modem reported"
    ) {
        KeyValueRow(label = "This phone", value = if (deviceSupported) "Satellite-capable" else "Not detected", mono = false)
        DEVICE_SUPPORT.forEach { (service, devices) ->
            Column(modifier = Modifier.padding(top = FlockTheme.spacing.sm)) {
                Text(
                    text = service,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = devices,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private val DEVICE_SUPPORT: List<Pair<String, String>> = listOf(
    "T-Mobile Starlink (T-Satellite)" to
        "60+ compatible devices including Samsung Galaxy S24/S25, iPhone 14+, Google Pixel 8+, and most flagship phones.",
    "Skylo Emergency SOS" to
        "Pixel 9, Pixel 9 Pro, Pixel 9 Pro XL, Pixel 9 Pro Fold, Pixel 10 series, Pixel Watch 4.",
    "Apple Emergency SOS (Globalstar)" to "iPhone 14, 15, 16 series, Apple Watch Ultra."
)

/** Static facts about the connected provider (shown in both modes). */
internal fun satProviderInfoRows(provider: SatelliteProvider): List<Pair<String, String>> = when (provider) {
    SatelliteProvider.STARLINK -> listOf(
        "Constellation" to "~6,000+ satellites",
        "D2D satellites" to "~650 (Jan 2026)",
        "Orbital speed" to "17,000 mph",
        "Pass duration" to "~10-15 min"
    )
    SatelliteProvider.SKYLO -> listOf(
        "Technology" to "NB-IoT NTN",
        "Modem" to "Exynos 5400 / MT T900",
        "Partner" to "Garmin Response",
        "Free period" to "2 years included"
    )
    SatelliteProvider.GLOBALSTAR -> listOf(
        "Constellation" to "24 satellites",
        "Coverage" to "Emergency SOS",
        "Partner" to "Apple iPhone"
    )
    else -> listOf("Status" to "Monitoring")
}

/**
 * Typical, not measured, values for the provider: the orbit the provider is known to use, the round-trip
 * range the monitor expects for that orbit ([SatelliteMonitor.OrbitType.expectedRttRangeMs]), the orbit
 * altitude, and generic 3GPP Rel-17 NTN messaging figures. Advanced mode only, always labelled "typical".
 */
internal fun satTypicalProviderRows(provider: SatelliteProvider): List<Pair<String, String>> {
    val orbit = satExpectedOrbit(provider)
    val altitude = when (provider) {
        SatelliteProvider.STARLINK -> "~540 km"
        SatelliteProvider.IRIDIUM -> "~780 km"
        SatelliteProvider.GLOBALSTAR -> "~1,414 km"
        SatelliteProvider.INMARSAT -> "~35,786 km (geostationary)"
        else -> null
    }
    return buildList {
        add("Orbit" to orbit.displayName)
        if (orbit != SatelliteMonitor.OrbitType.UNKNOWN) {
            val range = orbit.expectedRttRangeMs
            add("Round-trip latency" to "${range.first}-${range.last} ms")
        }
        altitude?.let { add("Orbit altitude" to it) }
        add("HARQ processes" to "32")
        add("Message send time" to "~10-60 s")
    }
}

/** The orbit a provider is expected to use; also drives the RTT / orbit validation banner. */
internal fun satExpectedOrbit(provider: SatelliteProvider): SatelliteMonitor.OrbitType = when (provider) {
    SatelliteProvider.STARLINK, SatelliteProvider.SKYLO,
    SatelliteProvider.GLOBALSTAR, SatelliteProvider.AST_SPACEMOBILE,
    SatelliteProvider.LYNK, SatelliteProvider.IRIDIUM -> SatelliteMonitor.OrbitType.LEO
    SatelliteProvider.INMARSAT -> SatelliteMonitor.OrbitType.GEO
    SatelliteProvider.UNKNOWN -> SatelliteMonitor.OrbitType.UNKNOWN
}
