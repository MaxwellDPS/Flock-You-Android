package com.flockyou.detection.handler

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.data.model.scoreToThreatLevel
import com.flockyou.detection.handler.BleDetectionHandler.Companion.MANUFACTURER_ID_APPLE
import com.flockyou.detection.handler.BleDetectionHandler.Companion.MANUFACTURER_ID_NORDIC
import com.flockyou.detection.handler.BleDetectionHandler.Companion.NORMAL_ADVERTISING_RATE
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Signature checks of [BleDetectionHandler]: Axon advertising-rate spikes, Raven service UUIDs
 * and MAC prefixes. Extracted for file-size management.
 */

private const val TAG = "BleDetectionHandler"

/**
 * How well a device with an advertising-rate spike is identified as Axon equipment.
 *
 * An Axon Signal unit advertises about once a second and bursts to 20-50 adverts a second when
 * it is triggered (siren, holster, crash sensor). The burst alone identifies nothing: any
 * device may advertise that fast. What the handler used to accept as "Axon" was the Nordic
 * Semiconductor company ID 0x0059 in the manufacturer data, with the device name not looked at
 * on that path. 0x0059 is the chip maker's ID, carried by development kits, beacons, sensors
 * and other Nordic-based products, so each of those at 20 adverts a second became
 * "CRITICAL: Axon Signal activation" (score 95).
 *
 * Pure; the inputs are what the advert and the pattern tables say about the device.
 */
internal object AxonSpikeEvidence {

    enum class Level {
        /** The device is identified as Axon equipment: Axon name pattern or Axon address block. */
        CONFIRMED,
        /** A burst from a device that may be an Axon unit but is not identified as one. */
        UNCONFIRMED,
        /** Not treated as an Axon activation. */
        NONE
    }

    /** Stored score of an unconfirmed burst: MEDIUM band. */
    const val UNCONFIRMED_SCORE = 55

    /** Name parts of consumer devices that advertise in bursts; never an Axon activation. */
    private val CONSUMER_NAME_PARTS = listOf(
        "sensor", "temp", "humidity", "co2", "beacon", "tile", "fitbit", "garmin", "watch",
        "band", "buds", "pixel", "airpods", "rinnai", "tuya", "smart", "bulb", "plug", "switch"
    )

    /** Names Axon units are known to use, but that other products use as well. */
    private val WEAK_NAME_PARTS = listOf("signal", "fleet", "body")
    private val WEAK_NAME_PREFIXES = listOf("ab2", "ab3", "ab4", "flex")
    private val HEX_ONLY_NAME = Regex("^[a-f0-9]{8,}$")

    /**
     * "axon" at the start of a word of the name ("Axon Signal", "unit-axon3", "AxonBody"). A
     * plain substring test also confirmed "Saxon ..." and "Taxonomy ..." at CRITICAL.
     */
    private val AXON_WORD = Regex("\\baxon")

    fun hasAxonWord(name: String): Boolean = AXON_WORD.containsMatchIn(name.lowercase())

    fun isConsumerName(name: String): Boolean =
        name.startsWith("seba") || CONSUMER_NAME_PARTS.any { name.contains(it) }

    fun isWeakAxonName(name: String): Boolean =
        name.isNotEmpty() && (WEAK_NAME_PARTS.any { name.contains(it) } ||
            WEAK_NAME_PREFIXES.any { name.startsWith(it) } || HEX_ONLY_NAME.matches(name))

