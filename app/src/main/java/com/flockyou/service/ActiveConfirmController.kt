package com.flockyou.service

import android.util.Log
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.MatchedPatterns
import com.flockyou.data.repository.DetectionUpsertPolicy
import com.flockyou.scanner.monitor.MonitorActionClient
import com.flockyou.scanner.monitor.UnicastMac
import com.flockyou.scanner.monitor.WifiMonitorCapability
import com.flockyou.scanner.monitor.WifiMonitorState
import com.flockyou.scanner.probes.ActiveConfirmControlRepository
import com.flockyou.scanner.probes.ActiveConfirmGate
import com.flockyou.scanner.probes.ActiveConfirmOutcome
import com.flockyou.scanner.probes.ActiveConfirmRateLimiter
import com.flockyou.scanner.probes.ActiveConfirmRequest
import com.flockyou.scanner.probes.ActiveConfirmStatus
import com.flockyou.scanner.probes.ActiveProbeSettings
import com.flockyou.scanner.probes.ActiveProbeSettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Read by the foreground notification: the service's own gate decision, nothing from the UI. */
internal object ActiveConfirmState {
    @Volatile var gateOpen: Boolean = false
}

/**
 * The WiFi presence check ("active confirm") in the `:scanning` process: the only code in
 * the app that makes the phone's WiFi radio transmit to another device.
 *
 * Why here: the daemon serves one client, and monitor-mode capture is that client in this
 * process. Doing the send here, under the same lock that starts and stops capture, is the
 * only place it cannot race the capture connection.
 *
 * What starts a send: a request the UI process writes into [ActiveConfirmControlRepository]
 * when the user taps the action on a WiFi detection. Nothing else: no schedule, no preset,
 * no detection rule, no broadcast (the adb receiver `WifiMonitorShellReceiver` only writes
 * the capture switch). Whoever writes the request, this class decides: every request goes
 * through `ActiveConfirmGate` with the settings read fresh from disk, the destination comes
 * from the service's own detection store, each request id is taken once (also across a
 * process restart), and one request is one frame.
 *
 * While the gate is open the foreground notification says so ([ActiveConfirmState]) and the
 * UI's banner follows the status written here.
 */
internal class ActiveConfirmController(private val service: ScanningService) {

    companion object {
        private const val TAG = "ActiveConfirm"
        /** A request older than this when the service sees it is dropped, not acted on. */
        private const val REQUEST_MAX_AGE_MS = 30_000L
        /** A location fix older than this cannot prove the phone is inside the authorized area. */
        const val LOCATION_MAX_AGE_MS = 2 * 60_000L
        /** How long a `HELLO` answer about the daemon is trusted while capture is not running. */
        private const val DAEMON_RECHECK_MS = 10 * 60_000L
        private const val WIFI_SETTLE_MS = 1_000L
        private const val WIFI_WAIT_MS = 10_000L
        /** Text of the pattern line; "Presence check" is its kind, so a newer check replaces it. */
        const val PATTERN_LABEL = "Presence check"
    }

    private val control = ActiveConfirmControlRepository(service.applicationContext)
    private val settingsRepository = ActiveProbeSettingsRepository(service.applicationContext)
    private val client = MonitorActionClient()
    private val scope get() = service.serviceScope
    /** One thing at a time: a gate evaluation (which may visit the daemon) or a request. */
    private val lock = Mutex()

    private var jobs: List<Job> = emptyList()
    @Volatile private var settings = ActiveProbeSettings()
    @Volatile private var daemonCanAction: Boolean? = null
    private var daemonCheckedAtMs = 0L
    private var lastReport: Triple<Boolean, String?, Boolean>? = null
    private var lastReportAtMs = 0L

    private val limiter = ActiveConfirmRateLimiter()
    /** The stored limits have been read into [limiter]; until then nothing is sent. */
    private var pacingLoaded = false

    private val engine = ActiveConfirmEngine(
        client = client,
        limiter = limiter,
        // Called on the IO thread that is doing the daemon visit, just before ACTION
        persistPacing = { pacing -> kotlinx.coroutines.runBlocking { control.savePacing(pacing) } },
        gate = { daemon -> decide(settings, daemon) },
        holdCapture = { service.holdWifiMonitorCaptureForAction() },
        releaseCapture = { service.releaseWifiMonitorCaptureAfterAction() },
        awaitWifi = ::awaitWifi
    )

