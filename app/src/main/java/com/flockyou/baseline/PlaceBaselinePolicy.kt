package com.flockyou.baseline

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectionUpsertPolicy
import com.flockyou.data.repository.OwnDeviceMatcher
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure rules of the place baseline: place matching, maturity, and the decision whether a
 * notification may be lowered. No Android types, no clock, no storage.
 *
 * The baseline never changes what is detected, stored or scored. It only decides
 *  1. the tag shown with a detection ("baseline at Home" / "new at Home"), and
 *  2. whether the notification of a baseline detection is posted normally, silently or not
 *     at all ([alertEffect]).
 *
 * [neverSuppressReason] lists what always alerts normally, even for a baseline identity.
 */
object PlaceBaselinePolicy {

    const val DEFAULT_RADIUS_M = 150
    const val MIN_RADIUS_M = 50
    const val MAX_RADIUS_M = 500

    /** An identity is baseline after it was seen on this many distinct days ... */
    const val MIN_DAYS_SEEN = 3
    /** ... and in this many sightings that were at least [SIGHTING_MIN_INTERVAL_MS] apart. */
    const val MIN_SIGHTINGS = 6
    const val SIGHTING_MIN_INTERVAL_MS = 10 * 60_000L

    /** Not seen for this long: no longer baseline (it "left"; that is not an alert). */
    const val BASELINE_STALE_MS = 30L * 86_400_000L
    /** Not seen for this long: forgotten. */
    const val ENTRY_FORGET_MS = 90L * 86_400_000L

    /** Days of presence before a place can call a device "new". */
    const val PLACE_MATURE_DAYS = 3
    /** How long a device that appeared at a mature place keeps the "new" tag. */
    const val NEW_TAG_MS = 7L * 86_400_000L

    /** A tracker seen this far outside every place counts as "seen away". */
    const val AWAY_MARGIN_M = 150.0
    /** How long a "seen away" sighting keeps a tracker from being baseline-suppressed. */
    const val AWAY_MEMORY_MS = 30L * 86_400_000L

    // ==================== Geometry ====================

