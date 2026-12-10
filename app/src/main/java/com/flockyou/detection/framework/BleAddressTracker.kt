package com.flockyou.detection.framework

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * BLE Address Tracker
 *
 * Tracks BLE device addresses over time to detect:
 * - Rotating MAC addresses (privacy feature abused by trackers)
 * - Devices following the user across locations
 * - Consistent advertisement payloads from different addresses
 * - Suspicious address rotation patterns
 */
class BleAddressTracker {

    companion object {
        private const val TAG = "BleAddressTracker"

        // Tracking thresholds
        private const val ROTATION_DETECTION_WINDOW_MS = 30 * 60 * 1000L  // 30 minutes
        private const val MIN_ADDRESSES_FOR_ROTATION = 3  // Need at least 3 different MACs
        private const val MAX_TRACKED_DEVICES = 500
        private const val LOCATION_DISTANCE_THRESHOLD_M = 100.0  // 100m = different location
        private const val FOLLOWING_LOCATION_THRESHOLD = 3  // 3+ locations = following
        private const val CLEANUP_INTERVAL_MS = 5 * 60 * 1000L  // 5 minutes
        private const val MAX_AGE_MS = 2 * 60 * 60 * 1000L  // 2 hours max tracking

        // A new MAC is only treated as a rotation of an already-tracked payload if that payload
        // was seen this recently. Generic payloads (same vendor + model) are shared by many
        // unrelated devices, so without continuity three different phones at three places
        // would be merged into one "rotating, following" device.
        private const val PAYLOAD_MERGE_CONTINUITY_MS = 5 * 60 * 1000L
    }

    // Track devices by their consistent identifiers (payload hash, service UUIDs)
    private val devicesByPayloadHash = ConcurrentHashMap<String, TrackedDevice>()

    // Track devices by MAC address for quick lookup
    private val devicesByMac = ConcurrentHashMap<String, TrackedDevice>()

    // State flows with lock objects for thread-safe updates
    // Using separate lock objects to avoid contention between different StateFlow updates
    private val _suspiciousDevices = MutableStateFlow<List<SuspiciousDevice>>(emptyList())
    val suspiciousDevices: StateFlow<List<SuspiciousDevice>> = _suspiciousDevices.asStateFlow()
    private val suspiciousDevicesLock = Any()

    private val _followingDevices = MutableStateFlow<List<FollowingDevice>>(emptyList())
    val followingDevices: StateFlow<List<FollowingDevice>> = _followingDevices.asStateFlow()
    private val followingDevicesLock = Any()

    @Volatile
    private var lastCleanupTime = System.currentTimeMillis()

    /**
     * Process a BLE device advertisement
     */
    fun processAdvertisement(
        macAddress: String,
        deviceName: String?,
        manufacturerId: Int?,
        manufacturerData: ByteArray?,
        serviceUuids: List<String>,
        rssi: Int,
        latitude: Double?,
        longitude: Double?,
        isRandomAddress: Boolean? = null
    ): BleTrackingAnalysis {
        val now = System.currentTimeMillis()

        // Periodic cleanup
        if (now - lastCleanupTime > CLEANUP_INTERVAL_MS) {
            cleanup()
            lastCleanupTime = now
        }

        // Classify address type
        val macBytes = parseMacAddress(macAddress)
        val addressCategory = classifyBleAddress(macBytes, isRandomAddress)

        // Generate payload hash for correlation across MAC rotations
        val payloadHash = generatePayloadHash(
            macAddress,
            deviceName,
            manufacturerId,
            manufacturerData,
            serviceUuids
        )

        // Find or create tracked device
        val trackedDevice = findOrCreateDevice(
            macAddress = macAddress,
            payloadHash = payloadHash,
            deviceName = deviceName,
            manufacturerId = manufacturerId,
            serviceUuids = serviceUuids
        )

        if (manufacturerData != null) trackedDevice.manufacturerData = manufacturerData

        // Update device tracking
        trackedDevice.updateSighting(
            macAddress = macAddress,
            rssi = rssi,
            latitude = latitude,
            longitude = longitude,
            timestamp = now
        )

        // Analyze for suspicious behavior
        return analyzeDevice(trackedDevice, addressCategory)
    }

