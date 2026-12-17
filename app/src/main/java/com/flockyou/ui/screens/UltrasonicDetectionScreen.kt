package com.flockyou.ui.screens

import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.History
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.MicPermissionState
import com.flockyou.ui.components.openAppPermissionSettings
import com.flockyou.ui.components.rememberMicrophonePermissionRequest
import com.flockyou.ui.components.toColor
import com.flockyou.ui.components.sensor.SensorAlertBanner
import com.flockyou.ui.components.sensor.SensorEmptyState
import com.flockyou.ui.components.sensor.SensorHeaderStatus
import com.flockyou.ui.components.sensor.SensorHistoryStrip
import com.flockyou.ui.components.sensor.SensorScreen
import com.flockyou.ui.components.sensor.sensorSection
import com.flockyou.ui.components.sensor.sensorSectionHeader
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Ultrasonic sensor screen on the shared [SensorScreen] scaffold.
 *
 * Shows near-ultrasonic (17.5–22 kHz) carriers the detector measured: their frequency, duration, on/off
 * pattern and where they were heard. No carrier is attributed to a company. It also carries the
 * content of the old Nearby "Audio" segment.
 *
 * Laid out as docs/ui-rework/designs/Ultrasonic.dc.html. Simple mode, in order: header status and switch, banners
 * (consent, microphone refused, not scanning, activity), the microphone notice, "Last 10 minutes" spectrum,
 * "Beacons heard", anomalies (only when there are any), "What this sensor watches" and a collapsed Technical
 * details row. Advanced mode is a superset: every beacon row opened with all its fields, identifiers (exact Hz,
 * dBFS, ids), the anomalies section even when empty, Technical details expanded with every raw field, the last
 * 24 hours strip, every event, the privacy explainer, the known-frequency table and the detector's diagnostics
 * (advanced-data-manifest sections 4 (Audio), 10 and 15h).
 *
 * Lists are de-duplicated and ordered on Dispatchers.Default ([orderUltrasonicLists]), never in composition.
 * Nothing animates.
 */
