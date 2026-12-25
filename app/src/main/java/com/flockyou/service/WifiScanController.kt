package com.flockyou.service

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.util.Log
import com.flockyou.scanner.ScannerModeHelper
import com.flockyou.scanner.system.IdleWifiScanStarter
import com.flockyou.scanner.system.WifiScannerIdleBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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

    /**
     * The last request never reached the scan throttle (the system refused it because the
     * device was idle): drop it from the bookkeeping so the next request may go out at once.
     */
    @Synchronized
    fun forgetLastRequest() {
        if (requestTimes.isNotEmpty() && requestTimes.last() == lastRequestTime) {
            requestTimes.removeLast()
        }
        lastRequestTime = 0L
    }

    /** Let the next request go out without waiting for the interval (the throttle window still applies). */
    @Synchronized
    fun allowImmediateRequest() {
        lastRequestTime = 0L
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
 * not BLE scanning is enabled), throttle-aware pacing, the privileged throttle bypass, and
 * device-idle (deep doze) handling, where the system refuses WifiManager.startScan() for every
 * caller: see [WifiIdleScanPolicy] for the platform behaviour and what is done about it.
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

        /** Carried in [SubsystemStatus.Paused]; the UI wording is in WifiIdleStatusText. */
        const val IDLE_PAUSE_REASON = "device idle"

        /** Error log / status codes of a failed scan: throttled by Android, failed otherwise. */
        const val CODE_SCAN_THROTTLED = -2
        const val CODE_SCAN_FAILED = -3
        val SCAN_FAILURE_CODES = setOf(CODE_SCAN_THROTTLED, CODE_SCAN_FAILED)
    }

    private val pacer = WifiScanPacer()
    private var receiver: BroadcastReceiver? = null
    private var loopJob: Job? = null

    private val powerManager: PowerManager? by lazy {
        service.getSystemService(Context.POWER_SERVICE) as? PowerManager
    }

    /** WifiScanner system API: the only scan path the idle check does not cover. */
    private val idleScanStarter: IdleWifiScanStarter by lazy { WifiScannerIdleBridge(service) }

    @Volatile
    private var idlePolicy = WifiIdleScanPolicy(WifiIdleScanPath.NONE)

    /** Wakes the loop early (idle state changed). */
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** True when the pending request was made through [idleScanStarter]. */
    @Volatile
    private var pendingIsPrivileged = false

    /** When the pending [idleScanStarter] request was made. */
    @Volatile
    private var pendingPrivilegedSince = 0L

    /** Earliest time for the retry of a request that lost the idle-exit race; 0 = none. */
    @Volatile
    private var idleExitRetryAt = 0L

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
        pendingIsPrivileged = false
        idleExitRetryAt = 0L
        idlePolicy = WifiIdleScanPolicy(selectIdleScanPath())
        WifiIdleStallGuard.reset()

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
                // Short sleeps so interval / enable changes are picked up promptly; an idle
                // mode change ends the sleep at once
                withTimeoutOrNull(sleep.coerceIn(MIN_SLEEP_MS, MAX_SLEEP_MS)) { wake.receive() }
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
        idlePolicy.reset()
        WifiIdleStallGuard.reset()
        publishIdleState()
    }

    /**
     * Whether this install may scan through WifiScanner while idle. Decided once per start;
     * the bridge is only resolved (reflection) on privileged installs.
     */
    private fun selectIdleScanPath(): WifiIdleScanPath = try {
        val privileged = scannerModeHelper.isPrivileged
        val path = WifiIdleScanPathSelector.select(
            WifiIdleScanCapabilities(
                privileged = privileged,
                hasNetworkSettings = WifiScannerIdleBridge.hasNetworkSettings(service),
                hasLocationHardware = WifiScannerIdleBridge.hasLocationHardware(service),
                wifiScannerReachable = privileged && idleScanStarter.isAvailable
            )
        )
        Log.w(TAG, "WiFi scan path in device idle: $path")
        path
    } catch (e: Exception) {
        Log.w(TAG, "Idle scan path check failed: ${e.message}")
        WifiIdleScanPath.NONE
    }

    private fun isDeviceIdle(): Boolean =
        try {
            powerManager?.isDeviceIdleMode == true
        } catch (e: Exception) {
            false
        }

    /** One loop iteration; returns how long to sleep before the next one. */
    @SuppressLint("MissingPermission")
    private fun tick(): Long {
        // Periodic recovery point of monitor-mode capture: follows the WiFi switch and the
        // scan state without its own loop. No-op outside OEM builds.
        service.updateWifiMonitorCapture(service.currentDetectionSettings)
        if (!isEnabled()) {
            unregisterReceiver()
            return IDLE_POLL_MS
        }
        registerReceiver()
        // Monitor-mode capture has the chip: the daemon may have switched WiFi off, which
        // must not be reported as "disabled" while access points keep arriving from it.
        val monitorOwnsRadio = WifiMonitorGate.ownsRadio

        if (!service.hasLocationPermissions()) {
            ScanningServiceState.wifiStatus.value = SubsystemStatus.PermissionDenied("ACCESS_FINE_LOCATION")
            return IDLE_POLL_MS * 2
        }

        // Scanning still works with WiFi off when "WiFi scanning" is enabled in location settings
        @Suppress("DEPRECATION")
        val canScan = wifiManager.isWifiEnabled ||
            runCatching { wifiManager.isScanAlwaysAvailable }.getOrDefault(false)
        if (!canScan && !monitorOwnsRadio) {
            ScanningServiceState.wifiStatus.value = SubsystemStatus.Disabled
            return IDLE_POLL_MS * 2
        }

        val state = scannerModeHelper.isWifiThrottlingEnabled()
        throttleEnabled = state

        val now = System.currentTimeMillis()
        // Read every tick: the broadcast only shortens the wait, it is not relied on
        when (idlePolicy.onIdleState(isDeviceIdle(), now)) {
            WifiIdleScanPolicy.Transition.ENTERED_IDLE -> {
                WifiIdleStallGuard.onIdleEntered()
                // Warning level: release builds strip info/debug logs, and these are rare
                Log.w(TAG, "Device idle: WiFi scan path ${idlePolicy.action()}")
            }
            WifiIdleScanPolicy.Transition.EXITED_IDLE -> {
                WifiIdleStallGuard.onIdleExited(now)
                // Idle ended or a maintenance window opened: scan now
                Log.w(TAG, "Device idle ended: requesting a WiFi scan now")
                pacer.allowImmediateRequest()
            }
            WifiIdleScanPolicy.Transition.NONE -> {}
        }
        val action = idlePolicy.action()
        publishIdleState()

        if (monitorOwnsRadio) {
            // A platform scan cannot succeed in monitor mode, and the capture delivers the
            // access points instead (each batch sets the WiFi status and the scan stats).
            // Below the idle bookkeeping on purpose: WifiIdleStallGuard and the idle period
            // on the health screen must keep following device idle while capture runs. Not
            // a failure and not a pause: nothing is counted and no status is written.
            requestPending.set(false)
            pendingIsPrivileged = false
            // Networks arrive again, so an earlier scan failure is over (as in onScanSucceeded)
            resolveLoggedFailures()
            return IDLE_POLL_MS
        }

        if (action == WifiIdleScanPolicy.Action.PAUSED) {
            // WifiManager.startScan() cannot succeed in device idle (WifiIdleScanPolicy): make
            // no request. Results of scans by the system or other apps still arrive through
            // the receiver, and the idle-mode broadcast ends the pause.
            requestPending.set(false)
            pendingIsPrivileged = false
            ScanningServiceState.wifiStatus.value = SubsystemStatus.Paused(IDLE_PAUSE_REASON)
            return IDLE_POLL_MS
        }
        val privileged = action == WifiIdleScanPolicy.Action.SCAN_PRIVILEGED

        // Unknown state is paced as throttled: an extra wait costs less than a rejected scan.
        // The throttle is applied by ScanRequestProxy, which the WifiScanner path does not use.
        val throttled = state != false && !privileged

        var interval = configuredIntervalMs()
        if (!throttled && scannerModeHelper.isThrottleBypassActive) {
            // Privileged build with the limit lifted: scan at the faster privileged rate
            interval = interval.coerceAtMost(scannerModeHelper.getRecommendedWifiScanInterval())
        }
        if (privileged) interval = idlePolicy.idleIntervalMs(interval)
        publishThrottleState(state, pacer.effectiveIntervalMs(interval, throttled))

        if (idleExitRetryAt > now) return idleExitRetryAt - now
        val wait = pacer.waitMs(now, interval, throttled)
        if (wait > 0L) return wait

        // A WifiScanner request that is still unanswered: results take several seconds, so it
        // gets its own time limit; when idle ended meanwhile it is nobody's failure
        if (pendingIsPrivileged) {
            val (verdict, remaining) = idlePolicy.pendingPrivilegedVerdict(pendingPrivilegedSince, now)
            when (verdict) {
                WifiIdleScanPolicy.PendingVerdict.WAIT -> return remaining.coerceAtLeast(MIN_SLEEP_MS)
                WifiIdleScanPolicy.PendingVerdict.ABANDON -> {
                    requestPending.set(false)
                    pendingIsPrivileged = false
                }
                WifiIdleScanPolicy.PendingVerdict.FAILED -> {
                    onPrivilegedScanFailed(
                        "no result after ${WifiIdleScanPolicy.PRIVILEGED_RESULT_TIMEOUT_MS / 1000}s"
                    )
                    // That may have dropped the privileged path: decide again
                    if (idlePolicy.action() != action) return MIN_SLEEP_MS
                }
            }
        }

        pacer.recordRequest(now)
        pendingPrivilegedSince = now
        pendingIsPrivileged = privileged
        requestPending.set(true)
        ScanningServiceState.scanStats.update { it.copy(totalWifiScans = it.totalWifiScans + 1) }
        service.broadcastScanStats()

        if (privileged) {
            val started = idleScanStarter.startScan { reason, description ->
                onPrivilegedScanFailed("reason $reason ${description.orEmpty()}".trim())
            }
            if (started) {
                ScanningServiceState.wifiStatus.value = SubsystemStatus.Active
                Log.w(TAG, "WiFi scan requested through WifiScanner (device idle, interval ${interval}ms)")
            } else {
                onPrivilegedScanFailed("request failed")
            }
            return pacer.effectiveIntervalMs(interval, throttled)
        }

        try {
            @Suppress("DEPRECATION")
            val started = wifiManager.startScan()
            if (started) {
                ScanningServiceState.wifiStatus.value = SubsystemStatus.Active
                Log.d(TAG, "WiFi scan requested (interval ${interval}ms, throttle=$state)")
            } else {
                onScanFailed("request rejected")
                // Refused because of device idle: re-evaluate soon instead of backing off
                if (idlePolicy.deviceIdle) return MIN_SLEEP_MS
                val retryAt = idleExitRetryAt
                if (retryAt > now) return retryAt - now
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
        // A WifiScanner request is pending: a "not updated" broadcast (sent to every app when
        // some other app's request is refused in idle) says nothing about it
        if (pendingIsPrivileged) return
        if (!requestPending.getAndSet(false)) return

        val now = System.currentTimeMillis()
        val idleNow = isDeviceIdle()
        when (idlePolicy.classifyFailure(idleNow, now)) {
            WifiIdleScanPolicy.FailureKind.IDLE_REFUSAL -> {
                // Refused by WifiServiceImpl.startScan() because the device is idle: not a
                // scan error, no backoff. The next tick pauses or takes the privileged path.
                if (idlePolicy.onIdleState(true, now) == WifiIdleScanPolicy.Transition.ENTERED_IDLE) {
                    WifiIdleStallGuard.onIdleEntered()
                }
                pacer.forgetLastRequest()
                countIdleSkippedScan()
                ScanningServiceState.wifiStatus.value = SubsystemStatus.Paused(IDLE_PAUSE_REASON)
                publishIdleState()
                Log.w(TAG, "WiFi scan refused: device idle ($source)")
                wake.trySend(Unit)
                return
            }
            WifiIdleScanPolicy.FailureKind.IDLE_EXIT_RACE -> {
                // WifiService had not yet handled the idle-exit broadcast: retry shortly
                pacer.forgetLastRequest()
                countIdleSkippedScan()
                idleExitRetryAt = now + WifiIdleScanPolicy.IDLE_EXIT_RETRY_MS
                Log.w(TAG, "WiFi scan refused just after idle ended ($source), retrying")
                wake.trySend(Unit)
                return
            }
            WifiIdleScanPolicy.FailureKind.REAL -> {}
        }
        if (WifiMonitorGate.handover.explainsScanFailure()) {
            // Monitor mode is taking the chip or giving it back (MonitorRadioHandover): not an
            // error and no backoff. The next scan follows at the normal interval.
            Log.w(TAG, "WiFi scan lost to a monitor-mode change ($source)")
            return
        }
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
                SubsystemStatus.Error(CODE_SCAN_THROTTLED, "Throttled by Android (next scan in ${nextInSec}s)")
        } else {
            ScanningServiceState.wifiStatus.value =
                SubsystemStatus.Error(CODE_SCAN_FAILED, "WiFi scan failed (not throttling), retry in ${nextInSec}s")
        }

        if (now - lastFailureLogTime > ERROR_LOG_INTERVAL_MS) {
            lastFailureLogTime = now
            if (throttled) {
                service.logError(
                    "WiFi", CODE_SCAN_THROTTLED,
                    "WiFi scan throttled: Android limits apps to ${WifiScanPacer.THROTTLE_MAX_REQUESTS} scans " +
                        "per 2 minutes. Next attempt in ${nextInSec}s. To lift the limit, turn off " +
                        "\"Wi-Fi scan throttling\" in Developer options.",
                    recoverable = true
                )
            } else {
                service.logError(
                    "WiFi", CODE_SCAN_FAILED,
                    "WiFi scan failed (not throttling - scan throttling is off). Next attempt in ${nextInSec}s.",
                    recoverable = true
                )
            }
        }
    }

    /**
     * A scan requested through WifiScanner failed (or never answered). Not counted as a scan
     * error; after [WifiIdleScanPolicy.MAX_PRIVILEGED_FAILURES] in a row the path is dropped
     * for this idle period and scanning pauses like on an unprivileged build.
     */
    private fun onPrivilegedScanFailed(source: String) {
        if (!pendingIsPrivileged) return
        if (!requestPending.getAndSet(false)) return
        pendingIsPrivileged = false
        countIdleSkippedScan()
        val dropped = idlePolicy.onPrivilegedFailure()
        Log.w(TAG, "WifiScanner scan failed in device idle ($source)" +
            if (dropped) "; path dropped, next try in ${WifiIdleScanPolicy.PRIVILEGED_RETRY_AFTER_MS / 60_000} min or when idle ends" else "")
        if (dropped) {
            ScanningServiceState.wifiStatus.value = SubsystemStatus.Paused(IDLE_PAUSE_REASON)
            publishIdleState()
            wake.trySend(Unit)
        }
    }

    private fun countIdleSkippedScan() {
        ScanningServiceState.scanStats.update { it.copy(wifiIdleSkippedScans = it.wifiIdleSkippedScans + 1) }
        service.broadcastScanStats()
    }

    private fun publishIdleState() {
        val since = idlePolicy.idleSinceMs
        val privileged = idlePolicy.privilegedPathInUse
        val last = idlePolicy.lastIdlePeriod
        val current = ScanningServiceState.scanStats.value
        if (current.wifiDeviceIdleSinceMs == since &&
            current.wifiIdlePrivilegedScan == privileged &&
            current.wifiLastIdleEndMs == last?.endedAtMs
        ) return
        ScanningServiceState.scanStats.update {
            it.copy(
                wifiDeviceIdleSinceMs = since,
                wifiIdlePrivilegedScan = privileged,
                wifiLastIdleEndMs = last?.endedAtMs,
                wifiLastIdleDurationMs = last?.durationMs ?: 0L,
                wifiLastIdlePaused = last?.paused ?: false
            )
        }
        service.broadcastScanStats()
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
        pendingIsPrivileged = false
        idleExitRetryAt = 0L
        if (idlePolicy.deviceIdle) {
            // Warning level so a release build shows that scans made in device idle return results
            val count = runCatching { wifiManager.scanResults.size }.getOrDefault(-1)
            Log.w(TAG, "WiFi scan results in device idle: $count networks")
        }
        idlePolicy.onScanSuccess()
        pacer.recordSuccess()
        val now = System.currentTimeMillis()

        // Scanning works again: the failure entries written since the last success describe
        // a condition that is over. Without this one transient failure (a scan the chip
        // refused while it was busy) stayed in the error log, and on Home as "1 issue", until
        // the user cleared it. A scanner that keeps failing never gets here and keeps its
        // entry. Re-arm the log limiter so a new failure streak is reported at once.
        resolveLoggedFailures()

        ScanningServiceState.wifiStatus.value = SubsystemStatus.Active
        service.serviceScope.launch { onResultsAvailable() }

        ScanningServiceState.scanStats.update {
            it.copy(successfulWifiScans = it.successfulWifiScans + 1, lastWifiSuccessTime = now)
        }
        service.broadcastScanStats()
        service.detectorCallbackImpl.onScanSuccess(DetectorHealthStatus.DETECTOR_WIFI)
    }

    private fun resolveLoggedFailures() {
        if (lastFailureLogTime == 0L) return
        lastFailureLogTime = 0L
        service.resolveErrors("WiFi", SCAN_FAILURE_CODES)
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
                if (intent?.action == PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED) {
                    // Entering idle, leaving it, or a maintenance window: re-evaluate now
                    wake.trySend(Unit)
                    return
                }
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
        // System (protected) broadcasts: no export flag needed
        val filter = IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).apply {
            addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
        }
        service.registerReceiver(newReceiver, filter)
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
