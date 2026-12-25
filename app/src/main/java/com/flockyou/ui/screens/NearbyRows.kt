package com.flockyou.ui.screens

import androidx.compose.runtime.Immutable
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DeviceType
import com.flockyou.data.repository.OwnDeviceMatcher
import com.flockyou.locate.LocateTarget
import com.flockyou.locate.TrackerLocate
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomaly
import com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo
import com.flockyou.monitoring.SatelliteMonitor
import com.flockyou.service.BLE_ADDRESS_PUBLIC
import com.flockyou.service.SeenDevice
import com.flockyou.service.UltrasonicDetector.BeaconDetection
import com.flockyou.service.UltrasonicDetector.UltrasonicAnomaly
import com.flockyou.ui.components.UiTimeFormat
import java.util.concurrent.ConcurrentHashMap

// Pure (JVM-testable) row derivation for the Nearby screen. Everything here runs off the main
// thread (Dispatchers.Default, see NearbyDevicesScreen), never in composition.

// ==================== Keyed rows ====================

/** One lazy-list row with a key that is unique within its list. */
@Immutable
internal data class KeyedRow<T>(val key: String, val item: T)

/**
 * Pairs every item with a unique LazyColumn key. Items whose [baseKey] repeats get a `#n`
 * suffix (in list order) instead of being dropped, so nothing is filtered and no duplicate
 * key can crash the list. Call inside `remember(list)` or off the main thread, not on every
 * recomposition.
 */
internal fun <T> withUniqueKeys(items: List<T>, baseKey: (T) -> String): List<KeyedRow<T>> {
    val seen = HashMap<String, Int>(items.size)
    return items.map { item ->
        val base = baseKey(item)
        val n = seen[base] ?: 0
        seen[base] = n + 1
        KeyedRow(if (n == 0) base else "$base#$n", item)
    }
}

/**
 * Seen BLE / WiFi devices newest-first by first sighting (then address), uniquely keyed.
 * A device that just came into range lands at the top, while rows do not reshuffle on
 * RSSI or last-seen ticks (firstSeen never changes for a given device).
 */
internal fun stableDeviceRows(devices: List<SeenDevice>): List<KeyedRow<SeenDevice>> =
    withUniqueKeys(
        devices.sortedWith(compareByDescending<SeenDevice> { it.firstSeen }.thenBy { it.id })
    ) { it.id }

/** HH:mm:ss for the Nearby screen, via the cached thread-safe [UiTimeFormat]. */
internal fun nearbyTime(epochMillis: Long): String = UiTimeFormat.format(epochMillis, "HH:mm:ss")

/** Full local date and time for the technical details. */
internal fun nearbyDateTime(epochMillis: Long): String =
    UiTimeFormat.format(epochMillis, "yyyy-MM-dd HH:mm:ss")

// ==================== Device row model ====================

/** The tag chip of a Nearby row. Priority when several apply: own, then tracker, then camera. */
internal enum class NearbyTag(val label: String) {
    OWN("Yours"),
    TRACKER("Tracker"),
    CAMERA("Camera")
}

/**
 * One BLE / Wi-Fi row with everything the row draws precomputed.
 *
 * @property key unique key within its list (stable across ticks)
 * @property idLine "random · 6E:21:…:9A", "Amazon · 34:3E:A4:…:7F" or the shortened id alone
 * @property idLineFull the same with the full address (advanced mode)
 * @property signalBars 1..4, see [signalBarsFor]
 * @property locateTarget "Locate tracker" target (BLE trackers only), else null
 * @property trackerType the tracker brand behind a [NearbyTag.TRACKER] row when it can be told
 *   (AirTag / Find My, Tile, SmartTag, or the pattern type), else null; used by the quiet-tracker
 *   switches (see [nearbyQuietResult])
 */
@Immutable
internal data class NearbyDeviceRowModel(
    val key: String,
    val device: SeenDevice,
    val isBle: Boolean,
    val tag: NearbyTag?,
    val isRandomAddress: Boolean,
    val idLine: String,
    val idLineFull: String,
    val signalBars: Int,
    val locateTarget: LocateTarget?,
    val trackerType: DeviceType? = null
)

/** Pattern lookups behind the tag and id line; swappable in tests. */
internal interface NearbyDeviceLookup {
    /** "Locate tracker" target for a BLE device that advertises like a tracker. */
    fun locateTarget(device: SeenDevice): LocateTarget?

    /** Device type from the name / SSID patterns, or the OUI prefix table when [isRandom] is false. */
    fun patternDeviceType(device: SeenDevice, isBle: Boolean, isRandom: Boolean): DeviceType?

    /** Vendor from the curated OUI prefix table, when [SeenDevice.manufacturer] is null. */
    fun prefixManufacturer(id: String): String?
}

