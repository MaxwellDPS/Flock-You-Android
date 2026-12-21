package com.flockyou.data.repository

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import kotlinx.coroutines.flow.Flow
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A device the user told us belongs to them ("This is mine").
 *
 * Marking a device as own only lowers ALERTING for it (no popup, no sound). It is still
 * detected, stored and shown. Behavioural detections are never affected, see [OwnDeviceMatcher].
 *
 * Stored in the encrypted database, never leaves the device.
 */
@Entity(
    tableName = "own_devices",
    indices = [Index(value = ["matchType", "matchValue"], unique = true)]
)
data class OwnDevice(
    @PrimaryKey
    val id: String = UUID.randomUUID().toString(),
    /** One of the [OwnDeviceMatcher] TYPE_* constants. */
    val matchType: String,
    /** Normalised value for [matchType]. */
    val matchValue: String,
    /** Human readable label shown in settings (device name / SSID / type). */
    val label: String? = null,
    /** DeviceType name at the time it was marked (display only). */
    val deviceType: String? = null,
    /** DetectionProtocol name at the time it was marked (display only). */
    val protocol: String? = null,
    /** Shared by all rows created from one "This is mine" tap, so they are removed together. */
    val groupId: String,
    val addedAt: Long = System.currentTimeMillis()
)

@Dao
interface OwnDeviceDao {
    @Query("SELECT * FROM own_devices ORDER BY addedAt DESC")
    fun observeAll(): Flow<List<OwnDevice>>

    @Query("SELECT * FROM own_devices")
    suspend fun getAll(): List<OwnDevice>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(devices: List<OwnDevice>)

    @Query("DELETE FROM own_devices WHERE matchType = :matchType AND matchValue = :matchValue")
    suspend fun deleteByKey(matchType: String, matchValue: String)

    @Query("SELECT COUNT(*) FROM own_devices WHERE matchType = :matchType AND matchValue = :matchValue")
    suspend fun countByKey(matchType: String, matchValue: String): Int

    @Query("DELETE FROM own_devices WHERE groupId = :groupId")
    suspend fun deleteGroup(groupId: String)

    @Query("DELETE FROM own_devices")
    suspend fun deleteAll()
}

/**
 * Pure matching rules for own devices.
 *
 * Identity used, by protocol:
 *  - WiFi: BSSID when known, otherwise the exact SSID. A network with our SSID but a different
 *    BSSID is NOT ours (that is exactly what an evil twin looks like).
 *  - Bluetooth LE: the MAC address. For randomised (locally administered) addresses the MAC
 *    stops matching after it rotates, so a second key is stored: device type + manufacturer +
 *    advertised name + service UUIDs. That key is only produced when the device advertises a
 *    name, because without one it would match every device of that model, including someone
 *    else's tracker.
 *  - Everything else (cellular, GNSS, RF, audio, satellite): cannot be marked as own.
 *
 * Trackers and following ("tracking") detections: a device the user marked is still recorded,
 * but its tracker / following alerts are not raised ([suppressesTrackingAlert]). That only
 * ever happens on the exact address the user marked (BLE MAC, WiFi BSSID): an address cannot
 * be produced by text in an advert, while a name or SSID can, so a stranger's tracker that
 * copies the name of the user's tracker must never inherit "mine". For the same reason
 * tracker types get no name-based key at all (every Tile advertising "Tile" would share it).
 * Coverage: static-address trackers (e.g. a Tile keeping one address for days) and WiFi
 * networks are re-identified for as long as they keep that address. A tracker that rotates
 * its address (AirTag, SmartTag) is "mine" only until it rotates; the app does not carry the
 * mark across a rotation because the rotation link is inferred, and a wrong link here would
 * silence a real stalking alert.
 */
object OwnDeviceMatcher {
    const val TYPE_MAC = "MAC"
    const val TYPE_BSSID = "BSSID"
    const val TYPE_SSID = "SSID"
    const val TYPE_BLE_ID = "BLE_ID"

    /**
     * Detection.deviceKey of the marked device (a rotating device's stable identity, set by its
     * handler). Stored when the user marks a device, but NOT part of [keysFor]: nothing is
     * lowered or suppressed on it unless the producer of the key asks for it explicitly through
     * [matchesDeviceKey], because the key is computed (a rotation link), not an address.
     */
    const val TYPE_DEVICE_KEY = "DEVICE_KEY"

