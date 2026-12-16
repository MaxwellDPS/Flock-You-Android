package com.flockyou.ui.screens

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AirportShuttle
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.TheaterComedy
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.RogueWifiMonitor
import com.flockyou.ui.components.FindingCard
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.viz.TechGroups
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.flattenRawFields
import com.flockyou.ui.components.sensor.SensorAlertBanner
import com.flockyou.ui.components.sensor.SensorAnomalyCard
import com.flockyou.ui.components.sensor.SensorExplainerCard
import com.flockyou.ui.components.sensor.SensorHistoryStrip
import com.flockyou.ui.components.sensor.SensorHourBucket
import com.flockyou.ui.components.sensor.icon
import com.flockyou.ui.components.sensor.sensorRelativeTime
import com.flockyou.ui.components.toColor
import java.util.Locale

/*
 * Simple-mode building blocks of the Wi-Fi sensor screen (Wifi.dc.html): banners (not scanning, open threat, evil
 * twin), environment summary, 24 h strip, threat, flagged-network and event cards, explainer. The Scanning card is
 * in WifiSensorScanning.kt. Each card carries its own "Technical details" section, collapsed by default in both
 * modes. Screen-level technical details live in WifiSensorTechnical.kt.
 */

internal const val WIFI_TIME_PATTERN = "HH:mm:ss"
internal const val WIFI_DATE_TIME_PATTERN = "MMM d, HH:mm:ss"

/** "51.50740, -0.12780" (5 dp, as the old network card), or null without a fix. */
internal fun wifiLocation(lat: Double?, lon: Double?): String? =
    if (lat != null && lon != null) String.format(Locale.US, "%.5f, %.5f", lat, lon) else null

/** Environment text (the old hero / WiFi Environment card), used by the Scanning card summary. Pure. */
internal fun wifiEnvironmentText(env: RogueWifiMonitor.WifiEnvironmentStatus?): String = when {
    env == null -> "Not scanning"
    env.potentialEvilTwins > 0 -> "Evil twin detected!"
    env.suspiciousNetworks > 0 -> "${env.suspiciousNetworks} suspicious"
    else -> "Environment appears safe"
}

@Composable
internal fun WifiNotScanningBanner() {
    SensorAlertBanner(
        level = ThreatLevel.INFO,
        title = "Not scanning",
        body = "Start scanning to monitor Wi-Fi security.",
        actionLabel = null,
        onAction = null
    )
}

/** Evil-twin warning from the environment counters, shown when no anomaly banner is. */
@Composable
internal fun WifiEvilTwinBanner(evilTwins: Int) {
    SensorAlertBanner(
        level = ThreatLevel.HIGH,
        title = "Evil twin warning",
        body = "$evilTwins network names are broadcast by more than one access point. " +
            "Someone may be impersonating a network you trust.",
        actionLabel = null,
        onAction = null
    )
}

/** Pure: "MEDIUM · POSSIBLE EVIL TWIN" (+ " · 3 open" when there is more than one threat). */
internal fun wifiThreatBannerTitle(anomaly: RogueWifiMonitor.WifiAnomaly, openCount: Int): String = buildString {
    append(anomaly.severity.name)
    append(" · ")
    append(anomaly.type.displayName.uppercase(Locale.getDefault()))
    if (openCount > 1) append(" · $openCount open")
}

/**
 * The open-threat banner of Wifi.dc.html: the most severe Wi-Fi threat in its severity's container colours, its
 * plain description (with the network name) and "Open detection" when the threat is stored as a detection.
 */
@Composable
internal fun WifiThreatBanner(anomaly: RogueWifiMonitor.WifiAnomaly, openCount: Int, onOpen: (() -> Unit)?) {
    val body = remember(anomaly) {
        val ssid = anomaly.ssid?.takeIf { it.isNotBlank() }
        if (ssid != null && !anomaly.description.contains(ssid)) "\u201c$ssid\u201d: ${anomaly.description}" else anomaly.description
    }
    SensorAlertBanner(
        level = anomaly.severity,
        title = wifiThreatBannerTitle(anomaly, openCount),
        body = body,
        actionLabel = if (onOpen != null) "Open detection" else null,
        onAction = onOpen
    )
}

