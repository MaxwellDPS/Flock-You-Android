package com.flockyou.shannon

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.StructPollfd
import android.system.OsConstants
import android.util.Log
import androidx.core.content.ContextCompat
import com.flockyou.shannon.sdm.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Monitors the Samsung Shannon modem diagnostic interface (/dev/umts_dm0)
 * for signalling events that indicate IMSI catcher presence. The session asks for NAS /
 * layer-3 messages and LTE RRC messages; of RRC only the connection release and the security
 * mode command are decoded ([LteRrcParser]). [ShannonAnomalyRules] decides which events are anomalies.
 *
 * This monitor follows the same lifecycle pattern as CellularMonitor:
 * - Constructor takes a Context and optional error callback
 * - startMonitoring() / stopMonitoring() / destroy() lifecycle
 * - Exposes StateFlows for status, anomalies, and statistics
 *
 * The monitor runs a read loop on Dispatchers.IO that:
 * 1. Opens /dev/umts_dm0 read-write
 * 2. Starts an SDM session limited to NAS / layer-3 signalling ([SdmCommands]); the modem
 *    sends nothing until a client does this
 * 3. Feeds the bytes it reads to SdmFrameParser for frame reassembly
 * 4. Passes signalling frames to NasMessageParser for event extraction
 * 5. Converts security-relevant events into ShannonAnomaly objects
 *
 * If the node can only be opened read-only the monitor still listens and uses whatever
 * another client's session delivers. With no session running the read ends at once: that is
 * reported once as "no write access" ([ShannonDiagStatus.NO_WRITE_ACCESS]) and re-checked
 * every 30 minutes. [ShannonCapabilityDetector] requires write access before the monitor is
 * started at all, so this path is only reached when its access check passed and the
 * read-write open was refused all the same.
 *
 * The monitor never gives up while it is started. Faults back off exponentially (5 s up to
 * 15 min, [ShannonReconnectTracker]); airplane mode off, a radio power / service state
 * change and a SIM state change ask for an earlier attempt, at most one per minute.
 */