    /**
     * Find existing device or create new one
     */
    private fun findOrCreateDevice(
        macAddress: String,
        payloadHash: String,
        deviceName: String?,
        manufacturerId: Int?,
        serviceUuids: List<String>
    ): TrackedDevice {
        // A known MAC is the strongest identity: check it first
        val existingByMac = devicesByMac[macAddress]
        if (existingByMac != null) {
            devicesByPayloadHash.putIfAbsent(payloadHash, existingByMac)
            return existingByMac
        }

        // New MAC: treat it as a rotation of a tracked payload only when that payload was
        // seen recently (temporal continuity). Otherwise it is a different device that
        // merely advertises the same generic payload.
        val now = System.currentTimeMillis()
        val existingByPayload = devicesByPayloadHash[payloadHash]
        if (existingByPayload != null && now - existingByPayload.lastSeen <= PAYLOAD_MERGE_CONTINUITY_MS) {
            devicesByMac[macAddress] = existingByPayload
            return existingByPayload
        }

        // Create new device (unique id if the payload hash is already taken by a stale device)
        val newDevice = TrackedDevice(
            primaryPayloadHash = if (existingByPayload == null) {
                payloadHash
            } else {
                "$payloadHash-${macAddress.takeLast(5).replace(":", "")}"
            },
            deviceName = deviceName,
            manufacturerId = manufacturerId,
            serviceUuids = serviceUuids.toMutableSet()
        )

        // Store in both maps
        devicesByPayloadHash[payloadHash] = newDevice
        devicesByMac[macAddress] = newDevice

        // Enforce max size
        if (devicesByPayloadHash.size > MAX_TRACKED_DEVICES) {
            cleanupOldest()
        }

        return newDevice
    }

    /**
     * Generate a hash of the advertisement payload for correlation
     */
    private fun generatePayloadHash(
        macAddress: String,
        deviceName: String?,
        manufacturerId: Int?,
        manufacturerData: ByteArray?,
        serviceUuids: List<String>
    ): String {
        val components = mutableListOf<String>()

        // Include manufacturer ID if present
        manufacturerId?.let { components.add("mfr:$it") }

        // Include first few bytes of manufacturer data (stable portion)
        manufacturerData?.let { data ->
            if (TrackerDatabase.isFindMyPayload(manufacturerId, data)) {
                // Find My (type 0x12): after type and length come a status byte and the
                // rotating public key, which changes with every MAC rotation. Hash only the
                // type and length, or rotating-MAC linking never works for AirTags.
                val offset = TrackerDatabase.appleDataOffset(data)
                val stable = data.copyOfRange(offset, minOf(data.size, offset + 2))
                components.add("findmy:${stable.toHexString()}")
            } else if (data.size >= 4) {
                // Use first 4 bytes as they're often stable identifiers
                val prefix = data.take(4).toByteArray().toHexString()
                components.add("mfrdata:$prefix")
            }
        }

        // Include service UUIDs (very stable identifier)
        if (serviceUuids.isNotEmpty()) {
            components.add("uuids:${serviceUuids.sorted().joinToString(",")}")
        }

        // Device name can be stable for some trackers
        deviceName?.takeIf { it.isNotEmpty() }?.let {
            components.add("name:$it")
        }

        return if (components.isNotEmpty()) {
            components.sorted().joinToString("|").hashCode().toString(16)
        } else {
            // Fallback - no stable identifiers. Key on the MAC: a time-based key created a new
            // map entry for every single advertisement and grew without bound.
            "mac_$macAddress"
        }
    }

