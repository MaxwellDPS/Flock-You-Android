package com.flockyou.ui.screens

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.flockyou.ui.components.ExpandableSection
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.sensor.SensorExplainerCard

/** "What this sensor watches" for Satellite + GNSS, with the list of checks. */
@Composable
internal fun SatelliteExplainer(title: String = "What this sensor watches") {
    SensorExplainerCard(
        title = title,
        body = "Unexpected switches to satellite networks, which can mean your mobile signal is being blocked, " +
            "and GPS spoofing or jamming that fakes or hides your position.",
        bullets = listOf(
            Icons.Filled.SatelliteAlt to "Detects unexpected satellite connections",
            Icons.Filled.SwapHoriz to "Flags repeated switching to satellite",
            Icons.Filled.Public to "Flags satellite network names it cannot match to a known provider",
            Icons.Filled.SignalCellularAlt to "Alerts on satellite use where the mobile network is good",
            Icons.Filled.Tune to "Flags a satellite network name on a terrestrial 5G frequency",
            Icons.Filled.Warning to "Compares a switch to satellite with cellular anomalies, reported jamming and known mobile cells"
        )
    )
}

/**
 * What this phone itself declares about satellite support. No list of phone models or services is shown: nothing
 * on the device can verify one. Collapsed in simple mode, expanded in advanced mode.
 */
@Composable
internal fun SatelliteDeviceSupportSection(deviceSupported: Boolean, advanced: Boolean) {
    ExpandableSection(
        title = "Device support",
        initiallyExpanded = advanced,
        icon = Icons.Filled.PhoneAndroid,
        subtitle = if (deviceSupported) "This phone declares satellite support" else "This phone declares no satellite support"
    ) {
        KeyValueRow(label = "This phone", value = if (deviceSupported) "Declares satellite support" else "No satellite support declared", mono = false)
        Text(
            text = "Read from the phone: its satellite telephony feature, or its satellite service answering that it " +
                "is supported. Whether a service is available also depends on your carrier, plan and region, which " +
                "the app cannot check. If you have one, say so under Detection settings > Satellite, so that its " +
                "connections are shown as expected.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