class ShannonDiagMonitor(
    private val context: Context,
    private val errorCallback: ((String, String) -> Unit)? = null
) {
    companion object {
        private const val TAG = "ShannonDiagMonitor"
        private const val DIAG_DEVICE_PATH = "/dev/umts_dm0"
        private const val READ_BUFFER_SIZE = 4096
        /** poll() timeout: also how quickly a cancelled reader notices */
        private const val POLL_TIMEOUT_MS = 1_000
        private const val EMPTY_READ_PAUSE_MS = 100L
        /** Longest a new run waits for the previous run's stop commands (a node write can block) */
        private const val STOP_JOIN_TIMEOUT_MS = 5_000L
        /** Init stops the vendor log daemon after the property changes; it must be gone before the node is opened */
        private const val DAEMON_STOP_WAIT_MS = 1_000L
        private const val STATS_LOG_INTERVAL_MS = 15 * 60 * 1000L
        private const val STATS_PUBLISH_INTERVAL_MS = 1_000L
        private const val DETECTOR_NAME = "Shannon Diagnostics"

        // Protected system broadcasts; the two telephony ones are @SystemApi constants
        // (Intent.ACTION_SIM_STATE_CHANGED, Intent.ACTION_SERVICE_STATE).
        private const val ACTION_SIM_STATE_CHANGED = "android.intent.action.SIM_STATE_CHANGED"
        private const val ACTION_SERVICE_STATE = "android.intent.action.SERVICE_STATE"
    }

    // ==================== Public State ====================

    private val _status = MutableStateFlow(ShannonDiagStatus.IDLE)
    val status: StateFlow<ShannonDiagStatus> = _status.asStateFlow()

    /** Why the monitor is not capturing, in plain language; null while it is. */
    private val _statusDetail = MutableStateFlow<String?>(null)
    val statusDetail: StateFlow<String?> = _statusDetail.asStateFlow()

    private val _events = MutableSharedFlow<NasSignalingEvent>(
        replay = 0,
        extraBufferCapacity = 64
    )
    val events: SharedFlow<NasSignalingEvent> = _events.asSharedFlow()

    // Rule state, anomalies and signalling log, behind one lock
    private val history = ShannonHistory()
    val anomalies: StateFlow<List<ShannonAnomaly>> = history.anomalies

    private val _statistics = MutableStateFlow(ShannonDiagStatistics())
    val statistics: StateFlow<ShannonDiagStatistics> = _statistics.asStateFlow()

    // ==================== Internal State ====================

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var readJob: Job? = null

    // Reader and stop thread of the run that stopMonitoring() just ended. The next run waits
    // for both, so the old run's SDM stop sequence cannot land on the new session.
    @Volatile private var previousReadJob: Job? = null
    @Volatile private var stopThread: Thread? = null
    private val frameParser = SdmFrameParser()
    private val nasParser = NasMessageParser()
    private val rrcParser = LteRrcParser()
    private val homeNetworks = HomeNetworkSource(context)
    private val nrRrcSampler = com.flockyou.shannon.sdm.RecordSampler()
    private val nrRrcParser = com.flockyou.shannon.sdm.NrRrcParser()
    private val modemLogDaemon = ShannonModemLogDaemon.create(context)

    // Said with the status while the vendor log daemon may be reading the node too
    @Volatile
    private var sharedNote: String? = null
    private val reconnect = ShannonReconnectTracker(DIAG_DEVICE_PATH)

    // Open diagnostic stream, kept so stopMonitoring() can close it and unblock read()
    @Volatile
    private var activeStream: RandomAccessFile? = null

    // Progress lines written so far (they thin out after the first few; see ShannonHeartbeat)
    @Volatile
    private var heartbeatsLogged = 0

    // Received frames by (group, command), for the statistics line; reader coroutine only
    private val frameTally = ShannonFrameTally()

    // Per-frame hook for the parser: count the type, keep only frames this app decodes
    private val countAndSelect: (Int, Int) -> Boolean = { group, command ->
        frameTally.add(group, command)
        SdmFrame.isSignaling(group, command)
    }
    private var lastStatsPublishAt = 0L

    // Last session-end cause written to the log (one line per distinct cause)
    @Volatile
    private var lastLoggedEndCause: String? = null

    // True when the open stream accepted the session start commands
    @Volatile
    private var sessionStarted = false

    // Wakes the wait between attempts (radio events); conflated, so events never queue up
    private val retryRequests = Channel<String>(Channel.CONFLATED)
    @Volatile private var waitingHealth: DiagHealth? = null
    @Volatile private var lastAttemptElapsedMs = 0L
    private var radioEventReceiver: BroadcastReceiver? = null

    private var eventsParsed = 0L
    private var lastStatsLogMs = 0L
    private var loggedFirstFrame = false

    // ==================== Lifecycle ====================

    fun startMonitoring() {
        // Only a live reader counts: a stopped run's last status write must not block a restart
        if (readJob?.isActive == true && (
            _status.value == ShannonDiagStatus.ACTIVE ||
            _status.value == ShannonDiagStatus.READ_ONLY ||
            _status.value == ShannonDiagStatus.STARTING)) {
            Log.w(TAG, "Already monitoring or starting")
            return
        }

        val capability = ShannonCapabilityDetector.detect()
        if (capability != ShannonCapabilityDetector.ShannonStatus.AVAILABLE) {
            _status.value = ShannonDiagStatus.UNAVAILABLE
            _statusDetail.value = "Unavailable: ${capability.displayName}"
            Log.w(TAG, "Shannon diagnostics unavailable: ${capability.displayName}")
            errorCallback?.invoke(DETECTOR_NAME, "Unavailable: ${capability.displayName}")
            return
        }

        // Also the way to retry at once while waiting (restart of the diag channel)
        _status.value = ShannonDiagStatus.STARTING
        _statusDetail.value = null
        modemLogDaemon.wanted = true
        registerRadioEventReceiver()
        startReadLoop()
    }

    fun stopMonitoring() {
        unregisterRadioEventReceiver()
        // Cancelling the reader also ends the retry loop: no attempt follows a stop
        val job = readJob
        job?.cancel()
        readJob = null
        if (job != null) previousReadJob = job
        waitingHealth = null
        val stream = activeStream
        activeStream = null
        if (stream != null) {
            // Off the caller's thread (a write to the node can block) and not on [scope],
            // which destroy() cancels straight after this call.
            stopThread = thread(name = "shannon-diag-stop") {
                if (sessionStarted) {
                    try {
                        for (packet in SdmCommands.stopSequence()) stream.write(packet)
                    } catch (_: Exception) {}
                    sessionStarted = false
                }
                // read() blocks and ignores coroutine cancellation. Closing the stream makes
                // the blocked read throw, so the IO thread and file descriptor are released
                // now instead of whenever the modem next sends a byte.
                try { stream.close() } catch (_: Exception) {}
            }
        }
        _status.value = ShannonDiagStatus.IDLE
        _statusDetail.value = null
        Log.d(TAG, "Shannon diagnostic monitoring stopped")
    }

    /**
     * The user turned the feature off: give the node back to the vendor's modem log daemon.
     * Call after [stopMonitoring]. No-op when this app did not stop the daemon.
     */
    fun releaseModemLogDaemon() {
        modemLogDaemon.wanted = false
        val reader = previousReadJob
        val stopping = stopThread
        scope.launch {
            // After this app's own stop commands, which would end the daemon's new session
            reader?.join()
            stopping?.join(STOP_JOIN_TIMEOUT_MS)
            if (modemLogDaemon.restore()) Log.w(TAG, "Vendor modem log daemon switched back on")
        }
    }

    /**
     * Forget every anomaly, signalling note, rule state and cell seen. For the purge paths: the service's
     * copies refill from here.
     */
    fun clearHistory() = history.clear {
        rrcParser.forgetCells()
        _statistics.value = _statistics.value.copy(anomalyCount = 0, recentSignalling = emptyList())
    }

    fun destroy() {
        stopMonitoring()
        scope.cancel()
        Log.d(TAG, "Shannon diagnostic monitor destroyed")
    }

    /**
     * Ask for an attempt before the current wait is over. Called for radio events; ignored
     * unless the monitor is waiting and the last attempt is old enough
     * ([ShannonReconnectTracker.eventRetryAllowed]).
     */
    fun requestRetry(reason: String) {
        val health = waitingHealth ?: return
        val sinceLastAttempt = SystemClock.elapsedRealtime() - lastAttemptElapsedMs
        if (!ShannonReconnectTracker.eventRetryAllowed(health, sinceLastAttempt)) return
        retryRequests.trySend(reason)
    }

    private fun registerRadioEventReceiver() {
        if (radioEventReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_AIRPLANE_MODE_CHANGED ->
                        if (!intent.getBooleanExtra("state", false)) requestRetry("airplane mode off")
                    ACTION_SIM_STATE_CHANGED -> {
                        scope.launch { homeNetworks.noteRegistrations() }
                        requestRetry("SIM state change")
                    }
                    ACTION_SERVICE_STATE -> {
                        scope.launch { homeNetworks.noteRegistrations() }
                        requestRetry("radio service state change")
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            addAction(ACTION_SIM_STATE_CHANGED)
            addAction(ACTION_SERVICE_STATE)
        }
        try {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            radioEventReceiver = receiver
        } catch (e: Exception) {
            // Timed retries still run
            Log.w(TAG, "Radio event receiver not registered: ${e.message}")
        }
    }

    private fun unregisterRadioEventReceiver() {
        val receiver = radioEventReceiver ?: return
        radioEventReceiver = null
        try { context.unregisterReceiver(receiver) } catch (_: Exception) {}
    }

    // ==================== Read Loop ====================

    private fun startReadLoop() {
        val previous = readJob ?: previousReadJob
        previous?.cancel()
        previousReadJob = null
        val stopping = stopThread
        stopThread = null
        readJob = scope.launch {
            // Off then on again in quick succession: the stopped run still has the node for a
            // moment (its reader notices the cancel within one poll timeout, its stop thread
            // is writing the SDM stop sequence). Opening before both are done would let that
            // stop sequence end this run's session.
            previous?.join()
            stopping?.join(STOP_JOIN_TIMEOUT_MS)
            frameParser.reset()
            nasParser.reset()
            endHistorySession()
            claimNode()
            while (isActive) {
                lastAttemptElapsedMs = SystemClock.elapsedRealtime()
                val end = try {
                    runSession()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Unexpected error in Shannon read loop: ${e.message}", e)
                    DiagSessionEnd.Ended(DiagAccess.READ_WRITE, sessionStarted = false, bytesRead = 0L,
                        error = e.message ?: e.javaClass.simpleName)
                }
                if (!isActive) break

                val decision = reconnect.onSessionEnd(end)
                publish(decision)
                frameParser.reset()
                nasParser.reset()
                endHistorySession()

                // Wait out the delay, or less when a radio event asks for an attempt
                waitingHealth = decision.health
                val wokenBy = withTimeoutOrNull(decision.delayMs) { retryRequests.receive() }
                waitingHealth = null
                if (wokenBy != null) Log.i(TAG, "Retrying after $wokenBy")
            }
        }
    }

    /** Stop the vendor's log daemon, the other reader of the node, where the image allows it. */
    private suspend fun claimNode() {
        val claim = modemLogDaemon.claim() ?: return
        sharedNote = if (claim == ShannonModemLogDaemon.Claim.SHARED) ShannonModemLogDaemon.SHARED_NOTE else null
        Log.w(TAG, "Vendor modem log daemon: $claim")
        if (claim == ShannonModemLogDaemon.Claim.JUST_STOPPED) delay(DAEMON_STOP_WAIT_MS)
    }

    /** One state change = one log line and one health report; repeats stay quiet. */
    private fun publish(decision: DiagRetryDecision) {
        _status.value = when (decision.health) {
            DiagHealth.NO_WRITE_ACCESS -> ShannonDiagStatus.NO_WRITE_ACCESS
            DiagHealth.NO_DATA -> ShannonDiagStatus.NO_DATA
            DiagHealth.ACCESS_DENIED -> ShannonDiagStatus.UNAVAILABLE
            DiagHealth.RECONNECTING -> ShannonDiagStatus.RECONNECTING
        }
        _statusDetail.value = decision.reason
        if (decision.announce) {
            Log.w(TAG, "${decision.reason} Next check in ${decision.delayMs / 1000}s or on a radio event.")
            errorCallback?.invoke(DETECTOR_NAME, decision.reason)
        } else {
            Log.d(TAG, "${decision.reason} (attempt ${reconnect.failures}, next in ${decision.delayMs / 1000}s)")
        }
        updateStatistics()
    }

    /** Open the node, read until the stream ends, and say how it ended. */
    private fun CoroutineScope.runSession(): DiagSessionEnd {
        val (stream, access) = try {
            openDevice()
        } catch (e: SecurityException) {
            return DiagSessionEnd.OpenFailed(permissionDenied = true, message = e.message)
        } catch (e: IOException) {
            return DiagSessionEnd.OpenFailed(permissionDenied = isPermissionDenied(e), message = e.message)
        }
        activeStream = stream
        var bytesTotal = 0L
        try {
            if (!isActive) return DiagSessionEnd.Ended(access, sessionStarted, 0L)
            // A node opened for writing whose start commands could not be written only listens,
            // like a read-only open. "Active" comes with the first byte.
            val logging = access == DiagAccess.READ_WRITE && sessionStarted
            _status.value = ShannonSessionStatus.onOpen(logging, _status.value)
            if (logging) {
                if (_status.value != ShannonDiagStatus.NO_DATA) _statusDetail.value = sharedNote
                Log.i(TAG, "Connected to Shannon diagnostic interface")
            } else if (access == DiagAccess.READ_WRITE) {
                _statusDetail.value = "The SDM start commands could not be written; listening only."
            }

            val buffer = ByteArray(READ_BUFFER_SIZE)
            val fd = stream.fd
            val pollFd = StructPollfd().apply { this.fd = fd; events = OsConstants.POLLIN.toShort() }
            val pollFds = arrayOf(pollFd)
            var lastDataAt = SystemClock.elapsedRealtime()
            var noDataAnnounced = false
            var emptyReads = 0L
            // Refreshes of the item selections: time of the last one, and how many went unanswered
            var lastRefreshAt = lastDataAt
            var unansweredRefreshes = 0
            var refreshes = 0L
            val sessionOpenedAt = SystemClock.elapsedRealtime()
            var lastHeartbeatAt = sessionOpenedAt
            while (isActive) {
                // Unconditional progress line: a release build has no other way to show
                // whether bytes arrive, and whether they frame, without lucky log timing
                val tickNow = SystemClock.elapsedRealtime()
                if (tickNow - lastHeartbeatAt >= ShannonHeartbeat.intervalMs(heartbeatsLogged)) {
                    lastHeartbeatAt = tickNow
                    heartbeatsLogged++
                    Log.w(TAG, ShannonHeartbeat.line(
                        openForMs = tickNow - sessionOpenedAt,
                        access = access,
                        sessionStarted = sessionStarted,
                        bytes = bytesTotal,
                        framesDecoded = frameParser.framesDecoded,
                        framesCorrupt = frameParser.framesCorrupt,
                        emptyReads = emptyReads,
                        refreshes = refreshes
                    ))
                    // Counters and frame types on the same cadence: the first stats line is
                    // written after a single read, so it says little about a running session
                    updateStatistics()
                    logStatistics(_statistics.value, force = true)
                }
                // The node's read() does not block until data arrives: it returns 0 when no
                // frame is queued, which Java's stream read() reports as end of stream. Wait
                // with poll() and read through Os, where 0 simply means "nothing yet".
                pollFd.revents = 0
                val ready = try {
                    Os.poll(pollFds, POLL_TIMEOUT_MS)
                } catch (e: ErrnoException) {
                    if (e.errno == OsConstants.EINTR) continue
                    return endWithCause(access, bytesTotal, "poll failed: ${errnoText(e)}")
                }
                if (!isActive) break

                val revents = pollFd.revents.toInt()
                val closedBits = OsConstants.POLLERR or OsConstants.POLLHUP or OsConstants.POLLNVAL
                if (revents and closedBits != 0 && revents and OsConstants.POLLIN == 0) {
                    return endWithCause(
                        access, bytesTotal, "node closed by the driver (poll revents=0x${revents.toString(16)})"
                    )
                }

                val bytesRead = if (ready > 0 && revents and OsConstants.POLLIN != 0) {
                    try {
                        Os.read(fd, buffer, 0, buffer.size)
                    } catch (e: ErrnoException) {
                        if (e.errno == OsConstants.EINTR || e.errno == OsConstants.EAGAIN) 0
                        else return endWithCause(access, bytesTotal, "read failed: ${errnoText(e)}")
                    } catch (e: IOException) {
                        return endWithCause(access, bytesTotal, "read failed: ${e.message ?: "I/O error"}")
                    }
                } else 0

                if (bytesRead <= 0) {
                    flushOverdue()
                    // Readable but empty (for example another reader took the frame): no spin
                    if (ready > 0) {
                        emptyReads++
                        Thread.sleep(EMPTY_READ_PAUSE_MS)
                    }
                    val silentFor = SystemClock.elapsedRealtime() - lastDataAt
                    if (logging) {
                        val sinceRefresh = SystemClock.elapsedRealtime() - lastRefreshAt
                        when (ShannonStreamRefresh.action(silentFor, sinceRefresh, unansweredRefreshes)) {
                            ShannonStreamRefresh.Action.REFRESH -> {
                                try {
                                    for (packet in SdmCommands.refreshSequence()) stream.write(packet)
                                } catch (e: IOException) {
                                    return endWithCause(access, bytesTotal, "item selection refresh failed: ${e.message ?: "I/O error"}")
                                }
                                lastRefreshAt = SystemClock.elapsedRealtime()
                                unansweredRefreshes++
                                refreshes++
                            }
                            ShannonStreamRefresh.Action.RESTART -> {
                                val cause = "the modem stopped answering item selections ($unansweredRefreshes in a row, " +
                                    "no byte for ${silentFor / 1000}s)"
                                logEndCause(access, bytesTotal, cause)
                                return silentSessionEnd(access, sessionStarted, bytesTotal, cause)
                            }
                            ShannonStreamRefresh.Action.NONE -> Unit
                        }
                    }
                    when (ShannonNoDataWatch.action(silentFor, noDataAnnounced || bytesTotal > 0L)) {
                        ShannonNoDataWatch.Action.ANNOUNCE -> {
                            noDataAnnounced = true
                            val readOnly = access == DiagAccess.READ_ONLY
                            val reason = ShannonNoDataWatch.reason(access, sessionStarted, DIAG_DEVICE_PATH)
                            _status.value = if (readOnly) ShannonDiagStatus.NO_WRITE_ACCESS else ShannonDiagStatus.NO_DATA
                            _statusDetail.value = reason
                            if (reconnect.announceOnce(if (readOnly) DiagHealth.NO_WRITE_ACCESS else DiagHealth.NO_DATA)) {
                                Log.w(TAG, "$reason No bytes in ${silentFor / 1000}s, empty reads=$emptyReads. Still listening.")
                                errorCallback?.invoke(DETECTOR_NAME, reason)
                            }
                            updateStatistics()
                        }
                        ShannonNoDataWatch.Action.RESTART -> {
                            // Only a session that never produced anything is restarted this
                            // way; a quiet modem after real data is normal (idle radio)
                            if (bytesTotal == 0L) {
                                return DiagSessionEnd.Ended(access, sessionStarted, 0L, noData = true)
                            }
                        }
                        ShannonNoDataWatch.Action.NONE -> Unit
                    }
                    continue
                }
                lastDataAt = SystemClock.elapsedRealtime()
                history.streamData(lastDataAt)
                unansweredRefreshes = 0

                if (bytesTotal == 0L) {
                    // Frame header bytes only (sync, length, type): enough to check framing
                    Log.w(TAG, "First modem data on this session: $bytesRead bytes, head=" +
                        ShannonHeartbeat.hexHead(buffer, bytesRead))
                    reconnect.onDataReceived()
                    // Also back from "no data" when the first byte comes late
                    _status.value = ShannonSessionStatus.onFirstData(logging)
                    if (logging) _statusDetail.value = sharedNote
                    if (access == DiagAccess.READ_ONLY) {
                        _statusDetail.value = "Listening read-only to a session started by another client"
                        Log.w(TAG, "Receiving modem diagnostics read-only (another client's session)")
                    }
                }
                bytesTotal += bytesRead

                // Frame the bytes. Every frame is counted by type, but only signalling frames
                // are materialised: the rest (trace records, hundreds a second on some modems)
                // are skipped by their length field without copying the body.
                val frames = frameParser.feed(buffer, 0, bytesRead, countAndSelect)

                var gotEvent = false
                for (frame in frames) {
                    val found = if (frame.command == SdmFrameParser.LTE_RRC_OTA_PACKET &&
                        frame.group == SdmFrameParser.GROUP_LTE
                    ) {
                        rrcParser.parseAll(frame).also {
                            rrcParser.servingCell(frame.radioId)?.let { cell -> history.servingCell(frame.radioId, cell) }
                        }
                    } else if (frame.command == SdmFrameParser.COMMON_NR_RRC_SIGNALING_INFO &&
                        frame.group == SdmFrameParser.GROUP_COMMON
                    ) {
                        // The sampler stays: the record layout was worked out on one modem only
                        nrRrcSampler.note(frame.payload)
                        listOfNotNull(nrRrcParser.parseRecord(frame.payload, frame.timestamp, frame.radioId))
                    } else {
                        listOfNotNull(nasParser.parse(frame)?.let(::withHomeNetwork))
                    }
                    for (event in found) {
                        eventsParsed++
                        gotEvent = true
                        _events.tryEmit(event)
                        processEvent(event, lastDataAt)
                    }
                }
                // After the messages just read: the outcome may be among them
                flushOverdue()

                // Counters move on every read; publishing them once a second is enough
                val statsNow = SystemClock.elapsedRealtime()
                if (gotEvent || frames.isNotEmpty() || statsNow - lastStatsPublishAt >= STATS_PUBLISH_INTERVAL_MS) {
                    lastStatsPublishAt = statsNow
                    updateStatistics()
                }
            }
            return DiagSessionEnd.Ended(access, sessionStarted, bytesTotal)
        } finally {
            // If stopMonitoring() took the stream it sends the stop commands and closes it.
            if (activeStream === stream) {
                activeStream = null
                // Cancelled before stopMonitoring() could see this stream (it was still being
                // opened): the session this run started is ended here, not left logging.
                if (!isActive && sessionStarted) {
                    try {
                        for (packet in SdmCommands.stopSequence()) stream.write(packet)
                    } catch (_: Exception) {}
                    sessionStarted = false
                }
                try { stream.close() } catch (_: Exception) {}
            }
        }
    }

    /**
     * Open the diagnostic node and start the SDM session. Falls back to a read-only open
     * when the node cannot be opened for writing; throws when it cannot be opened at all.
     */
    private fun openDevice(): Pair<RandomAccessFile, DiagAccess> {
        sessionStarted = false
        val stream = try {
            RandomAccessFile(DIAG_DEVICE_PATH, "rw")
        } catch (e: IOException) {
            Log.d(TAG, "Cannot open $DIAG_DEVICE_PATH for writing (${e.message}); trying read-only")
            return RandomAccessFile(DIAG_DEVICE_PATH, "r") to DiagAccess.READ_ONLY
        }
        try {
            for (packet in SdmCommands.startSequence()) stream.write(packet)
            sessionStarted = true
            Log.w(TAG, "SDM session started (NAS and LTE RRC signalling items only)")
        } catch (e: IOException) {
            Log.w(TAG, "Could not send SDM start commands: ${e.message}")
        }
        return stream to DiagAccess.READ_WRITE
    }

    /** A session ended by an error: one warning line per distinct cause, visible in release builds. */
    private fun endWithCause(access: DiagAccess, bytesTotal: Long, cause: String): DiagSessionEnd {
        logEndCause(access, bytesTotal, cause)
        return DiagSessionEnd.Ended(access, sessionStarted, bytesTotal, error = cause)
    }

    private fun logEndCause(access: DiagAccess, bytesTotal: Long, cause: String) {
        if (cause != lastLoggedEndCause) {
            lastLoggedEndCause = cause
            Log.w(TAG, "SDM session ended: $cause (access=$access, sessionStarted=$sessionStarted, bytes=$bytesTotal)")
        }
    }

    private fun errnoText(e: ErrnoException): String = "${OsConstants.errnoName(e.errno) ?: e.errno} (${e.message})"

    private fun isPermissionDenied(e: IOException): Boolean {
        if ((e.cause as? ErrnoException)?.errno == OsConstants.EACCES) return true
        val message = e.message ?: return false
        return message.contains("EACCES") || message.contains("Permission denied", ignoreCase = true)
    }

    // ==================== Event Processing ====================

    /** An LTE request for the IMSI is told whose tower it came from; every other event is left as it is. */
    private fun withHomeNetwork(event: NasSignalingEvent): NasSignalingEvent {
        if (event !is NasSignalingEvent.IdentityRequest ||
            event.identityType != IdentityType.IMSI || event.authType != AuthType.LTE
        ) return event
        return event.copy(homeNetwork = homeNetworks.isHome(rrcParser.towerPlmns(event.radioId)))
            .also { it.radioId = event.radioId } // not part of what copy() copies
    }

    /** [arrivedAtMs]: elapsedRealtime of the read that delivered it; a correction of the clock does not move it. */
    private fun processEvent(event: NasSignalingEvent, arrivedAtMs: Long) {
        history.record(event, arrivedAtMs) { note, found ->
            // Log.i is stripped from release builds (proguard-rules.pro), so this is a warning like the statistics line
            Log.w(TAG, "SDM signalling: ${note.message} -> ${note.outcome}")
            found.forEach(::logAnomaly)
        }
    }

    /**
     * A held IMSI request whose outcome is overdue is reported at its full rating. Its wait is
     * measured on elapsedRealtime; the wait for system information still uses the wall clock.
     */
    private fun flushOverdue() {
        val wallClock = System.currentTimeMillis()
        flushSystemInformation(wallClock)
        released(history.flushOverdue(SystemClock.elapsedRealtime(), wallClock))
    }

    /** A cell's system information whose scheduled SIB5 did not come by [until] is judged without it. */
    private fun flushSystemInformation(until: Long) {
        val events = rrcParser.flush(until)
        for (event in events) {
            eventsParsed++
            _events.tryEmit(event)
            processEvent(event, SystemClock.elapsedRealtime())
        }
        if (events.isNotEmpty()) updateStatistics()
    }

    private fun endHistorySession() {
        flushSystemInformation(Long.MAX_VALUE)
        released(history.endSession(System.currentTimeMillis()))
        // The next session may start on another cell
        rrcParser.endSession()
    }

    private fun released(anomalies: List<ShannonAnomaly>) {
        if (anomalies.isEmpty()) return
        anomalies.forEach(::logAnomaly)
        updateStatistics()
    }

    private fun logAnomaly(anomaly: ShannonAnomaly) {
        Log.w(TAG, "SHANNON ANOMALY: ${anomaly.type.displayName} - ${anomaly.description}")
    }

    private fun updateStatistics() {
        val seen = nasParser.pdusSeen
        val stats = history.read { anomalyCount, notes ->
            ShannonDiagStatistics(
                framesDecoded = frameParser.framesDecoded,
                bytesProcessed = frameParser.bytesProcessed,
                framesCorrupt = frameParser.framesCorrupt,
                anomalyCount = anomalyCount,
                isActive = _status.value == ShannonDiagStatus.ACTIVE || _status.value == ShannonDiagStatus.READ_ONLY,
                sessionStarted = sessionStarted,
                lteNasPdus = seen[NasPduLocator.Layout.EPS_MM] ?: 0L,
                nrNasPdus = seen[NasPduLocator.Layout.FIVEG_MM] ?: 0L,
                gsmUmtsPdus = (seen[NasPduLocator.Layout.GSM_MM] ?: 0L) + (seen[NasPduLocator.Layout.GSM_RR] ?: 0L),
                eventsParsed = eventsParsed,
                lteRrcPdus = rrcParser.pdusSeen,
                lteRrcDlDcchPdus = rrcParser.dlDcchSeen,
                lteRrcSysInfoPdus = rrcParser.bcchDlSchSeen,
                lteRrcChannels = rrcParser.channelSummary(),
                lastNasPduAtMs = nasParser.lastPduWallClockMs,
                recentSignalling = notes
            ).also { _statistics.value = it }
        }
        logStatistics(stats)
    }

    /**
     * Counters only, at warning level so they survive release log stripping: the one way to
     * tell from a device log whether the modem is delivering frames this parser understands.
     */
    private fun logStatistics(stats: ShannonDiagStatistics, force: Boolean = false) {
        val now = System.currentTimeMillis()
        val first = !loggedFirstFrame && stats.framesDecoded > 0
        if (!force && !first && now - lastStatsLogMs < STATS_LOG_INTERVAL_MS) return
        if (stats.framesDecoded == 0L && stats.framesCorrupt == 0L) return
        loggedFirstFrame = loggedFirstFrame || first
        lastStatsLogMs = now
        Log.w(TAG, "SDM stats: bytes=${stats.bytesProcessed} frames=${stats.framesDecoded} " +
                "rejected=${stats.framesCorrupt} lteNas=${stats.lteNasPdus} nrNas=${stats.nrNasPdus} " +
                "gsmUmts=${stats.gsmUmtsPdus} lteRrc=${stats.lteRrcPdus} lteRrcDlDcch=${stats.lteRrcDlDcchPdus} lteRrcSysInfo=${stats.lteRrcSysInfoPdus} " +
                "rrcDecoded=${rrcParser.schemaDecoded} rrcUndecodable=${rrcParser.schemaUndecodable} " +
                "rrcSchema=${rrcParser.schemaAvailable} rrcKinds(channel/direction:count)=[${stats.lteRrcChannels}] " +
                "rrcFirst=[${rrcParser.sampleSummary()}] nrRrc=${nrRrcSampler.seen} nrRrcDlDcch=${nrRrcParser.dlDcchSeen} nrRrcSecurityMode=${nrRrcParser.securityModeCommands} " +
                "nrRrcKinds(first two bytes:count)=[${nrRrcSampler.kinds()}] nrRrcFirst=[${nrRrcSampler.samples()}] events=${stats.eventsParsed} anomalies=${stats.anomalyCount} " +
                "lastNasAgeS=${stats.lastNasPduAtMs?.let { (now - it) / 1000 } ?: "none"} " +
                "types(group/command:count)=${frameTally.summary()}")
        nrRrcSampler.shapeLines().forEachIndexed { i, line -> Log.w(TAG, "SDM nrRrc shapes ${i + 1}: $line") }
    }
}

// ==================== Data Classes ====================

enum class ShannonDiagStatus(val displayName: String) {
    IDLE("Idle"),
    STARTING("Starting"),
    ACTIVE("Active"),
    /** Node open read-only; data arrives only while another client has a session running */
    READ_ONLY("Listening read-only"),
    /** Read access only and no session running: a diagnostic session cannot be started */
    NO_WRITE_ACCESS("No write access"),
    /** Node open and session requested, but the modem sends nothing */
    NO_DATA("No data from modem"),
    RECONNECTING("Reconnecting"),
    UNAVAILABLE("Unavailable"),
    ERROR("Error")
}

enum class ShannonAnomalyType(val displayName: String) {
    NULL_CIPHER("Null Cipher Negotiated"),
    IMSI_PAGING("IMSI Identity Request"),
    DEVICE_IDENTITY_REQUEST("Device Identity Requested Unprotected"),
    NULL_INTEGRITY("No Integrity Protection Negotiated"),
    SILENT_SMS("Silent SMS Received"),
    FORCED_2G("Forced 2G Redirect"),
    LEGACY_PRIORITY("Cell Ranks 2G/3G Above 4G"),
    NO_RESELECTION_INFO("Cell Broadcasts No Reselection Settings"),
    AUTH_ANOMALY("Authentication Anomaly")
}

enum class ShannonSeverity(val displayName: String) {
    CRITICAL("Critical"),
    HIGH("High"),
    MEDIUM("Medium"),
    LOW("Low")
}

data class ShannonAnomaly(
    val id: String,
    val timestamp: Long,
    val type: ShannonAnomalyType,
    val severity: ShannonSeverity,
    val confidence: Float,
    val description: String,
    val details: Map<String, String> = emptyMap()
)

data class ShannonDiagStatistics(
    val framesDecoded: Long = 0L,
    val bytesProcessed: Long = 0L,
    val framesCorrupt: Long = 0L,
    val anomalyCount: Int = 0,
    val isActive: Boolean = false,
    /** True when this app started the SDM session itself (node opened read-write) */
    val sessionStarted: Boolean = false,
    /** Signalling PDUs unwrapped from SDM records, by protocol family */
    val lteNasPdus: Long = 0L,
    val nrNasPdus: Long = 0L,
    val gsmUmtsPdus: Long = 0L,
    /** LTE RRC records received (all channels), and of those the downlink DL-DCCH messages looked into */
    val lteRrcPdus: Long = 0L,
    val lteRrcDlDcchPdus: Long = 0L,
    /** LTE system information messages (BCCH-DL-SCH) */
    val lteRrcSysInfoPdus: Long = 0L,
    /** RRC records by "channel/direction:count": shows whether the assumed record layout holds */
    val lteRrcChannels: String = "",
    /** PDUs decoded into a security-relevant event (most are not anomalies) */
    val eventsParsed: Long = 0L,
    /**
     * Wall clock time of the last NAS / layer-3 PDU, null when none arrived in this process.
     * A long gap while frames keep arriving is normal on an idle, registered phone (the
     * periodic update timer runs for close to an hour); none at all after the phone
     * registered means the signalling records are not being delivered.
     */
    val lastNasPduAtMs: Long? = null,
    /**
     * The last decoded signalling messages with the rules' verdict on each, newest first.
     * Message kinds and algorithm names only: no identity, no payload.
     */
    val recentSignalling: List<ShannonSignallingNote> = emptyList()
)

/** One decoded signalling message and what [ShannonAnomalyRules] made of it. */
data class ShannonSignallingNote(
    val timestamp: Long,
    /** What the message was, e.g. "Identity request: IMSI, plain, LTE/4G" */
    val message: String,
    /** "Not an anomaly: <why>" or "<severity> anomaly (<type>): <why>" */
    val outcome: String
)