    /**
     * @param deviceName advertised name, any case; null or blank when there is none
     * @param hasNordicCompanyId manufacturer data with company ID 0x0059
     * @param hasAppleCompanyId manufacturer data with company ID 0x004C
     * @param nameMatchesAxonPattern the name matches an Axon entry of the BLE name pattern table
     * @param addressInAxonBlock the address lies in Axon Enterprise's IEEE block
     */
    fun classify(
        deviceName: String?,
        hasNordicCompanyId: Boolean,
        hasAppleCompanyId: Boolean,
        nameMatchesAxonPattern: Boolean,
        addressInAxonBlock: Boolean
    ): Level {
        val name = deviceName?.trim()?.lowercase().orEmpty()

        // Positive identification wins over everything else, whatever chip the unit carries
        if (nameMatchesAxonPattern || addressInAxonBlock || hasAxonWord(name)) return Level.CONFIRMED
        // Otherwise only the two company IDs Axon Signal units were seen with are candidates
        if (!hasNordicCompanyId && !hasAppleCompanyId) return Level.NONE
        if (isConsumerName(name)) return Level.NONE

        // Nordic company ID: still reported whatever the name is (an Axon unit may carry any
        // unit name, or none), but as unconfirmed.
        if (hasNordicCompanyId) return Level.UNCONFIRMED

        // Apple company ID only: iPhones and AirPods burst all the time, so a name that Axon
        // units use is required, as before; such a name alone does not confirm the vendor.
        return if (isWeakAxonName(name)) Level.UNCONFIRMED else Level.NONE
    }
}

/**
 * Burst episodes of devices that are NOT identified as Axon ([AxonSpikeEvidence.Level.UNCONFIRMED]),
 * so that one such device makes one row per episode, not one per address.
 *
 * Why: rows of a BLE device are matched by exact address only (BleIdentityPolicy), and the
 * per-address rate limit lets one sighting through every 30 s. A device on a fixed address is
 * therefore one row whose sighting count grows; but a device that rotates its random address
 * (every few minutes to 15 minutes) started a new MEDIUM "Possible Axon" row, with its own
 * alert, at every rotation for as long as it kept bursting.
 *
 * The rule (it lowers only the number of rows and alerts, see below): a new address is taken
 * as the successor of an episode, and stored under the episode's first address, when
 *  - its advert has the same shape ([shapeOf]: company IDs, manufacturer data length, service
 *    UUIDs, name), and
 *  - that episode had a burst within the last [episodeGapMs], and its current address has had
 *    none for at least [silenceMs] (an address still bursting is a second device), and
 *  - exactly one episode fits.
 * Otherwise the address opens its own episode, as before. Nothing is dropped: every burst is
 * still reported, on the episode's row (re-sighting, current address in the patterns), and a
 * confirmed Axon burst is never collapsed. Two devices of the same shape that take turns can
 * share a row; both are the same unconfirmed finding, and two that burst at once stay apart.
 */
internal class UnconfirmedBurstEpisodes(
    private val episodeGapMs: Long = 5 * 60_000L,
    /** Longer than the 30 s per-address rate limit: an address still bursting is seen again within it. */
    private val silenceMs: Long = 60_000L
) {
    private class Episode(val rowAddress: String, var currentAddress: String, var lastSeen: Long)

    private val byShape = HashMap<String, MutableList<Episode>>()

    /** The address the burst of [address] at [now] is stored under. */
    @Synchronized
    fun rowAddressFor(shape: String, address: String, now: Long): String {
        val episodes = byShape.getOrPut(shape) { mutableListOf() }
        episodes.removeAll { now - it.lastSeen > episodeGapMs }
        episodes.firstOrNull { it.currentAddress == address || it.rowAddress == address }?.let {
            it.currentAddress = address
            it.lastSeen = now
            return it.rowAddress
        }
        val silent = episodes.filter { now - it.lastSeen >= silenceMs }
        if (silent.size == 1) {
            val episode = silent.single()
            episode.currentAddress = address
            episode.lastSeen = now
            return episode.rowAddress
        }
        episodes.add(Episode(address, address, now))
        return address
    }

    @Synchronized
    fun prune(now: Long) {
        byShape.values.forEach { list -> list.removeAll { now - it.lastSeen > episodeGapMs } }
        byShape.entries.removeIf { it.value.isEmpty() }
    }

    @Synchronized
    fun clear() = byShape.clear()

    companion object {
        /** What stays the same across an address rotation of one device. */
        fun shapeOf(context: BleDetectionContext): String {
            val companies = context.manufacturerData.entries.sortedBy { it.key }
                .joinToString(",") { "${it.key}:${it.value.length}" }
            val uuids = context.serviceUuids.map { it.toString().lowercase() }.sorted().joinToString(",")
            val name = context.deviceName?.trim()?.lowercase().orEmpty()
            return "$companies|$uuids|$name"
        }
    }
}

