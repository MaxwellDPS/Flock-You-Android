package com.flockyou.detection.cameras

import com.flockyou.data.cameras.KnownCamera
import com.flockyou.data.cameras.KnownCameraGeo
import com.flockyou.data.cameras.KnownCameraHit
import com.flockyou.data.cameras.KnownCameraType
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.ThreatScoring
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Decides when the user should be told about a camera from the imported dataset.
 *
 * - A camera alerts once when it comes into range and not again while the user stays in
 *   range (parked next to it, living on that street), nor for [cooldownMs] after leaving.
 * - Everything newly in range at one fix is one alert (nearest camera plus a count), and
 *   alerts are at least [minAlertIntervalMs] apart, so a dense downtown produces a handful of
 *   notifications rather than one per camera. Cameras held back by that interval stay
 *   eligible and are reported with the next alert if still in range.
 * - Look-ahead: location fixes arrive 15-30 s apart, which at road speed is several hundred
 *   metres. When speed and heading are known, cameras up to speed x [lookAheadSeconds] further
 *   along the heading (within [headingToleranceDeg]) count as in range, so the alert comes
 *   before the camera and not after it.
 *
 * Pure logic; state is in memory only.
 */
class KnownCameraProximityEngine(
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val minAlertIntervalMs: Long = DEFAULT_MIN_ALERT_INTERVAL_MS,
    private val lookAheadSeconds: Double = 30.0,
    private val maxLookAheadMeters: Double = 1_000.0,
    private val headingToleranceDeg: Double = 45.0
) {
    data class Fix(
        val latitude: Double,
        val longitude: Double,
        /** Metres per second, null when unknown. */
        val speedMps: Float?,
        /** Direction of travel, null when unknown. */
        val bearingDeg: Float?,
        val timeMs: Long
    )

    data class Alert(
        /** Nearest of the cameras that have not been alerted yet. */
        val nearest: KnownCameraHit,
        /** Cameras alerted now, nearest first. */
        val newCameras: List<KnownCameraHit>,
        /** All cameras currently in range, including ones alerted earlier. */
        val totalInRange: Int
    )

    /** Camera key -> last time it was in range after having been alerted. */
    private val alerted = HashMap<String, Long>()
    private var lastAlertAt = Long.MIN_VALUE

    /** Extra distance searched along the heading for this fix (0 when slow or heading unknown). */
    fun lookAheadMeters(fix: Fix): Double {
        val speed = fix.speedMps ?: return 0.0
        if (fix.bearingDeg == null || !speed.isFinite() || speed < MIN_LOOK_AHEAD_SPEED_MPS) return 0.0
        return min(speed * lookAheadSeconds, maxLookAheadMeters)
    }

    /**
     * @param radiusMeters the user's alert radius
     * @param includeGeneric also alert for non-ALPR surveillance cameras
     * @param query cameras within a radius of a point (the store's radius query)
     * @return the alert to raise for this fix, or null
     */
    @Synchronized
    fun onFix(
        fix: Fix,
        radiusMeters: Double,
        includeGeneric: Boolean,
        query: (latitude: Double, longitude: Double, radiusMeters: Double) -> List<KnownCameraHit>
    ): Alert? {
        val lookAhead = lookAheadMeters(fix)
        val inRange = query(fix.latitude, fix.longitude, radiusMeters + lookAhead).filter { hit ->
            if (!includeGeneric && hit.camera.type != KnownCameraType.ALPR) return@filter false
            if (hit.distanceMeters <= radiusMeters) return@filter true
            val heading = fix.bearingDeg ?: return@filter false
            val toCamera = KnownCameraGeo.bearingDegrees(
                fix.latitude, fix.longitude, hit.camera.latitude, hit.camera.longitude
            )
            KnownCameraGeo.angleDifference(heading.toDouble(), toCamera) <= headingToleranceDeg
        }

        val fresh = ArrayList<KnownCameraHit>()
        for (hit in inRange) {
            val key = hit.camera.key
            val last = alerted[key]
            if (last != null && fix.timeMs - last < cooldownMs) {
                // Still (or again) in range within the cooldown: keep it quiet
                alerted[key] = maxOf(last, fix.timeMs)
            } else {
                fresh.add(hit)
            }
        }
        prune(fix.timeMs)

        if (fresh.isEmpty()) return null
        if (lastAlertAt != Long.MIN_VALUE && fix.timeMs - lastAlertAt in 0 until minAlertIntervalMs) return null

        lastAlertAt = fix.timeMs
        for (hit in fresh) alerted[hit.camera.key] = fix.timeMs
        val ordered = fresh.sortedBy { it.distanceMeters }
        return Alert(nearest = ordered.first(), newCameras = ordered, totalInRange = inRange.size)
    }

    @Synchronized
    fun reset() {
        alerted.clear()
        lastAlertAt = Long.MIN_VALUE
    }

    private fun prune(now: Long) {
        if (alerted.size <= MAX_TRACKED_CAMERAS) return
        alerted.values.removeAll { now - it >= cooldownMs }
        if (alerted.size > MAX_TRACKED_CAMERAS) {
            // Still too many inside the cooldown: forget the oldest half
            val cutoff = alerted.values.sorted()[alerted.size / 2]
            alerted.values.removeAll { it <= cutoff }
        }
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 30 * 60 * 1000L
        const val DEFAULT_MIN_ALERT_INTERVAL_MS = 60 * 1000L
        const val MIN_LOOK_AHEAD_SPEED_MPS = 3f
        private const val MAX_TRACKED_CAMERAS = 5_000
    }
}

