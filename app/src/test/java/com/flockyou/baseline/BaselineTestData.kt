package com.flockyou.baseline

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel

/** Shared fixtures for the place-baseline tests. */
internal object BaselineTestData {
    const val DAY = 86_400_000L
    const val HOUR = 3_600_000L
    const val MINUTE = 60_000L

    /** A fixed "now" (2026-01-15 12:00 UTC); tests pass UTC explicitly where days matter. */
    const val NOW = 1_768_478_400_000L

    const val HOME_LAT = 52.5200
    const val HOME_LON = 13.4050
    /** About 1.1 km north of home. */
    const val AWAY_LAT = 52.5300
    const val AWAY_LON = 13.4050
    const val WORK_LAT = 52.5000
    const val WORK_LON = 13.4500

    val home = Place(id = "home", name = "Home", kind = PlaceKind.HOME, latitude = HOME_LAT, longitude = HOME_LON, radiusMeters = 150)
    val work = Place(id = "work", name = "Work", kind = PlaceKind.WORK, latitude = WORK_LAT, longitude = WORK_LON, radiusMeters = 150)

    fun wifi(
        bssid: String? = "00:11:22:33:44:55",
        ssid: String? = "Ring-Doorbell",
        type: DeviceType = DeviceType.RING_DOORBELL,
        method: DetectionMethod = DetectionMethod.SSID_PATTERN,
        level: ThreatLevel = ThreatLevel.LOW,
        lat: Double? = HOME_LAT,
        lon: Double? = HOME_LON,
        confirmed: Boolean = false,
        matchedPatterns: String? = null,
        id: String = "det-wifi"
    ) = Detection(
        id = id,
        protocol = DetectionProtocol.WIFI,
        detectionMethod = method,
        deviceType = type,
        macAddress = bssid,
        ssid = ssid,
        rssi = -60,
        signalStrength = SignalStrength.MEDIUM,
        latitude = lat,
        longitude = lon,
        threatLevel = level,
        threatScore = 40,
        confirmedThreat = confirmed,
        matchedPatterns = matchedPatterns
    )

    fun ble(
        mac: String? = "00:1A:7D:DA:71:13",
        name: String? = null,
        type: DeviceType = DeviceType.BLUETOOTH_BEACON,
        method: DetectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        level: ThreatLevel = ThreatLevel.LOW,
        lat: Double? = HOME_LAT,
        lon: Double? = HOME_LON,
        id: String = "det-ble"
    ) = Detection(
        id = id,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = method,
        deviceType = type,
        deviceName = name,
        macAddress = mac,
        rssi = -70,
        signalStrength = SignalStrength.WEAK,
        latitude = lat,
        longitude = lon,
        threatLevel = level,
        threatScore = 40
    )

    fun other(
        protocol: DetectionProtocol,
        type: DeviceType,
        method: DetectionMethod,
        level: ThreatLevel = ThreatLevel.HIGH,
        mac: String? = null,
        ssid: String? = null
    ) = Detection(
        id = "det-other",
        protocol = protocol,
        detectionMethod = method,
        deviceType = type,
        macAddress = mac,
        ssid = ssid,
        rssi = -60,
        signalStrength = SignalStrength.MEDIUM,
        latitude = HOME_LAT,
        longitude = HOME_LON,
        threatLevel = level,
        threatScore = 75
    )

    /** An entry that satisfies the baseline rule at [NOW]. */
    fun baselineEntry(
        keys: List<String>,
        firstSeen: Long = NOW - 10 * DAY,
        lastSeen: Long = NOW - HOUR,
        sightings: Int = PlaceBaselinePolicy.MIN_SIGHTINGS,
        daysSeen: Int = PlaceBaselinePolicy.MIN_DAYS_SEEN,
        excluded: Boolean = false,
        detectionIds: List<String> = emptyList()
    ) = BaselineEntry(
        keys = keys,
        kind = IdentityKind.WIFI,
        label = "Device",
        firstSeen = firstSeen,
        lastSeen = lastSeen,
        sightings = sightings,
        lastCounted = lastSeen,
        daysSeen = daysSeen,
        lastDay = 0,
        excluded = excluded,
        detectionIds = detectionIds
    )

    /** A place baseline that matured 20 days before [NOW]. */
    fun matureBaseline(placeId: String = "home", entries: List<BaselineEntry> = emptyList()) = PlaceBaseline(
        placeId = placeId,
        daysPresent = 10,
        lastPresentDay = 0,
        maturedAt = NOW - 20 * DAY,
        entries = entries
    )

    fun keysOf(detection: Detection): List<String> = BaselineIdentity.of(detection)!!.keys

    /** Snapshot with one place whose baseline contains [detection]'s identity. */
    fun snapshotWithBaseline(
        detection: Detection,
        place: Place = home,
        extraPlaces: List<Place> = emptyList(),
        extraBaselines: Map<String, PlaceBaseline> = emptyMap(),
        away: Map<String, Long> = emptyMap(),
        entry: BaselineEntry = baselineEntry(keysOf(detection))
    ) = BaselineSnapshot(
        places = listOf(place) + extraPlaces,
        baselines = mapOf(place.id to matureBaseline(place.id, listOf(entry))) + extraBaselines,
        away = away
    )
}
