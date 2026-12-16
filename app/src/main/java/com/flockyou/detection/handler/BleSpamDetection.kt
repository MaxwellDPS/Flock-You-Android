package com.flockyou.detection.handler

import android.content.Context
import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.detection.handler.BleDetectionHandler.Companion.APPLE_ACCESSORY_TYPE_CODES
import com.flockyou.detection.handler.BleDetectionHandler.Companion.APPLE_SPAM_THRESHOLD
import com.flockyou.detection.handler.BleDetectionHandler.Companion.BLE_SPAM_DETECTION_WINDOW_MS
import com.flockyou.detection.handler.BleDetectionHandler.Companion.DEVICE_NAME_CHANGE_THRESHOLD
import com.flockyou.detection.handler.BleDetectionHandler.Companion.FAST_PAIR_SPAM_THRESHOLD
import com.flockyou.detection.handler.BleDetectionHandler.Companion.HACKING_TOOL_TYPES
import com.flockyou.detection.handler.BleDetectionHandler.Companion.MANUFACTURER_ID_APPLE
import com.flockyou.detection.handler.BleDetectionHandler.Companion.MANUFACTURER_ID_GOOGLE
import com.flockyou.detection.handler.BleDetectionHandler.Companion.MULTIPLE_SPAM_SOURCES_LABEL
import com.flockyou.detection.handler.BleDetectionHandler.Companion.SPAM_THREAT_SCORE_THRESHOLD
import com.flockyou.detection.handler.BleDetectionHandler.Companion.UUID_GOOGLE_FAST_PAIR
import com.flockyou.detection.handler.BleDetectionHandler.SpamConfirmationState
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * BLE spam (Flipper Zero and similar) detection of [BleDetectionHandler]: event tracking,
 * candidate filtering, multi-window confirmation, analysis and the resulting detection / prompt.
 * Extracted for file-size management.
 */

private const val TAG = "BleDetectionHandler"

/**
 * Bonded device addresses, refreshed at most once a minute. Uses only BLUETOOTH_CONNECT
 * (already declared; pre-Android 12 needs no runtime permission) and yields an empty set
 * when it is not granted.
 */
@android.annotation.SuppressLint("MissingPermission") // checked below; SecurityException caught
internal fun BleDetectionHandler.currentBondedMacs(now: Long): Set<String> {
    if (now - bondedMacsRefreshedAt < bondedMacsRefreshIntervalMs) return bondedMacs
    bondedMacsRefreshedAt = now
    bondedMacs = try {
        val granted = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S ||
            androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.BLUETOOTH_CONNECT
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!granted) {
            emptySet()
        } else {
            val manager = context.getSystemService(Context.BLUETOOTH_SERVICE)
                as? android.bluetooth.BluetoothManager
            manager?.adapter?.bondedDevices
                ?.mapNotNullTo(HashSet()) { it.address?.uppercase() }
                ?: emptySet()
        }
    } catch (e: Exception) {
        emptySet()
    }
    return bondedMacs
}

/** Events in the window that may be spam: bonded and steady long-lived accessories removed. */
internal fun BleDetectionHandler.spamCandidates(events: List<BleSpamEvent>, now: Long): List<BleSpamEvent> =
    BleSpamAttribution.spamCandidates(
        events = events,
        firstSeenByMac = spamSourceTracker.firstSeenSnapshot(now),
        now = now,
        windowMs = BLE_SPAM_DETECTION_WINDOW_MS,
        bondedMacs = currentBondedMacs(now)
    )

/**
 * Check if spam detection is confirmed (sustained activity).
 * Returns true if this detection confirms a spam attack, false if still waiting.
 */