    /**
     * Analyze a tracked device for suspicious behavior
     */
    private fun analyzeDevice(
        device: TrackedDevice,
        addressCategory: BleAddressCategory
    ): BleTrackingAnalysis {
        val now = System.currentTimeMillis()

        // Calculate metrics
        val uniqueMacs = device.getSequentialMacsInWindow(ROTATION_DETECTION_WINDOW_MS)
        val isRotating = uniqueMacs >= MIN_ADDRESSES_FOR_ROTATION

        val rotationInterval = device.estimateRotationInterval()
        val uniqueLocations = device.getUniqueLocations(LOCATION_DISTANCE_THRESHOLD_M)
        val isFollowing = uniqueLocations >= FOLLOWING_LOCATION_THRESHOLD

        // Calculate following score (0-1)
        val followingScore = calculateFollowingScore(device)

        // Calculate consistency score (same payload across MACs)
        val consistencyScore = device.getPayloadConsistency()

        // Determine threat indicators
        val indicators = mutableListOf<String>()

        if (isRotating) {
            indicators.add("MAC address rotating ($uniqueMacs addresses in ${ROTATION_DETECTION_WINDOW_MS / 60000} min)")
        }

        if (addressCategory == BleAddressCategory.RANDOM_RESOLVABLE) {
            indicators.add("Using resolvable private address (tracker-like behavior)")
        }

        if (isFollowing) {
            indicators.add("Detected at $uniqueLocations different locations")
        }

        if (rotationInterval != null && rotationInterval < 20 * 60 * 1000L) {
            indicators.add("Fast address rotation (every ${rotationInterval / 60000} min)")
        }

        if (consistencyScore > 0.8f && uniqueMacs > 1) {
            indicators.add("Same payload from multiple MAC addresses (correlation: ${(consistencyScore * 100).toInt()}%)")
        }

        // Check against known tracker patterns
        val matchedSignatures = findMatchingSignatures(device)
        matchedSignatures.forEach { sig ->
            indicators.add("Matches ${sig.name} signature")
        }

        // Determine overall threat level
        val threatLevel = calculateThreatLevel(
            isRotating = isRotating,
            isFollowing = isFollowing,
            addressCategory = addressCategory,
            matchedSignatures = matchedSignatures,
            consistencyScore = consistencyScore
        )

        // Update suspicious devices state if needed
        if (threatLevel.severity >= com.flockyou.data.model.ThreatLevel.MEDIUM.severity) {
            updateSuspiciousDevices(device, threatLevel, indicators)
        }

        if (isFollowing) {
            updateFollowingDevices(device, uniqueLocations, followingScore)
        }

        return BleTrackingAnalysis(
            payloadHash = device.primaryPayloadHash,
            deviceName = device.deviceName,
            addressCategory = addressCategory,
            isRotatingAddress = isRotating,
            uniqueAddressCount = uniqueMacs,
            rotationIntervalMs = rotationInterval,
            isFollowing = isFollowing,
            uniqueLocationsCount = uniqueLocations,
            followingScore = followingScore,
            payloadConsistencyScore = consistencyScore,
            matchedSignatures = matchedSignatures,
            threatLevel = threatLevel,
            threatIndicators = indicators,
            firstSeen = device.firstSeen,
            lastSeen = device.lastSeen,
            totalSightings = device.sightings.size
        )
    }

    /**
     * Calculate following score based on location pattern
     */
    private fun calculateFollowingScore(device: TrackedDevice): Float {
        val locations = device.getLocationHistory()
        if (locations.size < 2) return 0f

        var score = 0f

        // Factor 1: Number of unique locations
        val uniqueLocations = device.getUniqueLocations(LOCATION_DISTANCE_THRESHOLD_M)
        score += (uniqueLocations.coerceAtMost(10) / 10f) * 0.4f

        // Factor 2: Duration of tracking
        val durationHours = (device.lastSeen - device.firstSeen) / (60 * 60 * 1000f)
        score += (durationHours.coerceAtMost(4f) / 4f) * 0.3f

        // Factor 3: Consistency of detections
        val avgTimeBetweenSightings = if (device.sightings.size > 1) {
            (device.lastSeen - device.firstSeen) / (device.sightings.size - 1f)
        } else 0f
        if (avgTimeBetweenSightings in 1000f..300000f) {  // 1s to 5min = consistent
            score += 0.3f
        }

        return score.coerceIn(0f, 1f)
    }

    /**
     * Find tracker signatures that match this device
     */
    private fun findMatchingSignatures(device: TrackedDevice): List<BleTrackerSignature> {
        val matches = mutableListOf<BleTrackerSignature>()

        // Check by service UUIDs
        device.serviceUuids.forEach { uuid ->
            matches.addAll(TrackerDatabase.findByServiceUuid(uuid))
        }

        // Check by device name
        device.deviceName?.let { name ->
            matches.addAll(TrackerDatabase.findByDeviceName(name))
        }

        // Manufacturer ID is vendor-level evidence only: 0x004C is every iPhone and Mac, 0x0075
        // every Galaxy device. It confirms a signature that also matched by UUID or name, and
        // stands alone only for signatures that define nothing more specific to check.
        val corroboratedIds = matches.map { it.id }.toSet()
        device.manufacturerId?.let { mfrId ->
            matches.addAll(
                TrackerDatabase.findByManufacturerId(mfrId).filter { sig ->
                    // An iBeacon signature needs the iBeacon frame (0x02 0x15), not just the
                    // Apple company id that every iPhone, Mac and AirPods advertises.
                    if (sig.beaconProtocol == BeaconProtocolType.IBEACON &&
                        !TrackerDatabase.isIBeaconPayload(mfrId, device.manufacturerData)
                    ) return@filter false
                    sig.id in corroboratedIds ||
                        (sig.serviceUuids.isEmpty() && sig.namePatterns.isEmpty())
                }
            )
        }

        return matches.distinctBy { it.id }
    }

