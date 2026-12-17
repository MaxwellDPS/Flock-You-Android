package com.flockyou.ui.screens

import androidx.compose.runtime.Immutable
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.UltrasonicDetector
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.UiTimeFormat
import java.util.Locale

// Pure formatting and ordering helpers of the Ultrasonic sensor screen (UltrasonicDetectionScreen.kt).

/**
 * Formats a frequency in Hz as kHz with one decimal place, e.g. 18500 -> "18.5kHz".
 * Integer division would show 18,500 Hz as "18kHz", hiding the difference between
 * beacon families that sit 500 Hz apart.
 */
internal fun formatKhz(hz: Int): String =
    String.format(Locale.US, "%.1fkHz", hz / 1000.0)

/** "18500 Hz (18.5kHz)": the exact value and its kHz form. */
internal fun formatHzWithKhz(hz: Int): String = "$hz Hz (${formatKhz(hz)})"

/** "-31.4 dB". */
internal fun formatDb(db: Double): String = String.format(Locale.US, "%.1f dB", db)

/** "47.60621, -122.33207" (5 decimal places, about 1 m), or null when either half is missing. */
internal fun formatLatLon5(lat: Double?, lon: Double?): String? =
    if (lat == null || lon == null) null else String.format(Locale.US, "%.5f, %.5f", lat, lon)

internal const val ULTRASONIC_TIME_PATTERN = "HH:mm:ss"
internal const val ULTRASONIC_DATE_TIME_PATTERN = "MMM d, HH:mm:ss"

/** "14:03:12", or null for 0. */
internal fun ultrasonicTime(epochMillis: Long): String? =
    epochMillis.takeIf { it > 0 }?.let { UiTimeFormat.format(it, ULTRASONIC_TIME_PATTERN) }

/** "Dec 10, 14:03:12", or null for 0. */
internal fun ultrasonicDateTime(epochMillis: Long): String? =
    epochMillis.takeIf { it > 0 }?.let { UiTimeFormat.format(it, ULTRASONIC_DATE_TIME_PATTERN) }

/** The monitor state line of the hero card. [serviceScanning] is the scanning service state. */
internal fun ultrasonicMonitorStateText(status: UltrasonicDetector.UltrasonicStatus?, serviceScanning: Boolean): String =
    when {
        // The last scan got no usable audio: say so rather than "scanning"
        status?.captureHealthy == false && serviceScanning -> "Microphone is not delivering audio"
        status?.ultrasonicActivityDetected == true -> "Near-ultrasonic signal heard"
        status?.isScanning == true -> "Listening for near-ultrasonic signals..."
        serviceScanning -> "Waiting for next scan..."
        else -> "Not scanning"
    }

/** Status tone for a threat level: INFO is calm, LOW / MEDIUM warn, HIGH and above are errors. */
internal fun ultrasonicThreatTone(level: ThreatLevel): StatusTone = when {
    level.severity >= ThreatLevel.HIGH.severity -> StatusTone.ERROR
    level.severity >= ThreatLevel.LOW.severity -> StatusTone.WARNING
    else -> StatusTone.ACTIVE
}

/**
 * Tone of a carrier's measured signal label. A signal with several tones (alternating, swept,
 * simultaneous) is the form that carries data, so it warns; a plain tone is informational.
 */
internal fun ultrasonicSourceTone(possibleSource: String): StatusTone = when {
    possibleSource.contains("tones", ignoreCase = true) -> StatusTone.WARNING
    possibleSource.contains("Swept", ignoreCase = true) -> StatusTone.WARNING
    else -> StatusTone.INFO
}

/** Plain-language "where it was heard" line for a carrier, or null when it was heard at one place only. */
internal fun ultrasonicLocationSummary(separatePlaces: Int): String? =
    if (separatePlaces >= 2) "Heard at $separatePlaces separate places" else null

/** Edges of the "Last 10 minutes" spectrum card, in Hz (the detector's 18–22 kHz beacon range). */
internal const val ULTRASONIC_SPECTRUM_LOW_HZ = 18_000
internal const val ULTRASONIC_SPECTRUM_HIGH_HZ = 22_000

