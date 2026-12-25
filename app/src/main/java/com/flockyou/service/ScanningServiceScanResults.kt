package com.flockyou.service

import android.annotation.SuppressLint
import android.app.*
import android.bluetooth.*
import android.bluetooth.le.ScanResult
import android.content.*
import android.os.*
import android.util.Log
import com.flockyou.BuildConfig
import com.flockyou.data.model.*
import com.flockyou.service.ScanningService.Companion.BLE_HEALTH_UPDATE_THROTTLE_MS
import com.flockyou.service.ScanningService.Companion.currentSettings
import com.flockyou.service.ScanningService.Companion.scanStats
import com.flockyou.service.ScanningService.Companion.seenBleDevices
import com.flockyou.service.ScanningService.Companion.seenWifiNetworks
import com.flockyou.service.ScanningService.Companion.trackPacket
import com.google.android.gms.location.*
import com.google.gson.Gson
import java.util.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update

/**
 * BLE and WiFi scan-result processing of [ScanningService], extracted for file-size management:
 * seen-device tracking and cleanup, per-result BLE processing, learned-signature checks and
 * WiFi scan-result processing.
 */

private const val TAG = "ScanningService"

internal fun ScanningService.cleanupSeenDevices(timeout: Long) {
    val cutoff = System.currentTimeMillis() - timeout
    val bleCountBefore = seenBleDevices.value.size
    val wifiCountBefore = seenWifiNetworks.value.size
    synchronized(ScanningServiceState) {
        seenBleDevices.value = seenBleDevices.value.filter { it.lastSeen > cutoff }
        seenWifiNetworks.value = seenWifiNetworks.value.filter { it.lastSeen > cutoff }
    }
    // Broadcast if devices were removed
    if (seenBleDevices.value.size != bleCountBefore) {
        broadcastSeenBleDevices()
    }
    if (seenWifiNetworks.value.size != wifiCountBefore) {
        broadcastSeenWifiNetworks()
    }
}

internal fun ScanningService.trackSeenBleDevice(
    macAddress: String,
    deviceName: String?,
    rssi: Int,
    serviceUuids: List<java.util.UUID>,
    manufacturerData: Map<Int, String> = emptyMap(),
    advertisingRate: Float = 0f,
    txPowerLevel: Int? = null,
    isConnectable: Boolean? = null,
    addressType: String? = null,
    source: String = SEEN_BY_PHONE,
    serviceData16: Map<Int, String> = emptyMap(),
    advertiseFlags: Int? = null
) {
    // Synchronize to prevent race conditions when multiple scan results arrive concurrently
    synchronized(ScanningServiceState) {
        val currentList = seenBleDevices.value.toMutableList()
        val existingIndex = currentList.indexOfFirst { it.id == macAddress }

        if (existingIndex >= 0) {
            // Update existing
            val existing = currentList[existingIndex]
            currentList[existingIndex] = existing.copy(
                name = deviceName ?: existing.name,
                rssi = rssi,
                lastSeen = System.currentTimeMillis(),
                seenCount = existing.seenCount + 1,
                manufacturerData = if (manufacturerData.isNotEmpty()) manufacturerData else existing.manufacturerData,
                advertisingRate = advertisingRate,
                txPowerLevel = txPowerLevel ?: existing.txPowerLevel,
                isConnectable = isConnectable ?: existing.isConnectable,
                addressType = addressType ?: existing.addressType,
                seenBy = seenByWith(existing.seenBy, source),
                serviceData16 = serviceData16.ifEmpty { existing.serviceData16 },
                advertiseFlags = advertiseFlags ?: existing.advertiseFlags
            )
        } else {
            // Add new
            val manufacturer = try {
                // Try to identify manufacturer from MAC OUI
                val oui = macAddress.take(8).uppercase()
                DetectionPatterns.getManufacturerFromOui(oui)
            } catch (e: Exception) { null }

            currentList.add(0, SeenDevice(
                id = macAddress,
                name = deviceName,
                type = "BLE",
                rssi = rssi,
                manufacturer = manufacturer,
                serviceUuids = serviceUuids.map { it.toString() },
                manufacturerData = manufacturerData,
                advertisingRate = advertisingRate,
                txPowerLevel = txPowerLevel,
                isConnectable = isConnectable,
                addressType = addressType,
                seenBy = listOf(source),
                serviceData16 = serviceData16.ifEmpty { null },
                advertiseFlags = advertiseFlags
            ))

            // Limit list size
            if (currentList.size > 100) {
                currentList.removeAt(currentList.lastIndex)
            }
        }

        seenBleDevices.value = currentList
    }

    // Broadcast outside the lock and at most once a second: serializing the whole list and
    // doing a Binder call per advertisement while holding the lock stalled every other
    // scan-result thread. The periodic IPC refresh delivers the trailing update.
    val now = System.currentTimeMillis()
    val last = lastSeenBleBroadcastMs.get()
    if (now - last >= 1000L && lastSeenBleBroadcastMs.compareAndSet(last, now)) {
        broadcastSeenBleDevices()
    }
}

