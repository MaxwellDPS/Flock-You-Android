package com.flockyou.scanner.esp

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.flockyou.scanner.monitor.MonitorBatch
import com.flockyou.scanner.monitor.MonitorFrameAggregator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** One plugged-in board as shown to the user. */
data class EspBoardStatus(
    val port: String,
    val chip: String,
    val firmware: String,
    /** Plain words: what it is capturing, or why it is not. */
    val doing: String,
    val capturing: Boolean,
    val recordsReceived: Long = 0,
    val recordsDropped: Long = 0,
    /** WiFi frames received on 2.4 GHz, on 5 GHz, and on another or an unknown frequency. */
    val wifiFrames24: Long = 0,
    val wifiFrames5: Long = 0,
    val wifiFramesOtherBand: Long = 0,
    /** BLE advertisements received. */
    val bleAdverts: Long = 0,
    /** The board is set to capture raw WiFi frames. */
    val capturesWifi: Boolean = false
)

data class EspSnifferStatus(
    val running: Boolean = false,
    val boards: List<EspBoardStatus> = emptyList(),
    /** Set while a USB device is waiting for the user to allow it. */
    val waitingForPermission: Boolean = false,
    /** Zigbee/Thread devices heard so far (counted only). */
    val zigbeeThreadDevices: Int = 0,
    /** PAN/address keys of those devices, e.g. 1A2B/0011223344556677, bounded. */
    val zigbeeThreadDeviceKeys: List<String> = emptyList(),
    /** A board is capturing 802.15.4 (Zigbee/Thread) now. */
    val ieee154Listening: Boolean = false,
    /**
     * 802.15.4 is wanted and a plugged-in board has the radio, but no board was given it: the
     * only capable board is the WiFi board ([EspBoardRoles]).
     */
    val ieee154NeedsAnotherBoard: Boolean = false
) {
    val capturing: Boolean get() = boards.any { it.capturing }
}

/** Where captured data goes. Called on I/O threads; implementations must not block for long. */
interface EspSnifferSink {
    fun onWifiBatch(batch: MonitorBatch)
    fun onBleAdvert(advert: EspBleAdvert)
    fun onIeee154Frame(frame: EspIeee154Frame) {}
    fun onSubGhzLevel(level: EspSubGhzLevel) {}
    fun onNrf24Energy(energy: EspNrf24Energy) {}
}

/**
 * Finds sniffer boards on USB, keeps a session with each and hands out roles
 * ([EspBoardRoles]). Receive-only: see [EspSnifferSession]. Nothing a board sends leaves the
 * phone; a board has no network connection of its own.
 *
 * It never gives up while running: a board that fails is retried with bounded backoff, and a
 * USB serial device that is not a sniffer is left alone until it is plugged in again.
 */
