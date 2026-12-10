package com.flockyou.scanner.system

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/** Starts a WiFi scan on a path that still works while the device is idle. */
internal interface IdleWifiScanStarter {
    /** True when the path was resolved and can be tried. */
    val isAvailable: Boolean

    /**
     * Request one full-band scan. Returns false when the request could not be made.
     * [onFailure] is called (on any thread) if the system later reports the scan as failed.
     * Results are not delivered here: a full-band scan is announced to every app through
     * WifiManager.SCAN_RESULTS_AVAILABLE_ACTION.
     */
    fun startScan(onFailure: (reason: Int, description: String?) -> Unit): Boolean
}

/**
 * Single scans through the `android.net.wifi.WifiScanner` system API, by reflection (the class
 * is `@SystemApi`, not in the public SDK).
 *
 * Why: `WifiManager.startScan()` is refused for every caller while the device is in deep doze,
 * but the refusal sits in WifiServiceImpl only; WifiScanningServiceImpl, which serves
 * WifiScanner, has no device-idle check (AOSP packages/modules/Wifi, android16-qpr2-release:
 * WifiServiceImpl.java lines 1236-1258, scanner/WifiScanningServiceImpl.java lines 384-411).
 * Details and the permission rule: [com.flockyou.service.WifiIdleScanPolicy].
 *
 * The request is a single scan reported after the scan, like the one
 * `ScanRequestProxy.startScan()` builds (ScanRequestProxy.java lines 536-565), except for the
 * scan type: the proxy runs inside the WiFi service and may ask for HIGH_ACCURACY, but
 * `WifiScanningServiceImpl.validateScanRequest()` (lines 1461-1491) rejects every type other
 * than SCAN_TYPE_LOW_LATENCY from a caller without NETWORK_STACK with REASON_INVALID_REQUEST
 * (-3, "bad request"). v0.0.7 asked for HIGH_ACCURACY and got exactly that on a device.
 * NETWORK_STACK is a signature permission the app does not hold, so the type is LOW_LATENCY.
 * The band is WIFI_BAND_24_5_WITH_DFS_6_GHZ (`@SystemApi`; the proxy's WIFI_BAND_ALL is
 * `@hide`), which `WifiScanner.isFullBandScan()` (framework WifiScanner.java lines 304-308)
 * counts as full band, so the results are cached and broadcast like those of a normal scan.
 *
 * Everything is resolved once and every failure (missing class, hidden-API block, missing
 * permission) makes [isAvailable] false or [startScan] return false; nothing is thrown.
 */
internal class WifiScannerIdleBridge(context: Context) : IdleWifiScanStarter {

    companion object {
        private const val TAG = "WifiScannerIdleBridge"
        /** The only scan type a caller without NETWORK_STACK may request (see class comment). */
        internal const val SCAN_TYPE_CONSTANT = "SCAN_TYPE_LOW_LATENCY"

        /** Value of the `@SystemApi` constant Context.WIFI_SCANNING_SERVICE. */
        private const val WIFI_SCANNING_SERVICE = "wifiscanner"
        private const val CLASS_SCANNER = "android.net.wifi.WifiScanner"
        private const val PERMISSION_NETWORK_SETTINGS = "android.permission.NETWORK_SETTINGS"
        private const val PERMISSION_LOCATION_HARDWARE = "android.permission.LOCATION_HARDWARE"

        fun hasNetworkSettings(context: Context): Boolean = granted(context, PERMISSION_NETWORK_SETTINGS)

        fun hasLocationHardware(context: Context): Boolean = granted(context, PERMISSION_LOCATION_HARDWARE)

        private fun granted(context: Context, permission: String): Boolean = try {
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        } catch (e: Exception) {
            false
        }
    }

    private val appContext = context.applicationContext

    private class Resolved(
        val scanner: Any,
        val settingsClass: Class<*>,
        val listenerClass: Class<*>,
        val startScan: Method,
        val band: Int,
        val reportEvents: Int,
        val scanType: Int?
    )

    private val resolved: Resolved? by lazy { resolve() }

