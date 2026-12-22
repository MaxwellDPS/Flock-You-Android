package com.flockyou.ui.screens

import androidx.compose.runtime.Immutable
import com.flockyou.ai.EnrichedDetectorData
import com.flockyou.ai.PlainWords
import com.flockyou.ai.ThreatAdvice
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionAddress
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.ObservationDeviceTypes
import com.flockyou.service.CellularMonitor
import com.flockyou.ui.components.DetectionField
import com.flockyou.ui.components.LIKELY_SAFE_FP_SCORE
import com.flockyou.ui.components.lastSeenAt
import com.flockyou.ui.components.measuredDbm
import com.flockyou.ui.components.signalReading
import com.flockyou.util.CopyText
import java.util.Locale

// The plain-language content of the detection detail screen: what it is, what to do, how sure the
// app is and why. Pure functions over the stored row and the detector's readings, so all of it is
// unit tested. Nothing here changes a score, a level or an alert.

/** How sure the app is that this is what the title says. [steps] of 4 bars are filled. */
internal enum class Certainty(val steps: Int, val label: String) {
    HINT(1, "Only a hint"),
    UNCLEAR(2, "Unclear"),
    LIKELY(3, "Likely"),
    VERY_LIKELY(4, "Very likely")
}

/** One reason for or against, with a short explanation. */
@Immutable
internal data class PlainReason(val title: String, val detail: String)

/** One of the two or three key facts under the title. */
@Immutable
internal data class PlainStat(val label: String, val value: String)

@Immutable
internal data class PlainExplanation(
    val title: String,
    val severityWord: String,
    val meaning: String,
    val stats: List<PlainStat>,
    val steps: List<String>,
    val certainty: Certainty,
    val certaintyNote: String,
    val pointsTo: List<PlainReason>,
    val pointsAway: List<PlainReason>,
    val pickedUp: List<DetectionField>
)

/** Most reasons listed on each side; the full list is in Technical details. */
private const val MAX_REASONS = 4

internal fun buildPlainExplanation(
    detection: Detection,
    enriched: EnrichedDetectorData?,
    ouiVendor: String?,
    now: Long
): PlainExplanation {
    val certainty = plainCertainty(detection, enriched, ouiVendor)
    return PlainExplanation(
        title = PlainWords.title(detection),
        severityWord = PlainWords.severity(detection.threatLevel),
        meaning = PlainWords.meaning(detection),
        stats = plainStats(detection, enriched, now),
        steps = ThreatAdvice.plainSteps(detection.deviceType, detection.detectionMethod, detection.threatLevel),
        certainty = certainty,
        certaintyNote = certaintyNote(detection, certainty),
        pointsTo = reasonsFor(detection, enriched, ouiVendor).distinctBy { it.title }.take(MAX_REASONS),
        pointsAway = reasonsAgainst(detection, enriched).distinctBy { it.title }.take(MAX_REASONS),
        pickedUp = pickedUpFacts(detection, ouiVendor)
    )
}

// ==================== Key facts ====================

/** Closeness in words, from the measured signal; null when there is no measurement. */
internal fun closenessWord(detection: Detection): String? {
    // Only for short-range radios: a strong cell or GPS signal says nothing about distance
    if (detection.protocol != DetectionProtocol.BLUETOOTH_LE && detection.protocol != DetectionProtocol.WIFI) return null
    return when (detection.signalReading().strength) {
        SignalStrength.EXCELLENT -> "Very close"
        SignalStrength.GOOD -> "Close"
        SignalStrength.MEDIUM -> "Nearby"
        SignalStrength.WEAK -> "Farther away"
        SignalStrength.VERY_WEAK -> "Far away"
        SignalStrength.UNKNOWN -> null
    }
}

/** "4 min", "9 h 38 min", "2 days". Under a minute reads "Under 1 min". */
internal fun plainDuration(millis: Long): String {
    val minutes = millis.coerceAtLeast(0) / 60_000
    val hours = minutes / 60
    return when {
        minutes < 1 -> "Under 1 min"
        hours < 1 -> "$minutes min"
        hours < 48 -> if (minutes % 60 == 0L) "$hours h" else "$hours h ${minutes % 60} min"
        else -> "${hours / 24} days"
    }
}

