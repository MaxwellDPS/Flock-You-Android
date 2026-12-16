package com.flockyou.service

import android.annotation.SuppressLint
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import com.flockyou.data.BlePattern
import com.flockyou.data.WifiPattern
import com.flockyou.detection.remoteid.DroneFlightPattern
import com.flockyou.detection.remoteid.RemoteIdDetectionFactory
import com.flockyou.detection.remoteid.RemoteIdFrame
import com.flockyou.detection.remoteid.RemoteIdParser
import com.flockyou.detection.remoteid.RemoteIdTransport
import com.flockyou.scanner.remoteid.RemoteIdNanScanner
import kotlinx.coroutines.launch

/**
 * Drone Remote ID (ASTM F3411) reception for [ScanningService], extracted for file size.
 *
 * Transports and what Android lets a normal app receive:
 *  - Bluetooth 4 legacy and Bluetooth 5 extended / long-range advertising: service data of
 *    UUID 0xFFFA from the service's own BLE scan ([processRemoteIdBle]). Extended and coded
 *    PHY advertisements are only delivered to a non-legacy scan ([configureRemoteIdBleScan]).
 *  - WiFi beacon: the ASD-STAN vendor element, read from `ScanResult.getInformationElements()`
 *    (Android 11 / API 30+; older releases do not expose beacon elements to apps).
 *  - WiFi Aware (NAN): passive subscribe, opt-in ([RemoteIdNanScanner]).
 *
 * Scan limits: sideload builds get BLE in duty cycles and WiFi results about every 30 s
 * (4 scans / 2 min); system and OEM builds scan continuously and every 10 s. Drones repeat
 * their messages every 1-3 s, so either way a drone in range is picked up, only the position
 * refresh rate differs. [com.flockyou.detection.remoteid.RemoteIdTracker] keeps a drone's
 * record across those gaps and merges the transports into one detection.
 */

private const val TAG = "RemoteIdScanHooks"

/** 16-bit UUID 0xFFFA "ASTM Remote ID" (Bluetooth SIG assigned numbers, SDO UUIDs). */
private val REMOTE_ID_SERVICE_UUID: ParcelUuid = ParcelUuid.fromString(RemoteIdParser.BLE_SERVICE_UUID)

/** Beacon results older than this are a cached scan, not a fresh reception. */
private const val MAX_WIFI_RESULT_AGE_MS = 60_000L

/**
 * Ask for extended advertisements on all supported PHYs so Bluetooth 5 long-range Remote ID
 * is received. Legacy advertisements are still reported by a non-legacy scan. Left as a
 * legacy scan when the toggle is off or the controller supports neither feature.
 */
internal fun ScanningService.configureRemoteIdBleScan(builder: ScanSettings.Builder) {
    if (BlePattern.DRONE_REMOTE_ID !in currentDetectionSettings.enabledBlePatterns) return
    try {
        val adapter = bluetoothAdapter ?: return
        if (adapter.isLeExtendedAdvertisingSupported || adapter.isLeCodedPhySupported) {
            builder.setLegacy(false)
            builder.setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
        }
    } catch (e: Exception) {
        Log.w(TAG, "Extended advertising scan not available: ${e.message}")
    }
}

/**
 * @return true when the advertisement was a Remote ID broadcast and has been handled
 */
@SuppressLint("MissingPermission")
internal suspend fun ScanningService.processRemoteIdBle(result: ScanResult): Boolean {
    val serviceData = result.scanRecord?.getServiceData(REMOTE_ID_SERVICE_UUID) ?: return false
    return processRemoteIdBleServiceData(serviceData, result.device?.address, result.rssi, result.isLegacy)
}

/**
 * The byte-level half of Bluetooth Remote ID reception, shared by the platform scan above and
 * by sources that deliver raw advertisements (`processRemoteIdBleAdvertisement` in
 * WifiRawFrameDetections.kt).
 *
 * @param serviceData service data of UUID 0xFFFA, the bytes after the UUID
 * @return true when it was a Remote ID broadcast and has been handled
 */
internal suspend fun ScanningService.processRemoteIdBleServiceData(
    serviceData: ByteArray,
    address: String?,
    rssi: Int?,
    isLegacy: Boolean
): Boolean {
    if (BlePattern.DRONE_REMOTE_ID !in currentDetectionSettings.enabledBlePatterns) return false
    val frame = RemoteIdParser.parseBleServiceData(serviceData) ?: return false
    if (address == null) return false
    val transport = if (isLegacy) RemoteIdTransport.BLUETOOTH_LEGACY else RemoteIdTransport.BLUETOOTH_EXTENDED
    handleRemoteIdFrame(transport, address, rssi, frame, ssid = null)
    return true
}