/** [NearbyDeviceLookup] on [TrackerLocate] and [DetectionPatterns], cached per device fingerprint. */
internal object DefaultNearbyDeviceLookup : NearbyDeviceLookup {
    private const val MAX_CACHE = 4096
    private val NONE = Any()
    private val locateCache = ConcurrentHashMap<String, Any>()
    private val typeCache = ConcurrentHashMap<String, Any>()
    private val prefixCache = ConcurrentHashMap<String, Any>()

    @Suppress("UNCHECKED_CAST")
    private fun <T> cached(cache: ConcurrentHashMap<String, Any>, key: String, compute: () -> T?): T? {
        if (cache.size > MAX_CACHE) cache.clear()
        val hit = cache.getOrPut(key) { compute() ?: NONE }
        return if (hit === NONE) null else hit as T
    }

    override fun locateTarget(device: SeenDevice): LocateTarget? =
        cached(
            locateCache,
            "${device.id}|${device.name}|${device.manufacturerData.hashCode()}|${device.serviceUuids.hashCode()}|${device.serviceData16.hashCode()}"
        ) { TrackerLocate.targetFor(device) }

    override fun patternDeviceType(device: SeenDevice, isBle: Boolean, isRandom: Boolean): DeviceType? =
        cached(typeCache, "$isBle|$isRandom|${device.id}|${device.name}") {
            val name = device.name?.takeIf { it.isNotBlank() }
            val byName = name?.let {
                if (isBle) DetectionPatterns.matchBleNamePattern(it) else DetectionPatterns.matchSsidPattern(it)
            }?.deviceType
            byName ?: if (!isRandom) DetectionPatterns.matchMacPrefix(device.id)?.deviceType else null
        }

    override fun prefixManufacturer(id: String): String? =
        cached(prefixCache, id) { DetectionPatterns.matchMacPrefix(id)?.manufacturer }
}

private val MAC_REGEX = Regex("^[0-9A-Fa-f]{2}([:-][0-9A-Fa-f]{2}){5}$")

/** True when [device] uses a random / private address (BLE address type, else the locally administered bit). */
internal fun isRandomAddress(device: SeenDevice): Boolean {
    val type = device.addressType
    return when {
        type == BLE_ADDRESS_PUBLIC -> false
        type != null && type.startsWith("random") -> true
        else -> OwnDeviceMatcher.isRandomizedMac(device.id)
    }
}

/**
 * Shortened address for the id line: "6E:21:…:9A" for a random address, "34:3E:A4:…:7F"
 * (vendor prefix kept) for a public one. A non-MAC id is returned unchanged.
 */
internal fun shortenAddress(id: String, random: Boolean): String {
    if (!MAC_REGEX.matches(id)) return id
    val octets = id.uppercase().split(':', '-')
    val head = octets.take(if (random) 2 else 3).joinToString(":")
    return "$head:…:${octets.last()}"
}

/** "random · <addr>" for a random address, "<vendor> · <addr>" when a vendor is known, else the address. */
internal fun nearbyIdLine(address: String, random: Boolean, manufacturer: String?): String = when {
    random -> "random · $address"
    !manufacturer.isNullOrBlank() -> "$manufacturer · $address"
    else -> address
}

/** Signal bars 1..4 (design Nearby.dc.html): > -55 dBm 4, > -67 3, > -80 2, else 1. */
internal fun signalBarsFor(rssi: Int): Int = when {
    rssi > -55 -> 4
    rssi > -67 -> 3
    rssi > -80 -> 2
    else -> 1
}

/** Device types tagged "Camera" (fixed / doorbell / ALPR cameras; not body cameras). */
internal fun isCameraType(type: DeviceType): Boolean =
    type != DeviceType.BODY_CAMERA && (
        type.name.contains("CAMERA") || type.name.contains("DOORBELL") ||
            type == DeviceType.LICENSE_PLATE_READER
        )

/** The tag from the three signals; see [NearbyTag] for the priority. */
internal fun classifyNearbyTag(isOwn: Boolean, isTracker: Boolean, patternType: DeviceType?): NearbyTag? = when {
    isOwn -> NearbyTag.OWN
    isTracker || (patternType != null && patternType in OwnDeviceMatcher.trackerDeviceTypes) -> NearbyTag.TRACKER
    patternType != null && isCameraType(patternType) -> NearbyTag.CAMERA
    else -> null
}

/**
 * Whether [device] is in the own-device list ([ownKeys] from `MainViewModel.ownDeviceKeys`).
 * Seen devices carry no detection, so only the address keys (BLE MAC / Wi-Fi BSSID) and the
 * Wi-Fi SSID are compared; the BLE stable-id key needs a detection's payload.
 */