/**
 * Record a seen (unmatched) WiFi network. Does not broadcast: the caller broadcasts once
 * after processing the whole scan result batch.
 */
internal fun ScanningService.trackSeenWifiNetwork(
    bssid: String,
    ssid: String,
    rssi: Int,
    frequencyMhz: Int? = null,
    capabilities: String? = null,
    channelWidth: Int? = null,
    source: String = SEEN_BY_PHONE
) = synchronized(ScanningServiceState) {
    // Same lock as trackSeenBleDevice/cleanupSeenDevices - this read-modify-write was unguarded
    val currentList = seenWifiNetworks.value.toMutableList()
    val existingIndex = currentList.indexOfFirst { it.id == bssid }

    if (existingIndex >= 0) {
        val existing = currentList[existingIndex]
        currentList[existingIndex] = existing.copy(
            name = ssid,
            rssi = rssi,
            lastSeen = System.currentTimeMillis(),
            seenCount = existing.seenCount + 1,
            frequencyMhz = frequencyMhz ?: existing.frequencyMhz,
            capabilities = capabilities ?: existing.capabilities,
            channelWidth = channelWidth ?: existing.channelWidth,
            seenBy = seenByWith(existing.seenBy, source)
        )
    } else {
        val manufacturer = try {
            val oui = bssid.take(8).uppercase()
            DetectionPatterns.getManufacturerFromOui(oui)
        } catch (e: Exception) { null }

        currentList.add(0, SeenDevice(
            id = bssid,
            name = ssid,
            type = "WiFi",
            rssi = rssi,
            manufacturer = manufacturer,
            frequencyMhz = frequencyMhz,
            capabilities = capabilities,
            channelWidth = channelWidth,
            seenBy = listOf(source)
        ))

        if (currentList.size > 100) {
            currentList.removeAt(currentList.lastIndex)
        }
    }

    seenWifiNetworks.value = currentList
}

@SuppressLint("MissingPermission")
internal suspend fun ScanningService.processBleScanResult(result: ScanResult) {
    // BLE switched off: drop results at once (the radio scan ends with the current cycle)
    if (!ScanningServiceState.currentSettings.value.enableBle) return
    val device = result.device
    val macAddress = device.address ?: return
    // The name in this advertisement; the stack's cached name only when it carries none
    val deviceName = com.flockyou.detection.handler.BleDetectionHandler.advertisedName(
        result.scanRecord?.deviceName, device.name
    )
    val rssi = result.rssi
    val serviceUuids = result.scanRecord?.serviceUuids?.map { it.uuid } ?: emptyList()

    // Extract manufacturer data for detection handlers
    val manufacturerData = mutableMapOf<Int, String>()
    result.scanRecord?.manufacturerSpecificData?.let { data ->
        for (i in 0 until data.size()) {
            val key = data.keyAt(i)
            val value = data.valueAt(i)
            manufacturerData[key] = value.joinToString("") { "%02X".format(it) }
        }
    }

    // Scan capture (capture/ServiceCaptureController): record the raw advertisement when the
    // user is recording. Live input is ignored while a capture is being replayed.
    com.flockyou.capture.CaptureTaps.recorder?.let { recorder ->
        captureBleAdvertisement(recorder, result, macAddress, deviceName, serviceUuids, manufacturerData)
    }
    if (com.flockyou.capture.CaptureTaps.replayActive) return
    // What the phone itself heard is left to the phone (EspSourceArbiter)
    com.flockyou.scanner.esp.EspSourceArbiter.phoneBle.mark(macAddress, System.currentTimeMillis())

    // Track packet rate for Signal trigger spike detection.
    // This is the ONLY trackPacket() call per advertisement: the rate is handed to
    // processBleWithHandler() below. Calling it twice doubled every advertising rate.
    val advertisingRate = trackPacket(macAddress)

    // Update scan stats (atomic - results arrive concurrently)
    scanStats.update {
        it.copy(
            bleDevicesSeen = it.bleDevicesSeen + 1,
            lastBleSuccessTime = System.currentTimeMillis()
        )
    }
    // Throttle: one Gson + Binder round per advertisement floods the UI process
    val statsNow = System.currentTimeMillis()
    val lastStats = lastScanStatsBroadcastMs.get()
    if (statsNow - lastStats >= 1000L && lastScanStatsBroadcastMs.compareAndSet(lastStats, statsNow)) {
        broadcastScanStats()
    }

    // Report successful scan for health monitoring (throttled to avoid excessive updates)
    val now = System.currentTimeMillis()
    if (now - lastBleHealthUpdateTime >= BLE_HEALTH_UPDATE_THROTTLE_MS) {
        lastBleHealthUpdateTime = now
        detectorCallbackImpl.onScanSuccess(DetectorHealthStatus.DETECTOR_BLE)
    }

    // Drone Remote ID (ASTM F3411) service data: RemoteIdScanHooks.kt
    if (processRemoteIdBle(result)) return

    // ==================== Handler-Based Detection ====================
    val handlerResult = processBleWithHandler(result, advertisingRate)
    if (handlerResult != null) {
        // Handler found a detection - process it
        handleDetection(
            handlerResult.detection,
            handlerResult.readings?.let { com.flockyou.ai.EnrichedDetectorData.Ble(it) }
        )
        return
    }

    // ==================== No Detection - Fallback Logic ====================
    // Track as seen device if enabled
    if (currentSettings.value.trackSeenDevices) {
        trackSeenBleDevice(
            macAddress, deviceName, rssi, serviceUuids, manufacturerData, advertisingRate,
            txPowerLevel = bleTxPowerOrNull(result.scanRecord?.txPowerLevel) ?: bleTxPowerOrNull(result.txPower),
            isConnectable = result.isConnectable, // API 26+, minSdk is 26
            addressType = bleAddressTypeFor(device, macAddress),
            serviceData16 = com.flockyou.detection.handler.BleDetectionHandler.serviceData16Hex(result.scanRecord),
            advertiseFlags = result.scanRecord?.advertiseFlags?.takeIf { it >= 0 }
        )
    }

    // User custom rules (Detection rules screen): ServiceRuleHooks.kt
    if (checkUserRulesBle(macAddress, deviceName, rssi, serviceUuids, manufacturerData.keys)) return

    // ==================== Learned Signature Detection ====================
    // Match whenever signatures exist; "learning mode" governs capturing, not matching.
    if (learnedSignatureHandler.hasSignatures()) {
        checkLearnedSignaturesViaHandler(macAddress, deviceName, rssi, serviceUuids, manufacturerData)
    }
}