/**
 * The stored record of a proximity alert: an INFO detection ("known ALPR ahead").
 *
 * INFO on purpose. It is advice about a mapped location, not something the phone sensed, and
 * the cross-domain correlation rules only consider LOW and above, so these rows can never
 * combine into a "coordinated surveillance" or "spatial cluster" threat.
 */
object KnownCameraAdvisory {
    /** In matchedPatterns of every advisory detection. */
    const val MARKER = "Known camera dataset"

    private const val ALPR_SCORE = 20
    private const val GENERIC_SCORE = 10

    fun isAdvisory(detection: Detection): Boolean =
        detection.detectionMethod == DetectionMethod.KNOWN_CAMERA_LOCATION

    fun deviceTypeFor(camera: KnownCamera): DeviceType = when {
        camera.type != KnownCameraType.ALPR -> DeviceType.CCTV_CAMERA
        camera.manufacturer?.contains("flock", ignoreCase = true) == true -> DeviceType.FLOCK_SAFETY_CAMERA
        else -> DeviceType.LICENSE_PLATE_READER
    }

    /** "Known ALPR ahead", "3 known cameras nearby". */
    fun title(alert: KnownCameraProximityEngine.Alert, radiusMeters: Double): String {
        val n = alert.newCameras.size
        val allAlpr = alert.newCameras.all { it.camera.type == KnownCameraType.ALPR }
        val noun = if (allAlpr) "ALPR" else "camera"
        return when {
            n > 1 -> "$n known ${noun}s nearby"
            alert.nearest.distanceMeters > radiusMeters -> "Known $noun ahead"
            else -> "Known $noun nearby"
        }
    }

    /** "Flock Safety ALPR · 120 m NE · facing S". */
    fun summary(
        alert: KnownCameraProximityEngine.Alert,
        fromLatitude: Double,
        fromLongitude: Double
    ): String {
        val camera = alert.nearest.camera
        val bearing = KnownCameraGeo.bearingDegrees(fromLatitude, fromLongitude, camera.latitude, camera.longitude)
        val parts = mutableListOf(
            camera.label,
            "${alert.nearest.distanceMeters.roundToInt()} m ${KnownCameraGeo.compassPoint(bearing)}"
        )
        camera.directionDeg?.let { parts.add("facing ${KnownCameraGeo.compassPoint(it.toDouble())}") }
        if (alert.newCameras.size > 1) parts.add("+${alert.newCameras.size - 1} more")
        return parts.joinToString(" · ")
    }

    /**
     * @param reference distinguishes this camera from others of the same type. It goes into
     *   `manufacturer` because that field is part of the de-duplication composite key (device
     *   type + protocol + manufacturer): without it every advisory within an hour would be
     *   folded into the first one. Pass the dataset id normally, or an opaque token when the
     *   user has switched off storing locations (a dataset id is a location).
     * @param storeLocation false when the user has switched off storing locations
     */
    fun toDetection(
        alert: KnownCameraProximityEngine.Alert,
        radiusMeters: Double,
        fromLatitude: Double,
        fromLongitude: Double,
        now: Long,
        reference: String,
        storeLocation: Boolean
    ): Detection {
        val camera = alert.nearest.camera
        val patterns = mutableListOf(
            "$MARKER: location listed in the imported file",
            summary(alert, fromLatitude, fromLongitude)
        )
        camera.operator?.takeIf { it != camera.manufacturer }?.let { patterns.add("Operator: $it") }
        if (alert.totalInRange > alert.newCameras.size) {
            patterns.add("${alert.totalInRange} known cameras in range")
        }
        return Detection(
            timestamp = now,
            // Derived from the phone's position; there is no "dataset" protocol and adding
            // one would touch every exhaustive when over DetectionProtocol.
            protocol = DetectionProtocol.GNSS,
            detectionMethod = DetectionMethod.KNOWN_CAMERA_LOCATION,
            deviceType = deviceTypeFor(camera),
            deviceName = title(alert, radiusMeters),
            macAddress = null,
            ssid = null,
            rssi = 0,
            signalStrength = SignalStrength.UNKNOWN,
            latitude = if (storeLocation) camera.latitude else null,
            longitude = if (storeLocation) camera.longitude else null,
            threatLevel = ThreatLevel.INFO,
            threatScore = if (camera.type == KnownCameraType.ALPR) ALPR_SCORE else GENERIC_SCORE,
            manufacturer = listOfNotNull(camera.manufacturer ?: camera.operator, "ref $reference")
                .joinToString(" · "),
            matchedPatterns = patternsJson(patterns),
            lastSeenTimestamp = now,
            detectionSource = DetectionSource.CAMERA_DATASET,
            // Nothing to analyse: keeps the row out of the false-positive / LLM queue
            analyzedAt = now
        )
    }