/** Pure: one plain-language line about the networks around you, for the Scanning card. Null before the first scan. */
internal fun wifiEnvironmentSummary(env: RogueWifiMonitor.WifiEnvironmentStatus?): String? {
    if (env == null) return null
    val parts = buildList {
        add(wifiEnvironmentText(env))
        add("${env.openNetworks} open")
        add("${env.hiddenNetworks} hidden")
        if (env.potentialEvilTwins > 0) {
            add("${env.potentialEvilTwins} possible evil twins")
            if (env.suspiciousNetworks > 0) add("${env.suspiciousNetworks} suspicious")
        }
    }
    return parts.joinToString(" · ")
}

/** The 24 h strip: bars in the Wi-Fi hue, hours with an anomaly in that anomaly's severity colour. */
@Composable
internal fun WifiHistoryCard(
    buckets: List<SensorHourBucket>,
    events24h: Int,
    anomalies24h: Int,
    onSeeAll: () -> Unit
) {
    val hue = DetectionProtocol.WIFI.toColor()
    val legend = listOf(
        "Events" to hue,
        "Medium" to ThreatLevel.MEDIUM.toColor(),
        "High" to ThreatLevel.HIGH.toColor(),
        "Critical" to ThreatLevel.CRITICAL.toColor()
    )
    SensorHistoryStrip(
        buckets = buckets,
        legend = legend,
        summary = "$events24h events · $anomalies24h threats",
        colorFor = { bucket ->
            val level = wifiLevelForSeverity(bucket.severity)
            if (level == null || level.severity <= ThreatLevel.INFO.severity) hue else level.toColor()
        },
        onSeeAll = onSeeAll,
        seeAllLabel = "All events"
    )
}

/** Effective threat score: the reporter's, else the type's base score. */
internal fun RogueWifiMonitor.WifiAnomaly.effectiveScore(): Int = threatScore ?: type.baseScore

/**
 * One WifiAnomaly. Simple: icon, type, SSID, time, severity, confidence + threat score, description.
 * Technical details: technical text, BSSID, signal, contributing factors, every related network; advanced adds
 * the location and time, and every field of the anomaly incl. the following analysis (RawFieldsSection).
 */
@Composable
internal fun WifiAnomalyItem(
    anomaly: RogueWifiMonitor.WifiAnomaly,
    onOpenDetection: (() -> Unit)? = null
) {
    val advanced = LocalAdvancedMode.current
    val details = remember(anomaly, advanced) {
        buildMap<String, Any?> {
            anomaly.bssid?.let { put("BSSID", it) }
            anomaly.rssi?.let { put("Signal", "$it dBm") }
            put("Threat score", "${anomaly.effectiveScore()}/100")
            if (anomaly.relatedNetworks.isNotEmpty()) put("Related networks", anomaly.relatedNetworks)
            if (advanced) {
                put("Location", wifiLocation(anomaly.latitude, anomaly.longitude))
                put("Detected at", UiTimeFormat.format(anomaly.timestamp, WIFI_DATE_TIME_PATTERN))
            }
        }
    }
    val subtitle = if (advanced) {
        listOfNotNull(anomaly.ssid, anomaly.bssid, anomaly.rssi?.let { "$it dBm" }).joinToString(" · ").ifEmpty { null }
    } else {
        anomaly.ssid
    }
    SensorAnomalyCard(
        icon = anomaly.type.icon(),
        title = anomaly.type.displayName,
        severity = anomaly.severity,
        confidence = "${anomaly.confidence.displayName} · threat score ${anomaly.effectiveScore()}/100",
        timestamp = anomaly.timestamp,
        description = anomaly.description,
        subtitle = subtitle,
        contributingFactors = anomaly.contributingFactors,
        technicalDetails = details,
        technicalText = anomaly.technicalDetails,
        rawObject = anomaly,
        onOpenDetection = onOpenDetection
    )
}

/**
 * One flagged network: lock icon, SSID or "(Hidden)", threat level, reason, signal and times seen. Technical
 * details (collapsed by default in both modes) list BSSID, frequency, security, first / last seen, times
 * seen and location; advanced shows them as groups (signal gauge, sighting span) and adds every field, folded.
 */