    override val isAvailable: Boolean
        get() = resolved != null

    @SuppressLint("PrivateApi") // WifiScanner is a system API reached by reflection on purpose
    private fun resolve(): Resolved? = try {
        val scanner = appContext.getSystemService(WIFI_SCANNING_SERVICE)
        if (scanner == null) {
            Log.d(TAG, "WifiScanner service not available")
            null
        } else {
            val scannerClass = Class.forName(CLASS_SCANNER)
            val settingsClass = Class.forName("$CLASS_SCANNER\$ScanSettings")
            val listenerClass = Class.forName("$CLASS_SCANNER\$ScanListener")
            val startScan = scannerClass.getMethod("startScan", settingsClass, listenerClass)
            val band = intConstant(scannerClass, "WIFI_BAND_24_5_WITH_DFS_6_GHZ")
                ?: intConstant(scannerClass, "WIFI_BAND_BOTH_WITH_DFS")
            val reportEvents = intConstant(scannerClass, "REPORT_EVENT_AFTER_EACH_SCAN")
            if (band == null || reportEvents == null) {
                Log.d(TAG, "WifiScanner constants not accessible")
                null
            } else {
                // Fields must be reachable too, or the settings cannot be filled in
                settingsClass.getField("band")
                settingsClass.getField("reportEvents")
                Resolved(
                    scanner = scanner,
                    settingsClass = settingsClass,
                    listenerClass = listenerClass,
                    startScan = startScan,
                    band = band,
                    reportEvents = reportEvents,
                    scanType = intConstant(scannerClass, SCAN_TYPE_CONSTANT)
                )
            }
        }
    } catch (e: Throwable) {
        // ClassNotFound / NoSuchMethod (hidden-API enforcement on a build that is not
        // platform-signed) / SecurityException: the path does not exist for this install.
        Log.d(TAG, "WifiScanner not usable: ${e.javaClass.simpleName}: ${e.message}")
        null
    }

    private fun intConstant(owner: Class<*>, name: String): Int? = try {
        owner.getField(name).getInt(null)
    } catch (e: Throwable) {
        null
    }

    override fun startScan(onFailure: (reason: Int, description: String?) -> Unit): Boolean {
        val r = resolved ?: return false
        return try {
            val settings = r.settingsClass.getDeclaredConstructor().newInstance()
            r.settingsClass.getField("band").setInt(settings, r.band)
            r.settingsClass.getField("reportEvents").setInt(settings, r.reportEvents)
            r.scanType?.let { type ->
                runCatching { r.settingsClass.getField("type").setInt(settings, type) }
            }
            // One listener per request: WifiScanner keys the request on the listener object
            // and drops it itself once the scan completes or fails.
            val listener = Proxy.newProxyInstance(
                r.listenerClass.classLoader,
                arrayOf(r.listenerClass),
                ListenerHandler(onFailure)
            )
            r.startScan.invoke(r.scanner, settings, listener)
            true
        } catch (e: InvocationTargetException) {
            Log.w(TAG, "WifiScanner.startScan failed: ${e.targetException}")
            false
        } catch (e: Throwable) {
            Log.w(TAG, "WifiScanner.startScan failed: $e")
            false
        }
    }

    /** Implements WifiScanner.ScanListener: only onFailure matters, results come by broadcast. */
    private class ListenerHandler(
        private val onFailure: (Int, String?) -> Unit
    ) : InvocationHandler {
        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            return when (method.name) {
                "onFailure" -> {
                    val reason = (args?.getOrNull(0) as? Int) ?: -1
                    val description = args?.getOrNull(1) as? String
                    try {
                        onFailure(reason, description)
                    } catch (e: Exception) {
                        Log.w(TAG, "onFailure handler threw", e)
                    }
                    null
                }
                // WifiScanner keeps listeners in a map: identity semantics
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.getOrNull(0)
                "toString" -> "FlockYouIdleScanListener@" + Integer.toHexString(System.identityHashCode(proxy))
                else -> null // onSuccess, onResults, onFullResult, onPeriodChanged: void
            }
        }
    }
}
