package com.flockyou.service

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.util.Log
import com.flockyou.scanner.ScannerModeHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Request pacing for WiFi scans. Pure logic, no Android types, so it can be unit tested.
 *
 * Android 9+ limits a foreground app to [THROTTLE_MAX_REQUESTS] scan requests per
 * [THROTTLE_WINDOW_MS]. While that throttle is on (or its state is unknown) requests are
 * spread evenly over the window and additionally checked against a sliding window of the
 * requests actually made, so the limit is not hit in normal operation. Failures back off
 * exponentially, anchored on the last request (not the last success) and capped.
 */
internal class WifiScanPacer {

    companion object {
        const val THROTTLE_WINDOW_MS = 120_000L
        const val THROTTLE_MAX_REQUESTS = 4
        const val MAX_BACKOFF_MS = 120_000L
        const val MIN_UNTHROTTLED_INTERVAL_MS = 5_000L
        private const val MAX_BACKOFF_SHIFT = 3
    }

    private val requestTimes = ArrayDeque<Long>()
    private var lastRequestTime = 0L
    private var consecutiveFailures = 0

    val failureCount: Int
        @Synchronized get() = consecutiveFailures

    /** Interval between requests for the given configured interval and throttle state. */
    @Synchronized
    fun effectiveIntervalMs(configuredIntervalMs: Long, throttled: Boolean): Long {
        val floor = if (throttled) THROTTLE_WINDOW_MS / THROTTLE_MAX_REQUESTS else MIN_UNTHROTTLED_INTERVAL_MS
        val base = configuredIntervalMs.coerceAtLeast(floor)
        if (consecutiveFailures == 0) return base
        val backedOff = base shl consecutiveFailures.coerceAtMost(MAX_BACKOFF_SHIFT)
        // Never back off to less than the configured interval, never beyond the cap otherwise
        return backedOff.coerceAtMost(MAX_BACKOFF_MS.coerceAtLeast(base))
    }

    /** Milliseconds to wait before the next request may be made; 0 = request now. */
    @Synchronized
    fun waitMs(now: Long, configuredIntervalMs: Long, throttled: Boolean): Long {
        var wait = 0L
        if (lastRequestTime > 0L) {
            val sinceLast = now - lastRequestTime
            // sinceLast < 0: wall clock moved backwards - do not stall on it
            if (sinceLast >= 0) {
                wait = effectiveIntervalMs(configuredIntervalMs, throttled) - sinceLast
            }
        }
        if (throttled) {
            while (requestTimes.isNotEmpty() &&
                (now - requestTimes.first() >= THROTTLE_WINDOW_MS || requestTimes.first() > now)
            ) {
                requestTimes.removeFirst()
            }
            if (requestTimes.size >= THROTTLE_MAX_REQUESTS) {
                wait = maxOf(wait, requestTimes.first() + THROTTLE_WINDOW_MS - now)
            }
        }
        return wait.coerceAtLeast(0L)
    }

    @Synchronized
    fun recordRequest(now: Long) {
        lastRequestTime = now
        requestTimes.addLast(now)
        while (requestTimes.size > THROTTLE_MAX_REQUESTS * 2) requestTimes.removeFirst()
    }

    @Synchronized
    fun recordFailure() {
        consecutiveFailures++
    }

    @Synchronized
    fun recordSuccess() {
        consecutiveFailures = 0
    }

    @Synchronized
    fun reset() {
        requestTimes.clear()
        lastRequestTime = 0L
        consecutiveFailures = 0
    }
}

/**
 * Owns WiFi scan requests for [ScanningService]: the result receiver, its own request loop
 * (independent of the BLE burst cycle, so the configured WiFi interval is honoured whether or
 * not BLE scanning is enabled), throttle-aware pacing, and the privileged throttle bypass.
 *
 * Extracted from ScanningService.kt for file-size management.
 */