internal fun BleDetectionHandler.isSpamConfirmed(spamType: BleSpamType, analysis: BleSpamAnalysis): Boolean {
    val now = System.currentTimeMillis()
    val current = spamConfirmations[spamType]

    // Very high threat scores bypass confirmation (clear attack)
    if (analysis.threatScore >= 85) {
        spamConfirmations.remove(spamType)
        Log.i(TAG, "BLE Spam $spamType: HIGH CONFIDENCE (score ${analysis.threatScore}) - bypassing confirmation")
        return true
    }

    if (current == null || (now - current.firstDetectionTime) > spamConfirmationWindowMs) {
        // Start new confirmation window
        spamConfirmations[spamType] = SpamConfirmationState(
            firstDetectionTime = now,
            detectionCount = 1,
            lastAnalysis = analysis
        )
        Log.d(TAG, "BLE Spam $spamType: Started confirmation (1/$spamConfirmationRequired)")
        return false
    }

    // Only count detections that are spaced apart (sustained activity, not one burst)
    if (now - current.lastCountedTime < spamConfirmationMinSpacingMs) {
        spamConfirmations[spamType] = current.copy(lastAnalysis = analysis)
        return false
    }

    // Increment count
    val newCount = current.detectionCount + 1
    spamConfirmations[spamType] = current.copy(
        detectionCount = newCount,
        lastAnalysis = analysis,
        lastCountedTime = now
    )
    Log.d(TAG, "BLE Spam $spamType: Confirmation progress ($newCount/$spamConfirmationRequired)")

    if (newCount >= spamConfirmationRequired) {
        spamConfirmations.remove(spamType)
        Log.i(TAG, "BLE Spam $spamType: CONFIRMED after $newCount detections")
        return true
    }

    return false
}

/**
 * Track BLE advertisements for spam detection.
 * This method is called for every BLE advertisement to build statistics
 * for detecting Flipper Zero BLE spam attacks.
 */
internal fun BleDetectionHandler.trackForBleSpam(context: BleDetectionContext) {
    val now = System.currentTimeMillis()
    val cutoff = now - BLE_SPAM_DETECTION_WINDOW_MS

    // Track Apple device advertisements (for iOS popup spam detection)
    if (context.manufacturerData.containsKey(MANUFACTURER_ID_APPLE)) {
        val data = context.manufacturerData[MANUFACTURER_ID_APPLE] ?: ""
        // Check for AirPods/Beats/Apple accessory advertisement patterns
        // These are the types of ads Flipper uses for popup spam
        if (isAppleAccessoryAdvertisement(data)) {
            val events = appleAdvertisements.computeIfAbsent("aggregate") { CopyOnWriteArrayList() }
            spamSourceTracker.noteSeen(context.macAddress, now)
            events.add(BleSpamEvent(
                timestamp = now,
                macAddress = context.macAddress,
                deviceName = context.deviceName,
                manufacturerData = data,
                rssi = context.rssi
            ))
            // Prune old events
            events.removeIf { it.timestamp < cutoff }
        }
    }

    // Track Fast Pair advertisements (for Android spam detection). Fast Pair adverts carry
    // their model id in FE2C service data, which need not appear in the service UUID list.
    if (context.serviceUuids.any { it == UUID_GOOGLE_FAST_PAIR } ||
        context.fastPairServiceData != null ||
        context.manufacturerData.containsKey(MANUFACTURER_ID_GOOGLE)) {
        val events = fastPairAdvertisements.computeIfAbsent("aggregate") { CopyOnWriteArrayList() }
        spamSourceTracker.noteSeen(context.macAddress, now)
        events.add(BleSpamEvent(
            timestamp = now,
            macAddress = context.macAddress,
            deviceName = context.deviceName,
            // The payload signature must reflect the advertised model, so a fixed-MAC
            // spammer cycling model ids is not mistaken for a steady accessory.
            manufacturerData = context.fastPairServiceData
                ?: context.manufacturerData[MANUFACTURER_ID_GOOGLE] ?: "",
            rssi = context.rssi
        ))
        // Prune old events
        events.removeIf { it.timestamp < cutoff }
    }

    // Track device name changes from same MAC (Flipper impersonation detection)
    context.deviceName?.let { name ->
        // Scan callbacks run concurrently and the spam check prunes these lists too. The
        // prune, the "is the newest name different" read and the append are done inside
        // compute() so they are one step per address: a read of the last element after
        // another thread emptied the list threw ArrayIndexOutOfBoundsException and took
        // the scanning process down.
        deviceNameHistory.compute(context.macAddress) { _, existing ->
            val nameEvents = existing ?: CopyOnWriteArrayList()
            nameEvents.removeIf { it.timestamp < cutoff }
            // ArrayList(collection) copies through toArray(), which is atomic here.
            if (ArrayList(nameEvents).lastOrNull()?.deviceName != name) {
                nameEvents.add(DeviceNameEvent(timestamp = now, deviceName = name))
            }
            nameEvents
        }
    }
}