class EspSnifferManager(
    context: Context,
    private val sink: EspSnifferSink,
    private val batchIntervalMs: Long = 10_000L
) {
    companion object {
        private const val TAG = "EspSniffer"
        private const val ACTION_USB_PERMISSION = "com.flockyou.ESP_USB_PERMISSION"
        private const val PERMISSION_REFUSED =
            "USB permission refused. Unplug and replug the board, or change its settings, to be asked again"
        private const val POLL_INTERVAL_MS = 3_000L
        private const val RETRY_BASE_MS = 2_000L
        private const val RETRY_MAX_MS = 5 * 60_000L
    }

    private val appContext = context.applicationContext
    private val usbManager = appContext.getSystemService(Context.USB_SERVICE) as? UsbManager

    private val _status = MutableStateFlow(EspSnifferStatus())
    val status: StateFlow<EspSnifferStatus> = _status

    @Volatile private var wants = EspSnifferWants()
    /** "vid:pid" of UART-bridge devices the user said are sniffer boards. */
    @Volatile private var chosenDevices: Set<String> = emptySet()
    private var scope: CoroutineScope? = null
    private var receiverRegistered = false

    private class Board(val device: UsbDevice) {
        @Volatile var job: Job? = null
        @Volatile var transport: EspTransport? = null
        @Volatile var session: EspSnifferSession? = null
        @Volatile var info: EspBoardInfo? = null
        @Volatile var config: EspCaptureConfig = EspCaptureConfig()
        @Volatile var problem: String? = null
        /** Not a sniffer (or one the app refuses): ignored until unplugged. */
        @Volatile var ignored = false
        @Volatile var permissionAsked = false
        /** The user answered the permission dialog with "Deny": not "waiting" any more. */
        @Volatile var permissionRefused = false
        var failures = 0
    }

    private val boards = ConcurrentHashMap<String, Board>()
    private val aggregatorLock = Any()
    private var aggregator = MonitorFrameAggregator(System.currentTimeMillis())
    private var wifiFramesSinceDrain = 0

    private val permissionReceiver = object : BroadcastReceiver() {
        // A grant is picked up by the poll loop. A refusal has to be recorded here: otherwise
        // the board stayed "waiting for USB permission" forever with no dialog on screen.
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) != false) return
            val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION") intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            } ?: return
            val board = boards[device.deviceName] ?: return
            board.permissionRefused = true
            board.problem = PERMISSION_REFUSED
            publish()
        }
    }

    val isRunning: Boolean get() = scope?.isActive == true

    @Synchronized
    fun start(wants: EspSnifferWants, chosenDevices: Set<String> = emptySet()) {
        // The user changed what the boards should do or which devices are boards: a device
        // whose USB permission was refused before is asked again (otherwise only replugging it
        // would bring the question back).
        if (wants != this.wants || chosenDevices != this.chosenDevices) {
            for (board in boards.values) {
                board.permissionAsked = false
                if (board.permissionRefused) {
                    board.permissionRefused = false
                    board.problem = null
                }
            }
        }
        this.wants = wants
        this.chosenDevices = chosenDevices
        if (isRunning) { reassignRoles(); return }
        if (usbManager == null) return
        if (!receiverRegistered) {
            ContextCompat.registerReceiver(
                appContext, permissionReceiver, IntentFilter(ACTION_USB_PERMISSION), ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiverRegistered = true
        }
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = newScope
        newScope.launch { pollLoop() }
        newScope.launch { batchLoop() }
        publish()
    }

    @Synchronized
    fun stop() {
        scope?.cancel()
        scope = null
        for (board in boards.values) {
            // Stop capture now rather than leaving the board running until its 15 s host
            // timeout. A session may be writing at the same moment; a failed write is harmless.
            board.transport?.let { t ->
                try { t.write(EspFraming.encode(EspProtocol.STOP)) } catch (_: Exception) {}
                t.close()
            }
        }
        boards.clear()
        if (receiverRegistered) {
            try { appContext.unregisterReceiver(permissionReceiver) } catch (_: Exception) {}
            receiverRegistered = false
        }
        _status.value = EspSnifferStatus()
    }

    private suspend fun pollLoop() {
        val manager = usbManager ?: return
        while (scope?.isActive == true) {
            try {
                val present = manager.deviceList.orEmpty()
                // Unplugged boards: their sessions end by themselves on the read error
                for (name in boards.keys.toList()) {
                    // Gone, or the user took back their choice of this device
                    if (name !in present || !EspUsbTransport.mayProbe(present.getValue(name), chosenDevices)) {
                        boards.remove(name)?.let { it.job?.cancel(); it.transport?.close() }
                        reassignRoles()
                    }
                }
                for ((name, device) in present) {
                    val board = boards[name] ?: run {
                        if (!EspUsbTransport.mayProbe(device, chosenDevices)) return@run null
                        Board(device).also { boards[name] = it }
                    } ?: continue
                    if (board.ignored || board.job?.isActive == true) continue
                    if (board.permissionRefused && manager.hasPermission(device)) {
                        // Granted after all (e.g. from the system's USB settings)
                        board.permissionRefused = false
                        board.problem = null
                    }
                    if (!manager.hasPermission(device)) {
                        if (!board.permissionAsked) {
                            board.permissionAsked = true
                            requestPermission(manager, device)
                        }
                        continue
                    }
                    board.job = scope?.launch { runBoard(manager, name, board) }
                }
            } catch (e: Exception) {
                Log.w(TAG, "USB scan failed: ${e.message}")
            }
            publish()
            delay(POLL_INTERVAL_MS)
        }
    }

    private fun requestPermission(manager: UsbManager, device: UsbDevice) {
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName)
        // Mutable: the system adds the device and the user's answer to the intent
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        manager.requestPermission(device, PendingIntent.getBroadcast(appContext, 0, intent, flags))
    }

    private suspend fun runBoard(manager: UsbManager, name: String, board: Board) {
        val active = { scope?.isActive == true && boards[name] === board }
        while (active()) {
            val end = runSession(manager, board, active)
            board.session = null
            board.info = null
            reassignRoles()
            if (!active()) return
            when (end) {
                EspSessionEnd.NotASniffer -> { board.ignored = true; board.problem = null; publish(); return }
                is EspSessionEnd.Rejected -> {
                    board.ignored = true
                    board.problem = end.reason
                    Log.w(TAG, "Board on $name not used: ${end.reason}")
                    publish()
                    return
                }
                is EspSessionEnd.Refused -> board.problem =
                    "The board refused the capture settings (${EspProtocol.ackStatusName(end.status)})"
                EspSessionEnd.Stalled -> board.problem = "The board stopped answering"
                is EspSessionEnd.Disconnected -> board.problem = "Connection to the board was lost"
                EspSessionEnd.Stopped -> return
            }
            board.failures++
            if (board.failures == 1) Log.w(TAG, "Board on $name: ${board.problem}; retrying")
            publish()
            delay(minOf(RETRY_BASE_MS shl minOf(board.failures - 1, 8), RETRY_MAX_MS))
        }
    }

    private fun runSession(manager: UsbManager, board: Board, active: () -> Boolean): EspSessionEnd {
        val transport = try {
            EspUsbTransport.open(manager, board.device)
        } catch (e: IOException) {
            return EspSessionEnd.Disconnected(e.message)
        }
        board.transport = transport
        try {
            val session = EspSnifferSession(transport, BoardListener(board))
            session.handshake(active)?.let { return it }
            board.session = session
            board.info = session.info
            board.problem = null
            Log.i(TAG, "Sniffer board: ${session.info?.chip} fw ${session.info?.firmware} caps=${session.info?.capabilities}")
            reassignRoles()
            return session.run(active) { board.config }
        } catch (e: IOException) {
            return EspSessionEnd.Disconnected(e.message)
        } catch (e: Exception) {
            // usb-serial throws unchecked exceptions when a device vanishes mid-call
            return EspSessionEnd.Disconnected(e.message ?: e.javaClass.simpleName)
        } finally {
            board.transport = null
            transport.close()
        }
    }

    @Synchronized
    private fun reassignRoles() {
        val ready = boards.filterValues { it.info != null }
        val configs = EspBoardRoles.assign(ready.mapValues { it.value.info!! }, wants)
        for ((name, board) in ready) board.config = configs[name] ?: EspCaptureConfig()
        publish()
    }

    private suspend fun batchLoop() {
        while (scope?.isActive == true) {
            delay(batchIntervalMs)
            val batch = synchronized(aggregatorLock) {
                if (wifiFramesSinceDrain == 0) null
                else { wifiFramesSinceDrain = 0; aggregator.drain(System.currentTimeMillis()) }
            }
            if (batch != null) sink.onWifiBatch(batch)
            publish()
        }
    }

    private fun publish() {
        val list = boards.entries.sortedBy { it.key }.mapNotNull { (name, board) ->
            val info = board.info
            val stats = board.session?.lastStats
            when {
                info != null -> EspBoardStatus(
                    port = name, chip = info.chip, firmware = info.firmware,
                    doing = EspBoardRoles.describe(board.config, info),
                    capturing = board.config.capturesAnything,
                    recordsReceived = board.session?.recordsReceived ?: 0,
                    recordsDropped = stats?.let { it.wifiDropped + it.bleDropped + it.otherDropped } ?: 0,
                    wifiFrames24 = board.session?.wifiFrames24 ?: 0,
                    wifiFrames5 = board.session?.wifiFrames5 ?: 0,
                    wifiFramesOtherBand = board.session?.wifiFramesOtherBand ?: 0,
                    bleAdverts = board.session?.bleAdverts ?: 0,
                    capturesWifi = board.config.wifi
                )
                board.problem != null -> EspBoardStatus(name, "", "", board.problem!!, capturing = false)
                else -> null
            }
        }
        val waiting = usbManager?.let { m ->
            boards.values.any { !it.ignored && it.permissionAsked && !it.permissionRefused && !m.hasPermission(it.device) }
        } ?: false
        val ready = boards.values.filter { it.info != null }
        val listening154 = ready.any { it.config.ieee154 }
        val blocked154 = wants.ieee154 && !listening154 && ready.any { it.info?.ieee154 == true }
        _status.value = EspSnifferStatus(
            running = isRunning, boards = list, waitingForPermission = waiting,
            ieee154Listening = listening154, ieee154NeedsAnotherBoard = blocked154
        )
    }

    private inner class BoardListener(private val board: Board) : EspRecordListener {
        override fun onWifiFrame(frame: EspWifiFrame) {
            if (frame.badFcs) return
            board.failures = 0
            val end = if (frame.hasFcs && !frame.truncated) frame.frame.size - 4 else frame.frame.size
            synchronized(aggregatorLock) {
                aggregator.onRawFrame(frame.frame, 0, end, frame.frequencyMhz.takeIf { it > 0 }, frame.rssiDbm)
                wifiFramesSinceDrain++
            }
        }
        override fun onBleAdvert(advert: EspBleAdvert) { board.failures = 0; sink.onBleAdvert(advert) }
        // A board capturing only 802.15.4 or sub-GHz never sends WiFi / BLE records: its
        // statistics show it is working, so its retry backoff starts from the bottom again
        override fun onStats(stats: EspStats) { board.failures = 0 }
        override fun onIeee154Frame(frame: EspIeee154Frame) = sink.onIeee154Frame(frame)
        override fun onSubGhzLevel(level: EspSubGhzLevel) = sink.onSubGhzLevel(level)
        override fun onNrf24Energy(energy: EspNrf24Energy) = sink.onNrf24Energy(energy)
        // Board firmware text is arbitrary (it may print addresses): debug builds only
        override fun onLog(text: String) { if (com.flockyou.BuildConfig.DEBUG) Log.d(TAG, "board: $text") }
    }
}