/** Activation history and the score derived from it; see [analyzeAxonActivations]. */
internal data class AxonActivationAnalysis(
    val rateDescription: String,
    val previousActivationsToday: Int,
    val isRecurringLocation: Boolean,
    val adjustedThreatScore: Int
)

/**
 * Check for an advertising rate spike of the kind an Axon Signal unit shows when triggered.
 *
 * What is measured: the device's advertising rate (adverts per second over the last seconds,
 * supplied by the caller), its manufacturer company IDs, its name and its address. Whether a
 * siren, holster or crash sensor caused the burst is not known and is not claimed.
 *
 * Outcome by [AxonSpikeEvidence]:
 *  - CONFIRMED: [DetectionMethod.AXON_SIGNAL_ACTIVATION], score 95 (lower for a unit that
 *    keeps bursting at the same place or many times a day, 100 for a strong burst at night),
 *    threat level taken from the score.
 *  - UNCONFIRMED: the same method and device type, score [AxonSpikeEvidence.UNCONFIRMED_SCORE],
 *    named and described as unconfirmed.
 *
 * @param wanted the evidence level this call reports; a burst of the other level returns null.
 *   The handler asks for CONFIRMED first and for UNCONFIRMED only after every signature check
 *   found nothing, so an unconfirmed burst never hides what the device is identified as.
 */
