package com.flockyou.capture

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.flockyou.BuildConfig
import com.flockyou.MainActivity
import com.flockyou.R
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.service.CellularMonitor
import com.flockyou.service.ScanningService
import com.flockyou.service.handleDetection
import com.flockyou.service.restoreTrackerSightings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Runs scan capture and replay inside the `:scanning` process.
 *
 * The test-mode screen (UI process) writes what it wants into [CaptureControlRepository];
 * this controller reacts and writes status back. Recording is never started by anything but
 * that request, shows an ongoing notification while active, and is never resumed after a
 * process restart.
 *
 * Replay feeds a capture through the real detection path: `BleDetectionHandler.handleDetection`
 * and `WifiDetectionHandler.processData` (which includes its rogue-AP monitor), a private
 * `CellularMonitor` + `CellularDetectionHandler.evaluateAnomaly`, then the service's
 * `handleDetection` (pattern gate, privacy, FP check, dedup/upsert, storage). Results are
 * marked with [ReplayMarker] so they are test data everywhere: no alert, no automation
 * broadcast, no correlation history, removable with "purge test detections".
 */
internal class ServiceCaptureController(private val service: ScanningService) {

    companion object {
        private const val TAG = "CaptureController"
        private const val NOTIFICATION_ID = 1043
        private const val STATUS_INTERVAL_MS = 2_000L

        /** A request older than this when the service sees it is dropped, not acted on. */
        private const val RECORD_REQUEST_MAX_AGE_MS = 5 * 60_000L
        private const val REPLAY_REQUEST_MAX_AGE_MS = 60_000L

        /** Time for the cellular analysis and asynchronous anomaly collectors to drain. */
        private const val REPLAY_TAIL_MS = 1_500L

        const val EPHEMERAL_REFUSAL = "Scan capture is not available in ephemeral mode: a capture is written to storage"
    }

    private val repository = CaptureControlRepository(service.applicationContext)
    private val scope get() = service.serviceScope
    private val requestLock = Mutex()

    private var controlJob: Job? = null
    private var recordingTicker: Job? = null
    private var replayJob: Job? = null
    private var lastReplayRequestId = 0L