    /**
     * "My hotspot": a network name the user marked as theirs from a following report on a
     * locally administered (randomised, changing) BSSID, such as a phone's hotspot. Honoured only
     * by [suppressesTrackingAlert] for following reports ([hotspotKeyOf]); never for evil twin,
     * deauth, rogue AP, hidden camera or any other finding, so a clone of the name is still
     * reported, and never for the name on a vendor (globally administered) BSSID.
     */
    const val TYPE_HOTSPOT_SSID = "HOTSPOT_SSID"

    /** Detection methods that describe behaviour, not a device. Never suppressed. */
    private val behaviouralMethods: Set<DetectionMethod> = setOf(
        DetectionMethod.BEHAVIOR_ANALYSIS,
        DetectionMethod.TRACKER_FOLLOWING,
        DetectionMethod.WIFI_EVIL_TWIN,
        DetectionMethod.WIFI_DEAUTH_ATTACK,
        DetectionMethod.WIFI_FORCED_DISCONNECT,
        DetectionMethod.WIFI_ROGUE_AP,
        DetectionMethod.WIFI_SIGNAL_ANOMALY,
        DetectionMethod.WIFI_FOLLOWING,
        DetectionMethod.WIFI_SURVEILLANCE_VAN,
        DetectionMethod.WIFI_KARMA_ATTACK,
        DetectionMethod.WIFI_CHANNEL_RESERVATION_FLOOD,
        // Joined-network findings are about what happens on a network, typically the user's own
        DetectionMethod.WIFI_NETWORK_MITM,
        DetectionMethod.WIFI_GATEWAY_CHANGE,
        DetectionMethod.WIFI_DNS_TAMPERING,
        DetectionMethod.WIFI_SECURITY_DOWNGRADE,
        DetectionMethod.WIFI_LINK_STATE_ANOMALY,
        DetectionMethod.KARMA_ATTACK_DETECTED,
        DetectionMethod.MITM_DETECTED,
        DetectionMethod.PINEAPPLE_DETECTED,
        DetectionMethod.PACKET_CAPTURE,
        DetectionMethod.FLIPPER_BLE_SPAM,
        DetectionMethod.FLIPPER_FAST_PAIR_SPAM,
        DetectionMethod.FLIPPER_APPLE_SPAM,
        // What a Remote ID drone is doing relative to the user (DroneFlightPatternAnalyzer)
        DetectionMethod.DRONE_INTERCEPT,
        DetectionMethod.DRONE_CIRCLING,
        DetectionMethod.DRONE_FOLLOWING
    )

    /** Consumer tracker types: marking one never uses its name, only its exact address. */
    val trackerDeviceTypes: Set<DeviceType> = setOf(
        DeviceType.AIRTAG,
        DeviceType.APPLE_FIND_MY_DEVICE,
        DeviceType.TILE_TRACKER,
        DeviceType.SAMSUNG_SMARTTAG,
        DeviceType.GENERIC_BLE_TRACKER,
        DeviceType.TRACKING_DEVICE
    )

    /**
     * Behavioural methods that are about one identifiable device travelling with the user. The
     * user may say that device is theirs (their own Tile, their car hotspot); every other
     * behavioural method (evil twin, deauth, spam, MITM, ...) is about an attack, never "mine".
     */
    private val trackingMethods: Set<DetectionMethod> = setOf(
        DetectionMethod.TRACKER_FOLLOWING,
        DetectionMethod.WIFI_FOLLOWING
    )

    /** Exact-address key types: the only keys that can suppress a tracking alert. */
    private val addressKeyTypes: Set<String> = setOf(TYPE_MAC, TYPE_BSSID)

    private val behaviouralDeviceTypes: Set<DeviceType> = setOf(
        DeviceType.ROGUE_AP,
        DeviceType.MAN_IN_MIDDLE,
        DeviceType.WIFI_PINEAPPLE,
        DeviceType.FLIPPER_ZERO_SPAM,
        DeviceType.STINGRAY_IMSI,
        DeviceType.CELLULAR_ANOMALY,
        DeviceType.GNSS_ANOMALY,
        DeviceType.SURVEILLANCE_VAN
    )

    /**
     * True for detections that must always alert normally even when the emitting device was
     * marked as own: following/stalking, evil twin, deauth, spam, MITM, and every protocol that
     * has no stable device identity.
     */
    fun isBehavioural(detection: Detection): Boolean =
        detection.detectionMethod in behaviouralMethods ||
            detection.deviceType in behaviouralDeviceTypes ||
            (detection.protocol != DetectionProtocol.WIFI &&
                detection.protocol != DetectionProtocol.BLUETOOTH_LE)

