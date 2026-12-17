package com.flockyou.service

import android.bluetooth.le.ScanSettings
import android.util.Log

/**
 * Extended (Bluetooth 5, non-legacy) advertisements for the service's own BLE scan.
 *
 * `ScanSettings` defaults to a legacy scan: only advertisements sent as legacy PDUs are
 * delivered. Anything a device sends as an extended advertisement is then never seen:
 * payloads over 31 octets (the 256-bit Find My Device network frame, see
 * detection/handler/BleTrackerFrames.kt), adverts on the coded long-range PHY, and any device
 * that simply advertises in the extended format. A non-legacy scan still reports every legacy
 * advertisement, so nothing is lost by asking for it.
 *
 * It used to be requested only while the Bluetooth Remote ID toggle was on
 * (configureRemoteIdBleScan); the other detectors lost extended adverts with that toggle off.
 *
 * `setLegacy` / `setPhy` and the two capability queries exist since API 26 (the app's minSdk).
 * On a controller with neither feature the scan stays legacy. Same on sideload, system and
 * OEM builds: this is a scan parameter, not a privilege. Cost: with PHY_LE_ALL_SUPPORTED the
 * controller also listens on the coded PHY in its scan windows where it supports it, which
 * Remote ID (on by default) already asked for.
 */
internal object ExtendedScanPolicy {
    /** Ask for a non-legacy scan when the controller can receive anything a legacy scan cannot. */
    fun useExtendedScan(extendedAdvertisingSupported: Boolean, codedPhySupported: Boolean): Boolean =
        extendedAdvertisingSupported || codedPhySupported
}

private const val TAG = "BleExtendedScan"

internal fun ScanningService.configureExtendedBleScan(builder: ScanSettings.Builder) {
    try {
        val adapter = bluetoothAdapter ?: return
        if (ExtendedScanPolicy.useExtendedScan(adapter.isLeExtendedAdvertisingSupported, adapter.isLeCodedPhySupported)) {
            builder.setLegacy(false)
            builder.setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
        }
    } catch (e: Exception) {
        Log.w(TAG, "Extended advertising scan not available: ${e.message}")
    }
}