internal fun BleDetectionHandler.checkAdvertisingRateSpike(
    context: BleDetectionContext,
    wanted: AxonSpikeEvidence.Level = AxonSpikeEvidence.Level.CONFIRMED
): BleDetectionResult? {
    if (context.advertisingRate < config.advertisingRateSpikeThreshold) {
        return null
    }

    val isNordic = context.manufacturerData.containsKey(MANUFACTURER_ID_NORDIC)
    val isAppleWrapper = context.manufacturerData.containsKey(MANUFACTURER_ID_APPLE)

    val advertisedName = context.deviceName?.takeIf { it.isNotBlank() }
    val evidence = AxonSpikeEvidence.classify(
        deviceName = advertisedName,
        hasNordicCompanyId = isNordic,
        hasAppleCompanyId = isAppleWrapper,
        nameMatchesAxonPattern = advertisedName
            ?.let { DetectionPatterns.matchBleNamePattern(it) }
            ?.manufacturer?.contains("Axon", ignoreCase = true) == true,
        addressInAxonBlock =
            DetectionPatterns.matchMacPrefix(context.macAddress)?.deviceType == DeviceType.AXON_POLICE_TECH
    )
    if (evidence == AxonSpikeEvidence.Level.NONE || evidence != wanted) {
        return null
    }
    val confirmed = evidence == AxonSpikeEvidence.Level.CONFIRMED

    val now = trackerClock()

    // Record this activation for historical analysis
    val activations = axonActivations.computeIfAbsent(context.macAddress) { CopyOnWriteArrayList() }
    activations.add(AxonActivationEvent(
        timestamp = now,
        latitude = context.latitude,
        longitude = context.longitude,
        advertisingRate = context.advertisingRate
    ))

    // Prune old activations (keep last 24 hours)
    val cutoff = now - (TRACKER_ANALYSIS_WINDOW_HOURS * 60 * 60 * 1000L)
    activations.removeIf { it.timestamp < cutoff }

    // Analyze activation patterns
    val activationAnalysis = analyzeAxonActivations(context, activations, now)
    val threatScore = if (confirmed) activationAnalysis.adjustedThreatScore else AxonSpikeEvidence.UNCONFIRMED_SCORE

    Log.w(TAG, "Advertising spike (${context.advertisingRate} pps), Axon evidence: $evidence")

    val manufacturer = when {
        confirmed -> "Axon Enterprise"
        isNordic -> "Unknown (Nordic Semiconductor chip)"
        else -> "Unknown (Apple company ID)"
    }
    // An unconfirmed burst says so in its name as well: the row is filed under the Axon
    // device type, and the name is what the list shows.
    val displayName = when {
        confirmed -> advertisedName ?: "Axon Signal Trigger (ACTIVE)"
        advertisedName != null -> "Possible Axon Signal activation (unconfirmed): $advertisedName"
        else -> "Possible Axon Signal activation (unconfirmed)"
    }

    val patterns = mutableListOf(
        "Advertising spike: ${context.advertisingRate.toInt()} packets/sec (normal: ~1 pps)",
        "Rate increase: ${(context.advertisingRate / NORMAL_ADVERTISING_RATE).toInt()}x normal",
        activationAnalysis.rateDescription
    )
    if (confirmed) {
        patterns.add("Identified as Axon equipment by its name or address block")
    } else {
        // No commas: stored pattern lists are split on them
        patterns.add(
            if (isNordic) {
                "UNCONFIRMED: only the Nordic Semiconductor company ID links this device to Axon; " +
                    "other Nordic-based devices advertise in bursts as well"
            } else {
                "UNCONFIRMED: the name is one Axon units use but it does not identify the vendor"
            }
        )
    }
    if (activationAnalysis.isRecurringLocation) {
        patterns.add("RECURRING: Activation at previously seen location")
    }
    if (activationAnalysis.previousActivationsToday > 0) {
        patterns.add("PATTERN: ${activationAnalysis.previousActivationsToday + 1} activations in past 24h")
    }

    // An unconfirmed burst of a device that rotates its address is kept on one row per burst
    // episode (UnconfirmedBurstEpisodes); a confirmed one keeps its own address as always
    val rowAddress = if (confirmed) context.macAddress else
        unconfirmedBurstEpisodes.rowAddressFor(UnconfirmedBurstEpisodes.shapeOf(context), context.macAddress, now)
    if (rowAddress != context.macAddress) {
        patterns.add("Address now: ${context.macAddress} (same burst episode as $rowAddress)")
    }

    val detection = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        // A behaviour (advertising rate), not a signature: it has its own method, which
        // DetectionSettingsGate.categoryAllows lists so the "police tech" rule switch still
        // applies. It was stored as BLE_SERVICE_UUID although no service UUID was matched.
        detectionMethod = DetectionMethod.AXON_SIGNAL_ACTIVATION,
        deviceType = DeviceType.AXON_POLICE_TECH,
        deviceName = displayName,
        macAddress = rowAddress,
        rssi = context.rssi,
        signalStrength = rssiToSignalStrength(context.rssi),
        latitude = context.latitude,
        longitude = context.longitude,
        // From the score. It used to be CRITICAL always, also where the analysis had lowered
        // the score to 80 or 85 for a unit that keeps bursting (patrol route, equipment test);
        // the store then pulled the score back up into the CRITICAL band.
        threatLevel = scoreToThreatLevel(threatScore),
        threatScore = threatScore,
        manufacturer = manufacturer,
        serviceUuids = context.serviceUuids.joinToString(",") { it.toString() },
        matchedPatterns = buildMatchedPatternsJson(patterns),
        rawData = formatRawBleData(context)
    )

    return BleDetectionResult(detection)
}

/** Silence that ends one advertising burst; longer than the 30 s per-address rate limit. */
internal const val AXON_BURST_GAP_MS = 60_000L

/**
 * History of one device's activations: how many in the last 24 hours, whether one happened at
 * this place before, and the score of a confirmed activation.
 *
 * An unit that keeps bursting is recorded about every 30 s. Recordings less than
 * [AXON_BURST_GAP_MS] apart are one activation. Each used to count, so one siren run of three
 * minutes read "7 activations in past 24h" and was lowered from CRITICAL to HIGH as "equipment
 * testing", and after five minutes as "recurring at a previously seen location".
 */