/**
 * BluetoothDevice.getAddressType() (API 35, public API). compileSdk is 34, so it is looked up
 * reflectively, once; null below API 35 or when the lookup fails.
 */
private val getAddressTypeMethod: java.lang.reflect.Method? by lazy {
    if (Build.VERSION.SDK_INT < 35) null
    else runCatching { BluetoothDevice::class.java.getMethod("getAddressType") }.getOrNull()
}

/**
 * Address type of a BLE device: from the API 35+ address type when available, otherwise from
 * the address bits ([bleAddressTypeOf]; a public address cannot be told apart there).
 */
private fun bleAddressTypeFor(device: BluetoothDevice, macAddress: String): String {
    val apiType = getAddressTypeMethod?.let { method ->
        runCatching { method.invoke(device) as? Int }.getOrNull()
    }
    return apiType?.let { bleAddressTypeFromApi(it, macAddress) } ?: bleAddressTypeOf(macAddress)
}

/**
 * Check a BLE device against learned signatures using LearnedSignatureHandler.
 */
internal suspend fun ScanningService.checkLearnedSignaturesViaHandler(
    macAddress: String,
    deviceName: String?,
    rssi: Int,
    serviceUuids: List<java.util.UUID>,
    manufacturerData: Map<Int, String>
) {
    val context = com.flockyou.detection.handler.LearnedSignatureContext.Ble(
        macAddress = macAddress,
        deviceName = deviceName,
        rssi = rssi,
        serviceUuids = serviceUuids,
        manufacturerIds = manufacturerData.keys.toList()
    )

    val detection = learnedSignatureHandler.processBleDevice(context)
    if (detection != null) {
        handleDetection(detection)
    }
}

@SuppressLint("MissingPermission")
internal suspend fun ScanningService.processWifiScanResults() {
    if (!hasLocationPermissions()) return
    // WiFi switched off: ignore a scan that was already in flight
    if (!ScanningServiceState.currentSettings.value.enableWifi) return

    val results = wifiManager.scanResults
    // What the phone itself heard is left to the phone (EspSourceArbiter)
    val now = System.currentTimeMillis()
    for (result in results) result.BSSID?.let { com.flockyou.scanner.esp.EspSourceArbiter.phoneWifi.mark(it, now) }
    processWifiResults(results)
}

/**
 * One batch of access points through every WiFi consumer. Platform scans arrive from
 * [processWifiScanResults]; monitor-mode capture (WifiMonitorSubsystem.kt) calls this directly.
 */