    /**
     * Calculate overall threat level
     */
    private fun calculateThreatLevel(
        isRotating: Boolean,
        isFollowing: Boolean,
        addressCategory: BleAddressCategory,
        matchedSignatures: List<BleTrackerSignature>,
        consistencyScore: Float
    ): com.flockyou.data.model.ThreatLevel {
        var score = 0

        // High impact factors
        if (isFollowing) score += 40
        if (matchedSignatures.any { it.threatLevel == com.flockyou.data.model.ThreatLevel.HIGH }) score += 30

        // Medium impact factors
        if (isRotating) score += 20
        if (addressCategory == BleAddressCategory.RANDOM_RESOLVABLE) score += 15

        // Low impact factors
        if (consistencyScore > 0.8f) score += 10
        if (matchedSignatures.isNotEmpty()) score += 10

        return when {
            score >= 70 -> com.flockyou.data.model.ThreatLevel.CRITICAL
            score >= 50 -> com.flockyou.data.model.ThreatLevel.HIGH
            score >= 30 -> com.flockyou.data.model.ThreatLevel.MEDIUM
            score >= 15 -> com.flockyou.data.model.ThreatLevel.LOW
            else -> com.flockyou.data.model.ThreatLevel.INFO
        }
    }

    /**
     * Update suspicious devices state flow.
     * Thread-safe: Uses synchronized block to prevent race conditions during read-modify-write.
     */
    private fun updateSuspiciousDevices(
        device: TrackedDevice,
        threatLevel: com.flockyou.data.model.ThreatLevel,
        indicators: List<String>
    ) {
        val suspicious = SuspiciousDevice(
            id = device.primaryPayloadHash,
            deviceName = device.deviceName,
            macAddresses = device.getMacAddresses().toList(),
            manufacturerId = device.manufacturerId,
            serviceUuids = device.serviceUuids.toList(),
            threatLevel = threatLevel,
            indicators = indicators,
            firstSeen = device.firstSeen,
            lastSeen = device.lastSeen,
            sightingCount = device.sightings.size
        )

        synchronized(suspiciousDevicesLock) {
            val currentList = _suspiciousDevices.value.toMutableList()
            val existingIndex = currentList.indexOfFirst { it.id == suspicious.id }

            if (existingIndex >= 0) {
                currentList[existingIndex] = suspicious
            } else {
                currentList.add(0, suspicious)
            }

            // Keep list manageable
            if (currentList.size > 50) {
                currentList.removeAt(currentList.size - 1)
            }

            _suspiciousDevices.value = currentList
        }
    }

    /**
     * Update following devices state flow.
     * Thread-safe: Uses synchronized block to prevent race conditions during read-modify-write.
     */
    private fun updateFollowingDevices(
        device: TrackedDevice,
        locationCount: Int,
        followingScore: Float
    ) {
        val following = FollowingDevice(
            id = device.primaryPayloadHash,
            deviceName = device.deviceName,
            currentMac = device.getLatestMac(),
            locationCount = locationCount,
            followingScore = followingScore,
            firstSeen = device.firstSeen,
            lastSeen = device.lastSeen,
            locations = device.getLocationHistory()
        )

        synchronized(followingDevicesLock) {
            val currentList = _followingDevices.value.toMutableList()
            val existingIndex = currentList.indexOfFirst { it.id == following.id }

            if (existingIndex >= 0) {
                currentList[existingIndex] = following
            } else {
                currentList.add(0, following)
            }

            // Keep list manageable
            if (currentList.size > 20) {
                currentList.removeAt(currentList.size - 1)
            }

            _followingDevices.value = currentList
        }
    }