    /** Same shape the WiFi/BLE handlers write: a JSON array of strings. */
    internal fun patternsJson(patterns: List<String>): String =
        patterns.joinToString(prefix = "[\"", postfix = "\"]", separator = "\",\"") { sanitize(it) }

    /**
     * Stored patterns are split on commas when two sightings are merged
     * (DetectionUpsertPolicy.mergeMatchedPatterns), so dataset text must not contain any.
     */
    internal fun sanitize(text: String): String =
        text.replace('"', '\'').replace(',', ';').replace('[', '(').replace(']', ')').replace("\\", "/")
}

/**
 * Corroboration of a live Flock / ALPR detection by the imported dataset: the phone sensed
 * an ALPR and the map says one stands here.
 */
object KnownCameraCorroboration {
    const val MATCH_RADIUS_M = 100.0

    /** In matchedPatterns of every corroborated detection. */
    const val MARKER = "Matches known camera location"

    private val ALPR_DEVICE_TYPES = setOf(DeviceType.FLOCK_SAFETY_CAMERA, DeviceType.LICENSE_PLATE_READER)

    /** Live ALPR-type detections with a position that have not been annotated yet. */
    fun isCandidate(detection: Detection): Boolean =
        detection.deviceType in ALPR_DEVICE_TYPES &&
            detection.detectionMethod != DetectionMethod.KNOWN_CAMERA_LOCATION &&
            detection.latitude != null && detection.longitude != null &&
            detection.matchedPatterns?.contains(MARKER) != true

    /**
     * Annotates [detection] and raises its score. Only ever raises: with no match the caller
     * leaves the detection untouched, a missing dataset entry says nothing (the datasets are
     * incomplete).
     *
     * The score is multiplied by 1 + [ThreatScoring.ConfidenceAdjustments.MULTIPLE_CONFIRMING_INDICATORS]:
     * the score is likelihood x impact x confidence with confidence at most 1.0, so this is
     * the smallest increase that adding that adjustment to the confidence can produce. The
     * threat level follows the score across a severity boundary but stops at HIGH: a mapped
     * camera is more certain, not more dangerous, and must not trigger the CRITICAL popup.
     *
     * @param includeIdentity false when the user has switched off storing locations (the
     *   dataset id and distance would give the position away)
     */
    fun apply(detection: Detection, hit: KnownCameraHit, includeIdentity: Boolean): Detection {
        if (detection.matchedPatterns?.contains(MARKER) == true) return detection

        val details = mutableListOf("imported dataset")
        if (includeIdentity) {
            details.add("${hit.distanceMeters.roundToInt()} m away")
            hit.camera.sourceId?.let { details.add(it) }
        }
        (hit.camera.manufacturer ?: hit.camera.operator)?.let { details.add(it) }
        val note = KnownCameraAdvisory.sanitize("$MARKER (${details.joinToString(" · ")})")

        // Integer arithmetic (rounded up) so 60 becomes exactly 72
        val percent = 100 + (ThreatScoring.ConfidenceAdjustments.MULTIPLE_CONFIRMING_INDICATORS * 100).roundToInt()
        val boosted = min(100, (detection.threatScore * percent + 99) / 100)
        val steps = ThreatScoring.scoreToSeverity(boosted).severity -
            ThreatScoring.scoreToSeverity(detection.threatScore).severity
        val current = detection.threatLevel.severity
        val raisedSeverity = (current + maxOf(steps, 0))
            .coerceAtMost(maxOf(ThreatLevel.HIGH.severity, current))
        val level = ThreatLevel.entries.first { it.severity == raisedSeverity }

        return detection.copy(
            threatScore = maxOf(detection.threatScore, boosted),
            threatLevel = level,
            matchedPatterns = appendPattern(detection.matchedPatterns, note)
        )
    }

    internal fun appendPattern(existing: String?, note: String): String {
        val current = existing?.trim().orEmpty()
        return when {
            current.isEmpty() || current == "[]" -> "[\"$note\"]"
            current.startsWith("[") && current.endsWith("]") ->
                current.substring(0, current.length - 1).trimEnd() + ",\"$note\"]"
            else -> "$current; $note"
        }
    }
}