@SuppressLint("MissingPermission")
internal suspend fun ScanningService.processWifiResults(
    results: List<android.net.wifi.ScanResult>,
    // Set for a monitor-mode batch, which is only a part of a scan (RfScanContinuity.kt)
    monitorPlan: MonitorPlan? = null
) {
    Log.d(TAG, "Processing ${results.size} WiFi scan results")
    // Scan capture: record the scan when recording; ignore live scans during a replay
    com.flockyou.capture.CaptureTaps.recorder?.let { recorder -> captureWifiScan(recorder, results) }
    if (com.flockyou.capture.CaptureTaps.replayActive) return
    // Where each access point was last heard, for the presence check (memory only)
    for (result in results) WifiChannelMemory.note(result.BSSID, result.frequency)

    // Update scan stats. successfulWifiScans / lastWifiSuccessTime are counted once, in
    // WifiScanController.onScanSucceeded(); atomic update (several threads write scanStats).
    scanStats.update { it.copy(wifiNetworksSeen = it.wifiNetworksSeen + results.size) }
    broadcastScanStats()

    // Feed results to monitors via handler
    processWifiWithHandler(results, monitorPlan)

    // Drone Remote ID vendor element in beacons (API 30+): RemoteIdScanHooks.kt
    processRemoteIdWifi(results)

    // Update location on the handler before processing
    currentLocation?.let { location ->
        wifiDetectionHandler.updateLocation(location.latitude, location.longitude)
    }

    // Process all scan results through WifiDetectionHandler
    serviceScope.launch {
        try {
            val detections = wifiDetectionHandler.processData(results)

            // Store enriched WiFi SSID/MAC match data for LLM analysis
            val enrichedResults = wifiDetectionHandler.lastEnrichedResults
            for ((detectionId, enrichedData) in enrichedResults) {
                enrichedDataCache.putWifiSsidMatch(detectionId, enrichedData)
                Log.d(TAG, "Stored WiFi SSID match heuristics for detection $detectionId (method: ${enrichedData.detectionMethodName})")
            }

            // Handle each detection
            for (detection in detections) {
                handleDetection(detection)
            }
            // User custom rules on networks no built-in signature matched (ServiceRuleHooks.kt)
            checkUserRulesWifi(results, detections.mapNotNull { it.macAddress }.toSet())

            // Track unmatched networks if enabled
            if (currentSettings.value.trackSeenDevices) {
                val matchedBssids = detections.mapNotNull { it.macAddress }.toSet()

                for (result in results) {
                    val bssid = result.BSSID ?: continue
                    if (bssid !in matchedBssids) {
                        val ssid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            result.wifiSsid?.toString()?.removeSurrounding("\"") ?: ""
                        } else {
                            @Suppress("DEPRECATION")
                            result.SSID ?: ""
                        }
                        if (ssid.isNotEmpty()) {
                            trackSeenWifiNetwork(
                                bssid, ssid, result.level,
                                frequencyMhz = result.frequency.takeIf { it > 0 },
                                capabilities = result.capabilities?.takeIf { it.isNotEmpty() },
                                channelWidth = wifiChannelWidthMhz(result.channelWidth)
                            )
                        }
                    }
                }
                // One broadcast per scan batch instead of one per network
                broadcastSeenWifiNetworks()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error processing WiFi scan results with handler", e)
        }
    }
}

/**
 * Format raw BLE data from ScanRecord for display in advanced mode.
 */
internal fun ScanningService.formatRawBleData(
    scanRecord: android.bluetooth.le.ScanRecord?,
    manufacturerData: Map<Int, String>
): String? {
    if (scanRecord == null && manufacturerData.isEmpty()) return null

    val hexParts = mutableListOf<String>()

    manufacturerData.forEach { (id, data) ->
        hexParts.add("%04X".format(id) + data)
    }

    scanRecord?.serviceData?.forEach { (uuid, data) ->
        val uuidShort = uuid.uuid.toString().substring(4, 8).uppercase()
        val dataHex = data.joinToString("") { "%02X".format(it) }
        hexParts.add("SD:$uuidShort:$dataHex")
    }

    if (hexParts.isEmpty()) {
        scanRecord?.bytes?.let { bytes ->
            return bytes.joinToString("") { "%02X".format(it) }
        }
    }

    return if (hexParts.isNotEmpty()) hexParts.joinToString("|") else null
}

/**
 * Format raw BLE data from pre-extracted manufacturer data map.
 */
internal fun ScanningService.formatRawBleDataFromMap(manufacturerData: Map<Int, String>): String? {
    if (manufacturerData.isEmpty()) return null

    return manufacturerData.entries.joinToString("|") { (id, data) ->
        "%04X".format(id) + data
    }
}