/** Number of bars on the spectrum card. */
internal const val ULTRASONIC_SPECTRUM_BUCKETS = 12

/** Window of the spectrum card: beacons last heard within it are drawn. */
internal const val ULTRASONIC_SPECTRUM_WINDOW_MS = 10 * 60 * 1000L

/** Height of a bar with nothing heard in it (just the noise floor). */
internal const val ULTRASONIC_SPECTRUM_IDLE_FRACTION = 0.1f

/** dB above the noise floor that fills a bar to the top. */
private const val ULTRASONIC_SPECTRUM_RANGE_DB = 40.0

/** Spectrum bucket (0 until [ULTRASONIC_SPECTRUM_BUCKETS]) of [hz], clamped. Pure. */
internal fun ultrasonicSpectrumBucket(hz: Int): Int {
    val span = ULTRASONIC_SPECTRUM_HIGH_HZ - ULTRASONIC_SPECTRUM_LOW_HZ
    return ((hz - ULTRASONIC_SPECTRUM_LOW_HZ).toLong() * ULTRASONIC_SPECTRUM_BUCKETS / span)
        .toInt()
        .coerceIn(0, ULTRASONIC_SPECTRUM_BUCKETS - 1)
}

/**
 * Height (0.15..1) of a spectrum bar for a beacon [peakDb] heard over [noiseFloorDb]: just above the floor is a
 * short bar, 40 dB above it a full bar. Pure.
 */
internal fun ultrasonicSpectrumFraction(peakDb: Double, noiseFloorDb: Double): Float =
    (0.15f + 0.85f * ((peakDb - noiseFloorDb) / ULTRASONIC_SPECTRUM_RANGE_DB).toFloat()).coerceIn(0.15f, 1f)

/**
 * One bar of the spectrum card.
 *
 * @param fraction bar height 0..1
 * @param heard a beacon was heard in this bucket within the window (drawn in the sensor hue)
 */
@Immutable
internal data class UltrasonicSpectrumBar(val fraction: Float, val heard: Boolean)

/** "40 s" / "3 min" / "2 h 5 min" for how long a beacon has been heard. Pure. */
internal fun ultrasonicDuration(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return when {
        s < 60 -> "$s s"
        s < 3600 -> "${s / 60} min"
        else -> if (s % 3600 / 60 == 0L) "${s / 3600} h" else "${s / 3600} h ${s % 3600 / 60} min"
    }
}

/** "-31.4 dBFS" (detector levels are relative to full scale). */
internal fun formatDbfs(db: Double): String = String.format(Locale.US, "%.1f dBFS", db)

/**
 * A beacon row as the Beacons heard list draws it, worked out off the main thread.
 *
 * @param title the latest matching anomaly's type, else the detector's measured signal label
 * @param severity latest matching anomaly's severity, else null (not scored: no badge)
 * @param separatePlaces separate places the carrier was heard at (fixes 100 m or more apart)
 * @param anomaly the newest anomaly at this beacon's frequency (within the match tolerance), if any
 */
@Immutable
internal data class UltrasonicBeaconRow(
    val beacon: UltrasonicDetector.BeaconDetection,
    val title: String,
    val severity: ThreatLevel?,
    val separatePlaces: Int,
    val anomaly: UltrasonicDetector.UltrasonicAnomaly?
)

/**
 * The lists the screen draws, ordered and de-duplicated off the main thread (see [orderUltrasonicLists]).
 *
 * @param beacons one row per frequency, oldest first, so rows do not jump as amplitudes change.
 * @param anomalies one row per id, newest first.
 * @param events one row per id, newest first; only the last 24 h unless built for advanced mode.
 * @param beaconRows one display row per beacon, in [beacons] order.
 * @param spectrum the bars of the "Last 10 minutes" card, low to high frequency.
 * @param spectrumHeardHz frequencies (Hz) drawn as heard on the spectrum card, for its description.
 */
