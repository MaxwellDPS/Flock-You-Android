package com.flockyou.detection.handler

import android.content.Context
import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionPattern
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToDistance
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.data.model.scoreToThreatLevel
import com.flockyou.detection.handler.BleDetectionHandler.AxonActivationAnalysis
import com.flockyou.detection.handler.BleDetectionHandler.Companion.MANUFACTURER_ID_APPLE
import com.flockyou.detection.handler.BleDetectionHandler.Companion.MANUFACTURER_ID_NORDIC
import com.flockyou.detection.handler.BleDetectionHandler.Companion.NORMAL_ADVERTISING_RATE
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Signature checks of [BleDetectionHandler] with their enriched prompts: Axon advertising-rate
 * spikes, Raven service UUIDs, MAC prefixes and device-name matches.
 * Extracted for file-size management.
 */

private const val TAG = "BleDetectionHandler"

/**
 * Check for advertising rate spike indicating Axon Signal trigger activation.
 *
 * Axon Signal devices normally advertise at ~1 packet/second but spike to
 * ~20-50 packets/second when activated (siren, gun draw, etc.).
 *
 * Enhanced with:
 * - Location correlation (near known police activity areas?)
 * - Time of day patterns
 * - Activation duration tracking
 * - Historical activation analysis
 */
internal fun BleDetectionHandler.checkAdvertisingRateSpike(context: BleDetectionContext): BleDetectionResult? {
    if (context.advertisingRate < config.advertisingRateSpikeThreshold) {
        return null
    }

    // Check for Nordic Semiconductor (common in Axon) or Apple wrapper
    val isNordic = context.manufacturerData.containsKey(MANUFACTURER_ID_NORDIC)
    val isAppleWrapper = context.manufacturerData.containsKey(MANUFACTURER_ID_APPLE)

    if (!isNordic && !isAppleWrapper) {
        return null
    }

    // CRITICAL: Validate device name before assuming this is Axon equipment
    // High advertising rates can occur in many devices (IoT sensors, beacons, etc.)
    val deviceName = context.deviceName?.lowercase() ?: ""

    // Known Axon-related name patterns (case insensitive)
    val isAxonNamePattern = deviceName.isEmpty() || // Unnamed could be Axon
        deviceName.contains("axon") ||
        deviceName.contains("signal") ||
        deviceName.contains("fleet") ||
        deviceName.contains("body") ||
        deviceName.startsWith("ab2") || deviceName.startsWith("ab3") || deviceName.startsWith("ab4") ||
        deviceName.startsWith("flex") ||
        deviceName.matches(Regex("^[a-f0-9]{8,}$")) // Hex-only names (common for LE devices)

    // Known consumer IoT patterns that should NOT be flagged as Axon
    val isConsumerIoTPattern = deviceName.startsWith("seba") || // Sensirion environmental sensors
        deviceName.contains("sensor") ||
        deviceName.contains("temp") ||
        deviceName.contains("humidity") ||
        deviceName.contains("co2") ||
        deviceName.contains("beacon") ||
        deviceName.contains("tile") ||
        deviceName.contains("fitbit") ||
        deviceName.contains("garmin") ||
        deviceName.contains("watch") ||
        deviceName.contains("band") ||
        deviceName.contains("buds") ||
        deviceName.contains("pixel") ||
        deviceName.contains("airpods") ||
        deviceName.contains("rinnai") || // Water heaters
        deviceName.contains("tuya") || // Smart home
        deviceName.contains("smart") ||
        deviceName.contains("bulb") ||
        deviceName.contains("plug") ||
        deviceName.contains("switch")

    // Skip detection if this looks like a consumer IoT device
    if (isConsumerIoTPattern) {
        Log.d(TAG, "Skipping advertising spike detection for consumer IoT device: ${context.deviceName}")
        return null
    }

    // For Apple wrapper devices with non-Axon names, require stronger evidence
    // Only Nordic manufacturer data is trusted for unknown devices
    // An unnamed device with only Apple manufacturer data is almost always an iPhone/AirPods
    // burst, so the Apple-wrapper path needs a positive (non-empty) Axon name match.
    if (isAppleWrapper && !isNordic && (deviceName.isEmpty() || !isAxonNamePattern)) {
        Log.d(TAG, "Skipping advertising spike detection: Apple wrapper device '${context.deviceName}' doesn't match Axon patterns")
        return null
    }

    val now = System.currentTimeMillis()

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
    val activationAnalysis = analyzeAxonActivations(context, activations)

    Log.w(TAG, "AXON SIGNAL ACTIVATION: ${context.macAddress} " +
            "(${context.advertisingRate} pps) - ${activationAnalysis.activationContext}")

    val manufacturer = if (isNordic) "Nordic Semiconductor (Axon)" else "Apple BLE Wrapper"
    val displayName = context.deviceName?.takeIf { it.isNotBlank() }
        ?: "Axon Signal Trigger (ACTIVE)"

    // Build enhanced matched patterns
    val patterns = mutableListOf(
        "Advertising spike: ${context.advertisingRate.toInt()} packets/sec (normal: ~1 pps)",
        "Rate increase: ${(context.advertisingRate / NORMAL_ADVERTISING_RATE).toInt()}x normal",
        activationAnalysis.activationContext
    )
    if (activationAnalysis.isRecurringLocation) {
        patterns.add("RECURRING: Activation at previously seen location")
    }
    if (activationAnalysis.previousActivationsToday > 0) {
        patterns.add("PATTERN: ${activationAnalysis.previousActivationsToday + 1} activations in past 24h")
    }
    patterns.add("Time context: ${activationAnalysis.timeOfDayContext}")

    val detection = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        // Known mislabel: this is an advertising-rate (behaviour) detection, no service UUID
        // was matched. The method is kept because DetectionSettingsGate.categoryAllows applies
        // the "police tech" rule switch to signature methods only; under a behavioural method
        // the activation alert would stop honouring that switch. Changing it needs a method
        // of its own that the gate also lists.
        detectionMethod = DetectionMethod.BLE_SERVICE_UUID,
        deviceType = DeviceType.AXON_POLICE_TECH,
        deviceName = displayName,
        macAddress = context.macAddress,
        rssi = context.rssi,
        signalStrength = rssiToSignalStrength(context.rssi),
        latitude = context.latitude,
        longitude = context.longitude,
        threatLevel = ThreatLevel.CRITICAL,
        threatScore = activationAnalysis.adjustedThreatScore,
        manufacturer = manufacturer,
        serviceUuids = context.serviceUuids.joinToString(",") { it.toString() },
        matchedPatterns = buildMatchedPatternsJson(patterns),
        rawData = formatRawBleData(context)
    )

    return BleDetectionResult(
        detection = detection,
        aiPrompt = buildEnhancedAxonSignalPrompt(context, activationAnalysis),
        confidence = calculateConfidence(context, 0.95f)
    )
}