/**
 * Check if manufacturer data looks like Apple accessory advertisement.
 * Flipper Zero spam uses these advertisement types to trigger iOS popups.
 */
internal fun BleDetectionHandler.isAppleAccessoryAdvertisement(manufacturerData: String): Boolean {
    if (manufacturerData.length < 4) return false

    // Apple Continuity types that trigger popups:
    // 0x07 = Proximity Pairing (AirPods and other accessories), 0x0F = Nearby Action
    val typeCode = manufacturerData.take(2).uppercase()
    return typeCode in APPLE_ACCESSORY_TYPE_CODES
}

/**
 * Check for BLE spam attack patterns.
 * Detects Flipper Zero BLE spam by looking for:
 * 1. Many Apple accessory advertisements in short time (iOS popup attack)
 * 2. Many Fast Pair advertisements in short time (Android notification spam)
 * 3. Rapid device name changes from single MAC (device impersonation)
 *
 * @return BleDetectionResult if spam attack detected, null otherwise
 */
internal fun BleDetectionHandler.checkBleSpamAttack(context: BleDetectionContext): BleDetectionResult? =
    // Scan callbacks arrive concurrently: the cooldown check, the confirmation counters and
    // the cooldown stamp must be one atomic step or two packets can both alert / confirm.
    synchronized(spamCheckLock) { checkBleSpamAttackLocked(context) }

