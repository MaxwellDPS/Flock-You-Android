package com.flockyou.detection

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.handler.DetectionHandler
import com.flockyou.detection.handler.DeviceTypeProfile
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Central registry that coordinates all detection handlers.
 *
 * This registry maintains mappings from protocols and device types to their
 * respective handlers, enabling efficient lookup and routing of detection tasks.
 *
 * Features:
 * - Protocol-based handler lookup
 * - Device type-based handler lookup
 * - Runtime handler registration for extensibility
 * - Device type profile retrieval
 *
 * Usage:
 * ```
 * // Get handler for a specific protocol
 * val bleHandler = registry.getHandler(DetectionProtocol.BLUETOOTH_LE)
 *
 * // Get handler that can detect a device type
 * val airtagHandler = registry.getHandlerForDeviceType(DeviceType.AIRTAG)
 *
 * // Get profile information for a device type
 * val profile = registry.getProfile(DeviceType.STINGRAY_IMSI)
 * ```
 */
@Singleton
class DetectionRegistry @Inject constructor(
    handlers: Set<@JvmSuppressWildcards DetectionHandler<*>>
) {
    companion object {
        private const val TAG = "DetectionRegistry"
    }

    /**
     * Map of protocol to handler.
     * Each protocol should have at most one primary handler.
     * Thread-safe: Uses ConcurrentHashMap for safe multi-threaded access.
     */
    private val handlersByProtocol: ConcurrentHashMap<DetectionProtocol, DetectionHandler<*>> = ConcurrentHashMap()

    /**
     * Map of device type to handler.
     * Multiple device types may map to the same handler.
     * Thread-safe: Uses ConcurrentHashMap for safe multi-threaded access.
     */
    private val handlersByDeviceType: ConcurrentHashMap<DeviceType, DetectionHandler<*>> = ConcurrentHashMap()

    /**
     * Set of all registered handlers (both injected and runtime-registered).
     * Thread-safe: Uses ConcurrentHashMap.newKeySet() for safe multi-threaded access.
     */
    private val allHandlers: MutableSet<DetectionHandler<*>> = ConcurrentHashMap.newKeySet()

    /**
     * Custom handlers registered at runtime.
     * Thread-safe: Uses ConcurrentHashMap.newKeySet() for safe multi-threaded access.
     */
    private val customHandlers: MutableSet<DetectionHandler<*>> = ConcurrentHashMap.newKeySet()

    init {
        // Build indexes from injected handlers
        handlers.forEach { handler ->
            registerHandlerInternal(handler, isCustom = false)
        }

        Log.i(TAG, "DetectionRegistry initialized with ${allHandlers.size} handlers")
        Log.d(TAG, "Protocols: ${handlersByProtocol.keys.map { it.name }}")
        Log.d(TAG, "Device types: ${handlersByDeviceType.size} mappings")
    }

    /**
     * Get the handler for a specific detection protocol.
     *
     * @param protocol The protocol to get a handler for
     * @return The handler for this protocol, or null if none registered
     */
    fun getHandler(protocol: DetectionProtocol): DetectionHandler<*>? {
        return handlersByProtocol[protocol]
    }

    /**
     * Get a handler that can detect the given device type.
     *
     * @param deviceType The device type to find a handler for
     * @return A handler capable of detecting this device type, or null if none found
     */
    fun getHandlerForDeviceType(deviceType: DeviceType): DetectionHandler<*>? {
        return handlersByDeviceType[deviceType]
    }

    /**
     * Get all registered handlers.
     *
     * @return List of all handlers (both injected and custom)
     */
    fun getAllHandlers(): List<DetectionHandler<*>> {
        return allHandlers.toList()
    }

    /**
     * Get the device type profile for a specific device type.
     *
     * The profile contains metadata about the device type including
     * which handler is responsible for detecting it.
     *
     * @param deviceType The device type to get a profile for
     * @return The profile, or null if no handler supports this device type
     */
    fun getProfile(deviceType: DeviceType): DeviceTypeProfile? {
        val handler = handlersByDeviceType[deviceType] ?: return null
        return handler.getProfile(deviceType)
    }

    /**
     * Register a custom handler at runtime.
     *
     * This allows for extensibility where users or plugins can add
     * new detection capabilities without modifying the core app.
     *
     * @param handler The handler to register
     */
    fun registerCustomHandler(handler: DetectionHandler<*>) {
        registerHandlerInternal(handler, isCustom = true)
        customHandlers.add(handler)
        Log.i(TAG, "Registered custom handler: ${handler.displayName} for protocol ${handler.protocol}")
    }

    /**
     * Unregister a handler by its protocol.
     *
     * This removes the handler from all indexes. Primarily intended
     * for removing custom handlers.
     * Thread-safe: Uses atomic operations on ConcurrentHashMap.
     *
     * @param protocol The protocol of the handler to unregister
     */
    fun unregisterHandler(protocol: DetectionProtocol) {
        val handler = handlersByProtocol.remove(protocol)
        if (handler != null) {
            // Remove from device type mappings using thread-safe iteration
            // ConcurrentHashMap's forEach is weakly consistent and safe for concurrent modification
            handlersByDeviceType.forEach { (deviceType, mappedHandler) ->
                if (mappedHandler == handler) {
                    handlersByDeviceType.remove(deviceType, handler)
                }
            }

            // Remove from handler sets (thread-safe sets)
            allHandlers.remove(handler)
            customHandlers.remove(handler)

            Log.i(TAG, "Unregistered handler for protocol: $protocol (${handler.displayName})")
        } else {
            Log.w(TAG, "No handler found to unregister for protocol: $protocol")
        }
    }

    /**
     * Get all custom (runtime-registered) handlers.
     *
     * @return List of custom handlers
     */
    fun getCustomHandlers(): List<DetectionHandler<*>> {
        return customHandlers.toList()
    }

    /**
     * Check if a handler exists for the given protocol.
     *
     * @param protocol The protocol to check
     * @return true if a handler is registered for this protocol
     */
    fun hasHandler(protocol: DetectionProtocol): Boolean {
        return handlersByProtocol.containsKey(protocol)
    }

    /**
     * Check if any handler can detect the given device type.
     *
     * @param deviceType The device type to check
     * @return true if a handler can detect this device type
     */
    fun canDetect(deviceType: DeviceType): Boolean {
        return handlersByDeviceType.containsKey(deviceType)
    }

    /**
     * Get all device types that can be detected.
     *
     * @return Set of all detectable device types
     */
    fun getDetectableDeviceTypes(): Set<DeviceType> {
        return handlersByDeviceType.keys.toSet()
    }

    /**
     * Get all supported protocols.
     *
     * @return Set of protocols that have registered handlers
     */
    fun getSupportedProtocols(): Set<DetectionProtocol> {
        return handlersByProtocol.keys.toSet()
    }

    /**
     * Get handlers grouped by protocol.
     *
     * @return Map of protocol to handler
     */
    fun getHandlersByProtocol(): Map<DetectionProtocol, DetectionHandler<*>> {
        return handlersByProtocol.toMap()
    }

    /**
     * Start monitoring on all handlers.
     */
    fun startAllHandlers() {
        allHandlers.forEach { handler ->
            try {
                handler.startMonitoring()
                Log.d(TAG, "Started handler: ${handler.displayName}")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start handler ${handler.displayName}", e)
            }
        }
    }

    /**
     * Stop monitoring on all handlers.
     */
    fun stopAllHandlers() {
        allHandlers.forEach { handler ->
            try {
                handler.stopMonitoring()
                Log.d(TAG, "Stopped handler: ${handler.displayName}")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to stop handler ${handler.displayName}", e)
            }
        }
    }

    /**
     * Update location on all handlers.
     */
    fun updateLocationOnAllHandlers(latitude: Double, longitude: Double) {
        allHandlers.forEach { handler ->
            try {
                handler.updateLocation(latitude, longitude)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to update location on handler ${handler.displayName}", e)
            }
        }
    }

    /**
     * Destroy all handlers and clean up resources.
     * Thread-safe: Creates a snapshot of handlers before iteration to avoid
     * concurrent modification issues during destruction.
     */
    fun destroyAllHandlers() {
        // Take a snapshot to avoid concurrent modification during iteration
        val handlersSnapshot = allHandlers.toList()
        handlersSnapshot.forEach { handler ->
            try {
                handler.destroy()
                Log.d(TAG, "Destroyed handler: ${handler.displayName}")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to destroy handler ${handler.displayName}", e)
            }
        }
        allHandlers.clear()
        customHandlers.clear()
        handlersByProtocol.clear()
        handlersByDeviceType.clear()
    }

    /**
     * Internal method to register a handler and build indexes.
     */
    private fun registerHandlerInternal(handler: DetectionHandler<*>, isCustom: Boolean) {
        // Add to all handlers
        allHandlers.add(handler)

        // Map by protocol
        val existingProtocolHandler = handlersByProtocol[handler.protocol]
        if (existingProtocolHandler != null && !isCustom) {
            Log.w(TAG, "Protocol ${handler.protocol} already has handler ${existingProtocolHandler.displayName}, " +
                    "replacing with ${handler.displayName}")
        }
        handlersByProtocol[handler.protocol] = handler

        // A replaced handler must leave every index, otherwise it lingers in allHandlers /
        // customHandlers (so it is still returned and still runs) and keeps stale device
        // type mappings that unregisterHandler() can no longer reach.
        if (existingProtocolHandler != null && existingProtocolHandler !== handler) {
            allHandlers.remove(existingProtocolHandler)
            customHandlers.remove(existingProtocolHandler)
            handlersByDeviceType.forEach { (deviceType, mappedHandler) ->
                if (mappedHandler === existingProtocolHandler) {
                    handlersByDeviceType.remove(deviceType, existingProtocolHandler)
                }
            }
        }

        // Map by device types
        handler.supportedDeviceTypes.forEach { deviceType ->
            val existingDeviceHandler = handlersByDeviceType[deviceType]
            if (existingDeviceHandler != null && existingDeviceHandler != handler) {
                Log.d(TAG, "Device type $deviceType already mapped to ${existingDeviceHandler.displayName}, " +
                        "adding ${handler.displayName} as alternative")
            }
            handlersByDeviceType[deviceType] = handler
        }

        Log.d(TAG, "Registered handler: ${handler.displayName} " +
                "(protocol=${handler.protocol}, deviceTypes=${handler.supportedDeviceTypes.size}, custom=$isCustom)")
    }

    /**
     * Get threat statistics for a collection of detections.
     * Useful for dashboard displays and summary views.
     */
    fun getThreatStatistics(detections: List<Detection>): ThreatStatistics {
        val criticalCount = detections.count { it.threatLevel == ThreatLevel.CRITICAL }
        val highCount = detections.count { it.threatLevel == ThreatLevel.HIGH }
        val mediumCount = detections.count { it.threatLevel == ThreatLevel.MEDIUM }
        val lowCount = detections.count { it.threatLevel == ThreatLevel.LOW }
        val infoCount = detections.count { it.threatLevel == ThreatLevel.INFO }

        val averageScore = if (detections.isEmpty()) 0.0 else {
            detections.map { it.threatScore }.average()
        }

        val maxScore = detections.maxOfOrNull { it.threatScore } ?: 0

        // Count unique device types
        val uniqueDeviceTypes = detections.map { it.deviceType }.toSet().size

        // Count unique protocols
        val uniqueProtocols = detections.map { it.protocol }.toSet().size

        return ThreatStatistics(
            totalCount = detections.size,
            criticalCount = criticalCount,
            highCount = highCount,
            mediumCount = mediumCount,
            lowCount = lowCount,
            infoCount = infoCount,
            averageScore = averageScore,
            maxScore = maxScore,
            uniqueDeviceTypes = uniqueDeviceTypes,
            uniqueProtocols = uniqueProtocols
        )
    }
}

/**
 * Statistics about a collection of detections.
 */
data class ThreatStatistics(
    val totalCount: Int,
    val criticalCount: Int,
    val highCount: Int,
    val mediumCount: Int,
    val lowCount: Int,
    val infoCount: Int,
    val averageScore: Double,
    val maxScore: Int,
    val uniqueDeviceTypes: Int,
    val uniqueProtocols: Int
) {
    /**
     * Count of significant threats (MEDIUM or higher).
     */
    val significantThreatCount: Int
        get() = criticalCount + highCount + mediumCount

    /**
     * Percentage of significant threats.
     */
    val significantThreatPercentage: Double
        get() = if (totalCount == 0) 0.0 else {
            (significantThreatCount.toDouble() / totalCount) * 100
        }
}
