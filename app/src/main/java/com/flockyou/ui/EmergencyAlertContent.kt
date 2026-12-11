package com.flockyou.ui

import com.flockyou.DeepLink
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_DETECTION_ID
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_DETECTION_METHOD
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_DEVICE_TYPE
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_DEVICE_TYPE_RAW
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_FIELD_LABELS
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_FIELD_VALUES
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_HEADLINE
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_MESSAGE
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_PLAY_SOUND
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_PROTOCOL
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_RSSI
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_SIGNAL_LABEL
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_THREAT_LEVEL
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_THREAT_SCORE
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_TIMESTAMP
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_TITLE
import com.flockyou.ui.EmergencyAlertActivity.Companion.EXTRA_VIBRATE
import com.flockyou.ui.components.detectionIdentityFields
import com.flockyou.ui.components.detectionRowTitle
import com.flockyou.ui.components.humanizeConstants
import com.flockyou.ui.components.signalReading

/** Title of every emergency alert (manifest section 14, "Title"). */
internal const val EMERGENCY_ALERT_TITLE = "SURVEILLANCE ALERT"
internal const val EMERGENCY_ALERT_DEFAULT_MESSAGE = "A surveillance device has been detected."
internal const val EMERGENCY_ALERT_DEFAULT_DEVICE_TYPE = "Unknown Device"

/**
 * Every identity field of the detection ([detectionIdentityFields] with internal ids, no primary
 * filter, no limit), as parallel label / value arrays. Advanced mode lists them all.
 */
const val EXTRA_ALL_FIELD_LABELS = "extra_all_field_labels"
const val EXTRA_ALL_FIELD_VALUES = "extra_all_field_values"

/**
 * The raw deviceName / ssid / manufacturer / firmware / MAC columns, as plain strings. The old alert
 * message always carried "Device: <deviceName>" and "Network: <ssid>"; these keep those values
 * reachable (Technical details and the "All intent extras" raw section) even when the identity
 * fields label them differently or leave them out.
 */
const val EXTRA_ALERT_DEVICE_NAME = "extra_device_name"
const val EXTRA_ALERT_SSID = "extra_ssid"
const val EXTRA_ALERT_MANUFACTURER = "extra_manufacturer"
const val EXTRA_ALERT_FIRMWARE_VERSION = "extra_firmware_version"
const val EXTRA_ALERT_MAC_ADDRESS = "extra_mac_address"

/**
 * What the full-screen emergency alert shows. Built in the scanning service from a [Detection]
 * ([buildEmergencyAlertExtras]), carried as intent extras, and read back by the alert activity
 * ([readEmergencyAlertContent]). Pure: no Android classes, so it is unit-tested on the JVM.
 *
 * @property title the EXTRA_TITLE text ("SURVEILLANCE ALERT")
 * @property message plain-language explainer (what was seen, how close, what the device does)
 * @property deviceType the device type display name
 * @property detectionId a valid detection id ([DeepLink.isValidId]) or null
 * @property headline the plain device name used by the Detections rows
 * @property fields up to two identity fields (label to value), e.g. "SSID" to "UFED-4PC"
 * @property allFields every identity field (advanced mode), followed by the raw device name /
 *   network / manufacturer / firmware / address columns that the identity fields do not already
 *   show as the same value; empty when the intent carried none
 * @property rssi the stored signal value, null when the intent did not carry one
 * @property signalLabel the honest signal reading ("-42 dBm (Excellent)"), null when not carried
 * @property threatScore 0-100, null when not carried
 * @property protocol / detectionMethod / rawDeviceType the enum names, for Technical details
 */
data class EmergencyAlertContent(
    val title: String,
    val message: String,
    val deviceType: String,
    val threatLevel: ThreatLevel,
    val timestamp: Long,
    val detectionId: String?,
    val headline: String,
    val fields: List<Pair<String, String>>,
    val allFields: List<Pair<String, String>> = emptyList(),
    val rssi: Int?,
    val signalLabel: String?,
    val threatScore: Int?,
    val protocol: String?,
    val detectionMethod: String?,
    val rawDeviceType: String?,
    val playSound: Boolean,
    val vibrate: Boolean
)