internal fun plainCount(n: Int): String = if (n == 1) "Once" else "$n times"

private fun plainStats(detection: Detection, enriched: EnrichedDetectorData?, now: Long): List<PlainStat> = buildList {
    val last = detection.lastSeenAt()
    val first = minOf(detection.timestamp, last)
    val chain = (enriched as? EnrichedDetectorData.Cellular)?.analysis?.encryptionDowngradeChain.orEmpty()
    if (chain.size > 1) add(PlainStat("Network", "${chain.first()} to ${chain.last()}"))
    closenessWord(detection)?.let { add(PlainStat("Distance", it)) }
    add(PlainStat("Seen", plainCount(detection.seenCount)))
    if (PlainWords.isMovingWithYou(detection.detectionMethod) && last > first) {
        add(PlainStat("With you", plainDuration(last - first)))
    } else {
        add(PlainStat("First seen", headerTimeLabel(first, now)))
    }
}

// ==================== Certainty ====================

/** Methods that read an identity the device itself states, or that a modem reports directly. */
private val directEvidenceMethods = setOf(
    DetectionMethod.RAVEN_SERVICE_UUID,
    DetectionMethod.AIRTAG_DETECTED,
    DetectionMethod.TILE_DETECTED,
    DetectionMethod.SMARTTAG_DETECTED,
    DetectionMethod.BLE_SERVICE_UUID,
    DetectionMethod.RETAIL_BEACON_DETECTED,
    DetectionMethod.DRONE_REMOTE_ID,
    DetectionMethod.CELL_MODEM_NULL_CIPHER,
    DetectionMethod.SDM_NULL_CIPHER_DETECTED,
    DetectionMethod.KNOWN_CAMERA_LOCATION,
    DetectionMethod.ADSB_LE_REGISTRY,
    DetectionMethod.ADSB_LE_REGISTRY_ORBIT,
    DetectionMethod.ADSB_EMERGENCY_SQUAWK
)

/** Methods that match a name the device broadcasts. Anyone can choose a name. */
private val nameMethods = setOf(
    DetectionMethod.SSID_PATTERN,
    DetectionMethod.BLE_DEVICE_NAME,
    DetectionMethod.WIFI_HIDDEN_CAMERA,
    DetectionMethod.WIFI_SURVEILLANCE_VAN
)

private val makerMethods = setOf(DetectionMethod.MAC_PREFIX, DetectionMethod.MANUFACTURER_OUI)

/** Places a following detection was seen at, when the detector stored them. */
private fun placesSeen(enriched: EnrichedDetectorData?): Int? = when (enriched) {
    is EnrichedDetectorData.Ble -> enriched.analysis.distinctLocationCount
    is EnrichedDetectorData.WifiFollowing -> enriched.analysis.distinctLocations
    is EnrichedDetectorData.TpmsFollowing -> enriched.analysis.distinctLocations
    is EnrichedDetectorData.Ultrasonic -> enriched.analysis.locationsDetected
    else -> null
}?.takeIf { it > 0 }

/**
 * True when the registered owner of the address and the maker the pattern stands for are the same
 * company: a second sign, independent of the name.
 */
internal fun makerConfirmsName(detection: Detection, enriched: EnrichedDetectorData?, ouiVendor: String?): Boolean {
    val match = enriched as? EnrichedDetectorData.WifiSsidMatch
    val registered = (match?.ouiVendor ?: ouiVendor)?.lowercase(Locale.ROOT) ?: return false
    val expected = (match?.patternManufacturer ?: detection.manufacturer)?.lowercase(Locale.ROOT) ?: return false
    val company = expected.split(' ', ',', '.', '/', '(').firstOrNull { it.length >= 3 } ?: return false
    return company != "unknown" && registered.split(' ', ',', '.', '/', '(').any { it == company }
}

/**
 * How sure the app is, from the kind of evidence, never from how often or how strongly the device
 * was heard: hearing a copied name fifty times does not make the name true.
 *
 * A likely-harmless verdict lowers it, except for something moving with the user.
 */
