package com.flockyou.scanner.esp.flash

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
import com.flockyou.data.EspSnifferSettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** What the firmware writer is doing, in words for the screen. */
sealed class EspFlashState {
    object Idle : EspFlashState()
    /** [fraction] is null while there is nothing to measure (waiting, erasing). */
    data class Working(val message: String, val fraction: Float? = null) : EspFlashState()
    /** [note] is something the user still has to do, or null. */
    data class Done(val chip: String, val version: String, val note: String? = null) : EspFlashState()
    data class Failed(val message: String) : EspFlashState()
}

/** A USB serial device the user could write firmware to. */
data class EspFlashCandidate(
    /** Android's name for the device while it is plugged in; changes when it re-enumerates. */
    val deviceName: String,
    val label: String,
    /** "vid:pid" in lower-case hex. */
    val usbId: String,
    /** Espressif's own vendor id: certainly an ESP chip, not some other serial gadget. */
    val espressif: Boolean
)

/**
 * Writes the sniffer firmware carried in the APK to a board plugged into the phone: a new
 * board, or one with older firmware. Everything stays on the phone and the cable: the
 * firmware comes from the app's own assets and nothing is downloaded.
 *
 * It lives in the UI process and outlives the settings page, so leaving the page does not
 * stop a write half-way. While it works, the scanning service is asked to let go of the
 * boards ([EspSnifferSettingsRepository.setFlashPause]).
 *
 * Steps: get the chip into its ROM bootloader (it may already be there; otherwise the
 * control lines restart it), ask the ROM which chip it is, pick that chip's images, write
 * and verify them ([EspRomFlasher]), restart into the new firmware.
 */