@Immutable
internal data class UltrasonicLists(
    val beacons: List<UltrasonicDetector.BeaconDetection> = emptyList(),
    val anomalies: List<UltrasonicDetector.UltrasonicAnomaly> = emptyList(),
    val events: List<UltrasonicDetector.UltrasonicEvent> = emptyList(),
    val beaconRows: List<UltrasonicBeaconRow> = emptyList(),
    val spectrum: List<UltrasonicSpectrumBar> =
        List(ULTRASONIC_SPECTRUM_BUCKETS) { UltrasonicSpectrumBar(ULTRASONIC_SPECTRUM_IDLE_FRACTION, heard = false) },
    val spectrumHeardHz: List<Int> = emptyList()
)

private const val DAY_MS = 24 * 60 * 60 * 1000L

/** Noise floor assumed before the detector reports one (the detector's own placeholder). */
private const val DEFAULT_NOISE_FLOOR_DB = -60.0

/** Orders the ultrasonic lists for display. Pure; run it on Dispatchers.Default. */
internal fun orderUltrasonicLists(
    beacons: List<UltrasonicDetector.BeaconDetection>,
    anomalies: List<UltrasonicDetector.UltrasonicAnomaly>,
    events: List<UltrasonicDetector.UltrasonicEvent>,
    allEvents: Boolean,
    now: Long,
    noiseFloorDb: Double? = null
): UltrasonicLists {
    val orderedBeacons = beacons
        // By track id: two emitters with different fingerprints can share a frequency
        .distinctBy { it.trackId.ifEmpty { it.frequency.toString() } }
        .sortedWith(compareBy({ it.firstDetected }, { it.frequency }))
    val orderedAnomalies = anomalies.distinctBy { it.id }.sortedByDescending { it.timestamp }
    val orderedEvents = events
        .distinctBy { it.id }
        .filter { allEvents || it.timestamp >= now - DAY_MS }
        .sortedByDescending { it.timestamp }
    val beaconRows = orderedBeacons.map { beacon ->
        // An anomaly belongs to the carrier it was reported for (same row key); one without
        // a key is matched by frequency
        val rowKey = com.flockyou.service.UltrasonicBeaconLogic.rowKey(beacon)
        val anomaly = orderedAnomalies.firstOrNull { it.rowKey == rowKey }
            ?: orderedAnomalies.firstOrNull { a ->
                val f = a.frequency
                a.rowKey == null && f != null &&
                    kotlin.math.abs(f - beacon.frequency) <= UltrasonicDetector.FREQUENCY_TOLERANCE
            }
        UltrasonicBeaconRow(
            beacon = beacon,
            title = anomaly?.type?.displayName ?: beacon.possibleSource,
            severity = anomaly?.severity,
            separatePlaces = com.flockyou.service.UltrasonicBeaconLogic.distinctLocations(beacon.locationHistory),
            anomaly = anomaly
        )
    }
    val floor = noiseFloorDb ?: DEFAULT_NOISE_FLOOR_DB
    val fractions = FloatArray(ULTRASONIC_SPECTRUM_BUCKETS) { ULTRASONIC_SPECTRUM_IDLE_FRACTION }
    val heard = BooleanArray(ULTRASONIC_SPECTRUM_BUCKETS)
    val recent = orderedBeacons.filter { it.lastDetected >= now - ULTRASONIC_SPECTRUM_WINDOW_MS }
    recent.forEach { beacon ->
        val i = ultrasonicSpectrumBucket(beacon.frequency)
        fractions[i] = maxOf(fractions[i], ultrasonicSpectrumFraction(beacon.peakAmplitudeDb, floor))
        heard[i] = true
    }
    return UltrasonicLists(
        beaconRows = beaconRows,
        spectrum = List(ULTRASONIC_SPECTRUM_BUCKETS) { UltrasonicSpectrumBar(fractions[it], heard[it]) },
        spectrumHeardHz = recent.map { it.frequency },
        beacons = orderedBeacons,
        anomalies = orderedAnomalies,
        events = orderedEvents
    )
}
