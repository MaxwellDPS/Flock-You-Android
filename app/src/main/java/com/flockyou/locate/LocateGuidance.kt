package com.flockyou.locate

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.detection.framework.hexToByteArray
import com.flockyou.detection.handler.TagFacts
import com.flockyou.service.SeenDevice
import java.net.URLEncoder

/** What "Locate tracker" needs to know about the device it was opened for. */
data class LocateTarget(
    val address: String,
    val name: String?,
    val deviceType: DeviceType?
)

/** Which detections / nearby devices can be located, and the navigation route for them. */
object TrackerLocate {

    const val ARG_ADDRESS = "mac"
    const val ARG_NAME = "name"
    const val ARG_TYPE = "type"
    const val ROUTE = "tracker_locate?$ARG_ADDRESS={$ARG_ADDRESS}&$ARG_NAME={$ARG_NAME}&$ARG_TYPE={$ARG_TYPE}"

    private val TRACKER_DEVICE_TYPES = setOf(
        DeviceType.AIRTAG,
        DeviceType.APPLE_FIND_MY_DEVICE,
        DeviceType.TILE_TRACKER,
        DeviceType.SAMSUNG_SMARTTAG,
        DeviceType.GENERIC_BLE_TRACKER
    )

    private val TRACKER_METHODS = setOf(
        DetectionMethod.AIRTAG_DETECTED,
        DetectionMethod.TILE_DETECTED,
        DetectionMethod.SMARTTAG_DETECTED,
        DetectionMethod.UNKNOWN_TRACKER,
        DetectionMethod.TRACKER_FOLLOWING
    )

    private val MAC_REGEX = Regex("^[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}$")

    fun isValidAddress(address: String?): Boolean = address != null && MAC_REGEX.matches(address)

    /** A BLE tracker detection with a usable address. */
    fun targetFor(detection: Detection): LocateTarget? {
        if (detection.protocol != DetectionProtocol.BLUETOOTH_LE) return null
        val address = detection.macAddress?.takeIf { isValidAddress(it) } ?: return null
        if (detection.deviceType !in TRACKER_DEVICE_TYPES && detection.detectionMethod !in TRACKER_METHODS) return null
        return LocateTarget(address.uppercase(), detection.deviceName, detection.deviceType)
    }

    /** A nearby BLE device that advertises like a tracker. */
    fun targetFor(device: SeenDevice): LocateTarget? {
        if (!device.type.equals("BLE", ignoreCase = true) || !isValidAddress(device.id)) return null
        val manufacturer = device.manufacturerData.entries.firstOrNull()
        val data = manufacturer?.value?.let {
            try {
                it.hexToByteArray()
            } catch (e: Exception) {
                null
            }
        }
        val label = LocateTargetFollower.trackerLabel(
            LocateAdvert(
                address = device.id,
                timestampMs = device.lastSeen,
                rssi = device.rssi,
                deviceName = device.name,
                manufacturerId = manufacturer?.key,
                manufacturerData = data,
                serviceUuids = device.serviceUuids.map { it.uppercase() },
                serviceDataUuids = device.serviceData16.orEmpty().keys.map { "0000%04X-0000-1000-8000-00805F9B34FB".format(it) }
            )
        ) ?: return null
        return LocateTarget(device.id.uppercase(), device.name ?: label, null)
    }

    fun route(target: LocateTarget): String =
        "tracker_locate?$ARG_ADDRESS=${encode(target.address)}" +
            "&$ARG_NAME=${encode(target.name.orEmpty())}" +
            "&$ARG_TYPE=${encode(target.deviceType?.name.orEmpty())}"

    /**
     * Rebuild the target from navigation arguments (already percent-decoded by Navigation);
     * null when the address is missing or malformed.
     */
    fun targetFromArgs(address: String?, name: String?, type: String?): LocateTarget? {
        val mac = address?.takeIf { isValidAddress(it) } ?: return null
        val deviceType = type?.takeIf { it.isNotEmpty() }?.let { t -> DeviceType.entries.firstOrNull { it.name == t } }
        return LocateTarget(mac.uppercase(), name?.takeIf { it.isNotBlank() }, deviceType)
    }

    /** Percent-encode for a route query value (URLEncoder writes a space as '+', which a URI does not decode). */
    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}

/** Search and "found it" guidance shown on the locate screen. */
object LocateGuidance {