    fun start() {
        // Sideload and stock system builds: the whole feature stays inert
        if (!OemFeatureFlags.WIFI_MONITOR_ENABLED) return
        jobs = listOf(
            scope.launch {
                guarded("status reset") { control.reportStopped("Scanning service started") }
                settingsRepository.settings.collect { latest ->
                    settings = latest
                    guarded("gate evaluation") { lock.withLock { evaluateGate() } }
                }
            },
            scope.launch {
                while (isActive) {
                    delay(ActiveConfirmStatus.REPORT_INTERVAL_MS)
                    guarded("gate evaluation") { lock.withLock { evaluateGate() } }
                }
            },
            scope.launch {
                // Scanning started or stopped: the notice follows at once
                ScanningServiceState.isScanning.collect {
                    guarded("gate evaluation") { lock.withLock { evaluateGate() } }
                }
            },
            scope.launch {
                control.request.collect { request ->
                    guarded("request") { lock.withLock { handle(request) } }
                }
            }
        )
    }

    fun shutdown() {
        jobs.forEach { it.cancel() }
        jobs = emptyList()
        ActiveConfirmState.gateOpen = false
        if (!OemFeatureFlags.WIFI_MONITOR_ENABLED) return
        // Best effort; a missed write goes stale by itself (ActiveConfirmStatus.STALE_AFTER_MS)
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            try { control.reportStopped("Scanning service stopped") } catch (_: Exception) {}
        }
    }

    // ==================== Gate ====================

    private fun decide(current: ActiveProbeSettings, daemon: Boolean?): ActiveConfirmGate.Decision {
        val location = service.currentLocation?.takeIf {
            System.currentTimeMillis() - it.time in 0..LOCATION_MAX_AGE_MS
        }
        return ActiveConfirmGate.evaluate(
            featureEnabled = OemFeatureFlags.WIFI_MONITOR_ENABLED,
            scanning = ScanningServiceState.isScanning.value,
            settings = current,
            latitude = location?.latitude,
            longitude = location?.longitude,
            daemonCanAction = daemon
        )
    }

    /**
     * Banner state: recomputed on every settings change, scan start / stop, before every
     * request and on a timer (expiry, area, daemon). Call with [lock] held.
     */
    private suspend fun evaluateGate() {
        val current = settings
        val couldOpen = decide(current, daemon = true).isOpen
        if (couldOpen) refreshDaemonCapability()
        val decision = decide(current, daemonCanAction)
        val open = decision.isOpen
        val reason = (decision as? ActiveConfirmGate.Decision.Refused)?.reason?.text

        if (ActiveConfirmState.gateOpen != open) {
            ActiveConfirmState.gateOpen = open
            // Warning level: release builds strip info and debug logs
            Log.w(TAG, if (open) "Active confirm is ON: this phone can send a WiFi frame on request"
                       else "Active confirm is off: $reason")
            service.refreshStatusNotification()
        }
        val report = Triple(open, reason, couldOpen)
        val now = System.currentTimeMillis()
        val heartbeatDue = (open || couldOpen) && now - lastReportAtMs >= ActiveConfirmStatus.REPORT_INTERVAL_MS
        if (report != lastReport || heartbeatDue) {
            control.reportGate(open, reason, couldOpen, now)
            lastReport = report
            lastReportAtMs = now
        }
    }

    /**
     * What the daemon offers. From the running capture's own handshake when there is one;
     * otherwise a `HELLO`-only visit (transmits nothing), and only while capture has no
     * connection of its own.
     */
    private suspend fun refreshDaemonCapability() {
        (service.wifiMonitorScanner?.state?.value as? WifiMonitorState.Capturing)?.let { capturing ->
            daemonCanAction = capturing.info.canAction
            daemonCheckedAtMs = System.currentTimeMillis()
            return
        }
        val now = System.currentTimeMillis()
        if (daemonCanAction != null && now - daemonCheckedAtMs < DAEMON_RECHECK_MS) return
        if (WifiMonitorCapability.detect() != WifiMonitorCapability.Status.AVAILABLE) {
            daemonCanAction = false
            daemonCheckedAtMs = now
            return
        }
        if (!service.tryHoldIdleWifiMonitorDaemon()) return // capture is connecting: ask later
        try {
            val info = withContext(kotlinx.coroutines.Dispatchers.IO) { client.probe() }
            // Unreachable stays "unknown" and is asked again at the next evaluation
            daemonCanAction = info?.canAction
            daemonCheckedAtMs = if (info != null) now else 0L
        } finally {
            service.releaseWifiMonitorCaptureAfterAction()
        }
    }

    // ==================== Request ====================

    private suspend fun handle(request: ActiveConfirmRequest) {
        if (request.id == 0L) return
        // Taken once, written before anything is sent: a restart cannot repeat a frame
        if (!control.claim(request.id)) return
        val result = try {
            val age = System.currentTimeMillis() - request.id
            if (age !in -REQUEST_MAX_AGE_MS..REQUEST_MAX_AGE_MS) {
                ActiveConfirmResult(ActiveConfirmOutcome.COULD_NOT_SEND, "The request was too old; nothing was sent")
            } else {
                // Limits from before a restart of this process; a failed read sends nothing
                if (!pacingLoaded) {
                    limiter.restore(control.loadPacing())
                    pacingLoaded = true
                }
                // The settings as they are on disk now, not as last collected
                settings = settingsRepository.settings.first()
                // The notice is up to date before anything can be sent
                evaluateGate()
                val detection = request.detectionId?.let { findDetection(it) }
                val outcome = engine.run(resolveTarget(detection))
                if (outcome.frameRequested && detection != null) logUse(detection, outcome)
                // Only an answer about the frame is noted on the row, not a refusal
                if (outcome.outcome != ActiveConfirmOutcome.COULD_NOT_SEND && detection != null) {
                    recordOnDetection(detection.id, outcome)
                }
                outcome
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                control.reportResult(request.id, ActiveConfirmOutcome.COULD_NOT_SEND, "The scanning service stopped")
            }
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Presence check failed", e)
            ActiveConfirmResult(ActiveConfirmOutcome.COULD_NOT_SEND, "Internal error; nothing was repeated")
        }
        control.reportResult(request.id, result.outcome, result.detail)
        evaluateGate()
    }

    private suspend fun findDetection(id: String): Detection? =
        if (service.useEphemeralStorage) service.ephemeralRepository.getDetectionById(id)
        else service.repository.getDetectionById(id)

    private fun resolveTarget(detection: Detection?): ActiveConfirmTargetResolution {
        fun none(reason: String) = ActiveConfirmTargetResolution.None(reason)
        if (detection == null) return none("This detection is no longer stored")
        if (detection.protocol != DetectionProtocol.WIFI) return none("Only WiFi detections can be checked")
        if (DetectionUpsertPolicy.isTestMode(detection)) return none("Test data has no real device to check")
        val mac = UnicastMac.parse(detection.macAddress)
            ?: return none("This detection has no single-device WiFi address")
        val sighting = WifiChannelMemory.lastSighting(mac.text)
            ?: return none(ActiveConfirmEngine.NOT_RECENTLY_SEEN)
        val age = WifiChannelMemory.monotonicMs() - sighting.atMonotonicMs
        // The engine refuses a sighting older than ActiveConfirmEngine.MAX_SIGHTING_AGE_MS
        return ActiveConfirmTargetResolution.Found(ActiveConfirmTarget(mac, sighting.frequencyMhz, age))
    }

    /** The chip has to be back with the WiFi framework before the daemon will send. */
    private suspend fun awaitWifi(wasCapturing: Boolean): Boolean {
        if (!wasCapturing) return isWifiOn()
        // The daemon restores WiFi when the capture connection closes; give it a moment
        delay(WIFI_SETTLE_MS)
        val deadline = System.currentTimeMillis() + WIFI_WAIT_MS
        while (!isWifiOn()) {
            if (System.currentTimeMillis() >= deadline) return false
            delay(250)
        }
        return true
    }

    private fun isWifiOn(): Boolean = try {
        service.wifiManager.isWifiEnabled
    } catch (e: Exception) {
        false
    }

    // ==================== After a frame ====================

    private fun logUse(detection: Detection, result: ActiveConfirmResult) {
        if (!settings.logActiveProbeUsage) return
        val prefix = UnicastMac.parse(detection.macAddress)?.prefix ?: "?"
        // Destination cut to its first three octets, like the daemon's own log
        Log.w(TAG, "Presence check: one frame requested to $prefix:xx:xx:xx, result ${result.outcome}")
    }

    /**
     * Notes the result on the detection as one pattern line. Level, score and every other
     * field stay as they are: a device answering "I am here" is not evidence about what it is.
     */
    private suspend fun recordOnDetection(detectionId: String, result: ActiveConfirmResult) {
        val word = when (result.outcome) {
            ActiveConfirmOutcome.ACKNOWLEDGED -> "acknowledged"
            ActiveConfirmOutcome.NOT_ACKNOWLEDGED -> "no acknowledgement heard"
            ActiveConfirmOutcome.COULD_NOT_SEND -> "no result"
        }
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
        val line = "$PATTERN_LABEL: $word, $time (one WiFi frame sent)"
        try {
            // Read again: the row may have been re-sighted while the frame was out
            val stored = findDetection(detectionId) ?: return
            val updated = stored.copy(
                matchedPatterns = MatchedPatterns.merge(stored.matchedPatterns, MatchedPatterns.toJson(listOf(line)))
            )
            if (service.useEphemeralStorage) {
                service.ephemeralRepository.updateDetection(updated)
                service.broadcastEphemeralDetections(force = true)
            } else {
                service.repository.updateDetection(updated)
            }
            service.broadcastDetectionRefresh()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Could not note the presence check on the detection", e)
        }
    }

    private suspend fun guarded(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Active confirm $what failed", e)
        }
    }
}
