package com.flockyou.baseline

/**
 * Data model for place profiles ("environment baselines").
 *
 * A place is a spot the user named (Home, Work, ...). While the user is there the scanning
 * service learns which stable device identities belong to the normal environment. Detections
 * of those identities are still detected, stored and scored exactly as everywhere else; only
 * their notification is lowered. See [PlaceBaselinePolicy] for the rules.
 *
 * Every class here is serialized with Gson (all fields have defaults so a missing field keeps
 * its default) and stored Keystore-encrypted by `PlaceBaselineRepository`. Nothing leaves the
 * device.
 */

enum class PlaceKind(val displayName: String) {
    HOME("Home"),
    WORK("Work"),
    CUSTOM("Custom")
}

/** A user-defined place. The coordinates are sensitive and only ever stored encrypted. */
data class Place(
    val id: String = "",
    val name: String = "",
    val kind: PlaceKind = PlaceKind.CUSTOM,
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val radiusMeters: Int = PlaceBaselinePolicy.DEFAULT_RADIUS_M,
    val createdAt: Long = 0L,
    /** Learning paused: nothing new is recorded, what was learned still applies. */
    val learningPaused: Boolean = false
)

/** What kind of identity an entry describes (decides how it is shown, never how it is scored). */
enum class IdentityKind(val displayName: String) {
    WIFI("WiFi"),
    BLE("Bluetooth"),
    ULTRASONIC("Ultrasonic"),
    CELL("Cell tower")
}

/**
 * One device identity seen at a place.
 *
 * [keys] are SHA-256 prefixes of the identity (see [BaselineIdentity]), not raw
 * MAC addresses. A device can have more than one key (a BLE device's MAC and its name-based
 * id); a sighting matches the entry when any key matches.
 */
data class BaselineEntry(
    val keys: List<String> = emptyList(),
    val kind: IdentityKind = IdentityKind.WIFI,
    /** Shown in the Places screen: SSID / device name / device type. */
    val label: String = "",
    /** DeviceType name at the last sighting (display only). */
    val deviceType: String? = null,
    val firstSeen: Long = 0L,
    val lastSeen: Long = 0L,
    /** Sightings at least [PlaceBaselinePolicy.SIGHTING_MIN_INTERVAL_MS] apart. */
    val sightings: Int = 0,
    /** Time of the last sighting that was counted in [sightings]. */
    val lastCounted: Long = 0L,
    /** Distinct local days with a sighting. */
    val daysSeen: Int = 0,
    /** Local epoch day of the last sighting. */
    val lastDay: Long = -1L,
    /** The user said "not normal here": never treated as baseline, kept so it is not re-learned. */
    val excluded: Boolean = false,
    /** Ids of the stored detections this entry was learned from (newest last, capped). */
    val detectionIds: List<String> = emptyList()
)

/** Everything learned at one place. */
data class PlaceBaseline(
    val placeId: String = "",
    /** Distinct local days the user was at the place with learning running. */
    val daysPresent: Int = 0,
    val lastPresentDay: Long = -1L,
    /** When [daysPresent] reached [PlaceBaselinePolicy.PLACE_MATURE_DAYS]; null until then. */
    val maturedAt: Long? = null,
    val entries: List<BaselineEntry> = emptyList()
)

/** A spot where the user repeatedly stayed for a long time; source of place suggestions. */
data class DwellCandidate(
    val id: String = "",
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val samples: Int = 0,
    val dwellMinutes: Int = 0,
    val days: Int = 0,
    val lastDay: Long = -1L,
    val lastTick: Long = 0L,
    /** The user declined the suggestion; kept so the same spot is not suggested again. */
    val dismissed: Boolean = false
)

/** What happens to the notification of a detection that is baseline at the current place. */
enum class BaselineAlertMode(val displayName: String, val description: String) {
    OFF("Alert normally", "Only tag the detection; notifications are unchanged"),
    SILENT("Notify silently", "Post the notification without sound, vibration or popup"),
    SUPPRESS(
        "No notification",
        "Do not notify for Info to Medium detections; High ones are still posted silently"
    );

    companion object {
        fun fromName(name: String?): BaselineAlertMode = entries.firstOrNull { it.name == name } ?: SILENT
    }
}

data class PlaceBaselineSettings(
    val alertMode: BaselineAlertMode = BaselineAlertMode.SILENT,
    /**
     * Keep a coarse record of where the device stays for a long time so a place can be
     * suggested. Off by default: it is location history, even if encrypted and on-device.
     */
    val suggestPlaces: Boolean = false
)

/** Decoded content of the place store, as both processes see it. */
data class BaselineSnapshot(
    val places: List<Place> = emptyList(),
    /** placeId -> learned baseline. */
    val baselines: Map<String, PlaceBaseline> = emptyMap(),
    /** Identity key -> last time a tracker with that identity was seen away from every place. */
    val away: Map<String, Long> = emptyMap(),
    val settings: PlaceBaselineSettings = PlaceBaselineSettings()
) {
    fun baselineOf(placeId: String): PlaceBaseline = baselines[placeId] ?: PlaceBaseline(placeId = placeId)
}

/** Where a detection stands relative to a place. */
enum class BaselineStatus {
    /** Not at a place, or the detection has no stable identity. */
    NONE,
    /** Seen at the place but not long enough to be baseline. */
    LEARNING,
    /** First appeared after the place's baseline had matured. */
    NEW_AT_PLACE,
    /** Part of the normal environment of the place. */
    BASELINE,
    /** The user marked it "not normal" at the place. */
    EXCLUDED
}

/** Why a baseline detection still alerts normally. */
enum class NeverSuppressReason(val description: String) {
    CONFIRMED_THREAT("you confirmed it as a threat"),
    CRITICAL_SEVERITY("critical severity"),
    CELLULAR_OR_IMSI("cellular / IMSI-catcher indicators always alert"),
    FORENSICS_DEVICE("forensics devices always alert"),
    COVERT_OR_ATTACK_DEVICE("covert surveillance and attack tools always alert"),
    BEHAVIOURAL("the alert is about behaviour, not about a known device"),
    TRACKER_SEEN_ELSEWHERE("this tracker was also seen away from the place"),
    ESCALATION("the device did something more serious than before"),
    TEST_MODE("test-mode detection")
}

data class BaselineAssessment(
    val status: BaselineStatus = BaselineStatus.NONE,
    val placeId: String? = null,
    val placeName: String? = null,
    /** Set when a never-suppress rule applies, whatever the status. */
    val blockReason: NeverSuppressReason? = null
) {
    /** The only state in which a notification may be lowered. */
    val suppressible: Boolean
        get() = status == BaselineStatus.BASELINE && blockReason == null && placeName != null

    /** Short tag shown with the detection, or null. */
    val tag: String?
        get() = when {
            placeName == null -> null
            status == BaselineStatus.BASELINE -> "baseline at $placeName"
            status == BaselineStatus.NEW_AT_PLACE -> "new at $placeName"
            else -> null
        }

    companion object {
        val NONE = BaselineAssessment()
    }
}

/** Effect of the place baseline on one notification; consumed by `AlertPolicy`. */
enum class BaselineAlertEffect { NONE, SILENT, SUPPRESS }