    /**
     * Clean up old devices
     */
    private fun cleanup() {
        val cutoff = System.currentTimeMillis() - MAX_AGE_MS

        val oldPayloadHashes = devicesByPayloadHash.entries
            .filter { it.value.lastSeen < cutoff }
            .map { it.key }

        oldPayloadHashes.forEach { hash ->
            val device = devicesByPayloadHash.remove(hash)
            device?.getMacAddresses()?.forEach { mac ->
                devicesByMac.remove(mac)
            }
        }

        // Devices replaced under their payload hash are only reachable through the MAC map
        devicesByMac.entries.removeIf { it.value.lastSeen < cutoff }
        devicesByPayloadHash.entries.removeIf { it.value.lastSeen < cutoff }

        Log.d(TAG, "Cleaned up ${oldPayloadHashes.size} old devices, ${devicesByPayloadHash.size} remaining")
    }

    /**
     * Remove oldest entries when over capacity
     */
    private fun cleanupOldest() {
        val oldest = devicesByPayloadHash.entries
            .sortedBy { it.value.lastSeen }
            .take(MAX_TRACKED_DEVICES / 4)

        oldest.forEach { entry ->
            devicesByPayloadHash.remove(entry.key)
            entry.value.getMacAddresses().forEach { mac ->
                devicesByMac.remove(mac)
            }
        }
    }

    /**
     * Clear all tracking data.
     * Thread-safe: Uses synchronized blocks for StateFlow updates.
     */
    fun clear() {
        devicesByPayloadHash.clear()
        devicesByMac.clear()
        synchronized(suspiciousDevicesLock) {
            _suspiciousDevices.value = emptyList()
        }
        synchronized(followingDevicesLock) {
            _followingDevices.value = emptyList()
        }
    }

    // ============================================================================
    // Inner Classes
    // ============================================================================