@Singleton
class EspFirmwareFlasher @Inject constructor(
    @ApplicationContext private val appContext: Context
) {
    companion object {
        private const val TAG = "EspFirmwareFlasher"
        private const val ACTION_USB_PERMISSION = "com.flockyou.ESP_FLASH_USB_PERMISSION"
        private const val FLIPPER_VENDOR_ID = 0x0483
        private const val FLIPPER_PRODUCT_ID = 0x5740
        /** Espressif's USB vendor id (USB-IF vendor list; ESP-IDF `USB_ESPRESSIF_VID`). */
        private const val ESPRESSIF_VENDOR_ID = 0x303A

        /**
         * How far ahead the scanning service is kept away from the boards. Renewed while a
         * write is making progress, so it only runs out if this process dies or hangs.
         */
        private const val PAUSE_MS = 5 * 60_000L
        private const val PAUSE_RENEW_MS = 60_000L
        /** Time the scanning service gets to close its port after the pause is written. */
        private const val RELEASE_WAIT_MS = 1_500L
        private const val PERMISSION_WAIT_MS = 60_000L
        private const val REAPPEAR_WAIT_MS = 12_000L
        /** A chip on its own USB port needs this long to drop off the bus and come back. */
        private const val REENUMERATE_SETTLE_MS = 1_200L
        /** Longest wait, after the settle time, for the restarted board's old device to go. */
        private const val OLD_DEVICE_GONE_WAIT_MS = 3_000L
        /** How long an open is retried while the scanning service still holds the port. */
        private const val OPEN_RETRY_MS = 5_000L

        const val BOOT_BUTTON_HELP =
            "The board did not enter its bootloader. Hold the BOOT button, press and release RESET " +
                "(or plug the board in while holding BOOT), then try again."

        /**
         * The device to continue with after a restart made a board re-enumerate: the one
         * still under its old name, else the only one with the same USB id that was not
         * there before. Otherwise none yet: a second, identical board that was plugged in
         * all along must never be taken for the one being flashed.
         *
         * @param before device names present before the restart
         * @param now device name to "vid:pid" of what is present now
         */
        fun pickReappeared(oldName: String, usbId: String, before: Set<String>, now: Map<String, String>): String? {
            val same = now.filterValues { it == usbId }.keys
            if (oldName in same) return oldName
            val fresh = same - before
            return fresh.singleOrNull()
        }

        fun usbId(device: UsbDevice): String = "%04x:%04x".format(device.vendorId, device.productId)
    }

    private val usbManager = appContext.getSystemService(Context.USB_SERVICE) as? UsbManager
    private val settings = EspSnifferSettingsRepository(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    @Volatile private var pauseSetAt = 0L
    /** Device name the user refused in the system dialog, until the next request. */
    @Volatile private var refusedDevice: String? = null

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) == false) {
                @Suppress("DEPRECATION")
                refusedDevice = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)?.deviceName ?: ""
            }
        }
    }

    private val _state = MutableStateFlow<EspFlashState>(EspFlashState.Idle)
    val state: StateFlow<EspFlashState> = _state

    /** The firmware in this APK; null when the build carries none. */
    val manifest: EspFirmwareManifest? by lazy {
        try {
            appContext.assets.open("${EspFirmwareBundle.ASSET_DIR}/${EspFirmwareBundle.MANIFEST}")
                .use { EspFirmwareBundle.parseManifest(it.readBytes().toString(Charsets.UTF_8)) }
        } catch (e: IOException) {
            null
        }
    }

    /** USB serial devices plugged in now, the Flipper Zero left out. */
    fun candidates(): List<EspFlashCandidate> = try {
        usbManager?.deviceList?.values.orEmpty()
            .filter { !(it.vendorId == FLIPPER_VENDOR_ID && it.productId == FLIPPER_PRODUCT_ID) }
            .filter { EspFlashUsbLink.findDriver(it) != null }
            .map {
                EspFlashCandidate(
                    deviceName = it.deviceName,
                    label = it.productName?.takeIf { name -> name.isNotBlank() } ?: "USB serial device",
                    usbId = usbId(it),
                    espressif = it.vendorId == ESPRESSIF_VENDOR_ID
                )
            }
            .sortedBy { it.deviceName }
    } catch (e: Exception) {
        emptyList()
    }

    /** Back to idle after the user has read the outcome. */
    fun acknowledge() {
        if (_state.value !is EspFlashState.Working) _state.value = EspFlashState.Idle
    }

    @Synchronized
    fun start(deviceName: String) {
        if (job?.isActive == true) return
        _state.value = EspFlashState.Working("Getting ready")
        job = scope.launch {
            ContextCompat.registerReceiver(
                appContext, permissionReceiver, IntentFilter(ACTION_USB_PERMISSION), ContextCompat.RECEIVER_NOT_EXPORTED
            )
            val outcome = try {
                renewPause(force = true)
                delay(RELEASE_WAIT_MS)
                write(deviceName)
            } catch (e: EspFlashException) {
                EspFlashState.Failed(e.message ?: "Writing the firmware failed")
            } catch (e: IOException) {
                EspFlashState.Failed("Lost the connection to the board (${e.message ?: "USB error"})")
            } catch (e: Exception) {
                // usb-serial throws unchecked exceptions when a device vanishes mid-call
                Log.w(TAG, "Firmware write failed", e)
                EspFlashState.Failed("Writing the firmware failed (${e.message ?: e.javaClass.simpleName})")
            } finally {
                try { appContext.unregisterReceiver(permissionReceiver) } catch (_: Exception) {}
                withContext(NonCancellable) { settings.setFlashPause(0) }
            }
            _state.value = outcome
        }
    }

    private fun step(message: String, fraction: Float? = null) {
        _state.value = EspFlashState.Working(message, fraction)
    }

    private suspend fun renewPause(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (force || now - pauseSetAt >= PAUSE_RENEW_MS) {
            pauseSetAt = now
            settings.setFlashPause(now + PAUSE_MS)
        }
    }

    private suspend fun write(deviceName: String): EspFlashState {
        val manager = usbManager ?: throw EspFlashException("This phone has no USB host support")
        val manifest = manifest ?: throw EspFlashException("This build of the app carries no board firmware")
        val device = manager.deviceList?.get(deviceName) ?: throw EspFlashException("The board is no longer plugged in")
        val id = usbId(device)
        val ownUsbPort = device.vendorId == ESPRESSIF_VENDOR_ID && device.productId == EspResetSequence.USB_JTAG_SERIAL_PID
        val before = manager.deviceList.orEmpty().keys.toSet()

        var link = open(manager, device)
        // Set once the chip sits in its bootloader: from then on it must be restarted on
        // every way out, or a refused board would stay there until someone presses RESET
        var inBootloader = false
        try {
            var loader = EspRomLoader(link)
            step("Looking for the board's bootloader")
            // A new board, or one started with BOOT held, is in download mode already
            var ready = loader.sync(attempts = 2)
            if (!ready) {
                step("Restarting the board into its bootloader")
                if (ownUsbPort) {
                    // The chip drops off USB when it restarts: the last line changes may fail
                    try { EspResetSequence.run(EspResetSequence.bootloaderViaUsbJtag, link) } catch (_: Exception) {}
                    link.close()
                    delay(REENUMERATE_SETTLE_MS)
                    link = open(manager, awaitReappeared(manager, deviceName, id, before))
                    loader = EspRomLoader(link)
                    ready = loader.sync(attempts = 8)
                } else {
                    for (bootDelay in longArrayOf(50, 550)) {
                        EspResetSequence.run(EspResetSequence.bootloaderViaBridge(bootDelay), link)
                        if (loader.sync(attempts = 5)) { ready = true; break }
                    }
                }
            }
            if (!ready) throw EspFlashException(BOOT_BUTTON_HELP)
            inBootloader = true
            renewPause()

            step("Identifying the chip")
            val chip = loader.identify()
            val target = manifest.forChip(chip)
                ?: throw EspFlashException("This build of the app carries no firmware for the ${chip.displayName}")
            val images = EspFirmwareBundle.loadImages(manifest, chip) { path ->
                appContext.assets.open("${EspFirmwareBundle.ASSET_DIR}/$path")
            }
            if (ownUsbPort) chip.watchdogs?.let { loader.disableWatchdogs(it) }

            var renewAt = System.currentTimeMillis() + PAUSE_RENEW_MS
            EspRomFlasher(loader).flash(chip, target.flashSizeBytes, images) { p ->
                if (System.currentTimeMillis() >= renewAt) {
                    renewAt = System.currentTimeMillis() + PAUSE_RENEW_MS
                    scope.launch { renewPause(force = true) }
                }
                val fraction = if (p.totalBytes > 0) p.doneBytes.toFloat() / p.totalBytes else null
                when (p.step) {
                    EspFlashStep.CHECKING -> step("Checking the ${p.image} on the ${chip.displayName}", fraction)
                    EspFlashStep.ERASING -> step("Erasing for the ${p.image}. Do not unplug the board", fraction)
                    EspFlashStep.WRITING -> step("Writing the ${p.image}. Do not unplug the board", fraction)
                    EspFlashStep.VERIFYING -> step("Verifying the ${p.image}", fraction)
                }
            }

            step("Restarting the board", 1f)
            inBootloader = false
            restart(loader, link, chip, ownUsbPort)
            val note = if (chip.firmwareUsesOwnUsbPort && !ownUsbPort) {
                "This firmware talks over the chip's own USB port: move the cable to the board's other " +
                    "USB socket (often marked USB) to use it."
            } else null
            return EspFlashState.Done(chip.displayName, manifest.version, note)
        } finally {
            if (inBootloader) restart(EspRomLoader(link), link, null, ownUsbPort)
            link.close()
        }
    }

    /**
     * Restarts the chip into whatever firmware it holds. The chip leaves the bus as it
     * restarts, so nothing here may fail the write that came before.
     */
    private fun restart(loader: EspRomLoader, link: EspFlashUsbLink, chip: EspChip?, ownUsbPort: Boolean) {
        if (ownUsbPort) {
            try { chip?.forceDownloadBootRegister?.let { loader.writeRegister(it, 0, mask = 0x1) } } catch (_: Exception) {}
        }
        try { EspResetSequence.run(EspResetSequence.restart(ownUsbPort), link) } catch (_: Exception) {}
    }

    /** Opens the device, asking the user for the USB permission first if needed. */
    private suspend fun open(manager: UsbManager, device: UsbDevice): EspFlashUsbLink {
        if (!manager.hasPermission(device)) {
            step("Allow the USB device in the system dialog")
            val intent = Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName)
            // Mutable: the system adds the device and the user's answer to the intent
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            refusedDevice = null
            manager.requestPermission(device, PendingIntent.getBroadcast(appContext, 0, intent, flags))
            val deadline = System.currentTimeMillis() + PERMISSION_WAIT_MS
            while (!manager.hasPermission(device)) {
                if (refusedDevice != null || System.currentTimeMillis() > deadline) {
                    throw EspFlashException("The USB device was not allowed.")
                }
                if (manager.deviceList?.containsKey(device.deviceName) != true) {
                    throw EspFlashException("The board was unplugged")
                }
                delay(300)
            }
        }
        // The scanning service may not have let go of the port yet (it closes it when it sees
        // the flash pause; RELEASE_WAIT_MS is usually but not always enough): the kernel then
        // refuses the interface claim. Retry for a while before giving up.
        val deadline = System.currentTimeMillis() + OPEN_RETRY_MS
        while (true) {
            try {
                return EspFlashUsbLink.open(manager, device)
            } catch (e: java.io.IOException) {
                if (System.currentTimeMillis() > deadline ||
                    manager.deviceList?.containsKey(device.deviceName) != true
                ) throw e
                delay(300)
            }
        }
    }

    private suspend fun awaitReappeared(manager: UsbManager, oldName: String, id: String, before: Set<String>): UsbDevice {
        val deadline = System.currentTimeMillis() + REAPPEAR_WAIT_MS
        // The old device may still be listed for a moment after the restart (detach not
        // processed yet). Taken for the "reappeared" board, it would be opened just as it
        // vanishes and the sync would fail. Wait for it to go first, within a bound: a board
        // that comes back under the same name is still found after that.
        val goneDeadline = System.currentTimeMillis() + OLD_DEVICE_GONE_WAIT_MS
        while (manager.deviceList.orEmpty().containsKey(oldName) && System.currentTimeMillis() < goneDeadline) {
            delay(100)
        }
        while (true) {
            val present = manager.deviceList.orEmpty()
            pickReappeared(oldName, id, before, present.mapValues { usbId(it.value) })?.let { return present.getValue(it) }
            if (System.currentTimeMillis() > deadline) throw EspFlashException(BOOT_BUTTON_HELP)
            delay(250)
        }
    }
}