/**
 * The intent extras of the emergency alert for [detection]. Values are String, Long, Int,
 * Boolean or Array<String>; [EmergencyAlertActivity.createIntent] puts them on the intent.
 */
fun buildEmergencyAlertExtras(
    detection: Detection,
    playSound: Boolean,
    vibrate: Boolean,
    now: Long = System.currentTimeMillis()
): Map<String, Any> {
    val fields = detectionIdentityFields(detection).filter { it.primary }.take(2)
    val allFields = detectionIdentityFields(detection, includeInternal = true)
    val reading = detection.signalReading()
    return buildMap {
        put(EXTRA_TITLE, EMERGENCY_ALERT_TITLE)
        put(EXTRA_MESSAGE, emergencyAlertMessage(detection, reading.strength))
        put(EXTRA_DEVICE_TYPE, detection.deviceType.displayName)
        put(EXTRA_THREAT_LEVEL, detection.threatLevel.name)
        put(EXTRA_DETECTION_ID, detection.id)
        put(EXTRA_TIMESTAMP, now)
        put(EXTRA_PLAY_SOUND, playSound)
        put(EXTRA_VIBRATE, vibrate)
        put(EXTRA_HEADLINE, detectionRowTitle(detection))
        put(EXTRA_FIELD_LABELS, fields.map { it.label }.toTypedArray())
        put(EXTRA_FIELD_VALUES, fields.map { it.value }.toTypedArray())
        put(EXTRA_ALL_FIELD_LABELS, allFields.map { it.label }.toTypedArray())
        put(EXTRA_ALL_FIELD_VALUES, allFields.map { it.value }.toTypedArray())
        detection.deviceName?.takeIf { it.isNotBlank() }?.let { put(EXTRA_ALERT_DEVICE_NAME, it) }
        detection.ssid?.takeIf { it.isNotBlank() }?.let { put(EXTRA_ALERT_SSID, it) }
        detection.manufacturer?.takeIf { it.isNotBlank() }?.let { put(EXTRA_ALERT_MANUFACTURER, it) }
        detection.firmwareVersion?.takeIf { it.isNotBlank() }?.let { put(EXTRA_ALERT_FIRMWARE_VERSION, it) }
        detection.macAddress?.takeIf { it.isNotBlank() }?.let { put(EXTRA_ALERT_MAC_ADDRESS, it) }
        put(EXTRA_RSSI, detection.rssi)
        put(EXTRA_SIGNAL_LABEL, reading.label)
        put(EXTRA_THREAT_SCORE, detection.threatScore)
        put(EXTRA_PROTOCOL, detection.protocol.name)
        put(EXTRA_DETECTION_METHOD, detection.detectionMethod.name)
        put(EXTRA_DEVICE_TYPE_RAW, detection.deviceType.name)
    }
}

/**
 * Reads the alert content back from intent extras. Each getter returns null when the extra is
 * absent (or of another type). Never throws: a failing getter counts as a missing extra, an
 * invalid id becomes null, an unknown threat level becomes CRITICAL, and a missing rssi or score
 * stays null.
 */