internal class WifiScanController(
    private val service: ScanningService,
    private val wifiManager: WifiManager,
    private val scannerModeHelper: ScannerModeHelper,
    /** Whether WiFi scanning is enabled in the current scan config. */
    private val isEnabled: () -> Boolean,
    /** Configured WiFi scan interval in ms, battery/boost multipliers already applied. */
    private val configuredIntervalMs: () -> Long,
    /** Called (on the service scope) when fresh scan results are available. */
    private val onResultsAvailable: suspend () -> Unit
) {
    companion object {
        private const val TAG = "WifiScanController"
        private const val ERROR_LOG_INTERVAL_MS = 60_000L
        private const val IDLE_POLL_MS = 5_000L
        private const val MAX_SLEEP_MS = 15_000L
        private const val MIN_SLEEP_MS = 1_000L
    }

    private val pacer = WifiScanPacer()
    private var receiver: BroadcastReceiver? = null
    private var loopJob: Job? = null

    /** True between a scan request and the first outcome reported for it. */
    private val requestPending = AtomicBoolean(false)

    @Volatile
    private var lastFailureLogTime = 0L

    @Volatile
    private var throttleEnabled: Boolean? = null

    /** Start the request loop. Idempotent. */
    @Synchronized
    fun start() {
        if (loopJob?.isActive == true) return
        pacer.reset()
        requestPending.set(false)

        // Privileged builds: lift the 4 scans / 2 min limit while scanning. The helper checks
        // API level, privilege mode and NETWORK_SETTINGS itself and never throws.
        try {
            scannerModeHelper.onServiceStart()
        } catch (e: Exception) {
            Log.w(TAG, "Throttle bypass unavailable: ${e.message}")
        }

        loopJob = service.serviceScope.launch {
            while (isActive) {
                val sleep = try {
                    tick()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "WiFi scan error", e)
                    service.logError("WiFi", -1, "Scan error: ${e.message}", recoverable = true)
                    IDLE_POLL_MS
                }
                // Short sleeps so interval / enable changes are picked up promptly
                delay(sleep.coerceIn(MIN_SLEEP_MS, MAX_SLEEP_MS))
            }
        }
    }

    /** Stop the loop, unregister the receiver and restore the system throttle setting. */
    @Synchronized
    fun stop() {
        loopJob?.cancel()
        loopJob = null
        unregisterReceiver()
        try {
            scannerModeHelper.onServiceStop()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to restore WiFi throttle setting: ${e.message}")
        }
        publishThrottleState(scannerModeHelper.isWifiThrottlingEnabled(), 0L)
    }

    /** One loop iteration; returns how long to sleep before the next one. */
    @SuppressLint("MissingPermission")
    private fun tick(): Long {
        if (!isEnabled()) {
            unregisterReceiver()
            return IDLE_POLL_MS
        }
        registerReceiver()

        if (!service.hasLocationPermissions()) {
            ScanningServiceState.wifiStatus.value = SubsystemStatus.PermissionDenied("ACCESS_FINE_LOCATION")
            return IDLE_POLL_MS * 2
        }

        // Scanning still works with WiFi off when "WiFi scanning" is enabled in location settings
        @Suppress("DEPRECATION")
        val canScan = wifiManager.isWifiEnabled ||
            runCatching { wifiManager.isScanAlwaysAvailable }.getOrDefault(false)
        if (!canScan) {
            ScanningServiceState.wifiStatus.value = SubsystemStatus.Disabled
            return IDLE_POLL_MS * 2
        }

        val state = scannerModeHelper.isWifiThrottlingEnabled()
        throttleEnabled = state
        // Unknown state is paced as throttled: an extra wait costs less than a rejected scan
        val throttled = state != false

        var interval = configuredIntervalMs()
        if (!throttled && scannerModeHelper.isThrottleBypassActive) {
            // Privileged build with the limit lifted: scan at the faster privileged rate
            interval = interval.coerceAtMost(scannerModeHelper.getRecommendedWifiScanInterval())
        }
        publishThrottleState(state, pacer.effectiveIntervalMs(interval, throttled))

        val now = System.currentTimeMillis()
        val wait = pacer.waitMs(now, interval, throttled)
        if (wait > 0L) return wait

        pacer.recordRequest(now)
        requestPending.set(true)
        ScanningServiceState.scanStats.update { it.copy(totalWifiScans = it.totalWifiScans + 1) }
        service.broadcastScanStats()

        try {
            @Suppress("DEPRECATION")
            val started = wifiManager.startScan()
            if (started) {
                ScanningServiceState.wifiStatus.value = SubsystemStatus.Active
                Log.d(TAG, "WiFi scan requested (interval ${interval}ms, throttle=$state)")
            } else {
                onScanFailed("request rejected")
            }
        } catch (e: SecurityException) {
            requestPending.set(false)
            ScanningServiceState.wifiStatus.value = SubsystemStatus.PermissionDenied("ACCESS_FINE_LOCATION")
            service.logError("WiFi", -1, "Failed to start scan: ${e.message}", recoverable = true)
        }
        return pacer.effectiveIntervalMs(interval, throttled)
    }

    /**
     * A scan failed. A rejected request is reported twice by the system (startScan() returns
     * false AND a results broadcast with EXTRA_RESULTS_UPDATED=false arrives), so only the
     * first report for a pending request counts.
     */
    private fun onScanFailed(source: String) {
        if (!requestPending.getAndSet(false)) return
        pacer.recordFailure()

        val state = throttleEnabled
        val throttled = state != false
        ScanningServiceState.scanStats.update {
            if (throttled) it.copy(throttledWifiScans = it.throttledWifiScans + 1)
            else it.copy(failedWifiScans = it.failedWifiScans + 1)
        }
        service.broadcastScanStats()

        val nextInSec = pacer.effectiveIntervalMs(currentInterval(throttled), throttled) / 1000
        Log.d(TAG, "WiFi scan failed ($source, throttle=$state, failures=${pacer.failureCount}, next in ${nextInSec}s)")

        if (throttled) {
            ScanningServiceState.wifiStatus.value =
                SubsystemStatus.Error(-2, "Throttled by Android (next scan in ${nextInSec}s)")
        } else {
            ScanningServiceState.wifiStatus.value =
                SubsystemStatus.Error(-3, "WiFi scan failed (not throttling), retry in ${nextInSec}s")
        }

        val now = System.currentTimeMillis()
        if (now - lastFailureLogTime > ERROR_LOG_INTERVAL_MS) {
            lastFailureLogTime = now
            if (throttled) {
                service.logError(
                    "WiFi", -2,
                    "WiFi scan throttled: Android limits apps to ${WifiScanPacer.THROTTLE_MAX_REQUESTS} scans " +
                        "per 2 minutes. Next attempt in ${nextInSec}s. To lift the limit, turn off " +
                        "\"Wi-Fi scan throttling\" in Developer options.",
                    recoverable = true
                )
            } else {
                service.logError(
                    "WiFi", -3,
                    "WiFi scan failed (not throttling - scan throttling is off). Next attempt in ${nextInSec}s.",
                    recoverable = true
                )
            }
        }
    }

    private fun currentInterval(throttled: Boolean): Long {
        val configured = configuredIntervalMs()
        return if (!throttled && scannerModeHelper.isThrottleBypassActive) {
            configured.coerceAtMost(scannerModeHelper.getRecommendedWifiScanInterval())
        } else {
            configured
        }
    }

    private fun onScanSucceeded() {
        requestPending.set(false)
        pacer.recordSuccess()
        val now = System.currentTimeMillis()

        ScanningServiceState.wifiStatus.value = SubsystemStatus.Active
        service.serviceScope.launch { onResultsAvailable() }

        ScanningServiceState.scanStats.update {
            it.copy(successfulWifiScans = it.successfulWifiScans + 1, lastWifiSuccessTime = now)
        }
        service.broadcastScanStats()
        service.detectorCallbackImpl.onScanSuccess(DetectorHealthStatus.DETECTOR_WIFI)
    }

    private fun publishThrottleState(state: Boolean?, intervalMs: Long) {
        val bypass = scannerModeHelper.isThrottleBypassActive
        val current = ScanningServiceState.scanStats.value
        if (current.wifiScanThrottleEnabled == state &&
            current.wifiThrottleBypassActive == bypass &&
            current.wifiScanIntervalMs == intervalMs
        ) return
        ScanningServiceState.scanStats.update {
            it.copy(
                wifiScanThrottleEnabled = state,
                wifiThrottleBypassActive = bypass,
                wifiScanIntervalMs = intervalMs
            )
        }
        service.broadcastScanStats()
    }

    @Synchronized
    private fun registerReceiver() {
        if (receiver != null) return
        // A tick that was already running when stop() was called must not re-register
        if (loopJob?.isActive != true) return
        val newReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) return
                try {
                    if (intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false)) {
                        onScanSucceeded()
                    } else {
                        onScanFailed("results not updated")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error handling WiFi scan broadcast", e)
                }
            }
        }
        // System broadcast: no export flag needed
        service.registerReceiver(newReceiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION))
        receiver = newReceiver
        service.detectorCallbackImpl.onDetectorStarted(DetectorHealthStatus.DETECTOR_WIFI)
    }

    @Synchronized
    private fun unregisterReceiver() {
        val current = receiver ?: return
        receiver = null
        try {
            service.unregisterReceiver(current)
            service.detectorCallbackImpl.onDetectorStopped(DetectorHealthStatus.DETECTOR_WIFI)
        } catch (e: Exception) {
            Log.e(TAG, "Error unregistering WiFi receiver", e)
        }
    }
}