internal fun isOwnSeenDevice(device: SeenDevice, isBle: Boolean, ownKeys: Set<String>): Boolean {
    if (ownKeys.isEmpty()) return false
    val mac = OwnDeviceMatcher.normalizeMac(device.id)
    return if (isBle) {
        mac != null && OwnDeviceMatcher.key(OwnDeviceMatcher.TYPE_MAC, mac) in ownKeys
    } else {
        (mac != null && OwnDeviceMatcher.key(OwnDeviceMatcher.TYPE_BSSID, mac) in ownKeys) ||
            (!device.name.isNullOrEmpty() &&
                OwnDeviceMatcher.key(OwnDeviceMatcher.TYPE_SSID, device.name) in ownKeys)
    }
}

/** Builds the row models of one list, in [stableDeviceRows] order. */
internal fun nearbyDeviceRows(
    devices: List<SeenDevice>,
    isBle: Boolean,
    ownKeys: Set<String>,
    lookup: NearbyDeviceLookup
): List<NearbyDeviceRowModel> = stableDeviceRows(devices).map { (key, device) ->
    val random = isRandomAddress(device)
    val target = if (isBle) lookup.locateTarget(device) else null
    val patternType = lookup.patternDeviceType(device, isBle, random)
    val tag = classifyNearbyTag(
        isOwn = isOwnSeenDevice(device, isBle, ownKeys),
        isTracker = target != null,
        patternType = patternType
    )
    val manufacturer = device.manufacturer ?: if (random) null else lookup.prefixManufacturer(device.id)
    NearbyDeviceRowModel(
        key = key,
        device = device,
        isBle = isBle,
        tag = tag,
        isRandomAddress = random,
        idLine = nearbyIdLine(shortenAddress(device.id, random), random, manufacturer),
        idLineFull = nearbyIdLine(device.id, random, manufacturer),
        signalBars = signalBarsFor(device.rssi),
        locateTarget = target,
        trackerType = if (tag == NearbyTag.TRACKER) nearbyTrackerType(device, patternType) else null
    )
}

/** SIG company identifier of Apple (Bluetooth SIG assigned numbers, company identifiers: 0x004C). */
private const val COMPANY_APPLE = 0x004C

/** SIG company identifier of Tile, Inc. (Bluetooth SIG assigned numbers, company identifiers: 0x067C). */
private const val COMPANY_TILE = 0x067C

/**
 * Tile service UUIDs, as in TrackerDatabase's "tile_tracker" signature: the three Bluetooth SIG
 * member UUIDs of Tile, Inc. (0xFE5A, listed before, is Cronologics Corporation's).
 */
private val TILE_SERVICE_UUIDS = setOf("FEED", "FEEC", "FD84")

private val TILE_NAME = Regex("^Tile.*", RegexOption.IGNORE_CASE)

/** Short 16-bit form of a SIG base UUID ("0000FEED-0000-1000-8000-00805F9B34FB" -> "FEED"), else the input uppercased. */
private fun shortUuid(uuid: String): String {
    val u = uuid.trim().uppercase()
    return if (u.length == 36 && u.startsWith("0000") && u.endsWith("-0000-1000-8000-00805F9B34FB")) u.substring(4, 8) else u
}

/** Lenient hex decoding of advert bytes ("1219..." or "12:19:..."); null when not hex. */
private fun hexBytes(hex: String): ByteArray? {
    val clean = hex.filter { it.isLetterOrDigit() }
    if (clean.isEmpty() || clean.length % 2 != 0) return null
    return try {
        ByteArray(clean.length / 2) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    } catch (e: NumberFormatException) {
        null
    }
}

/**
 * The quietable tracker brand of a nearby device tagged "Tracker", from its advert: an Apple Find
 * My payload is AIRTAG (the switch of the whole Find My family: the AirTag switch also quiets
 * APPLE_FIND_MY_DEVICE rows), the
 * SmartTag service SAMSUNG_SMARTTAG, the Tile company id / service / name TILE_TRACKER; otherwise
 * [patternType] when it is a tracker type, else null (generic trackers are never quieted).
 */
internal fun nearbyTrackerType(device: SeenDevice, patternType: DeviceType?): DeviceType? {
    val apple = device.manufacturerData[COMPANY_APPLE]
    if (apple != null && com.flockyou.detection.framework.TrackerDatabase.isFindMyPayload(COMPANY_APPLE, hexBytes(apple))) {
        return DeviceType.AIRTAG
    }
    if (com.flockyou.detection.framework.TrackerDatabase.hasSmartTagService(device.serviceUuids)) {
        return DeviceType.SAMSUNG_SMARTTAG
    }
    if (COMPANY_TILE in device.manufacturerData ||
        device.serviceUuids.any { shortUuid(it) in TILE_SERVICE_UUIDS } ||
        device.name?.let { TILE_NAME.matches(it) } == true
    ) {
        return DeviceType.TILE_TRACKER
    }
    return patternType?.takeIf { it in OwnDeviceMatcher.trackerDeviceTypes }
}