    val HIDING_PLACES: List<String> = listOf(
        "Bags and clothing: outer and inner pockets, linings, under the base board of a bag, coat hems, luggage tags.",
        "Car exterior: inside wheel wells, behind bumpers and the number plate, on top of the fuel tank guard, " +
            "under the chassis rails (often in a magnetic case), in the tow-hook cover.",
        "Car interior: under and between seats, seat-back pockets, glove box, spare-wheel well, boot lining, " +
            "under floor mats, behind the sun visor, in door pockets.",
        "OBD-II port under the dashboard (plug-in trackers), and the fuse box or 12V sockets for wired ones.",
        "Bicycles and prams: under the saddle, inside the handlebar ends, in the bottle cage or reflector mounts.",
        "Gifts and parcels you were given recently: soft toys, key rings, phone cases, wallets."
    )

    val SEARCH_TIPS: List<String> = listOf(
        "Hold the phone flat and walk slowly: readings lag by a second or two.",
        "Turn around on the spot. Your body blocks the signal, so the level is highest when you face the tracker.",
        "When the gauge is high, move the phone along surfaces. The level jumps within a hand's width of the tracker.",
        "Metal (car bodies) blocks Bluetooth: check from inside and outside the car separately."
    )

    val WHEN_FOUND: List<String> = listOf(
        "If you think someone is tracking you, consider your safety first. Removing or disabling the tracker " +
            "tells its owner that you found it and where; you may prefer to do that somewhere safe or public.",
        "Photograph it where you found it and note the serial number printed on it. Keep it as evidence.",
        "Hold an NFC phone against it: AirTags and many other trackers show a page with the serial number " +
            "and how to disable them.",
        "To stop it reporting, remove the battery (AirTag: press and twist the steel back anticlockwise). " +
            "Do not destroy it if you intend to report it.",
        "If you feel unsafe, contact the police or a domestic-violence support service. A serial number lets " +
            "police request the owner's account from the manufacturer."
    )

    /** Existing per-device advice from the pattern database ([DetectionPatterns.getDeviceTypeInfo]). */
    fun deviceRecommendations(deviceType: DeviceType?): List<String> =
        deviceType?.let { DetectionPatterns.getDeviceTypeInfo(it).recommendations } ?: emptyList()

    /** Shown when the device's broadcasts do not accept connections, so no command can reach it. */
    const val NOT_CONNECTABLE =
        "This device isn't accepting connections right now, so it can't be told to play a sound. Trackers " +
            "usually refuse while their owner's phone is near, and phones, laptops and earbuds that use Find My " +
            "may never accept. Use the signal gauge to find it."

    /** Advice for a tag that cannot be told to ring. The DULT standard: a separated tag beeps when it is moved. */
    const val MOVE_AND_LISTEN =
        "Move it and listen: many tags beep by themselves when they are moved after some time away from their " +
            "owner. Shake out the bag or drive a short way, then keep quiet and listen. Silence doesn't mean there is no tag."

    /** False for tags that only ring for their owner, so the button could never work. */
    fun canTryPlaySound(deviceType: DeviceType?, facts: TagFacts? = null): Boolean =
        deviceType != DeviceType.TILE_TRACKER && deviceType != DeviceType.SAMSUNG_SMARTTAG &&
            facts?.kind != TagFacts.Kind.TILE && facts?.kind != TagFacts.Kind.SMARTTAG

    /** "Can be made to ring" for a tag, or null when nothing is known about it. */
    fun ringSupport(facts: TagFacts): String? = when (facts.kind) {
        TagFacts.Kind.TILE, TagFacts.Kind.SMARTTAG -> "No, only its owner can ring it"
        TagFacts.Kind.SAMSUNG_LOST_PHONE, TagFacts.Kind.APPLE_DEVICE, TagFacts.Kind.FMDN_PHONE,
        TagFacts.Kind.FMDN, TagFacts.Kind.FIND_MY, TagFacts.Kind.AIRPODS -> null
        else -> when (facts.isConnectable) {
            false -> "Not right now, it accepts no connections"
            true -> "You can try from Locate tracker. It may refuse, above all near its owner"
            null -> null
        }
    }

    /**
     * Whether "play sound" is worth offering. Known when the device type says so; otherwise the
     * attempt itself finds out from the tag's GATT services.
     */
    fun playSoundNote(deviceType: DeviceType?): String = when (deviceType) {
        DeviceType.AIRTAG ->
            "AirTags accept a play-sound command from any phone once they have been away from their owner."
        DeviceType.TILE_TRACKER ->
            "Tile tags only ring for their owner, from the Tile app, so Flock-You can't make this one play a " +
                "sound. If it isn't yours, use the signal gauge to find it."
        DeviceType.SAMSUNG_SMARTTAG ->
            "SmartTags have no known way for anyone but the owner to ring them, so Flock-You can't make this one " +
                "play a sound. If it isn't yours, use the signal gauge to find it."
        else ->
            "Works with trackers that implement the industry unwanted-tracking standard (Find My and " +
                "Find My Device network tags) and with Pebblebee tags. Others will refuse."
    }
}
