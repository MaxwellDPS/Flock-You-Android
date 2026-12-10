package com.flockyou.directboot

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.os.UserManager
import android.util.Log
import com.flockyou.BuildConfig
import com.flockyou.monitoring.DirectBootObservationBuffer

/**
 * OEM-only, direct-boot-aware receiver that captures BLE advertisements between boot and the
 * first unlock (OEM feature 11, "pre-unlock scanning").
 *
 * STATUS: SKELETON, DISABLED BY DEFAULT. The manifest entry (app/src/oem/AndroidManifest.xml)
 * has android:enabled bound to OEM_FEATURE_DIRECT_BOOT_SCAN_ENABLED, which defaults to false.
 * Do not turn it on until FlockYouApplication is made safe before unlock: Android creates the
 * Application object in EVERY process of the app, including the ":directboot" process this
 * receiver runs in, and FlockYouApplication.onCreate() currently injects Hilt singletons and
 * reads SharedPreferences, both of which throw IllegalStateException in credential-protected
 * storage before first unlock. That is the boot crash commit cac3b5f fixed by removing
 * directBootAware from BootReceiver. Enabling this receiver without an
 * `if (!userManager.isUserUnlocked) return` guard in the Application (and lazy injection of
 * the repositories it holds) brings that crash back.
 *
 * Design, chosen so this class itself is safe before unlock:
 *  - It touches nothing but [DirectBootObservationBuffer] (plain files in device-protected
 *    storage). No Hilt, DataStore, Room or SharedPreferences.
 *  - It runs no service. The scan is a PendingIntent scan owned by the Bluetooth stack, which
 *    delivers batches back to this receiver, so there is no long-lived process to keep alive.
 *  - The buffer is bounded; once full, results are dropped.
 *  - After unlock (BOOT_COMPLETED, or a scan batch arriving while unlocked) the scan is
 *    stopped. Draining the buffer into the detection pipeline is the scanning service's job
 *    (DirectBootObservationBuffer.drain) and is not wired yet.
 */
class DirectBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (!BuildConfig.FEATURE_DIRECT_BOOT_SCAN_ENABLED) return

        try {
            when (intent.action) {
                Intent.ACTION_LOCKED_BOOT_COMPLETED -> {
                    if (isUserUnlocked(context)) {
                        Log.i(TAG, "User already unlocked at LOCKED_BOOT_COMPLETED; nothing to do")
                    } else {
                        startScan(context)
                    }
                }
                // Sent only after the user has unlocked.
                Intent.ACTION_BOOT_COMPLETED -> stopScan(context)
                ACTION_SCAN_RESULT -> {
                    if (isUserUnlocked(context)) {
                        // The normal scanning service owns scanning from here on.
                        stopScan(context)
                    } else {
                        handleScanResult(context, intent)
                    }
                }
            }
        } catch (e: Exception) {
            // Never let a pre-unlock failure crash-loop the process.
            Log.e(TAG, "Direct-boot receiver failed for ${intent.action}", e)
        }
    }

    private fun isUserUnlocked(context: Context): Boolean = try {
        context.getSystemService(UserManager::class.java)?.isUserUnlocked ?: true
    } catch (e: Exception) {
        true // unknown: behave as unlocked and stay out of the way
    }

    private fun hasScanPermissions(context: Context): Boolean {
        val location = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val scan = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        return location && scan
    }

    private fun scanner(context: Context): BluetoothLeScanner? {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return null
        if (!adapter.isEnabled) return null
        return adapter.bluetoothLeScanner
    }

    private fun scanPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, DirectBootReceiver::class.java).setAction(ACTION_SCAN_RESULT)
        // Mutable: the Bluetooth stack fills in the scan results.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(context, REQUEST_CODE_SCAN, intent, flags)
    }

    @SuppressLint("MissingPermission")
    private fun startScan(context: Context) {
        if (!hasScanPermissions(context)) {
            Log.w(TAG, "Scan permissions not granted; pre-unlock capture not started")
            return
        }
        val scanner = scanner(context) ?: run {
            Log.w(TAG, "Bluetooth off or unavailable; pre-unlock capture not started")
            return
        }
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
            .setReportDelay(REPORT_DELAY_MS)
            .build()
        // One empty filter: unfiltered scans are paused by the stack while the screen is off.
        val filters = listOf(ScanFilter.Builder().build())
        val result = scanner.startScan(filters, settings, scanPendingIntent(context))
        Log.i(TAG, "Pre-unlock BLE capture started (result=$result)")
    }

    @SuppressLint("MissingPermission")
    private fun stopScan(context: Context) {
        try {
            if (hasScanPermissions(context)) {
                scanner(context)?.stopScan(scanPendingIntent(context))
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to stop pre-unlock BLE capture: ${e.message}")
        }
        synchronized(lastWritten) { lastWritten.clear() }
        Log.i(TAG, "Pre-unlock BLE capture stopped")
    }

    @SuppressLint("MissingPermission")
    private fun handleScanResult(context: Context, intent: Intent) {
        val errorCode = intent.getIntExtra(BluetoothLeScanner.EXTRA_ERROR_CODE, 0)
        if (errorCode != 0) {
            Log.w(TAG, "Pre-unlock scan error $errorCode")
            return
        }
        @Suppress("DEPRECATION")
        val results: List<ScanResult> =
            intent.getParcelableArrayListExtra<ScanResult>(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT)
                ?: return

        val nowElapsed = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val fresh = ArrayList<DirectBootObservationBuffer.Observation>()
        synchronized(lastWritten) {
            for (r in results) {
                val address = r.device?.address ?: continue
                val last = lastWritten[address]
                if (last != null && nowElapsed - last < PER_DEVICE_INTERVAL_MS) continue
                if (lastWritten.size >= MAX_TRACKED_ADDRESSES) lastWritten.clear()
                lastWritten[address] = nowElapsed
                fresh.add(
                    DirectBootObservationBuffer.Observation(
                        timestampMs = nowWall,
                        kind = DirectBootObservationBuffer.KIND_BLE,
                        address = address,
                        name = r.scanRecord?.deviceName,
                        rssi = r.rssi
                    )
                )
            }
        }
        if (fresh.isEmpty()) return
        val written = DirectBootObservationBuffer.append(context, fresh)
        if (written < fresh.size) {
            // Buffer full: nothing more can be recorded, so stop spending power on the scan.
            Log.i(TAG, "Direct-boot buffer full; stopping pre-unlock capture")
            stopScan(context)
        }
    }

    companion object {
        private const val TAG = "DirectBootReceiver"
        const val ACTION_SCAN_RESULT = "com.flockyou.directboot.SCAN_RESULT"
        private const val REQUEST_CODE_SCAN = 0x0DB0
        private const val REPORT_DELAY_MS = 10_000L
        private const val PER_DEVICE_INTERVAL_MS = 60_000L
        private const val MAX_TRACKED_ADDRESSES = 4096

        /** address -> elapsedRealtime of last buffered sighting (best effort, per process). */
        private val lastWritten = HashMap<String, Long>()
    }
}