/** Look for the Remote ID vendor element in the beacons of a WiFi scan (API 30+). */
internal suspend fun ScanningService.processRemoteIdWifi(results: List<android.net.wifi.ScanResult>) {
    val settings = currentDetectionSettings
    // Also the periodic recovery point of the opt-in NAN receiver (WiFi Aware comes and goes)
    updateRemoteIdNanScanner(settings)
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
    if (WifiPattern.DRONE_REMOTE_ID !in settings.enabledWifiPatterns) return

    val nowMicros = SystemClock.elapsedRealtime() * 1000L
    var withoutElements = 0
    var failures = 0
    var firstFailure: Exception? = null
    for (result in results) {
        try {
            if (nowMicros - result.timestamp > MAX_WIFI_RESULT_AGE_MS * 1000L) continue
            val bssid = result.BSSID ?: continue
            val elements = beaconElementsOrNull(result)
            if (elements == null) {
                withoutElements++
                continue
            }
            for (element in elements) {
                if (element.id != RemoteIdParser.WIFI_VENDOR_ELEMENT_ID) continue
                val body = elementBodyOrNull(element) ?: continue
                val frame = RemoteIdParser.parseWifiVendorElement(body) ?: continue
                val ssid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    result.wifiSsid?.toString()?.removeSurrounding("\"")
                } else {
                    @Suppress("DEPRECATION")
                    result.SSID
                }
                handleRemoteIdFrame(RemoteIdTransport.WIFI_BEACON, bssid, result.level, frame, ssid)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            failures++
            if (firstFailure == null) firstFailure = e
        }
    }
    reportBeaconElementProblems(results.size, withoutElements, failures, firstFailure)
}

/**
 * The beacon elements of a scan result, or null when the platform delivered none.
 *
 * `ScanResult.getInformationElements()` wraps its backing array without a null check, so a
 * result whose array was never filled throws NullPointerException instead of returning an
 * empty list. Seen on a Pixel 9 Pro XL OEM build for every result of every scan: one warning
 * per result (about 70 per scan) pushed everything else out of the log.
 */
@androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
private fun beaconElementsOrNull(
    result: android.net.wifi.ScanResult
): List<android.net.wifi.ScanResult.InformationElement>? = try {
    result.informationElements
} catch (e: NullPointerException) {
    null
}

/** The body of one element; null when the platform object holds no bytes. */
@androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
private fun elementBodyOrNull(element: android.net.wifi.ScanResult.InformationElement): ByteArray? = try {
    val buffer = element.bytes
    ByteArray(buffer.remaining()).also { buffer.get(it) }
} catch (e: NullPointerException) {
    null
}

/** At most one line per kind of problem and interval, never one per scan result. */
private const val BEACON_PROBLEM_LOG_INTERVAL_MS = 10 * 60_000L
private val lastNoElementsLogMs = java.util.concurrent.atomic.AtomicLong(0L)
private val lastElementFailureLogMs = java.util.concurrent.atomic.AtomicLong(0L)

private fun reportBeaconElementProblems(total: Int, withoutElements: Int, failures: Int, firstFailure: Exception?) {
    val now = SystemClock.elapsedRealtime()
    if (withoutElements > 0 && dueForLog(lastNoElementsLogMs, now)) {
        Log.w(
            TAG,
            "WiFi scan: $withoutElements of $total results carry no beacon elements; " +
                "Remote ID in WiFi beacons cannot be read from them"
        )
    }
    if (failures > 0 && dueForLog(lastElementFailureLogMs, now)) {
        Log.w(
            TAG,
            "Could not read beacon elements of $failures of $total results: " +
                "${firstFailure?.javaClass?.simpleName}: ${firstFailure?.message}"
        )
    }
}

private fun dueForLog(last: java.util.concurrent.atomic.AtomicLong, now: Long): Boolean {
    val previous = last.get()
    if (previous != 0L && now - previous < BEACON_PROBLEM_LOG_INTERVAL_MS) return false
    return last.compareAndSet(previous, now)
}

