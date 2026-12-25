package com.flockyou.locate

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.flockyou.detection.handler.BleDetectionHandler
import com.flockyou.detection.handler.TagAdvert
import com.flockyou.detection.handler.TagFacts
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.util.concurrent.ConcurrentHashMap

class LocateScanException(message: String) : Exception(message)

/**
 * Foreground BLE scan for "Locate tracker" mode.
 *
 * It registers its own scan callback in the UI process, so the `:scanning` service's scanner
 * (a different process and a different callback) is not touched or reconfigured. The scan is
 * unfiltered on purpose: following a tag across an address rotation needs to see the new
 * address, which no address filter would let through. Android only delivers unfiltered results
 * while the screen is on, which is the only time this screen is used. SCAN_MODE_LOW_LATENCY is
 * allowed for a foreground app in every privilege mode.
 */
class LocateScanner(context: Context) {

    private val appContext = context.applicationContext
    private val devices = ConcurrentHashMap<String, BluetoothDevice>()
    private val connectable = ConcurrentHashMap<String, Boolean>()
    private val tagAdverts = ConcurrentHashMap<String, TagAdvert>()

    /** The platform device object for an address heard by this scan (needed to open GATT to a random address). */
    fun deviceFor(address: String): BluetoothDevice? = devices[address.uppercase()]

    /**
     * Whether the latest advertisement from [address] accepts connections; null when it has not
     * been heard. Tags can change this, e.g. when they are separated from their owner.
     */
    fun isConnectable(address: String): Boolean? = connectable[address.uppercase()]

    /** What the latest advertisement from [address] says as a tag's; null when it is no tag or was not heard. */
    fun tagFacts(address: String): TagFacts? = tagAdverts[address.uppercase()]?.let { TagFacts.of(it) }

    fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    fun hasPermissions(): Boolean = requiredPermissions().all {
        ContextCompat.checkSelfPermission(appContext, it) == PackageManager.PERMISSION_GRANTED
    }

    fun isBluetoothEnabled(): Boolean = try {
        appContext.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
    } catch (e: SecurityException) {
        false
    }

    /**
     * Advertisements while collected. Fails with [LocateScanException] when the scan cannot run
     * (Bluetooth off, permission missing, scan refused by the system).
     */
    @SuppressLint("MissingPermission")
    fun adverts(): Flow<LocateAdvert> = callbackFlow {
        if (!hasPermissions()) throw LocateScanException("Bluetooth scan permission is not granted.")
        val scanner = appContext.getSystemService(BluetoothManager::class.java)?.adapter
            ?.takeIf { it.isEnabled }?.bluetoothLeScanner
            ?: throw LocateScanException("Bluetooth is off.")

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                toAdvert(result)?.let { trySend(it) }
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { r -> toAdvert(r)?.let { trySend(it) } }
            }

            override fun onScanFailed(errorCode: Int) {
                close(LocateScanException(describeScanFailure(errorCode)))
            }
        }
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setReportDelay(0)
            .build()
        try {
            scanner.startScan(null, settings, callback)
        } catch (e: SecurityException) {
            throw LocateScanException("Bluetooth scan permission is not granted.")
        }
        awaitClose {
            try {
                scanner.stopScan(callback)
            } catch (e: Exception) {
                // Bluetooth was switched off or the permission was revoked; nothing left to stop.
            }
        }
    }

    private fun toAdvert(result: ScanResult): LocateAdvert? {
        val address = result.device?.address?.uppercase() ?: return null
        devices[address] = result.device
        connectable[address] = result.isConnectable
        if (devices.size > MAX_DEVICES) devices.keys.take(devices.size - MAX_DEVICES).forEach {
            devices.remove(it)
            connectable.remove(it)
            tagAdverts.remove(it)
        }
        val record = result.scanRecord
        val manufacturer = record?.manufacturerSpecificData
        tagAdverts[address] = TagAdvert(
            macAddress = address,
            manufacturerData = buildMap {
                if (manufacturer != null) for (i in 0 until manufacturer.size()) {
                    put(manufacturer.keyAt(i), manufacturer.valueAt(i).joinToString("") { "%02X".format(it) })
                }
            },
            serviceData16 = BleDetectionHandler.serviceData16Hex(record),
            serviceUuids16 = TagAdvert.shortUuids(record?.serviceUuids.orEmpty().map { it.uuid.toString() }),
            isConnectable = result.isConnectable,
            advertiseFlags = record?.advertiseFlags?.takeIf { it >= 0 },
            heardAtMs = System.currentTimeMillis()
        )
        val manufacturerId = if (manufacturer != null && manufacturer.size() > 0) manufacturer.keyAt(0) else null
        // Elapsed-realtime clock: monotonic, so gaps are measured correctly if the wall clock is changed.
        val timestampMs = if (result.timestampNanos > 0) result.timestampNanos / 1_000_000 else SystemClock.elapsedRealtime()
        return LocateAdvert(
            address = address,
            timestampMs = timestampMs,
            rssi = result.rssi,
            deviceName = record?.deviceName,
            manufacturerId = manufacturerId,
            manufacturerData = manufacturerId?.let { manufacturer?.get(it) },
            serviceUuids = record?.serviceUuids?.map { it.uuid.toString().uppercase() } ?: emptyList(),
            serviceDataUuids = record?.serviceData?.keys?.map { it.uuid.toString().uppercase() } ?: emptyList()
        )
    }

    private fun describeScanFailure(errorCode: Int): String = when (errorCode) {
        ScanCallback.SCAN_FAILED_APPLICATION_REGISTRATION_FAILED ->
            "Bluetooth could not register the scan. Turn Bluetooth off and on, then try again."
        ScanCallback.SCAN_FAILED_FEATURE_UNSUPPORTED -> "This phone does not support the Bluetooth scan needed."
        // SCAN_FAILED_SCANNING_TOO_FREQUENTLY (6, API 30): more than 5 scan starts in 30 seconds.
        6 -> "Android is limiting Bluetooth scans right now. Wait 30 seconds and try again."
        else -> "The Bluetooth scan failed (error $errorCode)."
    }

    companion object {
        private const val MAX_DEVICES = 500

        /** Clock used for [LocateAdvert.timestampMs]; use it for "now" when evaluating readings. */
        fun nowMs(): Long = SystemClock.elapsedRealtime()
    }
}