internal fun BleDetectionHandler.analyzeAxonActivations(
    context: BleDetectionContext,
    activations: List<AxonActivationEvent>,
    now: Long
): AxonActivationAnalysis {
    // Count previous activations today
    val oneDayAgo = now - (24 * 60 * 60 * 1000L)
    val times = (activations.map { it.timestamp }.filter { it > oneDayAgo } + now).sorted()
    val burstStarts = times.filterIndexed { i, t -> i == 0 || t - times[i - 1] >= AXON_BURST_GAP_MS }
    val previousActivationsToday = burstStarts.size - 1
    val currentBurstStart = burstStarts.last()

    // Check if this is a recurring location
    val isRecurringLocation = if (context.latitude != null && context.longitude != null) {
        activations.any { activation ->
            activation.latitude != null && activation.longitude != null &&
                    activation.timestamp < currentBurstStart && // An earlier burst, not this one
                    activation.timestamp < now - (5 * 60 * 1000) && // At least 5 minutes ago
                    calculateDistance(
                        context.latitude, context.longitude,
                        activation.latitude, activation.longitude
                    ) < SAME_LOCATION_RADIUS_METERS
        }
    } else false

    val calendar = java.util.Calendar.getInstance()
    calendar.timeInMillis = now
    val hour = calendar.get(java.util.Calendar.HOUR_OF_DAY)

    // The rate band only; what triggered the unit cannot be told from the rate
    val rateDescription = when {
        context.advertisingRate > 40 -> "Very high advertising rate (above 40 per second)"
        context.advertisingRate > 30 -> "High advertising rate (above 30 per second)"
        else -> "Advertising rate above the activation threshold"
    }

    // Adjust threat score based on patterns
    val baseThreatScore = 95
    val adjustedThreatScore = when {
        isRecurringLocation && previousActivationsToday >= 2 -> minOf(baseThreatScore, 85) // Likely patrol route
        previousActivationsToday >= 5 -> minOf(baseThreatScore, 80) // Very frequent, likely equipment testing
        hour in 0..5 && context.advertisingRate > 30 -> 100 // Late night high activity = critical
        else -> baseThreatScore
    }

    return AxonActivationAnalysis(
        rateDescription = rateDescription,
        previousActivationsToday = previousActivationsToday,
        isRecurringLocation = isRecurringLocation,
        adjustedThreatScore = adjustedThreatScore
    )
}

/**
 * Check for Raven gunshot detector by service UUIDs.
 *
 * Raven devices advertise specific service UUIDs for GPS, power management,
 * network status, and diagnostics based on firmware version.
 */
internal fun BleDetectionHandler.checkRavenDevice(context: BleDetectionContext): BleDetectionResult? {
    if (!DetectionPatterns.isRavenDevice(context.serviceUuids)) {
        return null
    }

    val matchedServices = DetectionPatterns.matchRavenServices(context.serviceUuids)
    val firmwareVersion = DetectionPatterns.estimateRavenFirmwareVersion(context.serviceUuids)

    // Build proper display name - never null
    val displayName = context.deviceName?.takeIf { it.isNotBlank() }
        ?: "Raven Acoustic Sensor ($firmwareVersion)"

    Log.w(TAG, "RAVEN DEVICE DETECTED: $firmwareVersion")

    // Build comprehensive matched patterns
    val patterns = matchedServices.map { "${it.name}: ${it.description}" }.toMutableList()
    patterns.add("Firmware: $firmwareVersion")
    patterns.add("AUDIO SURVEILLANCE: Continuously monitors for gunfire and 'human distress'")
    patterns.add("CIVIL LIBERTIES: Records audio in public spaces without consent")

    val detection = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.RAVEN_SERVICE_UUID,
        deviceType = DeviceType.RAVEN_GUNSHOT_DETECTOR,
        deviceName = displayName,
        macAddress = context.macAddress,
        rssi = context.rssi,
        signalStrength = rssiToSignalStrength(context.rssi),
        latitude = context.latitude,
        longitude = context.longitude,
        threatLevel = ThreatLevel.CRITICAL,
        threatScore = 100,
        manufacturer = "Flock Safety / SoundThinking",
        firmwareVersion = firmwareVersion,
        serviceUuids = context.serviceUuids.joinToString(",") { it.toString() },
        matchedPatterns = buildMatchedPatternsJson(patterns),
        rawData = formatRawBleData(context)
    )

    return BleDetectionResult(detection)
}