fun readEmergencyAlertContent(
    getString: (String) -> String?,
    getLong: (String) -> Long?,
    getInt: (String) -> Int?,
    getBoolean: (String) -> Boolean?,
    getStringArray: (String) -> Array<String>?,
    now: Long = System.currentTimeMillis()
): EmergencyAlertContent {
    fun str(key: String): String? = runCatching { getString(key) }.getOrNull()
    fun long(key: String): Long? = runCatching { getLong(key) }.getOrNull()
    fun int(key: String): Int? = runCatching { getInt(key) }.getOrNull()
    fun bool(key: String): Boolean? = runCatching { getBoolean(key) }.getOrNull()
    fun array(key: String): List<String> =
        runCatching { getStringArray(key) }.getOrNull()?.map { it.orEmpty() }.orEmpty()

    val deviceType = str(EXTRA_DEVICE_TYPE)?.takeIf { it.isNotBlank() } ?: EMERGENCY_ALERT_DEFAULT_DEVICE_TYPE
    val labels = array(EXTRA_FIELD_LABELS)
    val values = array(EXTRA_FIELD_VALUES)
    val fields = labels.zip(values).filter { (label, value) -> label.isNotBlank() && value.isNotBlank() }
    val identity = array(EXTRA_ALL_FIELD_LABELS).zip(array(EXTRA_ALL_FIELD_VALUES))
        .filter { (label, value) -> label.isNotBlank() && value.isNotBlank() }
        .ifEmpty { fields }
    val shown = identity.map { it.second.trim() }.toSet()
    val rawColumns = listOf(
        "Device name" to EXTRA_ALERT_DEVICE_NAME,
        "Network" to EXTRA_ALERT_SSID,
        "Manufacturer" to EXTRA_ALERT_MANUFACTURER,
        "Firmware" to EXTRA_ALERT_FIRMWARE_VERSION,
        "Address" to EXTRA_ALERT_MAC_ADDRESS
    ).mapNotNull { (label, key) ->
        str(key)?.trim()?.takeIf { it.isNotEmpty() && it !in shown }?.let { label to it }
    }
    val allFields = identity + rawColumns
    val level = str(EXTRA_THREAT_LEVEL)?.let { name -> ThreatLevel.entries.firstOrNull { it.name == name } }
        ?: ThreatLevel.CRITICAL

    return EmergencyAlertContent(
        title = str(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: EMERGENCY_ALERT_TITLE,
        message = str(EXTRA_MESSAGE)?.takeIf { it.isNotBlank() } ?: EMERGENCY_ALERT_DEFAULT_MESSAGE,
        deviceType = deviceType,
        threatLevel = level,
        timestamp = long(EXTRA_TIMESTAMP) ?: now,
        detectionId = str(EXTRA_DETECTION_ID)?.takeIf { DeepLink.isValidId(it) },
        headline = str(EXTRA_HEADLINE)?.takeIf { it.isNotBlank() } ?: deviceType,
        fields = fields,
        allFields = allFields,
        rssi = int(EXTRA_RSSI),
        signalLabel = str(EXTRA_SIGNAL_LABEL)?.takeIf { it.isNotBlank() },
        threatScore = int(EXTRA_THREAT_SCORE),
        protocol = str(EXTRA_PROTOCOL)?.takeIf { it.isNotBlank() },
        detectionMethod = str(EXTRA_DETECTION_METHOD)?.takeIf { it.isNotBlank() },
        rawDeviceType = str(EXTRA_DEVICE_TYPE_RAW)?.takeIf { it.isNotBlank() },
        playSound = bool(EXTRA_PLAY_SOUND) ?: true,
        vibrate = bool(EXTRA_VIBRATE) ?: true
    )
}

/**
 * One or two plain sentences: what was seen and how close, then the first sentence of the
 * device type's description when there is one. Device / network identifiers are not repeated
 * here (they are the alert's fields) and enum names never appear.
 */
internal fun emergencyAlertMessage(detection: Detection, strength: SignalStrength): String {
    val name = detection.deviceType.displayName.trim().ifEmpty { "surveillance device" }
    val article = if (name.first().lowercaseChar() in "aeiou") "An" else "A"
    val closeness = when (strength) {
        SignalStrength.EXCELLENT -> "very close to you"
        SignalStrength.GOOD -> "close to you"
        SignalStrength.MEDIUM -> "nearby"
        SignalStrength.WEAK, SignalStrength.VERY_WEAK -> "within range, but not close"
        SignalStrength.UNKNOWN -> "in your vicinity"
    }
    val seen = "$article $name was detected $closeness."
    val about = runCatching { DetectionPatterns.getDeviceTypeInfo(detection.deviceType) }.getOrNull()
        ?.let { info -> firstSentence(info.fullDescription) ?: firstSentence(info.shortDescription) }
    val text = if (about != null) "$seen $about" else seen
    return humanizeConstants(text).replace('_', ' ')
}

private val SENTENCE_END = Regex("(?<=[.!?])\\s+")

/** The first sentence of [text] ending in punctuation, or null when [text] is blank. */
internal fun firstSentence(text: String?): String? {
    val trimmed = text?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val first = trimmed.split(SENTENCE_END, limit = 2).first().trim()
    return if (first.last() in ".!?") first else "$first."
}