    fun normalizeMac(mac: String?): String? =
        mac?.trim()?.uppercase()?.replace('-', ':')?.takeIf { it.isNotEmpty() }

    /** The address of [detection] for matching; null for a row key that is no device's address. */
    private fun matchableMac(detection: Detection): String? =
        normalizeMac(detection.macAddress?.takeUnless { com.flockyou.data.model.DetectionAddress.isSyntheticKey(it) })

    /** Locally administered bit set in the first octet = randomised / private address. */
    fun isRandomizedMac(mac: String?): Boolean {
        val first = normalizeMac(mac)?.substringBefore(':')?.take(2)?.toIntOrNull(16) ?: return false
        return first and 0x02 != 0
    }

    /** Stable BLE identity for devices with rotating addresses, or null when not identifying enough. */
    fun bleStableId(detection: Detection): String? {
        // Never for trackers: the name is advert text a stranger's tracker can copy
        if (detection.deviceType in trackerDeviceTypes) return null
        val name = detection.deviceName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val uuids = detection.serviceUuids.orEmpty()
            .split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.sorted()
            .joinToString(",")
        return listOf(
            detection.deviceType.name,
            detection.manufacturer?.trim()?.lowercase().orEmpty(),
            name.lowercase(),
            uuids
        ).joinToString("|")
    }

    /**
     * Keys that identify the device behind [detection], most specific first.
     * Empty when the detection cannot be tied to a device.
     */
    fun keysFor(detection: Detection): List<Pair<String, String>> {
        val mac = matchableMac(detection)
        return when (detection.protocol) {
            DetectionProtocol.WIFI -> when {
                mac != null -> listOf(TYPE_BSSID to mac)
                !detection.ssid.isNullOrEmpty() -> listOf(TYPE_SSID to detection.ssid)
                else -> emptyList()
            }
            DetectionProtocol.BLUETOOTH_LE -> buildList {
                if (mac != null) add(TYPE_MAC to mac)
                if (mac == null || isRandomizedMac(mac)) {
                    bleStableId(detection)?.let { add(TYPE_BLE_ID to it) }
                }
            }
            else -> emptyList()
        }
    }

    /**
     * A tracker sighting or a following detection about one device with an exact address (BLE
     * MAC / WiFi BSSID). These can be marked as own; their alerts are then suppressed.
     */
    fun isTrackingDetection(detection: Detection): Boolean {
        val protocolOk = detection.protocol == DetectionProtocol.BLUETOOTH_LE ||
            detection.protocol == DetectionProtocol.WIFI
        if (!protocolOk || matchableMac(detection) == null) return false
        if (detection.deviceType in behaviouralDeviceTypes) return false
        val behaviouralNonTracking = detection.detectionMethod in behaviouralMethods &&
            detection.detectionMethod !in trackingMethods
        if (behaviouralNonTracking) return false
        return detection.deviceType in trackerDeviceTypes || detection.detectionMethod in trackingMethods
    }

    /** Whether the user can mark this detection as their own device at all. */
    fun canMark(detection: Detection): Boolean =
        (!isBehavioural(detection) || isTrackingDetection(detection)) && keysFor(detection).isNotEmpty()

    /**
     * The detection is a tracker / following detection of a device the user marked as theirs,
     * matched on its exact address. It is still stored and shown; its alert and notification
     * are not raised. Name- or SSID-based keys never count here.
     */
    fun suppressesTrackingAlert(detection: Detection, ownKeys: Set<String>): Boolean {
        if (ownKeys.isEmpty() || !isTrackingDetection(detection)) return false
        if (keysFor(detection).any { (type, value) -> type in addressKeyTypes && key(type, value) in ownKeys }) return true
        // "My hotspot": only a following report on a randomised BSSID ([hotspotKeyOf])
        return hotspotKeyOf(detection)?.let { (type, value) -> key(type, value) in ownKeys } == true
    }

    /**
     * The [TYPE_HOTSPOT_SSID] key of [detection], or null when it is not a following report of a
     * tracking-type WiFi network on a locally administered BSSID with a name. Only such a
     * report can store or match the key: an attack finding (evil twin, deauth, rogue AP, hidden
     * camera, surveillance van, ...) never has [DetectionMethod.WIFI_FOLLOWING] with a tracker
     * type, and a vendor BSSID is a fixed access point, not a phone hotspot.
     */
    fun hotspotKeyOf(detection: Detection): Pair<String, String>? {
        if (detection.protocol != DetectionProtocol.WIFI) return null
        if (detection.detectionMethod != DetectionMethod.WIFI_FOLLOWING) return null
        if (detection.deviceType !in trackerDeviceTypes) return null
        val mac = matchableMac(detection) ?: return null
        if (!isRandomizedMac(mac)) return null
        val ssid = detection.ssid?.takeIf { it.isNotBlank() } ?: return null
        return TYPE_HOTSPOT_SSID to ssid
    }