internal fun plainCertainty(detection: Detection, enriched: EnrichedDetectorData?, ouiVendor: String?): Certainty {
    val method = detection.detectionMethod
    if (PlainWords.isMovingWithYou(method)) {
        val places = placesSeen(enriched)
        val severe = detection.threatLevel.severity >= ThreatLevel.HIGH.severity
        return if ((places != null && places >= 3) || severe) Certainty.LIKELY else Certainty.UNCLEAR
    }
    if (isLikelyHarmless(detection)) return Certainty.HINT
    val observation = ObservationDeviceTypes.isNeutral(detection.deviceType) ||
        method in ObservationDeviceTypes.cellularObservationMethods ||
        method in ObservationDeviceTypes.gnssObservationMethods
    return when {
        observation || detection.deviceType == DeviceType.UNKNOWN_SURVEILLANCE -> Certainty.UNCLEAR
        method in nameMethods -> if (makerConfirmsName(detection, enriched, ouiVendor)) Certainty.VERY_LIKELY else Certainty.LIKELY
        method in makerMethods -> Certainty.UNCLEAR
        method in directEvidenceMethods -> Certainty.VERY_LIKELY
        else -> Certainty.UNCLEAR
    }
}

/** The false-positive check says harmless. Never true for something moving with the user. */
internal fun isLikelyHarmless(detection: Detection): Boolean {
    if (PlainWords.isMovingWithYou(detection.detectionMethod)) return false
    val fp = detection.fpScore ?: return false
    return fp >= LIKELY_SAFE_FP_SCORE
}

private fun certaintyNote(detection: Detection, certainty: Certainty): String {
    val isCell = detection.protocol == DetectionProtocol.CELLULAR
    return when {
        PlainWords.isMovingWithYou(detection.detectionMethod) ->
            "Not proof. It could belong to someone traveling with you."
        isLikelyHarmless(detection) -> "Our check found that this is probably something ordinary."
        certainty == Certainty.VERY_LIKELY && detection.detectionMethod in nameMethods -> "Two separate signs match."
        certainty == Certainty.VERY_LIKELY -> "It identified itself, or your phone reported it directly."
        certainty == Certainty.LIKELY -> "The name matches. Names can be copied, so this is not proof."
        isCell -> "A warning sign, not a confirmed fake tower."
        else -> "A warning sign, not proof."
    }
}

// ==================== Reasons ====================

private fun reasonsFor(detection: Detection, enriched: EnrichedDetectorData?, ouiVendor: String?): List<PlainReason> = buildList {
    when (enriched) {
        is EnrichedDetectorData.Cellular -> addAll(cellularReasons(enriched.analysis))
        is EnrichedDetectorData.Ble -> {
            val a = enriched.analysis
            if (a.isFollowingUser) {
                add(PlainReason("Moves when you move", "Seen at ${a.distinctLocationCount} places along your route"))
                if (a.durationMinutes >= 30) {
                    add(PlainReason("Stays for a long time", "Near you for ${plainDuration(a.durationMinutes * 60_000)}"))
                }
            }
            if (a.isBleSpam) add(PlainReason("A flood of requests", "${a.spamEventsCount} in a short time"))
        }
        is EnrichedDetectorData.WifiFollowing -> {
            val a = enriched.analysis
            if (a.distinctLocations > 1) {
                add(PlainReason("Shows up where you go", "Seen at ${a.distinctLocations} places"))
            }
            if (a.reappearedElsewhere) add(PlainReason("Went away and came back", "Heard again far from the last place"))
        }
        is EnrichedDetectorData.TpmsFollowing -> {
            val a = enriched.analysis
            if (a.distinctLocations > 1) add(PlainReason("Same car, different places", "Seen at ${a.distinctLocations} places"))
            if (a.days > 1) add(PlainReason("On more than one day", "Seen on ${a.days} days"))
        }
        is EnrichedDetectorData.Gnss -> {
            val a = enriched.analysis
            if (a.cn0TooUniform || a.allConstellationsIdenticalSignals) {
                add(PlainReason("GPS signals look too alike", "Real ones differ from satellite to satellite"))
            }
            if (a.driftAnomalous) add(PlainReason("GPS time jumped", "Real satellites keep very steady time"))
            if (a.lowElevHighSignalCount > 0) {
                add(PlainReason("Low satellites are too strong", "Those near the horizon are normally weak"))
            }
            if (a.signalDropCount > 0) add(PlainReason("Signals dropped suddenly", "Several satellites got weaker"))
        }
        else -> Unit
    }
    methodReason(detection.detectionMethod)?.let(::add)
    if (detection.detectionMethod in nameMethods && makerConfirmsName(detection, enriched, ouiVendor)) {
        add(PlainReason("Its maker fits", "The hardware is registered to the same company"))
    }
    // Never leave the card without a reason: the method's own description is always true
    if (isEmpty()) add(PlainReason(detection.detectionMethod.displayName, detection.detectionMethod.description))
}