    fun start() {
        controlJob = scope.launch {
            try {
                // Nothing survives a process restart: a recording or replay the previous
                // process was running is reported as ended, and its request withdrawn.
                val status = repository.status.first()
                if (status.recording) {
                    repository.reportRecordingStopped("Recording ended: the scanning service restarted")
                }
                if (status.replaying) {
                    repository.reportReplay(
                        status.replayHandledId, false, status.replayDone, status.replayTotal,
                        status.replayDetections, "Replay ended: the scanning service restarted"
                    )
                }
                lastReplayRequestId = status.replayHandledId
                repository.request.collect { request -> requestLock.withLock { handle(request) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Capture control failed", e)
            }
        }
    }

    fun shutdown() {
        controlJob?.cancel()
        controlJob = null
        replayJob?.cancel()
        replayJob = null
        CaptureTaps.recorder?.stop(ScanCaptureRecorder.REASON_SERVICE_STOPPED)
        CaptureTaps.replayActive = false
    }

    private suspend fun handle(request: CaptureRequest) {
        val recorder = CaptureTaps.recorder
        if (request.recordRequested && recorder == null) {
            startRecording(request)
        } else if (!request.recordRequested && recorder != null) {
            recorder.stop(ScanCaptureRecorder.REASON_USER)
        }

        if (request.replayRequestId == 0L) {
            replayJob?.cancel()
        } else if (request.replayRequestId != lastReplayRequestId) {
            lastReplayRequestId = request.replayRequestId
            startReplay(request)
        }
    }

    /** Ephemeral mode was switched on: a running recording ends (what is on disk so far stays, it was the user's recording). */
    fun onEphemeralModeEnabled() {
        CaptureTaps.recorder?.stop(ScanCaptureRecorder.REASON_USER)
    }

    // ==================== Recording ====================

    private suspend fun startRecording(request: CaptureRequest) {
        val now = System.currentTimeMillis()
        if (service.currentPrivacySettings.ephemeralModeEnabled || service.storagePrivacyAssumed) {
            // A capture is a file of everything scanned: not while nothing observed may be
            // written to disk
            repository.reportRecordingStopped(EPHEMERAL_REFUSAL)
            return
        }
        if (CaptureTaps.replayActive) {
            repository.reportRecordingStopped("Cannot record while a capture is being replayed")
            return
        }
        if (request.recordRequestedAtMs == 0L || now - request.recordRequestedAtMs > RECORD_REQUEST_MAX_AGE_MS) {
            repository.reportRecordingStopped("Recording request expired before the scanning service saw it")
            return
        }
        val options = request.toOptions()
        val file: File
        val recorder: ScanCaptureRecorder
        try {
            CaptureStore.pruneOldest(service)
            file = CaptureStore.newCaptureFile(service, now)
            var self: ScanCaptureRecorder? = null
            recorder = ScanCaptureRecorder.toFile(
                file = file,
                header = buildHeader(now, options),
                transform = buildTransform(options),
                clock = { SystemClock.elapsedRealtime() },
                onFinished = { reason -> self?.let { onRecordingFinished(it, file, reason) } }
            )
            self = recorder
        } catch (e: Exception) {
            Log.e(TAG, "Could not start capture", e)
            repository.reportRecordingStopped("Could not start recording: ${e.message}")
            return
        }

        // Seed the capture with the state the scanners already have, so a replay starts from
        // the same serving cell and position instead of waiting for the next change.
        service.currentLocation?.let { location -> com.flockyou.service.captureLocation(recorder, location) }
        service.cellularMonitor?.lastKnownCell?.let { cell ->
            recorder.record { t ->
                CaptureEvent.Cell(
                    t = t, cellId = cell.cellId, lac = cell.lac, tac = cell.tac, mcc = cell.mcc,
                    mnc = cell.mnc, signalDbm = cell.signalStrength, networkType = cell.networkType
                )
            }
        }

        CaptureTaps.recorder = recorder
        showRecordingNotification(options, now)
        repository.reportRecordingStarted(file.name, now)
        Log.i(TAG, "Scan capture started: ${file.name} (redacted=${options.redacted}, location=${options.locationMode})")

        recordingTicker = scope.launch {
            while (recorder.isActive) {
                delay(STATUS_INTERVAL_MS)
                // An empty record applies the duration cap and the wiped-file check even when
                // no scanner is delivering anything
                recorder.record { null }
                if (recorder.isActive) {
                    repository.reportRecordingProgress(recorder.eventCount, recorder.bytesWritten)
                }
            }
        }
    }

    /** Called exactly once per recording, from whichever thread ended it. */
    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    private fun onRecordingFinished(recorder: ScanCaptureRecorder, file: File, reason: String) {
        if (CaptureTaps.recorder === recorder) CaptureTaps.recorder = null
        recordingTicker?.cancel()
        cancelRecordingNotification()
        val message = when (reason) {
            ScanCaptureRecorder.REASON_USER -> null
            ScanCaptureRecorder.REASON_SIZE_CAP -> "Recording stopped: size limit reached"
            ScanCaptureRecorder.REASON_DURATION_CAP -> "Recording stopped: time limit reached"
            ScanCaptureRecorder.REASON_SERVICE_STOPPED -> "Recording stopped: the scanning service stopped"
            ScanCaptureRecorder.REASON_WIPED -> "Recording discarded: captures were wiped"
            else -> "Recording stopped: write error"
        }
        Log.i(TAG, "Scan capture finished (${file.name}, reason=$reason, events=${recorder.eventCount})")
        // Not on the service scope: this also runs while the service is being destroyed
        kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                repository.reportRecordingStopped(message, recorder.eventCount, recorder.bytesWritten)
            } catch (e: Exception) {
                Log.w(TAG, "Could not report capture status: ${e.message}")
            }
        }
    }