@Composable
internal fun WifiSuspiciousNetworkItem(network: RogueWifiMonitor.SuspiciousNetwork) {
    val advanced = LocalAdvancedMode.current
    val subtitle = remember(network, advanced) { if (advanced) "${network.reason} · ${network.bssid}" else network.reason }
    FindingCard(
        threatLevel = network.threatLevel,
        title = network.ssid.ifEmpty { "(Hidden)" },
        subtitle = subtitle,
        icon = if (network.isOpen) Icons.Filled.LockOpen else Icons.Filled.Lock,
        meta = "${network.rssi} dBm · seen ${network.seenCount}x"
    ) {
        TechnicalDetailsSection { adv ->
            if (adv) {
                val groups = remember(network) { wifiSuspiciousNetworkGroups(network) }
                TechGroups(groups)
                RawFieldsSection(obj = network, initiallyExpanded = false)
            } else {
                KeyValueRow(label = "BSSID", value = network.bssid)
                KeyValueRow(label = "Frequency", value = "${network.frequency} MHz")
                KeyValueRow(
                    label = "Security",
                    value = if (network.isOpen) "Open (No encryption)" else "Encrypted",
                    mono = false
                )
                KeyValueRow(label = "First seen", value = UiTimeFormat.format(network.firstSeen, WIFI_TIME_PATTERN))
                KeyValueRow(label = "Last seen", value = UiTimeFormat.format(network.lastSeen, WIFI_TIME_PATTERN))
                KeyValueRow(label = "Times seen", value = network.seenCount.toString())
                wifiLocation(network.latitude, network.longitude)?.let { KeyValueRow(label = "Location", value = it) }
            }
        }
    }
}

/** One rogue-WiFi timeline event; advanced shows it as groups under "Event fields", then every field (folded). */
@Composable
internal fun WifiEventItem(event: RogueWifiMonitor.WifiEvent) {
    val advanced = LocalAdvancedMode.current
    val time = remember(event.timestamp) { sensorRelativeTime(event.timestamp, System.currentTimeMillis()) }
    val subtitle = remember(event, advanced) {
        buildList {
            add(event.type.displayName)
            event.ssid?.let { add(it.ifEmpty { "(Hidden)" }) }
            if (advanced) event.bssid?.let { add(it) }
            event.rssi?.let { add("$it dBm") }
        }.joinToString(" · ")
    }
    FindingCard(
        threatLevel = event.threatLevel,
        title = event.title,
        subtitle = subtitle,
        icon = event.type.icon(),
        meta = time
    ) {
        Text(
            text = event.description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (advanced) {
            val rows = remember(event) { flattenRawFields(event) }
            val groups = remember(event) { wifiEventGroups(event) }
            TechnicalDetailsSection(title = "Event fields", visibleInSimpleMode = false) { _ ->
                TechGroups(groups)
                RawFieldsSection(fields = rows, title = "All event fields", initiallyExpanded = false)
            }
        }
    }
}

/**
 * "What this sensor watches": the plain-language paragraph of Wifi.dc.html, then one line per check (evil twin,
 * deauth, hidden cameras, surveillance van, following network, karma).
 */
@Composable
internal fun WifiAboutCard() {
    SensorExplainerCard(
        title = "What this sensor watches",
        body = "Hidden cameras, plate-reading cameras, fake hotspots (evil twins), deauthentication attacks, " +
            "forensic kits and networks that seem to follow you from place to place.",
        bullets = listOf(
            Icons.Filled.Groups to "Evil twin: one network name from several access points, which may be " +
                "impersonating a network you trust",
            Icons.Filled.Bolt to "Deauth attack: rapid disconnections that may push you onto a rogue access point",
            Icons.Filled.Videocam to "Hidden cameras: IoT cameras broadcasting Wi-Fi (Hikvision, Dahua and others)",
            Icons.Filled.DirectionsCar to "Surveillance van: mobile hotspots with surveillance-related names",
            Icons.Filled.AirportShuttle to "Following network: a network seen at several of your locations, which " +
                "may be tracking you",
            Icons.Filled.TheaterComedy to "Karma attack: an access point answering every network name your phone asks for"
        )
    )
}