/**
 * Analyze Axon Signal activation patterns for context.
 */
internal fun BleDetectionHandler.analyzeAxonActivations(
    context: BleDetectionContext,
    activations: List<AxonActivationEvent>
): AxonActivationAnalysis {
    val now = System.currentTimeMillis()

    // Count previous activations today
    val oneDayAgo = now - (24 * 60 * 60 * 1000L)
    val previousActivationsToday = activations.count { it.timestamp < now - 5000 && it.timestamp > oneDayAgo }

    // Check if this is a recurring location
    val isRecurringLocation = if (context.latitude != null && context.longitude != null) {
        activations.any { activation ->
            activation.latitude != null && activation.longitude != null &&
                    activation.timestamp < now - (5 * 60 * 1000) && // At least 5 minutes ago
                    calculateDistance(
                        context.latitude, context.longitude,
                        activation.latitude, activation.longitude
                    ) < SAME_LOCATION_RADIUS_METERS
        }
    } else false

    // Determine time of day context
    val calendar = java.util.Calendar.getInstance()
    calendar.timeInMillis = now
    val hour = calendar.get(java.util.Calendar.HOUR_OF_DAY)
    val timeOfDayContext = when {
        hour in 0..5 -> "Late night (00:00-06:00) - unusual activity hours"
        hour in 6..8 -> "Early morning (06:00-09:00) - morning shift/commute"
        hour in 9..16 -> "Daytime (09:00-17:00) - regular patrol hours"
        hour in 17..20 -> "Evening (17:00-21:00) - evening shift"
        else -> "Night (21:00-00:00) - night shift hours"
    }

    // Determine activation context based on patterns
    val activationContext = when {
        context.advertisingRate > 40 -> "Very high rate suggests imminent engagement (weapon drawn, crash, or emergency)"
        context.advertisingRate > 30 -> "High rate suggests active police engagement (siren activated)"
        else -> "Moderate spike suggests manual activation or minor trigger"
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
        activationContext = activationContext,
        timeOfDayContext = timeOfDayContext,
        previousActivationsToday = previousActivationsToday,
        isRecurringLocation = isRecurringLocation,
        estimatedDurationSeconds = 0, // Would need continuous monitoring to determine
        adjustedThreatScore = adjustedThreatScore
    )
}