private fun cellularReasons(a: CellularMonitor.CellularAnomalyAnalysis): List<PlainReason> = buildList {
    if (isStationary(a)) add(PlainReason("You were not moving", "Phones rarely need to switch when still"))
    if (a.cellSeenCount <= 1) add(PlainReason("Tower not seen before", "Your phone has no history with it"))
    if (a.signalSpikeDetected || a.downgradeWithSignalSpike) {
        add(PlainReason("Signal suddenly got stronger", "A tower very close by can cause this"))
    }
    if (a.operatorChanged) add(PlainReason("The network company changed", "Your phone moved to a different one"))
    if (a.impossibleSpeed) add(PlainReason("The towers don't add up", "No one could travel between them that fast"))
}

private fun isStationary(a: CellularMonitor.CellularAnomalyAnalysis): Boolean =
    a.movementKnown && a.movementType == CellularMonitor.MovementType.STATIONARY

private fun methodReason(method: DetectionMethod): PlainReason? = when (method) {
    in nameMethods -> PlainReason("Its name fits", "Devices of this kind use names like this")
    in makerMethods -> PlainReason("Its maker fits", "The hardware comes from a company that makes these")
    DetectionMethod.BLE_SERVICE_UUID,
    DetectionMethod.RAVEN_SERVICE_UUID -> PlainReason("It announces what it does", "Its Bluetooth services match this kind of device")
    DetectionMethod.AIRTAG_DETECTED,
    DetectionMethod.TILE_DETECTED,
    DetectionMethod.SMARTTAG_DETECTED,
    DetectionMethod.UNKNOWN_TRACKER -> PlainReason("It signals like a tracker", "Tags send a pattern of their own")
    DetectionMethod.DRONE_REMOTE_ID -> PlainReason("It says it is a drone", "Drones broadcast an ID while flying")
    DetectionMethod.CELL_ENCRYPTION_DOWNGRADE -> PlainReason("Your phone fell back to 2G", "2G protects calls and texts poorly")
    DetectionMethod.CELL_TOWER_CHANGE -> PlainReason("Your phone switched towers", "It happened without a clear reason")
    DetectionMethod.CELL_RAPID_SWITCHING -> PlainReason("Many tower switches", "More than usual in a short time")
    DetectionMethod.CELL_SIGNAL_ANOMALY -> PlainReason("The signal changed suddenly", "Without a clear reason")
    DetectionMethod.KNOWN_CAMERA_LOCATION -> PlainReason("A camera is listed here", "In the camera map you imported")
    else -> null
}

