package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhonelinkRing
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Store
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.UltrasonicDetector
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.components.color
import com.flockyou.ui.components.sensor.SensorAlertBanner
import com.flockyou.ui.components.sensor.SensorAnomalyCard
import com.flockyou.ui.components.sensor.SensorExplainerCard
import com.flockyou.ui.components.sensor.icon
import com.flockyou.ui.theme.FlockTheme

// Sections of the Ultrasonic sensor screen (UltrasonicDetectionScreen.kt, design Ultrasonic.dc.html): banners,
// microphone notice, spectrum card, event rows, anomaly cards and the explainers. The Beacons heard list and the
// screen's Technical details are in UltrasonicSensorTechnical.kt.

/** The system refused the microphone foreground-service type: background listening is silenced. */
@Composable
internal fun UltrasonicMicRefusedBanner() {
    SensorAlertBanner(
        level = ThreatLevel.MEDIUM,
        title = "Microphone blocked in the background",
        body = "Android did not give the scanner the microphone, so ultrasonic listening stops while the app " +
            "is in the background. Keep Flock-You open, or check that the microphone permission is allowed.",
        actionLabel = null,
        onAction = null
    )
}

/** Scanning is stopped: nothing is being listened to. */
@Composable
internal fun UltrasonicNotScanningBanner() {
    SensorAlertBanner(
        level = ThreatLevel.INFO,
        title = "Not scanning",
        body = "Start scanning to detect ultrasonic beacons.",
        actionLabel = null,
        onAction = null
    )
}

/**
 * Shown after the header switch refused to turn ultrasonic detection on: it needs the Privacy-screen consent
 * and the microphone permission first. The switch stays off.
 */
@Composable
internal fun UltrasonicConsentNotice(onOpenPrivacy: () -> Unit) {
    SensorAlertBanner(
        level = ThreatLevel.LOW,
        title = "Ultrasonic detection needs your OK",
        body = "Listening for beacons uses the microphone. Give consent in Privacy settings and allow the " +
            "microphone permission, then turn this sensor on.",
        actionLabel = "Open Privacy settings",
        onAction = onOpenPrivacy
    )
}

/**
 * Microphone notice at the top of the screen (design: Ultrasonic.dc.html): what is listened to, how often, and that
 * audio never leaves the phone. The live monitor state, active beacon count and last scan are in the screen's
 * Technical details; the header pill carries the state.
 */
@Composable
internal fun UltrasonicMicNotice() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = Icons.Filled.Mic,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(FlockTheme.sizes.iconMd)
            )
            Text(
                // The analysed band starts at 17.5 kHz (DetectionConstants / ThresholdMapping
                // defaults), and the microphone is opened in windows (scan timing settings,
                // default 5 s every 20 s), so a single short burst can fall between them
                text = "Listens for near-ultrasonic sound (17.5–22 kHz, inaudible to most adults) in windows " +
                    "of a few seconds (by default 5 s every 20 s), so a single short burst between windows is " +
                    "missed. Audio is analysed on the phone and never recorded or stored.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

/** "Ultrasonic activity detected" banner (the old activity card), worded for the current threat level. */
@Composable
internal fun UltrasonicActivityBanner(status: UltrasonicDetector.UltrasonicStatus) {
    val count = status.activeBeaconCount
    SensorAlertBanner(
        level = status.threatLevel,
        title = "${status.threatLevel.displayName} · $count beacon${if (count == 1) "" else "s"}",
        body = "Ultrasonic activity detected. This may indicate cross-device tracking beacons from TV, radio, " +
            "or retail tracking systems.",
        actionLabel = null,
        onAction = null
    )
}

/**
 * "Last 10 minutes": the 18–22 kHz band in [ULTRASONIC_SPECTRUM_BUCKETS] bars. A bar where a beacon was heard in
 * the window is drawn in the sensor hue, as tall as the beacon stood above the noise floor; the rest are idle
 * bars. Bars are worked out off the main thread ([orderUltrasonicLists]); drawn in one static pass, no animation.
 */
@Composable
internal fun UltrasonicSpectrumCard(bars: List<UltrasonicSpectrumBar>, heardHz: List<Int>) {
    val hue = FlockTheme.colors.protocolAudio
    val idle = MaterialTheme.colorScheme.outlineVariant
    val gap = FlockTheme.spacing.xxs
    val corner = FlockTheme.spacing.xxs
    val description = remember(heardHz) {
        if (heardHz.isEmpty()) {
            "Ultrasonic level by frequency, nothing heard in the last 10 minutes"
        } else {
            "Ultrasonic level by frequency, beacons near " + heardHz.joinToString(", ") { formatKhz(it) }
        }
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(FlockTheme.sizes.touchTarget + FlockTheme.spacing.xl)
                    .clearAndSetSemantics { contentDescription = description }
                    .drawBehind {
                        if (bars.isEmpty()) return@drawBehind
                        val g = gap.toPx()
                        val w = (size.width - g * (bars.size - 1)) / bars.size
                        val r = CornerRadius(corner.toPx(), corner.toPx())
                        bars.forEachIndexed { i, bar ->
                            val h = size.height * bar.fraction
                            drawRoundRect(
                                color = if (bar.heard) hue else idle,
                                topLeft = Offset(i * (w + g), size.height - h),
                                size = Size(w, h),
                                cornerRadius = r
                            )
                        }
                    }
            )
            Row(modifier = Modifier.fillMaxWidth()) {
                BandAxisLabel("18 kHz", Modifier.weight(1f))
                BandAxisLabel("20 kHz", Modifier.weight(1f), Alignment.CenterHorizontally)
                BandAxisLabel("22 kHz", Modifier.weight(1f), Alignment.End)
            }
        }
    }
}