    /**
     * Tracked BLE device with sighting history
     */
    private class TrackedDevice(
        val primaryPayloadHash: String,
        var deviceName: String?,
        var manufacturerId: Int?,
        val serviceUuids: MutableSet<String>
    ) {
        /** Latest manufacturer data seen (needed to confirm payload-specific signatures). */
        @Volatile
        var manufacturerData: ByteArray? = null

        val firstSeen: Long = System.currentTimeMillis()
        var lastSeen: Long = firstSeen
        val sightings = mutableListOf<DeviceSighting>()
        private val macAddresses = mutableSetOf<String>()

        fun updateSighting(
            macAddress: String,
            rssi: Int,
            latitude: Double?,
            longitude: Double?,
            timestamp: Long
        ) {
            lastSeen = timestamp
            macAddresses.add(macAddress)

            sightings.add(DeviceSighting(
                macAddress = macAddress,
                rssi = rssi,
                latitude = latitude,
                longitude = longitude,
                timestamp = timestamp
            ))

            // Keep sighting history manageable
            if (sightings.size > 200) {
                sightings.removeAt(0)
            }
        }

        fun getMacAddresses(): Set<String> = macAddresses.toSet()

        fun getLatestMac(): String = sightings.lastOrNull()?.macAddress ?: ""

        fun getUniqueMacsInWindow(windowMs: Long): Int {
            val cutoff = System.currentTimeMillis() - windowMs
            return sightings
                .filter { it.timestamp > cutoff }
                .map { it.macAddress }
                .distinct()
                .size
        }

        /**
         * Number of MACs used one after another in the window. Address rotation is sequential:
         * once a device moves to a new address the old one does not come back. If an earlier
         * MAC reappears after a different one (A, B, A) these are separate devices seen
         * concurrently that share a payload, not one device rotating - report 1.
         */
        fun getSequentialMacsInWindow(windowMs: Long): Int {
            val cutoff = System.currentTimeMillis() - windowMs
            val superseded = mutableSetOf<String>()
            var current: String? = null
            for (sighting in sightings.toList().filter { it.timestamp > cutoff }.sortedBy { it.timestamp }) {
                val mac = sighting.macAddress
                if (mac == current) continue
                if (mac in superseded) return 1
                current?.let { superseded.add(it) }
                current = mac
            }
            return superseded.size + if (current != null) 1 else 0
        }

        fun estimateRotationInterval(): Long? {
            if (macAddresses.size < 2) return null

            // Find times when MAC address changed
            val changeTimestamps = mutableListOf<Long>()
            var lastMac: String? = null

            for (sighting in sightings.sortedBy { it.timestamp }) {
                if (lastMac != null && sighting.macAddress != lastMac) {
                    changeTimestamps.add(sighting.timestamp)
                }
                lastMac = sighting.macAddress
            }

            if (changeTimestamps.size < 2) return null

            // Calculate average interval between changes
            var totalInterval = 0L
            for (i in 1 until changeTimestamps.size) {
                totalInterval += changeTimestamps[i] - changeTimestamps[i - 1]
            }

            return totalInterval / (changeTimestamps.size - 1)
        }

        fun getUniqueLocations(thresholdMeters: Double): Int {
            val locationsWithCoords = sightings
                .filter { it.latitude != null && it.longitude != null }
                .map { LocationPoint(it.latitude!!, it.longitude!!, it.timestamp) }

            if (locationsWithCoords.isEmpty()) return 0

            val uniqueLocations = mutableListOf<LocationPoint>()
            for (loc in locationsWithCoords) {
                val isUnique = uniqueLocations.none { existing ->
                    haversineDistance(loc.latitude, loc.longitude, existing.latitude, existing.longitude) < thresholdMeters
                }
                if (isUnique) {
                    uniqueLocations.add(loc)
                }
            }

            return uniqueLocations.size
        }

        fun getLocationHistory(): List<LocationPoint> {
            return sightings
                .filter { it.latitude != null && it.longitude != null }
                .map { LocationPoint(it.latitude!!, it.longitude!!, it.timestamp) }
                // ~100 m buckets. Whole-degree buckets (~111 km) collapsed every history to one
                // point, which made the following score always 0.
                .distinctBy {
                    "${Math.round(it.latitude * 1000)}_${Math.round(it.longitude * 1000)}"
                }
        }

        fun getPayloadConsistency(): Float {
            // If we have multiple MACs but same payload hash, consistency is high
            if (macAddresses.size <= 1) return 0f
            // The fact that we're tracking by payload hash means we already detected consistency
            return 0.9f
        }

        private fun haversineDistance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val R = 6371000.0  // Earth radius in meters
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
                    kotlin.math.cos(Math.toRadians(lat1)) * kotlin.math.cos(Math.toRadians(lat2)) *
                    kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)
            val c = 2 * kotlin.math.atan2(kotlin.math.sqrt(a), kotlin.math.sqrt(1 - a))
            return R * c
        }
    }

    private data class DeviceSighting(
        val macAddress: String,
        val rssi: Int,
        val latitude: Double?,
        val longitude: Double?,
        val timestamp: Long
    )
}

// ============================================================================
// Result Data Classes
// ============================================================================

/**
 * Complete analysis result for a BLE device
 */
data class BleTrackingAnalysis(
    val payloadHash: String,
    val deviceName: String?,
    val addressCategory: BleAddressCategory,

    // Address rotation analysis
    val isRotatingAddress: Boolean,
    val uniqueAddressCount: Int,
    val rotationIntervalMs: Long?,

    // Following analysis
    val isFollowing: Boolean,
    val uniqueLocationsCount: Int,
    val followingScore: Float,

    // Correlation analysis
    val payloadConsistencyScore: Float,

    // Signature matching
    val matchedSignatures: List<BleTrackerSignature>,

    // Threat assessment
    val threatLevel: com.flockyou.data.model.ThreatLevel,
    val threatIndicators: List<String>,

    // Timing
    val firstSeen: Long,
    val lastSeen: Long,
    val totalSightings: Int
)

/**
 * Suspicious device summary for UI
 */
data class SuspiciousDevice(
    val id: String,
    val deviceName: String?,
    val macAddresses: List<String>,
    val manufacturerId: Int?,
    val serviceUuids: List<String>,
    val threatLevel: com.flockyou.data.model.ThreatLevel,
    val indicators: List<String>,
    val firstSeen: Long,
    val lastSeen: Long,
    val sightingCount: Int
)

/**
 * Device that appears to be following the user
 */
data class FollowingDevice(
    val id: String,
    val deviceName: String?,
    val currentMac: String,
    val locationCount: Int,
    val followingScore: Float,
    val firstSeen: Long,
    val lastSeen: Long,
    val locations: List<LocationPoint>
)