/**
 * Build enhanced AI prompt for Axon Signal with full context.
 */
internal fun BleDetectionHandler.buildEnhancedAxonSignalPrompt(
    context: BleDetectionContext,
    analysis: AxonActivationAnalysis
): String {
    val displayName = context.deviceName?.takeIf { it.isNotBlank() }
        ?: "Axon Signal Trigger"

    return """CRITICAL ALERT: Axon Signal Trigger Activation Detected

=== DEVICE INFORMATION ===
Device Name: $displayName
MAC Address: ${context.macAddress}
Signal Strength: ${context.rssi} dBm (${rssiToSignalStrength(context.rssi).displayName})
Location: ${formatLocation(context)}

=== ACTIVATION ANALYSIS ===
Current Advertising Rate: ${context.advertisingRate.toInt()} packets/second
Normal Rate: ~1 packet/second
Rate Increase: ${(context.advertisingRate / NORMAL_ADVERTISING_RATE).toInt()}x normal

Activation Context: ${analysis.activationContext}
Time Context: ${analysis.timeOfDayContext}
Previous Activations (24h): ${analysis.previousActivationsToday}
Recurring Location: ${if (analysis.isRecurringLocation) "Yes - previously seen here" else "No - new location"}

=== WHAT IS AXON SIGNAL? ===
Axon Signal is a body camera activation system used by law enforcement. Signal devices
are installed in police vehicles, holsters, and other equipment. They broadcast at
normal rates (~1 packet/sec) during standby but spike to 20-50+ packets/sec when
an "activation event" occurs:

Activation Triggers:
- Police siren activated (Signal Vehicle)
- Weapon drawn from holster (Signal Sidearm)
- Vehicle crash or rapid deceleration (Signal Vehicle)
- Manual activation button pressed
- Door open while in pursuit mode

=== WHAT THIS MEANS FOR YOU ===
This detection indicates active police engagement in your immediate vicinity.
When Signal activates, it triggers ALL nearby Axon body cameras to start recording
automatically. This creates a network of synchronized recording devices.

Privacy Implications:
- Multiple body cameras are likely now recording
- Dash cameras in the vicinity are likely recording
- Your presence, appearance, and actions may be captured
- Footage is stored on Axon's Evidence.com cloud platform
- Retention period varies by department (typically 60-180 days)

=== RECOMMENDED ACTIONS ===
1. Be aware that you may be recorded by multiple cameras
2. If interacting with police, remain calm and cooperative
3. Note the time and location for potential FOIA requests
4. You have the right to record police in public spaces
5. If concerned about being recorded, move away from the area

=== TECHNICAL DETAILS ===
Manufacturer IDs: ${context.manufacturerData.keys.joinToString { "0x${"%04X".format(it)}" }}
Nordic Semiconductor detected: ${context.manufacturerData.containsKey(MANUFACTURER_ID_NORDIC)}
Apple BLE wrapper: ${context.manufacturerData.containsKey(MANUFACTURER_ID_APPLE)}

=== CONTEXT ASSESSMENT ===
${if (analysis.isRecurringLocation) """
This activation occurred at a location where Axon Signal has been detected before.
This could indicate:
- Regular patrol route
- Known police checkpoint or activity area
- Repeated law enforcement activity in this area
""" else """
This is the first Axon Signal activation detected at this location.
"""}

${if (analysis.previousActivationsToday > 0) """
There have been ${analysis.previousActivationsToday} other activation(s) from this device
in the past 24 hours. ${if (analysis.previousActivationsToday >= 3) "This frequency suggests either an active patrol shift or equipment testing." else ""}
""" else ""}

---
Analyze this detection and provide situational awareness guidance.
Consider the time of day, location context, and activation patterns.
"""
}