/** Start or stop the WiFi Aware receiver to match the user's toggle and the WiFi switch. */
internal fun ScanningService.updateRemoteIdNanScanner(settings: com.flockyou.data.DetectionSettings) {
    val wanted = WifiPattern.DRONE_REMOTE_ID_NAN in settings.enabledWifiPatterns &&
        ScanningServiceState.currentSettings.value.enableWifi &&
        ScanningServiceState.isScanning.value
    if (!wanted) {
        stopRemoteIdNanScanner()
        return
    }
    val scanner = remoteIdNanScanner ?: RemoteIdNanScanner(applicationContext) { peerToken, frame ->
        serviceScope.launch {
            if (WifiPattern.DRONE_REMOTE_ID_NAN in currentDetectionSettings.enabledWifiPatterns) {
                handleRemoteIdFrame(RemoteIdTransport.WIFI_NAN, peerToken, rssi = null, frame = frame, ssid = null)
            }
        }
    }.also { remoteIdNanScanner = it }
    if (!scanner.isRunning && !scanner.start()) {
        Log.d(TAG, "WiFi Aware Remote ID receiver not available (no hardware, WiFi off or permission missing)")
    }
}

internal fun ScanningService.stopRemoteIdNanScanner() {
    remoteIdNanScanner?.stop()
    remoteIdNanScanner = null
}

/**
 * Feed one frame to the tracker and, when an update is due, run it through the normal
 * detection pipeline and store the drone's latest position on its row.
 */
internal suspend fun ScanningService.handleRemoteIdFrame(
    transport: RemoteIdTransport,
    address: String,
    rssi: Int?,
    frame: RemoteIdFrame,
    ssid: String?
) {
    val location = currentLocation
    val update = remoteIdTracker.onFrame(
        transport = transport,
        address = address,
        rssi = rssi,
        messages = frame.messages,
        phoneLatitude = location?.latitude,
        phoneLongitude = location?.longitude,
        ssid = ssid,
        // Approach / circling / following analysis, per the user's toggles (RemoteIdFlightAlerts.kt)
        flightPatterns = DroneFlightPattern.enabledFor(currentDetectionSettings, transport)
    ) ?: return

    try {
        val storeInMemory = useEphemeralStorage
        val name = RemoteIdDetectionFactory.deviceNameFor(update.snapshot.uasId)
        var canonical = update.canonicalAddress

        // A row stored for this UAS ID by an earlier run (or under an address the drone has
        // since rotated away from) is reused instead of adding a second row for one drone
        val uasId = update.snapshot.uasId
        if (update.checkStoredRow && uasId != null) {
            val stored = if (storeInMemory) ephemeralRepository.getRemoteIdDetectionByName(name)
            else repository.getRemoteIdDetectionByName(name)
            val storedAddress = stored?.macAddress
            if (storedAddress != null && storedAddress != canonical) {
                remoteIdTracker.adoptCanonicalAddress(uasId, storedAddress)
                canonical = storedAddress
            }
        }

        // With location storage off, the distance (phone to drone) is left out as well:
        // next to the drone's own coordinates it would give the phone's position away
        val snapshot = if (currentPrivacySettings.storeLocationWithDetections) update.snapshot
        else update.snapshot.copy(distanceToDroneM = null, distanceToOperatorM = null, flightDetail = null)
        val detection = RemoteIdDetectionFactory.toDetection(
            update.copy(canonicalAddress = canonical, snapshot = snapshot),
            // Threat is scored on the measured distance even when it is not stored
            threatSnapshot = update.snapshot,
            phoneLatitude = location?.latitude,
            phoneLongitude = location?.longitude
        )
        handleDetection(detection)

        // The upsert refreshes only time / RSSI / phone location on a known row: write the
        // drone's new position and identity explicitly
        val rawData = detection.rawData ?: return
        if (storeInMemory) {
            ephemeralRepository.updateRemoteIdSnapshot(canonical, name, rawData)
            broadcastEphemeralDetections()
        } else {
            repository.updateRemoteIdSnapshot(canonical, name, rawData)
        }
        // The flight so far, for the replay on the Drones map (RemoteIdFlightRecording.kt)
        recordDroneFlight(canonical, update.snapshot, update.track)
        // A flight pattern that has just started: raise the row and alert once per episode
        raiseDroneFlightAlert(update, detection, canonical, storeInMemory)
        broadcastDetectionRefresh(force = false)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Failed to store Remote ID update: ${e.message}", e)
    }
}