    private fun buildHeader(now: Long, options: CaptureOptions): CaptureHeader = CaptureHeader(
        createdAtMs = now,
        appVersion = BuildConfig.VERSION_NAME,
        appVersionCode = BuildConfig.VERSION_CODE.toLong(),
        // The model helps reproduce radio quirks; it is a product name, not a device identifier
        deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
        sdkInt = Build.VERSION.SDK_INT,
        privilegeMode = when (service.scannerModeHelper.privilegeMode) {
            is PrivilegeMode.Sideload -> "Sideload"
            is PrivilegeMode.System -> "System"
            is PrivilegeMode.OEM -> "OEM"
        },
        options = options,
        sources = listOfNotNull(
            CaptureFormat.TYPE_BLE,
            CaptureFormat.TYPE_WIFI,
            CaptureFormat.TYPE_CELL,
            CaptureFormat.TYPE_LOCATION.takeIf { options.locationMode != CaptureLocationMode.NONE },
            CaptureFormat.TYPE_GNSS,
            CaptureFormat.TYPE_ULTRASONIC
        )
    )

    private fun buildTransform(options: CaptureOptions): (CaptureEvent) -> CaptureEvent? {
        val redactor = CaptureRedactor(
            salt = CaptureRedactor.newSalt(),
            locationMode = options.locationMode,
            keepSsid = { DetectionPatterns.matchSsidPattern(it) != null },
            keepBleName = { DetectionPatterns.matchBleNamePattern(it) != null }
        )
        return if (options.redacted) {
            { event -> redactor.redact(event) }
        } else {
            // Not redacted: identifiers stay, but the location choice still applies
            { event -> if (event is CaptureEvent.Location) redactor.redactLocation(event) else event }
        }
    }

    private fun showRecordingNotification(options: CaptureOptions, startedAt: Long) {
        try {
            val openApp = PendingIntent.getActivity(
                service, NOTIFICATION_ID, Intent(service, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
            )
            val detail = if (options.redacted) "Identifiers are hashed" else "NOT redacted: contains MAC addresses and SSIDs"
            val notification = NotificationCompat.Builder(service, ScanningService.CHANNEL_ID)
                .setContentTitle("Recording scan capture")
                .setContentText("$detail. Stop it in Settings > Test Mode.")
                .setSmallIcon(R.drawable.ic_radar)
                .setContentIntent(openApp)
                .setOngoing(true)
                .setSilent(true)
                .setWhen(startedAt)
                .setUsesChronometer(true)
                .build()
            service.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification)
        } catch (e: Exception) {
            // POST_NOTIFICATIONS may be denied; the test-mode screen still shows the state
            Log.w(TAG, "Could not show recording notification: ${e.message}")
        }
    }

    private fun cancelRecordingNotification() {
        try {
            service.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        } catch (e: Exception) {
            Log.w(TAG, "Could not cancel recording notification: ${e.message}")
        }
    }

    // ==================== Replay ====================