    /** The device behind [detection] is in [ownKeys] (set of "TYPE\u0000value"). */
    fun matchesDevice(detection: Detection, ownKeys: Set<String>): Boolean {
        if (ownKeys.isEmpty()) return false
        return keysFor(detection).any { (type, value) -> key(type, value) in ownKeys }
    }

    /**
     * The detection should get lowered alerting: it is one of the user's devices and it is not a
     * behavioural detection.
     */
    fun shouldLowerAlert(detection: Detection, ownKeys: Set<String>): Boolean =
        (!isBehavioural(detection) && matchesDevice(detection, ownKeys)) ||
            suppressesTrackingAlert(detection, ownKeys)

    fun key(type: String, value: String): String = "$type\u0000$value"

    fun keySet(devices: List<OwnDevice>): Set<String> =
        devices.mapTo(HashSet()) { key(it.matchType, it.matchValue) }

    /** The deviceKey entry to store for [detection], or null when it has none. */
    fun deviceKeyOf(detection: Detection): Pair<String, String>? =
        detection.deviceKey?.trim()?.takeIf { it.isNotEmpty() }?.let { TYPE_DEVICE_KEY to it }

    /**
     * Whether the user marked the device with [detection]'s deviceKey as theirs. Opt-in for the
     * producer of the key: [shouldLowerAlert] and [suppressesTrackingAlert] never look at it.
     */
    fun matchesDeviceKey(detection: Detection, ownKeys: Set<String>): Boolean {
        val (type, value) = deviceKeyOf(detection) ?: return false
        return key(type, value) in ownKeys
    }

    /** Rows to store when the user marks [detection] as theirs. */
    fun entriesFor(detection: Detection, now: Long = System.currentTimeMillis()): List<OwnDevice> {
        val groupId = UUID.randomUUID().toString()
        val label = detection.deviceName?.takeIf { it.isNotBlank() }
            ?: detection.ssid?.takeIf { it.isNotBlank() }
            ?: detection.deviceType.displayName
        return (keysFor(detection) + listOfNotNull(deviceKeyOf(detection), hotspotKeyOf(detection))).map { (type, value) ->
            OwnDevice(
                matchType = type,
                matchValue = value,
                label = label,
                deviceType = detection.deviceType.name,
                protocol = detection.protocol.name,
                groupId = groupId,
                addedAt = now
            )
        }
    }
}

/**
 * Access to the own-device list. Works in both the UI process and the :scanning process
 * (each has its own Room instance; multi-instance invalidation keeps [ownKeys] fresh).
 */
@Singleton
class OwnDeviceRepository @Inject constructor(
    private val database: FlockYouDatabase
) {
    private val dao: OwnDeviceDao get() = database.ownDeviceDao()

    val ownDevices: Flow<List<OwnDevice>> get() = dao.observeAll()

    suspend fun ownKeys(): Set<String> = OwnDeviceMatcher.keySet(dao.getAll())

    /** @return false when the detection cannot be marked (behavioural or no identity). */
    suspend fun markAsOwn(detection: Detection): Boolean {
        if (!OwnDeviceMatcher.canMark(detection)) return false
        dao.insertAll(OwnDeviceMatcher.entriesFor(detection))
        return true
    }

    suspend fun unmark(detection: Detection) {
        (OwnDeviceMatcher.keysFor(detection) + listOfNotNull(
            OwnDeviceMatcher.deviceKeyOf(detection), OwnDeviceMatcher.hotspotKeyOf(detection)
        ))
            .forEach { (type, value) -> dao.deleteByKey(type, value) }
    }

    /** Whether the device with this Detection.deviceKey was marked as the user's own. */
    suspend fun isOwnDeviceKey(deviceKey: String): Boolean =
        deviceKey.isNotBlank() && dao.countByKey(OwnDeviceMatcher.TYPE_DEVICE_KEY, deviceKey.trim()) > 0

    suspend fun remove(device: OwnDevice) = dao.deleteGroup(device.groupId)

    suspend fun clear() = dao.deleteAll()
}