internal fun BleDetectionHandler.checkBleSpamAttackLocked(context: BleDetectionContext): BleDetectionResult? {
    val now = System.currentTimeMillis()

    // Rate limit spam alerts to prevent alert fatigue
    if (now - lastSpamAlertTime < spamAlertCooldownMs) {
        return null
    }

    // Check for Apple device spam (iOS popup attack)
    val spamCutoff = now - BLE_SPAM_DETECTION_WINDOW_MS
    // Adverts from bonded devices and steady long-lived accessories (the user's own earbuds)
    // are not spam events: they neither count towards the threshold nor get attributed.
    val appleEvents = spamCandidates(
        appleAdvertisements["aggregate"]?.filter { it.timestamp >= spamCutoff } ?: emptyList(), now
    )
    if (appleEvents.size >= APPLE_SPAM_THRESHOLD) {
        val uniqueMacs = appleEvents.map { it.macAddress }.toSet().size
        val spamAnalysis = analyzeBleSpam(appleEvents, "Apple/iOS Popup")

        if (spamAnalysis.isLikelySpam) {
            // Require confirmation before alerting (prevents transient false positives)
            if (!isSpamConfirmed(BleSpamType.APPLE_POPUP, spamAnalysis)) {
                return null  // Still waiting for confirmation
            }

            lastSpamAlertTime = now
            Log.w(TAG, "FLIPPER BLE SPAM CONFIRMED: iOS Popup Attack - " +
                    "${appleEvents.size} Apple ads from $uniqueMacs sources in ${BLE_SPAM_DETECTION_WINDOW_MS}ms")

            return createBleSpamDetection(
                context = context,
                spamType = BleSpamType.APPLE_POPUP,
                analysis = spamAnalysis,
                attribution = BleSpamAttribution.attribute(appleEvents)
            )
        }
    }

    // Check for Fast Pair spam (Android notification attack)
    val fastPairEvents = spamCandidates(
        fastPairAdvertisements["aggregate"]?.filter { it.timestamp >= spamCutoff } ?: emptyList(), now
    )
    if (fastPairEvents.size >= FAST_PAIR_SPAM_THRESHOLD) {
        val uniqueMacs = fastPairEvents.map { it.macAddress }.toSet().size
        val spamAnalysis = analyzeBleSpam(fastPairEvents, "Fast Pair/Android")

        if (spamAnalysis.isLikelySpam) {
            // Require confirmation before alerting (prevents transient false positives)
            if (!isSpamConfirmed(BleSpamType.FAST_PAIR, spamAnalysis)) {
                return null  // Still waiting for confirmation
            }

            lastSpamAlertTime = now
            Log.w(TAG, "FLIPPER BLE SPAM CONFIRMED: Android Fast Pair Attack - " +
                    "${fastPairEvents.size} Fast Pair ads from $uniqueMacs sources in ${BLE_SPAM_DETECTION_WINDOW_MS}ms")

            return createBleSpamDetection(
                context = context,
                spamType = BleSpamType.FAST_PAIR,
                analysis = spamAnalysis,
                attribution = BleSpamAttribution.attribute(fastPairEvents)
            )
        }
    }

    // Check for rapid device name changes (Flipper impersonation)
    // Entries are only pruned when the same MAC is seen again, so apply the window here
    // too; otherwise a MAC that cycled names once and left would re-alert forever.
    for (mac in deviceNameHistory.keys) {
        // Prune and copy in one step per address (see trackForBleSpam): a plain toList()
        // reads the size and then the element, and can be overtaken by a prune in between.
        var nameEvents: List<DeviceNameEvent> = emptyList()
        deviceNameHistory.computeIfPresent(mac) { _, allNameEvents ->
            allNameEvents.removeIf { it.timestamp < spamCutoff }
            if (allNameEvents.isEmpty()) {
                null
            } else {
                nameEvents = ArrayList(allNameEvents)
                allNameEvents
            }
        }
        if (nameEvents.isEmpty()) continue
        if (nameEvents.size >= DEVICE_NAME_CHANGE_THRESHOLD) {
            val uniqueNames = nameEvents.map { it.deviceName }.toSet().size
            if (uniqueNames >= DEVICE_NAME_CHANGE_THRESHOLD) {
                val impersonationAnalysis = BleSpamAnalysis(
                    isLikelySpam = true,
                    spamType = "Device Impersonation",
                    totalEvents = nameEvents.size,
                    uniqueSources = 1,
                    eventsPerSecond = nameEvents.size.toFloat() / (BLE_SPAM_DETECTION_WINDOW_MS / 1000f),
                    suspicionReasons = listOf(
                        "Single MAC address changing names rapidly",
                        "$uniqueNames different device names in ${BLE_SPAM_DETECTION_WINDOW_MS / 1000}s",
                        "Classic Flipper Zero impersonation behavior",
                        "Names seen: ${nameEvents.takeLast(5).map { it.deviceName }.joinToString(", ")}"
                    ),
                    // Kept below the >= 85 confirmation bypass so impersonation is
                    // actually subject to the sustained-activity check.
                    threatScore = 80
                )

                // Require confirmation before alerting (prevents transient false positives)
                if (!isSpamConfirmed(BleSpamType.DEVICE_IMPERSONATION, impersonationAnalysis)) {
                    continue  // Still waiting for confirmation, check other MACs
                }

                lastSpamAlertTime = now
                Log.w(TAG, "FLIPPER DEVICE IMPERSONATION CONFIRMED: one address changed names $uniqueNames times")

                return createBleSpamDetection(
                    // The packet that tripped the check usually belongs to another device:
                    // do not attribute its name/UUIDs to the impersonating MAC.
                    context = context.copy(
                        macAddress = mac,
                        deviceName = nameEvents.lastOrNull()?.deviceName,
                        serviceUuids = emptyList(),
                        manufacturerData = emptyMap()
                    ),
                    spamType = BleSpamType.DEVICE_IMPERSONATION,
                    analysis = impersonationAnalysis
                )
            }
        }
    }

    return null
}