    /** Great-circle distance in metres (Haversine). */
    fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
        return r * 2 * atan2(sqrt(a), sqrt(1 - a))
    }

    fun isValidCoordinate(lat: Double, lon: Double): Boolean =
        !lat.isNaN() && !lon.isNaN() && lat in -90.0..90.0 && lon in -180.0..180.0 &&
            !(lat == 0.0 && lon == 0.0)

    fun distanceTo(place: Place, lat: Double, lon: Double): Double =
        distanceMeters(place.latitude, place.longitude, lat, lon)

    /** The place containing the point; with overlapping places, the one whose centre is nearest. */
    fun placeAt(places: List<Place>, lat: Double, lon: Double): Place? {
        if (!isValidCoordinate(lat, lon)) return null
        return places
            .map { it to distanceTo(it, lat, lon) }
            .filter { (place, distance) -> distance <= place.radiusMeters }
            .minByOrNull { it.second }
            ?.first
    }

    /** The point is clearly outside every place (by [margin] beyond each radius). */
    fun isAwayFromAllPlaces(
        places: List<Place>,
        lat: Double,
        lon: Double,
        margin: Double = AWAY_MARGIN_M
    ): Boolean {
        if (!isValidCoordinate(lat, lon)) return false
        return places.all { distanceTo(it, lat, lon) > it.radiusMeters + margin }
    }

    // ==================== Maturity ====================

    fun isPlaceMature(baseline: PlaceBaseline): Boolean =
        baseline.maturedAt != null && baseline.daysPresent >= PLACE_MATURE_DAYS

    /** Sustained presence: enough distinct days and sightings, seen recently, not excluded. */
    fun isBaseline(entry: BaselineEntry, now: Long): Boolean =
        !entry.excluded &&
            entry.daysSeen >= MIN_DAYS_SEEN &&
            entry.sightings >= MIN_SIGHTINGS &&
            now - entry.lastSeen <= BASELINE_STALE_MS

    fun entryStatus(entry: BaselineEntry, baseline: PlaceBaseline, now: Long): BaselineStatus {
        val maturedAt = baseline.maturedAt
        return when {
            entry.excluded -> BaselineStatus.EXCLUDED
            isBaseline(entry, now) -> BaselineStatus.BASELINE
            isPlaceMature(baseline) && maturedAt != null && entry.firstSeen > maturedAt &&
                now - entry.firstSeen <= NEW_TAG_MS -> BaselineStatus.NEW_AT_PLACE
            else -> BaselineStatus.LEARNING
        }
    }

    fun findEntry(baseline: PlaceBaseline, keys: Collection<String>, detectionId: String? = null): BaselineEntry? =
        baseline.entries.firstOrNull { entry -> entry.keys.any { it in keys } }
            ?: detectionId?.let { id -> baseline.entries.firstOrNull { id in it.detectionIds } }

    // ==================== Never-suppress rules ====================

    private val forensicsTypes = setOf(DeviceType.CELLEBRITE_FORENSICS, DeviceType.GRAYKEY_DEVICE)

    private val covertOrAttackTypes = setOf(
        DeviceType.HIDDEN_CAMERA,
        DeviceType.HIDDEN_TRANSMITTER,
        DeviceType.GNSS_SPOOFER,
        DeviceType.GNSS_JAMMER,
        DeviceType.GNSS_ANOMALY,
        DeviceType.RF_JAMMER,
        DeviceType.PACKET_SNIFFER,
        DeviceType.WIFI_PINEAPPLE,
        DeviceType.MAN_IN_MIDDLE,
        DeviceType.ROGUE_AP,
        DeviceType.SURVEILLANCE_VAN,
        DeviceType.FLIPPER_ZERO_SPAM
    )

    private val nonDeviceProtocols = setOf(
        DetectionProtocol.CELLULAR,
        DetectionProtocol.SATELLITE,
        DetectionProtocol.GNSS,
        DetectionProtocol.RF
    )

    private fun isCellularMethod(method: DetectionMethod): Boolean =
        method.name.startsWith("CELL_") || method.name.startsWith("SDM_")

    /**
     * Why [detection] must alert normally even if its identity is baseline, or null when a
     * baseline may lower its notification.
     *
     * @param seenElsewhere the same identity was also seen away from the place (only matters
     *   for tracker types: such a tracker is moving with the user)
     * @param isEscalation the stored detection was just raised to a more serious level/method
     */
    fun neverSuppressReason(
        detection: Detection,
        seenElsewhere: Boolean,
        isEscalation: Boolean = false
    ): NeverSuppressReason? = when {
        detection.confirmedThreat -> NeverSuppressReason.CONFIRMED_THREAT
        detection.threatLevel.severity >= ThreatLevel.CRITICAL.severity -> NeverSuppressReason.CRITICAL_SEVERITY
        detection.protocol == DetectionProtocol.CELLULAR ||
            detection.deviceType == DeviceType.STINGRAY_IMSI ||
            detection.deviceType == DeviceType.CELLULAR_ANOMALY ||
            isCellularMethod(detection.detectionMethod) -> NeverSuppressReason.CELLULAR_OR_IMSI
        detection.deviceType in forensicsTypes ||
            detection.detectionMethod == DetectionMethod.FORENSIC_DEVICE -> NeverSuppressReason.FORENSICS_DEVICE
        detection.deviceType in covertOrAttackTypes -> NeverSuppressReason.COVERT_OR_ATTACK_DEVICE
        detection.protocol in nonDeviceProtocols -> NeverSuppressReason.BEHAVIOURAL
        (detection.protocol == DetectionProtocol.WIFI || detection.protocol == DetectionProtocol.BLUETOOTH_LE) &&
            OwnDeviceMatcher.isBehavioural(detection) -> NeverSuppressReason.BEHAVIOURAL
        BaselineIdentity.isTracker(detection) && seenElsewhere -> NeverSuppressReason.TRACKER_SEEN_ELSEWHERE
        isEscalation -> NeverSuppressReason.ESCALATION
        DetectionUpsertPolicy.isTestMode(detection) -> NeverSuppressReason.TEST_MODE
        else -> null
    }

    /** The identity was seen away from every place recently, or is known at another place. */
    fun isSeenElsewhere(keys: Collection<String>, placeId: String?, snapshot: BaselineSnapshot, now: Long): Boolean {
        if (keys.isEmpty()) return false
        val away = keys.any { key -> snapshot.away[key]?.let { now - it <= AWAY_MEMORY_MS } == true }
        if (away) return true
        return snapshot.baselines.any { (otherId, baseline) ->
            otherId != placeId && snapshot.places.any { it.id == otherId } &&
                baseline.entries.any { entry -> entry.keys.any { it in keys } }
        }
    }

    // ==================== Assessment ====================

    /**
     * Assess a detection made right now at ([lat], [lon]) (the device's current position).
     * Used by the scanning service for the alert decision. Without a usable position, or
     * outside every place, the answer is [BaselineAssessment.NONE]: alert normally.
     */
    fun assessAt(
        detection: Detection,
        snapshot: BaselineSnapshot,
        lat: Double?,
        lon: Double?,
        now: Long,
        isEscalation: Boolean = false
    ): BaselineAssessment {
        if (lat == null || lon == null) return BaselineAssessment.NONE
        val place = placeAt(snapshot.places, lat, lon) ?: return BaselineAssessment.NONE
        val identity = BaselineIdentity.of(detection) ?: return BaselineAssessment.NONE
        return assessAtPlace(detection, identity.keys, place, snapshot, now, isEscalation, allowUnseenAsNew = true)
    }

    /**
     * Where a stored detection stands, for display (tag, "hide baseline" filter, FP evidence).
     * Uses the detection's stored coordinates when it has them; otherwise looks its identity
     * up in every place. A detection without coordinates that is not known at any place gets
     * no tag.
     */
    fun describe(detection: Detection, snapshot: BaselineSnapshot, now: Long): BaselineAssessment {
        if (snapshot.places.isEmpty()) return BaselineAssessment.NONE
        val keys = BaselineIdentity.of(detection)?.keys.orEmpty()
        val lat = detection.latitude
        val lon = detection.longitude
        val located = if (lat != null && lon != null) placeAt(snapshot.places, lat, lon) else null
        if (lat != null && lon != null && located == null) return BaselineAssessment.NONE

        val candidates = if (located != null) listOf(located) else snapshot.places
        return candidates
            .mapNotNull { place ->
                val baseline = snapshot.baselineOf(place.id)
                if (findEntry(baseline, keys, detection.id) == null) null
                else assessAtPlace(detection, keys, place, snapshot, now, isEscalation = false, allowUnseenAsNew = false)
            }
            .minByOrNull { statusRank(it.status) }
            ?: BaselineAssessment.NONE
    }

    private fun statusRank(status: BaselineStatus): Int = when (status) {
        BaselineStatus.EXCLUDED -> 0
        BaselineStatus.BASELINE -> 1
        BaselineStatus.NEW_AT_PLACE -> 2
        BaselineStatus.LEARNING -> 3
        BaselineStatus.NONE -> 4
    }

    private fun assessAtPlace(
        detection: Detection,
        keys: List<String>,
        place: Place,
        snapshot: BaselineSnapshot,
        now: Long,
        isEscalation: Boolean,
        allowUnseenAsNew: Boolean
    ): BaselineAssessment {
        val baseline = snapshot.baselineOf(place.id)
        val entry = findEntry(baseline, keys, detection.id)
        val status = when {
            entry != null -> entryStatus(entry, baseline, now)
            // First appearance at a place whose baseline has matured
            allowUnseenAsNew && keys.isNotEmpty() && isPlaceMature(baseline) -> BaselineStatus.NEW_AT_PLACE
            else -> BaselineStatus.NONE
        }
        if (status == BaselineStatus.NONE) return BaselineAssessment.NONE
        val entryKeys = entry?.keys.orEmpty() + keys
        return BaselineAssessment(
            status = status,
            placeId = place.id,
            placeName = place.name,
            blockReason = neverSuppressReason(
                detection,
                seenElsewhere = isSeenElsewhere(entryKeys, place.id, snapshot, now),
                isEscalation = isEscalation
            )
        )
    }

    // ==================== Alert effect ====================

    /**
     * What the baseline does to the notification. Only a [BaselineAssessment.suppressible]
     * assessment has any effect. HIGH detections are at most silenced, never dropped, and
     * CRITICAL ones are untouched (also enforced again in `AlertPolicy.decide`).
     */
    fun alertEffect(
        assessment: BaselineAssessment,
        mode: BaselineAlertMode,
        threatLevel: ThreatLevel
    ): BaselineAlertEffect = when {
        !assessment.suppressible -> BaselineAlertEffect.NONE
        mode == BaselineAlertMode.OFF -> BaselineAlertEffect.NONE
        threatLevel.severity >= ThreatLevel.CRITICAL.severity -> BaselineAlertEffect.NONE
        mode == BaselineAlertMode.SUPPRESS && threatLevel.severity < ThreatLevel.HIGH.severity ->
            BaselineAlertEffect.SUPPRESS
        else -> BaselineAlertEffect.SILENT
    }
}
