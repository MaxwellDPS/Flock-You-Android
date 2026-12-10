package com.flockyou.service

import android.annotation.SuppressLint
import android.bluetooth.le.ScanResult
import android.location.Location
import android.os.Build
import com.flockyou.capture.CaptureEvent
import com.flockyou.capture.CaptureWifiAp
import com.flockyou.capture.ScanCaptureRecorder
import com.flockyou.detection.handler.BleDetectionHandler
import java.util.UUID

/**
 * Scan-capture tap points of [ScanningService]: convert what the scanners delivered into
 * capture events. Only called while the user is recording (see
 * com.flockyou.capture.ServiceCaptureController); redaction happens inside the recorder.
 */

/** TX power value Android reports when the advertisement carries none (ScanResult.TX_POWER_NOT_PRESENT). */
private const val TX_POWER_NOT_PRESENT = 127

@SuppressLint("MissingPermission")
internal fun captureBleAdvertisement(
    recorder: ScanCaptureRecorder,
    result: ScanResult,
    macAddress: String,
    deviceName: String?,
    serviceUuids: List<UUID>,
    manufacturerData: Map<Int, String>
) {
    recorder.record { t ->
        val record = result.scanRecord
        CaptureEvent.Ble(
            t = t,
            address = macAddress,
            rssi = result.rssi,
            name = deviceName,
            serviceUuids = serviceUuids.map { it.toString() },
            manufacturerData = manufacturerData.toMap(),
            fastPairServiceData = BleDetectionHandler.fastPairServiceDataHex(record),
            rawHex = record?.bytes?.joinToString("") { "%02X".format(it) },
            connectable = result.isConnectable,
            txPower = result.txPower.takeIf { it != TX_POWER_NOT_PRESENT }
        )
    }
}

internal fun captureWifiScan(recorder: ScanCaptureRecorder, results: List<android.net.wifi.ScanResult>) {
    recorder.record { t ->
        CaptureEvent.Wifi(
            t = t,
            accessPoints = results.mapNotNull { result ->
                val bssid = result.BSSID ?: return@mapNotNull null
                val ssid = wifiSsidOf(result)
                CaptureWifiAp(
                    ssid = ssid,
                    bssid = bssid,
                    frequency = result.frequency,
                    level = result.level,
                    capabilities = result.capabilities ?: "",
                    hidden = ssid.isEmpty()
                )
            }
        )
    }
}

internal fun captureLocation(recorder: ScanCaptureRecorder, location: Location) {
    recorder.record { t ->
        CaptureEvent.Location(
            t = t,
            latitude = location.latitude,
            longitude = location.longitude,
            accuracyM = if (location.hasAccuracy()) location.accuracy else null
        )
    }
}

@Suppress("DEPRECATION")
private fun wifiSsidOf(result: android.net.wifi.ScanResult): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        result.wifiSsid?.toString()?.removeSurrounding("\"") ?: result.SSID ?: ""
    } else {
        result.SSID ?: ""
    }