private fun reasonsAgainst(detection: Detection, enriched: EnrichedDetectorData?): List<PlainReason> = buildList {
    val moving = PlainWords.isMovingWithYou(detection.detectionMethod)
    if (isLikelyHarmless(detection)) add(PlainReason("Looks ordinary", "It matches something common and harmless"))
    when (enriched) {
        is EnrichedDetectorData.Cellular -> {
            val a = enriched.analysis
            if (a.isLikelyEdgeCoverage) add(PlainReason("Coverage is weak here", "That alone can cause this"))
            if (a.isLikelyCarrierBehavior || a.isLikelyNormalHandoff || a.isLikely5gBeamSteering) {
                add(PlainReason("Networks do this normally", "It fits how phone companies move phones around"))
            }
            if (a.movementKnown && !isStationary(a)) add(PlainReason("You were moving", "Phones switch towers as you travel"))
        }
        is EnrichedDetectorData.Ble -> if (moving) {
            // Standard deviation above about 8 dB: the distance keeps changing
            if (enriched.analysis.rssiVariance > 64) {
                add(PlainReason("Signal goes up and down", "It may be near you, not on you"))
            }
        } else if (enriched.analysis.isPassingBy) {
            add(PlainReason("It seems to be passing by", "It did not stay near you"))
        }
        is EnrichedDetectorData.WifiFollowing -> {
            val a = enriched.analysis
            if (a.isLikelyPublicTransit) add(PlainReason("May be a bus or train", "Their Wi-Fi rides along with you"))
            if (a.isLikelyMobileHotspot) add(PlainReason("May be a personal hotspot", "Perhaps from someone you travel with"))
            if (a.isLikelyCommuterDevice) add(PlainReason("May share your commute", "It shows up at the same times"))
        }
        is EnrichedDetectorData.TpmsFollowing -> if (enriched.analysis.ownVehicleCandidate) {
            add(PlainReason("May be your own car", "Its sensors ride along with you"))
        }
        is EnrichedDetectorData.Gnss -> {
            val a = enriched.analysis
            if (a.isLikelyIndoorSignalLoss) add(PlainReason("You may be indoors", "Roofs and walls block GPS"))
            if (a.isLikelyUrbanMultipath) add(PlainReason("Tall buildings nearby", "They bounce GPS signals around"))
        }
        else -> Unit
    }
    if (!moving && detection.seenCount <= 1) {
        // Only a device can pass by; a network or GPS reading just happened once
        val isDevice = detection.protocol == DetectionProtocol.BLUETOOTH_LE || detection.protocol == DetectionProtocol.WIFI
        add(
            if (isDevice) PlainReason("Seen only once", "It may just be passing by")
            else PlainReason("Happened only once", "A single reading can be a glitch")
        )
    }
    if (ThreatAdvice.categoryOf(detection.deviceType) == ThreatAdvice.Category.RECORDING && !moving) {
        add(PlainReason("Recording not confirmed", "Your phone can't see if it is switched on"))
    }
}

// ==================== What your phone picked up ====================

private fun String?.known(): String? = this?.trim()?.takeUnless { it.isEmpty() || CopyText.isPlaceholder(it) }

private val attackerTypes = setOf(DeviceType.STINGRAY_IMSI, DeviceType.GNSS_SPOOFER, DeviceType.GNSS_JAMMER)

/** The few identifying values worth showing without opening Technical details. */
private fun pickedUpFacts(detection: Detection, ouiVendor: String?): List<DetectionField> = buildList {
    val wifi = detection.protocol == DetectionProtocol.WIFI
    detection.ssid.known()?.let { add(DetectionField(if (wifi) "Wi-Fi name" else "Network", it, monospace = true)) }
    detection.deviceName.known()?.takeIf { it != detection.ssid }?.let { add(DetectionField("Name", it, monospace = true)) }
    // Below HIGH these type names would claim an attacker that the title says is not confirmed
    val unconfirmedAttacker = detection.deviceType in attackerTypes &&
        detection.threatLevel.severity < ThreatLevel.HIGH.severity
    if (!unconfirmedAttacker) add(DetectionField("Type", detection.deviceType.displayName, monospace = false))
    // The cellular handler stores "Cell: 48211" in the maker column
    val maker = detection.manufacturer.known()
    if (maker != null && maker.startsWith("Cell:")) {
        add(DetectionField("Cell ID", maker.removePrefix("Cell:").trim(), monospace = true))
    } else {
        (maker ?: ouiVendor.known())?.let { add(DetectionField("Maker", it, monospace = false)) }
    }
    add(DetectionField("Found by", PlainWords.sensor(detection.protocol), monospace = false))
    val reading = detection.signalReading()
    val signal = if (detection.measuredDbm() != null || reading.valueText != null) reading.valueText else null
    signal?.let { add(DetectionField("Signal", it, monospace = true)) }
    DetectionAddress.deviceAddressOrNull(detection.macAddress.known())?.let { add(DetectionField("Address", it, monospace = true)) }
    add(DetectionField("Threat score", "${detection.threatScore.coerceIn(0, 100)} / 100", monospace = false))
}