/**
 * Scoring of a Bluetooth address-block (OUI) match. Pure.
 *
 * The fleet / "unknown surveillance" entries of the OUI table name vendors of modems, routers
 * and embedded modules (Sierra Wireless, Cradlepoint, Digi, CalAmp, Microchip, Telit, u-blox,
 * Toradex, Raspberry Pi). Their parts are in police cars, but also in car accessories, kiosks,
 * buses and hobby boards, and over Bluetooth nothing else in the advert says "vehicle". A
 * field drive stored two HIGH "fleet vehicle" rows that way, both on 00:1E:C0 (Microchip
 * Technology in the bundled IEEE list assets/oui.csv), one named after a car air-suspension
 * controller. Wi-Fi already treats such an OUI alone as LOW unless a vehicle SSID or movement
 * backs it up (service/RogueWifiVehicleRules.kt, FLEET_OUI_ONLY_SCORE = 40); Bluetooth now uses
 * the same LOW score. The device is still reported, on the map and in the list, and a named
 * police / fleet device is matched earlier by its name pattern at the full score.
 * Vendor-specific blocks (Flock Safety, Axon, ...) keep their table score.
 */
internal object BleMacPrefixRules {
    /** Score of a fleet / module vendor OUI with nothing else (LOW band), as for Wi-Fi. */
    const val OUI_ONLY_SCORE = 40

    /** Device types whose OUI entries name general module / router vendors. */
    val VENDOR_ONLY_TYPES = setOf(DeviceType.FLEET_VEHICLE, DeviceType.UNKNOWN_SURVEILLANCE)

    fun score(prefix: DetectionPatterns.MacPrefix): Int =
        if (prefix.deviceType in VENDOR_ONLY_TYPES) minOf(prefix.threatScore, OUI_ONLY_SCORE)
        else prefix.threatScore
}

/**
 * Check MAC address prefix (OUI) against known manufacturers.
 */
internal fun BleDetectionHandler.checkMacPrefix(context: BleDetectionContext): BleDetectionResult? {
    val macPrefix = DetectionPatterns.matchMacPrefix(context.macAddress) ?: return null

    // Build proper display name - never null
    val displayName = context.deviceName?.takeIf { it.isNotBlank() }
        ?: "${macPrefix.manufacturer} Device (${context.macAddress.takeLast(8)})"

    Log.d(TAG, "MAC prefix match -> ${macPrefix.deviceType}")

    // Build comprehensive matched patterns
    val patterns = mutableListOf<String>()
    patterns.add(macPrefix.description.ifEmpty { "MAC prefix: ${macPrefix.prefix}" })
    patterns.add("Manufacturer OUI: ${macPrefix.prefix} -> ${macPrefix.manufacturer}")

    // Add context based on device type
    when (macPrefix.deviceType) {
        DeviceType.FLEET_VEHICLE -> {
            patterns.add("FLEET: vendor whose modems/modules are used in fleet and police vehicles, " +
                "and in many other products - the address block alone does not show a vehicle")
        }
        DeviceType.UNKNOWN_SURVEILLANCE -> {
            patterns.add("Module vendor only: the address block alone does not identify the product")
        }
        DeviceType.FLOCK_SAFETY_CAMERA -> {
            patterns.add("ALPR: LTE modem manufacturer commonly used in Flock cameras")
        }
        DeviceType.AXON_POLICE_TECH -> {
            patterns.add("POLICE TECH: address block registered to Axon Enterprise")
        }
        else -> {}
    }

    val detection = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.MAC_PREFIX,
        deviceType = macPrefix.deviceType,
        deviceName = displayName,
        macAddress = context.macAddress,
        rssi = context.rssi,
        signalStrength = rssiToSignalStrength(context.rssi),
        latitude = context.latitude,
        longitude = context.longitude,
        threatLevel = scoreToThreatLevel(BleMacPrefixRules.score(macPrefix)),
        threatScore = BleMacPrefixRules.score(macPrefix),
        manufacturer = macPrefix.manufacturer,
        serviceUuids = context.serviceUuids.joinToString(",") { it.toString() },
        matchedPatterns = buildMatchedPatternsJson(patterns),
        rawData = formatRawBleData(context)
    )

    return BleDetectionResult(detection)
}