/** Normalised OUI key, as `OuiLookupViewModel.lookupResults` keys its map. */
internal fun ouiCacheKey(macOrOui: String): String =
    macOrOui.uppercase().replace("-", "").replace(":", "").replace(".", "").take(6)

// ==================== Screen rows ====================

/**
 * Every ordered, uniquely keyed list and count the Nearby screen renders, derived from one
 * [NearbyUiState] snapshot. Built off the main thread (see [NearbyDevicesScreen]). Nothing is
 * filtered here: every input item appears in its row list (duplicate keys get a `#n` suffix).
 */
@Immutable
internal data class NearbyRows(
    val bleRows: List<NearbyDeviceRowModel> = emptyList(),
    val wifiRows: List<NearbyDeviceRowModel> = emptyList(),
    val bleNamedCount: Int = 0,
    val bleKnownMfrCount: Int = 0,
    val wifiNamedCount: Int = 0,
    val wifiKnownMfrCount: Int = 0,
    val cellTowerCount: Int = 0,
    val beaconRows: List<KeyedRow<BeaconDetection>> = emptyList(),
    val ultrasonicAnomalyRows: List<KeyedRow<UltrasonicAnomaly>> = emptyList(),
    val gnssSatelliteRows: List<KeyedRow<SatelliteInfo>> = emptyList(),
    val gnssAnomalyRows: List<KeyedRow<GnssAnomaly>> = emptyList(),
    val satelliteAnomalyRows: List<KeyedRow<SatelliteMonitor.SatelliteAnomaly>> = emptyList()
) {
    /** Devices in the subtitle: Bluetooth + Wi-Fi + cell towers. */
    val deviceCount: Int get() = bleRows.size + wifiRows.size + cellTowerCount
}

internal fun NearbyUiState.toNearbyRows(
    ownKeys: Set<String> = emptySet(),
    lookup: NearbyDeviceLookup = DefaultNearbyDeviceLookup
): NearbyRows = NearbyRows(
    // BLE / WiFi rows in a stable first-seen order (then address), never re-sorted by RSSI
    // or last-seen on each tick. Unique keys survive duplicate ids.
    bleRows = nearbyDeviceRows(seenBleDevices, isBle = true, ownKeys = ownKeys, lookup = lookup),
    wifiRows = nearbyDeviceRows(seenWifiNetworks, isBle = false, ownKeys = ownKeys, lookup = lookup),
    bleNamedCount = seenBleDevices.count { !it.name.isNullOrEmpty() },
    bleKnownMfrCount = seenBleDevices.count { it.manufacturer != null },
    wifiNamedCount = seenWifiNetworks.count { !it.name.isNullOrEmpty() },
    wifiKnownMfrCount = seenWifiNetworks.count { it.manufacturer != null },
    cellTowerCount = seenCellTowers.size,
    // Beacons in a stable first-detected order (then frequency): lastDetected changes every
    // tick and would reshuffle the rows. Anomaly timestamps never change, so newest-first is stable.
    beaconRows = withUniqueKeys(
        ultrasonicBeacons.sortedWith(compareBy({ it.firstDetected }, { it.frequency }))
    ) { "beacon-${it.frequency}" },
    ultrasonicAnomalyRows = withUniqueKeys(ultrasonicAnomalies.sortedByDescending { it.timestamp }) { it.id },
    // Satellites arrive pre-ordered (constellation, svid) from the ViewModel: no re-sort.
    gnssSatelliteRows = withUniqueKeys(gnssSatellites) { "${it.constellation.code}-${it.svid}" },
    gnssAnomalyRows = withUniqueKeys(gnssAnomalies.sortedByDescending { it.timestamp }) { it.id },
    // Two anomalies of one type can share a millisecond timestamp; withUniqueKeys suffixes
    // repeats so every LazyColumn key is unique without using the list position.
    satelliteAnomalyRows = withUniqueKeys(satelliteAnomalies.take(20)) { "sat-${it.type}-${it.timestamp}" }
)

// ==================== Hold list ====================

/** The rows to draw: the frozen [snapshot] while [held] (the live rows until one is taken), else [live]. */
internal fun heldOrLive(held: Boolean, snapshot: NearbyRows?, live: NearbyRows): NearbyRows =
    if (held) snapshot ?: live else live

/** Bluetooth / Wi-Fi rows in [live] whose key is not in the frozen [snapshot] (the "N new" pill). */
internal fun countNewRows(snapshot: NearbyRows, live: NearbyRows): Int {
    val bleKeys = snapshot.bleRows.mapTo(HashSet()) { it.key }
    val wifiKeys = snapshot.wifiRows.mapTo(HashSet()) { it.key }
    return live.bleRows.count { it.key !in bleKeys } + live.wifiRows.count { it.key !in wifiKeys }
}