    private suspend fun startReplay(request: CaptureRequest) {
        val id = request.replayRequestId
        val problem = when {
            System.currentTimeMillis() - id > REPLAY_REQUEST_MAX_AGE_MS -> "Replay request expired before the scanning service saw it"
            CaptureTaps.recorder != null -> "Stop recording before replaying a capture"
            else -> null
        }
        val file = request.replayFile?.let { CaptureStore.fileFor(service, it) }?.takeIf { it.isFile }
        if (problem != null || file == null) {
            repository.reportReplay(id, false, 0, 0, 0, problem ?: "Capture file not found")
            return
        }
        val previous = replayJob
        replayJob = scope.launch {
            previous?.cancelAndJoin()
            val sink = ServiceReplaySink(id)
            try {
                val capture = file.inputStream().use { CaptureCodec.read(it) }
                sink.total = capture.events.size
                CaptureTaps.replayActive = true
                // Start from a clean slate so rate limits and history left by live scanning
                // do not change what the capture produces
                service.bleDetectionHandler.clearHistory()
                service.wifiDetectionHandler.clearHistory()
                repository.reportReplay(id, true, 0, sink.total, 0, null)
                Log.i(TAG, "Replaying ${file.name}: ${sink.total} events at speed ${request.replaySpeed}")

                val result = CaptureReplayer.replay(capture.events, sink, request.replaySpeed)
                delay(REPLAY_TAIL_MS)

                val notes = listOfNotNull(
                    "Replayed ${result.replayed} events, ${sink.detections} detections stored",
                    "${result.skipped} diagnostic events (GNSS/ultrasonic) not replayed".takeIf { result.skipped > 0 },
                    "${capture.malformedLines} malformed lines skipped".takeIf { capture.malformedLines > 0 },
                    "${capture.unknownTypeLines} lines of unknown type skipped".takeIf { capture.unknownTypeLines > 0 },
                    "capture was cut short".takeIf { capture.truncated || capture.end == null },
                    "WiFi replayed by pattern matching only (rogue-AP analysis needs Android 13+)".takeIf { sink.wifiPatternOnly }
                )
                repository.reportReplay(id, false, sink.total, sink.total, sink.detections, notes.joinToString("; "))
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    repository.reportReplay(id, false, sink.done, sink.total, sink.detections, "Replay stopped")
                }
                throw e
            } catch (e: CaptureFormatException) {
                repository.reportReplay(id, false, 0, 0, 0, e.message ?: "Not a readable capture")
            } catch (e: Exception) {
                Log.e(TAG, "Replay failed", e)
                repository.reportReplay(id, false, sink.done, sink.total, sink.detections, "Replay failed: ${e.message}")
            } finally {
                sink.close()
                // Replayed devices must not linger in the handlers' live state
                service.bleDetectionHandler.clearHistory()
                service.wifiDetectionHandler.clearHistory()
                CaptureTaps.replayActive = false
                // The live tracker following history was cleared for the replay: load it back
                service.restoreTrackerSightings()
            }
        }
    }

    /** Feeds replayed events to the real detection path of the service. */
    private inner class ServiceReplaySink(private val requestId: Long) : CaptureReplaySink {
        var total = 0
        @Volatile var done = 0
        @Volatile var detections = 0
        @Volatile var wifiPatternOnly = false

        private var latitude: Double? = null
        private var longitude: Double? = null
        private var lastProgressReportAt = 0L

        // Cellular: private monitor on capture time, see CellularMonitor.beginReplaySession()
        private val cellClockBase = SystemClock.elapsedRealtime()
        @Volatile private var cellClock = cellClockBase
        private var cellMonitor: CellularMonitor? = null
        private var cellJob: Job? = null

        private suspend fun store(detection: Detection) {
            service.handleDetection(ReplayMarker.mark(detection))
            detections++
        }

        override suspend fun onBle(event: CaptureEvent.Ble, advertisingRate: Float) {
            val context = CaptureContexts.bleContext(event, advertisingRate, latitude, longitude)
            val result = service.bleDetectionHandler.handleDetection(context) ?: return
            store(result.detection)
        }

        override suspend fun onWifi(event: CaptureEvent.Wifi) {
            if (event.accessPoints.isEmpty()) return
            val handler = service.wifiDetectionHandler
            val lat = latitude
            val lon = longitude
            if (lat != null && lon != null) handler.updateLocation(lat, lon)

            val results = event.accessPoints.mapNotNull { ReplayWifiScanResults.create(it) }
            if (results.size == event.accessPoints.size) {
                val found = handler.processData(results)
                for ((detectionId, enriched) in handler.lastEnrichedResults) {
                    service.enrichedDataCache.putWifiSsidMatch(detectionId, enriched)
                }
                found.forEach { store(it) }
            } else {
                // This Android version cannot build platform ScanResult objects: run the
                // handler's SSID / OUI matching directly, without the rogue-AP monitor
                wifiPatternOnly = true
                for (ap in event.accessPoints) {
                    val match = handler.handlePatternMatching(
                        CaptureContexts.wifiContext(ap, lat, lon), event.accessPoints.size
                    ) ?: continue
                    match.enrichedData?.let { service.enrichedDataCache.putWifiSsidMatch(match.detection.id, it) }
                    store(match.detection)
                }
            }
        }

        override suspend fun onCell(event: CaptureEvent.Cell) {
            val monitor = cellMonitor ?: startCellMonitor()
            cellClock = cellClockBase + event.t
            val lat = latitude
            val lon = longitude
            if (lat != null && lon != null) monitor.updateLocation(lat, lon, cellClock)
            monitor.processSnapshot(
                CellularMonitor.CellSnapshot(
                    timestamp = cellClock,
                    cellId = event.cellId,
                    lac = event.lac,
                    tac = event.tac,
                    mcc = event.mcc,
                    mnc = event.mnc,
                    signalStrength = event.signalDbm,
                    networkType = event.networkType,
                    latitude = lat,
                    longitude = lon
                )
            )
        }

        private fun startCellMonitor(): CellularMonitor {
            val monitor = CellularMonitor(service.applicationContext, null)
            monitor.beginReplaySession { cellClock }
            cellMonitor = monitor
            cellJob = scope.launch {
                val finished = HashSet<String>()
                monitor.anomalies.collect { anomalies ->
                    for (anomaly in anomalies) {
                        if (anomaly.id in finished) continue
                        val evaluation = service.cellularDetectionHandler.evaluateAnomaly(anomaly)
                        // A deferred (rate-limited) anomaly is evaluated again on the next emission
                        if (!evaluation.isFinal) continue
                        finished.add(anomaly.id)
                        monitor.markAnomalyHandled(anomaly.id)
                        val detection = evaluation.detectionOrNull ?: continue
                        anomaly.analysis?.let { service.enrichedDataCache.putCellular(detection.id, it) }
                        store(detection.copy(macAddress = "replay_${anomaly.id}"))
                    }
                }
            }
            return monitor
        }

        override suspend fun onLocation(event: CaptureEvent.Location) {
            latitude = event.latitude
            longitude = event.longitude
        }

        override suspend fun onProgress(done: Int, total: Int) {
            this.done = done
            val now = SystemClock.elapsedRealtime()
            if (now - lastProgressReportAt >= STATUS_INTERVAL_MS) {
                lastProgressReportAt = now
                repository.reportReplay(requestId, true, done, total, detections, null)
            }
        }

        fun close() {
            cellJob?.cancel()
            cellJob = null
            try {
                cellMonitor?.destroy()
            } catch (e: Exception) {
                Log.w(TAG, "Replay cellular monitor cleanup failed: ${e.message}")
            }
            cellMonitor = null
        }
    }
}

/**
 * Builds platform WiFi scan results for a replay. `ScanResult()` is public from API 33;
 * below that it is a hidden constructor, tried reflectively. When neither works the replay
 * falls back to pattern matching without platform objects.
 */
internal object ReplayWifiScanResults {
    @Volatile private var unsupported = false

    @Suppress("DEPRECATION")
    fun create(ap: CaptureWifiAp): android.net.wifi.ScanResult? {
        if (unsupported) return null
        val result = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                android.net.wifi.ScanResult()
            } else {
                android.net.wifi.ScanResult::class.java.getDeclaredConstructor().newInstance()
            }
        } catch (t: Throwable) {
            unsupported = true
            return null
        }
        result.SSID = ap.ssid
        result.BSSID = ap.bssid
        result.level = ap.level
        result.frequency = ap.frequency
        result.capabilities = ap.capabilities
        // Microseconds since boot, as the platform fills it in
        result.timestamp = SystemClock.elapsedRealtime() * 1000L
        return result
    }
}