/**
 * Analyze BLE spam events to determine if it's a real attack.
 */
internal fun BleDetectionHandler.analyzeBleSpam(events: List<BleSpamEvent>, spamTypeName: String): BleSpamAnalysis {
    if (events.isEmpty()) {
        return BleSpamAnalysis(
            isLikelySpam = false,
            spamType = spamTypeName,
            totalEvents = 0,
            uniqueSources = 0,
            eventsPerSecond = 0f,
            suspicionReasons = emptyList(),
            threatScore = 0
        )
    }

    val uniqueMacs = events.map { it.macAddress }.toSet()
    val uniqueNames = events.mapNotNull { it.deviceName }.toSet()
    val timeSpanMs = (events.maxOf { it.timestamp } - events.minOf { it.timestamp }).coerceAtLeast(1)
    val eventsPerSecond = events.size.toFloat() / (timeSpanMs / 1000f).coerceAtLeast(0.1f)

    val suspicionReasons = mutableListOf<String>()
    var threatScore = 40  // Lowered base score (was 50) - require more indicators

    // High event rate is suspicious - raised thresholds to reduce false positives
    if (eventsPerSecond > 8f) {
        suspicionReasons.add("Very high advertisement rate: ${String.format("%.1f", eventsPerSecond)}/sec")
        threatScore += 25  // Strong indicator
    } else if (eventsPerSecond > 4f) {
        suspicionReasons.add("Elevated advertisement rate: ${String.format("%.1f", eventsPerSecond)}/sec")
        threatScore += 15
    }

    // Many unique MACs broadcasting similar ads is suspicious
    // (Flipper cycles through random MACs) - raised threshold
    if (uniqueMacs.size > 8) {
        suspicionReasons.add("Many unique MAC addresses (${uniqueMacs.size}) - likely MAC randomization")
        threatScore += 20
    } else if (uniqueMacs.size > 5) {
        suspicionReasons.add("Multiple MAC addresses (${uniqueMacs.size})")
        threatScore += 10
    }

    // Many unique device names is suspicious (impersonation) - raised threshold
    if (uniqueNames.size > 5) {
        suspicionReasons.add("Many unique device names (${uniqueNames.size}) - device impersonation")
        threatScore += 15
    } else if (uniqueNames.size > 3) {
        suspicionReasons.add("Multiple device names (${uniqueNames.size})")
        threatScore += 5
    }

    // Single MAC with many events is suspicious (stationary attacker) - raised threshold
    if (uniqueMacs.size == 1 && events.size > 20) {
        suspicionReasons.add("Single source flooding: ${events.size} events from one MAC")
        threatScore += 20
    } else if (uniqueMacs.size == 1 && events.size > 15) {
        suspicionReasons.add("Concentrated source: ${events.size} events from one MAC")
        threatScore += 10
    }

    // Determine if this is likely spam - raised threshold to reduce false positives
    val isLikelySpam = suspicionReasons.isNotEmpty() && threatScore >= SPAM_THREAT_SCORE_THRESHOLD

    if (isLikelySpam) {
        suspicionReasons.add(0, "ACTIVE BLE SPAM ATTACK DETECTED")
        suspicionReasons.add("Likely Flipper Zero or similar device")
    }

    return BleSpamAnalysis(
        isLikelySpam = isLikelySpam,
        spamType = spamTypeName,
        totalEvents = events.size,
        uniqueSources = uniqueMacs.size,
        eventsPerSecond = eventsPerSecond,
        suspicionReasons = suspicionReasons,
        threatScore = threatScore.coerceIn(0, 100)
    )
}

/**
 * Create a detection result for BLE spam attack.
 */