/**
 * Check for Raven gunshot detector by service UUIDs.
 *
 * Raven devices advertise specific service UUIDs for GPS, power management,
 * network status, and diagnostics based on firmware version.
 *
 * Enhanced with:
 * - Known deployment location database context
 * - Audio surveillance implications
 * - Civil liberties context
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

    Log.w(TAG, "RAVEN DEVICE DETECTED: ${context.macAddress} - $firmwareVersion")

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

    return BleDetectionResult(
        detection = detection,
        aiPrompt = buildEnhancedRavenPrompt(context, matchedServices, firmwareVersion),
        confidence = calculateConfidence(context, 1.0f)
    )
}

/**
 * Build enhanced AI prompt for Raven with civil liberties context.
 */
internal fun BleDetectionHandler.buildEnhancedRavenPrompt(
    context: BleDetectionContext,
    matchedServices: List<DetectionPatterns.RavenServiceInfo>,
    firmwareVersion: String
): String {
    val displayName = context.deviceName?.takeIf { it.isNotBlank() }
        ?: "Raven Acoustic Sensor"
    val servicesSection = matchedServices.joinToString("\n") { service ->
        "- ${service.name}: ${service.description}\n  Data exposed: ${service.dataExposed}"
    }

    return """CRITICAL: Raven Acoustic Surveillance Device Detected

=== DEVICE INFORMATION ===
Device Name: $displayName
MAC Address: ${context.macAddress}
Signal Strength: ${context.rssi} dBm (${rssiToSignalStrength(context.rssi).displayName})
Firmware Version: $firmwareVersion
Location: ${formatLocation(context)}

=== WHAT IS THIS DEVICE? ===
Raven is Flock Safety's acoustic surveillance system. These solar-powered devices
are deployed throughout communities and continuously monitor audio using AI to detect:

1. GUNFIRE DETECTION (Primary Purpose)
   - Listens for gunshot acoustic signatures
   - Triangulates location with other sensors
   - Sends instant alerts to law enforcement

2. "HUMAN DISTRESS" DETECTION (Announced October 2025)
   - Listens for screaming, shouting, calls for help
   - Definition of "distress" is intentionally vague
   - Scope of audio captured is unclear

=== MATCHED BLE SERVICES (${matchedServices.size}) ===
$servicesSection

=== AUDIO SURVEILLANCE IMPLICATIONS ===
Unlike cameras which have a visible field of view, audio surveillance:
- Captures sound omnidirectionally
- Can hear through walls and obstacles
- Records private conversations unintentionally
- Has no clear indication when "listening"
- Processes ALL audio to detect "distress"

What this means for your privacy:
- Your conversations within range may be processed
- AI determines what constitutes "distress"
- Audio clips are transmitted to Flock's cloud
- Law enforcement receives alerts without warrant
- Data retention policies are opaque

=== CIVIL LIBERTIES CONCERNS ===
- First Amendment: Chilling effect on public speech
- Fourth Amendment: Warrantless audio surveillance
- No consent from recorded individuals
- Disproportionate deployment in minority communities
- "Human distress" is subjective and prone to bias
- False positives can trigger armed police response

=== BLE VULNERABILITY (GainSec Research) ===
Raven devices expose sensitive data via Bluetooth:
- Exact GPS coordinates of the sensor
- Battery and solar power status
- Cellular network information
- Upload statistics and detection counts
- System diagnostics and errors

This vulnerability allows mapping of the surveillance network.

=== KNOWN DEPLOYMENT CONTEXT ===
Raven devices are typically deployed:
- Along major roadways
- In "high crime" areas (often minority neighborhoods)
- Near parks and public spaces
- In residential areas with HOA agreements
- At shopping centers and business districts

=== RECOMMENDED ACTIONS ===
1. Document this detection (location, time, signal strength)
2. Check if your local government approved this surveillance
3. Request records on Raven deployment in your area (FOIA)
4. Contact local civil liberties organizations
5. Attend city council meetings about surveillance spending

=== LEGAL RESOURCES ===
- EFF (Electronic Frontier Foundation): eff.org
- ACLU local chapter
- Local privacy advocacy groups
- Community oversight boards (if they exist)

=== RAW DETECTION DATA ===
${formatRawBleData(context)}

---
Analyze this detection and provide guidance on the civil liberties implications,
community organizing opportunities, and legal options for the user.
"""
}