@Composable
fun UltrasonicDetectionScreen(
    viewModel: MainViewModel,
    onNavigateBack: () -> Unit,
    onNavigate: (Route) -> Unit = {}
) {
    // Only the ultrasonic slice: other sensors' IPC ticks do not recompose this screen.
    val state by viewModel.ultrasonicState.collectAsStateWithLifecycle()
    val enabledMap by viewModel.sensorEnabledState.collectAsStateWithLifecycle()
    val enabled = enabledMap[DetectionProtocol.AUDIO] ?: false
    val advanced = LocalAdvancedMode.current

    // Set when the header switch refused to turn the sensor on (consent or microphone missing).
    var consentRefused by rememberSaveable { mutableStateOf(false) }

    // Microphone asked in context: with consent already given but RECORD_AUDIO missing, the switch shows the
    // system dialog and retries the same enable call on grant. Without consent the refused call below shows
    // UltrasonicConsentNotice as before; nothing listens without consent.
    val consentFlow = remember(viewModel) {
        viewModel.privacySettingsRepository.settings
            .map { it.ultrasonicConsentAcknowledged }
            .distinctUntilChanged()
    }
    val consentGiven by consentFlow.collectAsStateWithLifecycle(initialValue = false)
    // Null, or how the last in-context microphone request was refused.
    var micDenial by rememberSaveable { mutableStateOf<MicPermissionState?>(null) }
    val context = LocalContext.current
    val micRequest = rememberMicrophonePermissionRequest { granted, permanent ->
        if (granted) {
            micDenial = null
            val applied = viewModel.setSensorEnabled(DetectionProtocol.AUDIO, true)
            consentRefused = !applied
        } else {
            micDenial = MicPermissionState.of(granted = false, permanentlyDenied = permanent)
        }
    }

    val noiseFloor = state.status?.noiseFloorDb
    val lists by produceState(UltrasonicLists(), state.beacons, state.anomalies, state.events, advanced, noiseFloor) {
        val beacons = state.beacons
        val anomalies = state.anomalies
        val events = state.events
        value = withContext(Dispatchers.Default) {
            orderUltrasonicLists(
                beacons,
                anomalies,
                events,
                allEvents = advanced,
                now = System.currentTimeMillis(),
                noiseFloorDb = noiseFloor
            )
        }
    }
    val rawCounts = remember(state.anomalies, state.beacons, state.events) {
        UltrasonicRawCounts(state.anomalies.size, state.beacons.size, state.events.size)
    }
    val historySummary = remember(state.history24h) {
        val total = state.history24h.sumOf { it.count.coerceAtLeast(0) }
        val anomalyHours = state.history24h.count { it.severity != null && it.severity > ThreatLevel.INFO.severity }
        buildString {
            append(ultrasonicCountLabel(total, "event"))
            if (anomalyHours > 0) append(" · ").append(ultrasonicCountLabel(anomalyHours, "hour")).append(" with anomalies")
        }
    }

    val status = state.status
    val (statusLabel, statusTone) = ultrasonicHeaderTone(state.microphoneRefused, enabled, status, state.isScanning)

    SensorScreen(
        title = "Ultrasonic",
        onNavigateBack = onNavigateBack,
        status = SensorHeaderStatus(statusLabel, statusTone),
        enabled = enabled,
        onEnabledChange = { want ->
            if (want && consentGiven && !micRequest.isGranted()) {
                consentRefused = false
                micRequest.launch()
            } else {
                val applied = viewModel.setSensorEnabled(DetectionProtocol.AUDIO, want)
                consentRefused = want && !applied
                if (want && applied) micDenial = null
            }
        },
        hue = DetectionProtocol.AUDIO.toColor()
    ) {
        if (consentRefused && !enabled) {
            sensorSection(key = "us-consent", contentType = "banner") {
                UltrasonicConsentNotice(onOpenPrivacy = { onNavigate(Route.Privacy) })
            }
        }
        if (state.microphoneRefused) {
            sensorSection(key = "us-mic-refused", contentType = "banner") { UltrasonicMicRefusedBanner() }
        }
        // The detector opened the microphone but got silence or read errors: it hears nothing
        val captureIssue = status?.takeIf { enabled && !it.captureHealthy }?.captureIssue
        if (captureIssue != null && !state.microphoneRefused) {
            sensorSection(key = "us-capture-issue", contentType = "banner") {
                SensorAlertBanner(
                    level = ThreatLevel.LOW,
                    title = "Microphone is not delivering audio",
                    body = captureIssue,
                    actionLabel = null,
                    onAction = null
                )
            }
        }
        val denial = micDenial
        if (denial != null && !enabled) {
            // The switch asked for the microphone and was refused: the existing refused notice (unless the
            // service already shows it), plus a way to system settings when Android no longer asks.
            if (!state.microphoneRefused) {
                sensorSection(key = "us-mic-denied", contentType = "banner") { UltrasonicMicRefusedBanner() }
            }
            if (denial == MicPermissionState.PERMANENTLY_DENIED) {
                sensorSection(key = "us-mic-blocked", contentType = "banner") {
                    SensorAlertBanner(
                        level = ThreatLevel.LOW,
                        title = "Microphone permission is blocked",
                        body = "Android no longer asks for the microphone. Allow it in system settings, then turn " +
                            "Ultrasonic on again.",
                        actionLabel = "Open settings",
                        onAction = { openAppPermissionSettings(context) }
                    )
                }
            }
            if (advanced) {
                sensorSection(key = "us-mic-permission", contentType = "key-value") {
                    KeyValueRow(label = "Microphone permission", value = denial.label)
                }
            }
        }
        if (!state.isScanning) {
            sensorSection(key = "us-not-scanning", contentType = "banner") { UltrasonicNotScanningBanner() }
        }
        if (status != null && status.ultrasonicActivityDetected) {
            sensorSection(key = "us-activity", contentType = "banner") { UltrasonicActivityBanner(status) }
        }

        // Microphone notice
        sensorSection(key = "us-mic-notice", contentType = "notice") { UltrasonicMicNotice() }

        // Last 10 minutes
        sensorSectionHeader(key = "us-spectrum-header", title = "Last 10 minutes")
        sensorSection(key = "us-spectrum", contentType = "spectrum") {
            UltrasonicSpectrumCard(bars = lists.spectrum, heardHz = lists.spectrumHeardHz)
        }

        // Beacons heard
        sensorSectionHeader(
            key = "us-beacons-header",
            title = if (lists.beaconRows.isEmpty()) "Beacons heard" else "Beacons heard (${lists.beaconRows.size})"
        )
        if (lists.beaconRows.isEmpty()) {
            sensorSection(key = "us-beacons-empty", contentType = "empty") {
                SensorEmptyState(
                    icon = Icons.Filled.CheckCircle,
                    title = "No beacons heard",
                    body = if (state.isScanning) "Listening for ultrasonic tracking..." else "Start scanning to detect beacons"
                )
            }
        } else {
            sensorSection(key = "us-beacons", contentType = "ultrasonic-beacons") {
                UltrasonicBeaconsCard(rows = lists.beaconRows)
            }
        }

        // Anomalies: shown when there are any; advanced mode always shows the section
        if (advanced || lists.anomalies.isNotEmpty()) {
            sensorSectionHeader(key = "us-anomalies-header", title = "Anomalies (${lists.anomalies.size})")
        }
        if (lists.anomalies.isEmpty()) {
            if (advanced) {
                sensorSection(key = "us-anomalies-empty", contentType = "empty") {
                    SensorEmptyState(
                        icon = Icons.Filled.CheckCircle,
                        title = "No anomalies detected",
                        body = "No suspicious ultrasonic activity"
                    )
                }
            }
        } else {
            items(
                items = lists.anomalies,
                key = { "us-anomaly-${it.id}" },
                contentType = { "ultrasonic-anomaly" }
            ) { anomaly ->
                UltrasonicAnomalyItem(anomaly)
            }
        }

        // What this sensor watches
        sensorSectionHeader(key = "us-watches-header", title = "What this sensor watches")
        sensorSection(key = "us-watches", contentType = "explainer") { UltrasonicWatchesSection() }

        // Technical details: collapsed by default in both modes
        sensorSection(key = "us-technical", contentType = "technical") {
            UltrasonicTechnicalSection(
                status = status,
                serviceScanning = state.isScanning,
                microphoneRefused = state.microphoneRefused,
                lists = lists,
                rawCounts = rawCounts
            )
        }

        if (advanced) {
            // Last 24 hours
            sensorSectionHeader(key = "us-history-header", title = "Last 24 hours")
            sensorSection(key = "us-history", contentType = "history-strip") {
                val audio = FlockTheme.colors.protocolAudio
                SensorHistoryStrip(
                    buckets = state.history24h,
                    legend = listOf("Events" to audio, "Anomalies" to ThreatLevel.HIGH.toColor()),
                    summary = historySummary,
                    colorFor = { bucket ->
                        val severity = bucket.severity
                        if (severity == null || severity <= ThreatLevel.INFO.severity) {
                            FlockTheme.colors.protocolAudio
                        } else {
                            (ThreatLevel.entries.firstOrNull { it.severity == severity } ?: ThreatLevel.HIGH).toColor()
                        }
                    },
                    onSeeAll = null
                )
            }

            // Every event
            sensorSectionHeader(key = "us-events-header", title = "All events (${lists.events.size})")
            if (lists.events.isEmpty()) {
                sensorSection(key = "us-events-empty", contentType = "empty") {
                    SensorEmptyState(
                        icon = Icons.Filled.History,
                        title = "No events yet",
                        body = if (state.isScanning) "Scans and beacons will appear here." else "Start scanning to see events."
                    )
                }
            } else {
                items(
                    items = lists.events,
                    key = { "us-event-${it.id}" },
                    contentType = { "ultrasonic-event" }
                ) { event ->
                    UltrasonicEventRow(event)
                }
            }

            sensorSection(key = "us-privacy", contentType = "explainer") { UltrasonicPrivacyCard() }
            sensorSection(key = "us-diagnostics", contentType = "diagnostics") {
                UltrasonicDiagnostics(viewModel.sensorHealthState)
            }
        }
    }
}