internal fun BleDetectionHandler.createBleSpamDetection(
    context: BleDetectionContext,
    spamType: BleSpamType,
    analysis: BleSpamAnalysis,
    attribution: BleSpamAttribution.Attribution? = null
): BleDetectionResult {
    // Aggregate spam checks fire on whichever packet happens to cross the threshold, which
    // is usually an unrelated device: never report that packet's MAC/name/UUIDs/RSSI.
    // With several (randomised) sources there is no single MAC to report at all.
    val triggerContext = context
    @Suppress("NAME_SHADOWING")
    val context = if (attribution == null) triggerContext else triggerContext.copy(
        macAddress = attribution.macAddress ?: MULTIPLE_SPAM_SOURCES_LABEL,
        deviceName = attribution.deviceName,
        rssi = attribution.rssi ?: triggerContext.rssi,
        serviceUuids = emptyList(),
        manufacturerData = emptyMap()
    )
    val detectionMac = if (attribution == null) context.macAddress else attribution.macAddress

    val (deviceType, detectionMethod) = when (spamType) {
        BleSpamType.APPLE_POPUP -> DeviceType.FLIPPER_ZERO_SPAM to DetectionMethod.FLIPPER_APPLE_SPAM
        BleSpamType.FAST_PAIR -> DeviceType.FLIPPER_ZERO_SPAM to DetectionMethod.FLIPPER_FAST_PAIR_SPAM
        BleSpamType.DEVICE_IMPERSONATION -> DeviceType.FLIPPER_ZERO_SPAM to DetectionMethod.FLIPPER_BLE_SPAM
    }

    val displayName = when (spamType) {
        BleSpamType.APPLE_POPUP -> "Flipper Zero BLE Spam (iOS Popup Attack)"
        BleSpamType.FAST_PAIR -> "Flipper Zero BLE Spam (Android Fast Pair)"
        BleSpamType.DEVICE_IMPERSONATION -> "Flipper Zero Device Impersonation"
    }

    Log.w(TAG, "BLE SPAM ATTACK: $displayName - ThreatScore: ${analysis.threatScore}")

    val patterns = analysis.suspicionReasons.toMutableList()
    patterns.add("Total events: ${analysis.totalEvents} in ${BLE_SPAM_DETECTION_WINDOW_MS / 1000}s")
    patterns.add("Unique sources: ${analysis.uniqueSources}")
    patterns.add("Rate: ${String.format("%.1f", analysis.eventsPerSecond)} events/sec")
    if (attribution?.isMultiSource == true) {
        patterns.add("Source: $MULTIPLE_SPAM_SOURCES_LABEL (${attribution.sourceCount} addresses, median RSSI shown)")
    }

    val detection = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = detectionMethod,
        deviceType = deviceType,
        deviceName = displayName,
        macAddress = detectionMac,
        rssi = context.rssi,
        signalStrength = rssiToSignalStrength(context.rssi),
        latitude = context.latitude,
        longitude = context.longitude,
        threatLevel = ThreatLevel.HIGH,
        threatScore = analysis.threatScore,
        manufacturer = "Flipper Devices (likely)",
        serviceUuids = context.serviceUuids.joinToString(",") { it.toString() },
        matchedPatterns = buildMatchedPatternsJson(patterns),
        rawData = formatRawBleData(context)
    )

    return BleDetectionResult(
        detection = detection,
        aiPrompt = buildBleSpamPrompt(context, spamType, analysis),
        confidence = if (analysis.isLikelySpam) 0.9f else 0.6f
    )
}

/**
 * Build AI prompt for BLE spam attack detection.
 */