/**
 * Check MAC address prefix (OUI) against known manufacturers.
 * Enhanced with proper device name handling and OUI lookup context.
 */
internal fun BleDetectionHandler.checkMacPrefix(context: BleDetectionContext): BleDetectionResult? {
    val macPrefix = DetectionPatterns.matchMacPrefix(context.macAddress) ?: return null

    // Skip police equipment if disabled
    if (!config.enablePoliceEquipmentDetection && isPoliceEquipment(macPrefix.deviceType)) {
        return null
    }

    // Build proper display name - never null
    val displayName = context.deviceName?.takeIf { it.isNotBlank() }
        ?: "${macPrefix.manufacturer} Device (${context.macAddress.takeLast(8)})"

    Log.d(TAG, "MAC prefix match: ${context.macAddress} -> ${macPrefix.deviceType}")

    // Build comprehensive matched patterns
    val patterns = mutableListOf<String>()
    patterns.add(macPrefix.description.ifEmpty { "MAC prefix: ${macPrefix.prefix}" })
    patterns.add("Manufacturer OUI: ${macPrefix.prefix} -> ${macPrefix.manufacturer}")

    // Add context based on device type
    when (macPrefix.deviceType) {
        DeviceType.FLEET_VEHICLE -> {
            patterns.add("FLEET: Mobile router commonly used in police/government vehicles")
        }
        DeviceType.FLOCK_SAFETY_CAMERA -> {
            patterns.add("ALPR: LTE modem manufacturer commonly used in Flock cameras")
        }
        DeviceType.AXON_POLICE_TECH -> {
            patterns.add("POLICE TECH: Nordic/TI BLE chip common in body cameras")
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
        threatLevel = scoreToThreatLevel(macPrefix.threatScore),
        threatScore = macPrefix.threatScore,
        manufacturer = macPrefix.manufacturer,
        serviceUuids = context.serviceUuids.joinToString(",") { it.toString() },
        matchedPatterns = buildMatchedPatternsJson(patterns),
        rawData = formatRawBleData(context)
    )

    return BleDetectionResult(
        detection = detection,
        aiPrompt = buildEnhancedMacPrefixPrompt(context, macPrefix),
        confidence = calculateConfidence(context, 0.70f)
    )
}

/**
 * Build enhanced AI prompt for MAC prefix detections with OUI context.
 */
internal fun BleDetectionHandler.buildEnhancedMacPrefixPrompt(
    context: BleDetectionContext,
    macPrefix: DetectionPatterns.MacPrefix
): String {
    val displayName = context.deviceName?.takeIf { it.isNotBlank() }
        ?: "${macPrefix.manufacturer} Device"
    val deviceInfo = DetectionPatterns.getDeviceTypeInfo(macPrefix.deviceType)

    return """BLE Device Detected via MAC OUI: ${macPrefix.deviceType.displayName}

=== DEVICE IDENTIFICATION ===
Display Name: $displayName
MAC Address: ${context.macAddress}
MAC Prefix (OUI): ${macPrefix.prefix}
Manufacturer: ${macPrefix.manufacturer}
Signal Strength: ${context.rssi} dBm (${rssiToSignalStrength(context.rssi).displayName})
Location: ${formatLocation(context)}

=== OUI DATABASE LOOKUP ===
The first 3 bytes of a MAC address (OUI - Organizationally Unique Identifier) identify
the hardware manufacturer. This detection was triggered by:

OUI: ${macPrefix.prefix}
Registered To: ${macPrefix.manufacturer}
Associated Device Type: ${macPrefix.deviceType.displayName}
Threat Score: ${macPrefix.threatScore}/100
Match Confidence: Lower than name/UUID matches (hardware only)

=== ABOUT THIS DEVICE TYPE ===
${deviceInfo.fullDescription}

Capabilities:
${deviceInfo.capabilities.joinToString("\n") { "- $it" }}

Privacy Concerns:
${deviceInfo.privacyConcerns.joinToString("\n") { "- $it" }}

=== DETECTION CONFIDENCE ===
MAC prefix matching has LOWER confidence than name or UUID matching because:
- Many legitimate devices use the same hardware manufacturers
- OUI only identifies the chip/modem, not the end device
- Device could be surveillance equipment OR regular consumer device

This detection should be treated as "possible" rather than "confirmed" surveillance.

=== ADDITIONAL CONTEXT ===
Service UUIDs found: ${context.serviceUuids.size}
${if (context.serviceUuids.isNotEmpty()) context.serviceUuids.joinToString("\n") { "- $it" } else "(none)"}

Manufacturer Data IDs: ${context.manufacturerData.keys.joinToString { "0x${"%04X".format(it)}" }.ifEmpty { "(none)" }}

=== FALSE POSITIVE INDICATORS ===
This detection might be a false positive if:
- The device has a consumer-oriented name (e.g., "John's Laptop")
- It's a known device in your household
- The signal is very weak (far away, incidental detection)
- You're near an office building or commercial area

=== RECOMMENDED ACTIONS ===
${deviceInfo.recommendations.takeIf { it.isNotEmpty() }?.joinToString("\n") { "- $it" } ?: """
- Monitor this device for patterns
- Note if it appears at multiple locations
- Check signal strength over time
- Compare with other detection methods"""}

---
Analyze this MAC prefix detection and provide assessment of:
1. Likelihood this is surveillance equipment vs. false positive
2. Additional investigation steps
3. What to do if confirmed as surveillance
"""
}

/**
 * Build AI prompt for device name pattern match with enhanced LLM context.
 */
internal fun BleDetectionHandler.buildDeviceNamePrompt(
    context: BleDetectionContext,
    pattern: DetectionPattern
): String {
    val displayName = context.deviceName ?: pattern.deviceType.displayName
    val deviceInfo = DetectionPatterns.getDeviceTypeInfo(pattern.deviceType)

    return """BLE Device Detected: ${pattern.deviceType.displayName}

=== DEVICE IDENTIFICATION ===
Device Name: $displayName
MAC Address: ${context.macAddress}
Signal Strength: ${context.rssi} dBm (${rssiToSignalStrength(context.rssi).displayName})
Estimated Distance: ${rssiToDistance(context.rssi)}
Location: ${formatLocation(context)}

=== PATTERN MATCH ===
Matched Pattern: ${pattern.pattern}
Device Type: ${pattern.deviceType.displayName}
Manufacturer: ${pattern.manufacturer ?: "Unknown"}
Threat Score: ${pattern.threatScore}/100
Description: ${pattern.description}
${pattern.sourceUrl?.let { "Research Source: $it" } ?: ""}

=== WHAT IS THIS DEVICE? ===
${deviceInfo.fullDescription}

=== CAPABILITIES ===
${deviceInfo.capabilities.joinToString("\n") { "- $it" }}

=== PRIVACY CONCERNS ===
${deviceInfo.privacyConcerns.joinToString("\n") { "- $it" }}

=== SERVICE UUIDs (${context.serviceUuids.size}) ===
${context.serviceUuids.joinToString("\n") { "- $it" }.ifEmpty { "(none advertised)" }}

=== MANUFACTURER DATA ===
${context.manufacturerData.entries.joinToString("\n") { (id, data) ->
    "- Company ID 0x${"%04X".format(id)}: $data"
}.ifEmpty { "(none)" }}

=== BEHAVIORAL DATA ===
Advertising Rate: ${String.format("%.1f", context.advertisingRate)} packets/sec
${when {
    context.advertisingRate > 20f -> "WARNING: Very high advertising rate - possible activation event"
    context.advertisingRate > 10f -> "Elevated advertising rate - active communication"
    context.advertisingRate > 2f -> "Slightly elevated rate - device is active"
    else -> "Normal advertising rate"
}}

=== RECOMMENDED ACTIONS ===
${deviceInfo.recommendations.takeIf { it.isNotEmpty() }?.joinToString("\n") { "- $it" } ?: """
- Document this detection with timestamp and location
- Monitor for this device at other locations
- Check signal strength changes over time
- Consider the context (are you near expected surveillance?)"""}

---
Analyze this detection and provide:
1. Assessment of what this device is doing in this location
2. Privacy risk level based on proximity and device type
3. Additional context about this device category
4. Personalized recommendations for the user
"""
}