@Composable
private fun BandAxisLabel(text: String, modifier: Modifier, align: Alignment.Horizontal = Alignment.Start) {
    Column(modifier = modifier, horizontalAlignment = align) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * One timeline event: type icon, title, time, description, frequency, and a threat badge for anomalies.
 * Advanced mode adds every remaining field (type, id, exact Hz, threat level, anomaly flag, location).
 */
@Composable
internal fun UltrasonicEventRow(event: UltrasonicDetector.UltrasonicEvent) {
    val advanced = LocalAdvancedMode.current
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = FlockTheme.sizes.touchTarget)
                // One TalkBack node per event: title, time, description, frequency and level.
                .semantics(mergeDescendants = true) {}
                .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md),
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = event.type.icon(),
                contentDescription = null,
                tint = if (event.isAnomaly) ultrasonicThreatTone(event.threatLevel).color()
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(FlockTheme.sizes.iconMd)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = event.title,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = ultrasonicTime(event.timestamp).orEmpty(),
                        style = FlockTheme.typography.dataSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (event.description.isNotBlank()) {
                    Text(
                        text = event.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (event.frequency != null || event.isAnomaly) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        event.frequency?.let { hz ->
                            Text(
                                text = if (advanced) formatHzWithKhz(hz) else formatKhz(hz),
                                style = FlockTheme.typography.dataSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        if (event.isAnomaly) ThreatBadge(threatLevel = event.threatLevel, compact = true)
                    }
                }
                if (advanced) {
                    Text(
                        text = buildString {
                            append(event.type.name)
                            append(" · ").append(event.type.displayName)
                            append(" · threat ").append(event.threatLevel.name)
                            append(" · anomaly ").append(if (event.isAnomaly) "yes" else "no")
                            formatLatLon5(event.latitude, event.longitude)?.let { append(" · ").append(it) }
                            append(" · ").append(ultrasonicDateTime(event.timestamp) ?: event.timestamp.toString())
                            append(" · id ").append(event.id)
                        },
                        style = FlockTheme.typography.dataSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/**
 * Anomaly card on the shared [SensorAnomalyCard]: type icon, type, time, confidence, description, severity.
 * Technical details hold the technical text, frequency, amplitude, contributing factors and location; advanced
 * mode adds every field of the anomaly, including the full beacon analysis.
 */
@Composable
internal fun UltrasonicAnomalyItem(anomaly: UltrasonicDetector.UltrasonicAnomaly) {
    val details = remember(anomaly) {
        buildMap<String, Any?> {
            put("Frequency", anomaly.frequency?.let { formatHzWithKhz(it) })
            put("Amplitude", anomaly.amplitudeDb?.let { formatDb(it) })
            put("Location", formatLatLon5(anomaly.latitude, anomaly.longitude))
            put("Confidence", anomaly.confidence.displayName)
            put("Type", anomaly.type.name)
            put("Base score", anomaly.type.baseScore)
            put("Time", ultrasonicDateTime(anomaly.timestamp))
            put("Id", anomaly.id)
        }
    }
    SensorAnomalyCard(
        icon = anomaly.type.icon(),
        title = anomaly.type.displayName,
        subtitle = anomaly.frequency?.let { formatKhz(it) },
        severity = anomaly.severity,
        confidence = anomaly.confidence.displayName.substringBefore(" "),
        timestamp = anomaly.timestamp,
        description = anomaly.description,
        contributingFactors = anomaly.contributingFactors,
        technicalText = anomaly.technicalDetails,
        technicalDetails = details,
        rawObject = anomaly
    )
}

/** Privacy explainer: what happens to the audio. */
@Composable
internal fun UltrasonicPrivacyCard() {
    SensorExplainerCard(
        title = "Privacy protected",
        body = "Audio is analysed in memory for its frequencies only, wiped after each frame, and never stored or transmitted.",
        bullets = listOf(
            Icons.Filled.Shield to "Analysed on this phone, in real time",
            Icons.Filled.Lock to "No recordings are kept",
            Icons.Filled.Mic to "Listens in short windows to save battery"
        )
    )
}

/**
 * "What this sensor watches": a plain paragraph under a section title, as drawn. Advanced mode adds what
 * such signals are used for and what the sensor cannot tell.
 */
@Composable
internal fun UltrasonicWatchesSection() {
    val advanced = LocalAdvancedMode.current
    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        Text(
            text = "Inaudible tones just above the range of hearing (about 17.5–22 kHz). Some adverts, apps and " +
                "shops use such tones as beacons that an app with microphone access can pick up.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (advanced) {
            Text(
                text = "The sensor measures a tone's frequency, duration and on/off pattern. It does not decode " +
                    "it and cannot tell who emits it; ordinary electronics also produce tones in this range. " +
                    "Systems that only listen emit nothing and cannot be detected. Such signals are used to:",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            ULTRASONIC_USES.forEach { (icon, text) ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(FlockTheme.sizes.iconSm)
                    )
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

private val ULTRASONIC_USES = listOf(
    Icons.Filled.PhonelinkRing to "Track users across devices (TV to phone)",
    Icons.Filled.Tv to "Attribute advertising effectiveness (TV ad tracking beacons)",
    Icons.Filled.Store to "Monitor retail location and behavior",
    Icons.Filled.SyncAlt to "Enable cross-device login and authentication",
    Icons.Filled.Campaign to "Link online and offline activity",
    Icons.Filled.Fingerprint to "Audio fingerprinting"
)

/** A carrier's measured signal label, in its tone. */
@Composable
internal fun UltrasonicSourceText(source: String) {
    Text(
        text = source,
        style = MaterialTheme.typography.bodySmall,
        fontWeight = FontWeight.Medium,
        color = ultrasonicSourceTone(source).color()
    )
}

/** "1 beacon" / "3 beacons". */
internal fun ultrasonicCountLabel(count: Int, noun: String): String =
    "$count $noun${if (count == 1) "" else "s"}"

/** Tone for the header status pill. */
internal fun ultrasonicHeaderTone(
    microphoneRefused: Boolean,
    enabled: Boolean,
    status: UltrasonicDetector.UltrasonicStatus?,
    serviceScanning: Boolean
): Pair<String, StatusTone> = when {
    !enabled -> "Off" to StatusTone.DISABLED
    !serviceScanning -> "Not scanning" to StatusTone.INACTIVE
    microphoneRefused -> "Mic blocked" to StatusTone.WARNING
    status?.captureHealthy == false -> "No audio" to StatusTone.WARNING
    status?.ultrasonicActivityDetected == true -> "Signal" to ultrasonicThreatTone(status.threatLevel)
    status?.isScanning == true -> "Listening" to StatusTone.ACTIVE
    else -> "Waiting" to StatusTone.INACTIVE
}