internal fun BleDetectionHandler.buildBleSpamPrompt(
    context: BleDetectionContext,
    spamType: BleSpamType,
    analysis: BleSpamAnalysis
): String {
    val attackTypeName = when (spamType) {
        BleSpamType.APPLE_POPUP -> "iOS Popup Spam Attack"
        BleSpamType.FAST_PAIR -> "Android Fast Pair Spam Attack"
        BleSpamType.DEVICE_IMPERSONATION -> "BLE Device Impersonation Attack"
    }

    val attackDescription = when (spamType) {
        BleSpamType.APPLE_POPUP -> """
                An iOS Popup Spam attack floods the Bluetooth spectrum with fake Apple device
                advertisements (AirPods, Beats, Apple TV, etc.). This causes iPhones and iPads
                in the vicinity to display constant pairing request popups, which can:
                - Make devices difficult or impossible to use
                - Crash older iOS versions
                - Distract users (possibly as cover for other attacks)
                - Harass specific individuals
            """.trimIndent()
        BleSpamType.FAST_PAIR -> """
                An Android Fast Pair Spam attack floods the Bluetooth spectrum with fake
                Google Fast Pair advertisements. This causes Android phones to display
                constant pairing notifications, which can:
                - Fill the notification shade with spam
                - Drain battery with constant notifications
                - Distract users
                - Make devices annoying to use
            """.trimIndent()
        BleSpamType.DEVICE_IMPERSONATION -> """
                Device Impersonation attack detected - a single MAC address is rapidly
                changing its advertised device name, impersonating multiple different
                Bluetooth devices. This is a classic Flipper Zero behavior used for:
                - Confusing Bluetooth scanners
                - Testing device responses to various names
                - Potentially triggering vulnerabilities in specific device handlers
            """.trimIndent()
    }

    return """CRITICAL ALERT: Flipper Zero BLE Spam Attack Detected

=== ATTACK TYPE ===
$attackTypeName

=== WHAT'S HAPPENING ===
$attackDescription

=== DETECTION STATISTICS ===
Total advertisements detected: ${analysis.totalEvents}
Unique source MACs: ${analysis.uniqueSources}
Advertisement rate: ${String.format("%.1f", analysis.eventsPerSecond)} per second
Time window: ${BLE_SPAM_DETECTION_WINDOW_MS / 1000} seconds
Threat Score: ${analysis.threatScore}/100

=== ANALYSIS ===
${analysis.suspicionReasons.joinToString("\n") { "- $it" }}

=== WHAT IS FLIPPER ZERO? ===
Flipper Zero is a portable multi-tool device (small, orange/black with LCD screen and D-pad)
that can interact with various radio protocols. The BLE spam attack is one of its most
notorious (and malicious) capabilities.

Firmware variants that enable BLE spam:
- Unleashed firmware
- RogueMaster firmware
- Xtreme firmware
- Various custom firmwares

THIS IS MALICIOUS USE - there is NO legitimate reason for BLE spam attacks.

=== IMMEDIATE ACTIONS ===
1. Turn off Bluetooth on your device to stop the popups/notifications
2. Look around for person with small handheld device (orange/black, LCD screen, D-pad)
3. Flipper Zero has limited range (~10-30m), so attacker is nearby
4. If attack follows you, document and consider reporting to authorities
5. Note time and location for pattern analysis

=== IDENTIFICATION TIPS ===
- Flipper Zero is about the size of a small TV remote
- Has a small LCD screen showing a dolphin mascot
- Orange/black body (though some have custom shells)
- Person may be looking at their device and then at you (checking if attack is working)
- Check if the popups stop when a specific person leaves

=== PROTECTION ===
- iOS: Settings > Bluetooth > Turn off (or use Control Center)
- Android: Settings > Connected devices > Connection preferences > Bluetooth > Off
- The attack only works when Bluetooth is enabled
- Airplane mode also stops the attack

=== LEGAL CONTEXT ===
While owning a Flipper Zero is legal, using it to spam BLE and disrupt devices
may violate computer fraud laws, harassment statutes, or FCC regulations
depending on jurisdiction. Document the incident if you wish to report it.

=== CURRENT DETECTION ===
Location: ${formatLocation(context)}
Signal Strength: ${context.rssi} dBm
${if (analysis.uniqueSources == 1) "Single attacker device detected" else "Attack appears to use MAC randomization"}

---
Provide guidance on protecting from this attack, identifying the attacker,
and what legal/reporting options are available.
"""
}

/**
 * Check if a detected device is a hacking tool (Flipper Zero, etc.)
 * and adjust context scoring for location awareness.
 */
internal fun BleDetectionHandler.isHackingTool(deviceType: DeviceType): Boolean {
    return deviceType in HACKING_TOOL_TYPES
}
