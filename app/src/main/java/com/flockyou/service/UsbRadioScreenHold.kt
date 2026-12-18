package com.flockyou.service

import android.os.PowerManager
import android.util.Log
import com.flockyou.adsb.live.AdsbLiveSnapshot
import com.flockyou.adsb.live.AdsbReceiverState
import com.flockyou.adsb.live.AdsbSourceKind
import com.flockyou.data.EspSnifferSettingsRepository
import com.flockyou.scanner.esp.EspSnifferStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

// Keeps the screen on (dimmed) while a USB radio is attached, so the phone does not lock.
//
// Why: on GrapheneOS-style builds with the USB-C port set to "charging-only when locked", a radio
// that is already attached keeps working through the lock, but the next unlock re-enables the
// port, which resets it and drops the radio; while locked, a dropped radio cannot re-attach.
// Seen on a Pixel 8 (2026-12-18): lock 14:07 charging-only, unlock 14:21:52 ports_enabled, board
// lost 14:21:58, re-enumerated 14:22:02, gone 14:22:03, relock 14:22:22 refused it. A phone whose
// screen never times out never locks, so the radio stays attached.
//
// A partial wake lock (the scan loop's) keeps only the CPU; the screen still times out and locks.
// SCREEN_DIM_WAKE_LOCK is deprecated in favour of FLAG_KEEP_SCREEN_ON, but that flag needs a
// visible window and the radio runs in the :scanning service with no activity on screen.
// Pressing the power button still turns the screen off and locks the phone.

private const val TAG = "UsbRadioScreenHold"
private const val SCREEN_HOLD_TAG = "FlockYou:UsbRadioScreenHold"

/** The lock is taken with a timeout and renewed, so a missed release cannot keep it forever. */
private const val HOLD_TIMEOUT_MS = 30 * 60_000L
private const val HOLD_RENEW_MS = 20 * 60_000L

/**
 * True while a USB radio is attached and in use: a sniffer board is open by the running board
 * manager, or the aircraft receiver is taking samples from an RTL-SDR stick. Pure.
 */
internal fun usbRadioInUse(esp: EspSnifferStatus, adsb: AdsbLiveSnapshot): Boolean =
    (esp.running && esp.boards.isNotEmpty()) ||
        (adsb.state == AdsbReceiverState.RECEIVING && adsb.source == AdsbSourceKind.USB)

/** One service per process; this keeps the hold out of ScanningService.kt. */
private object UsbRadioScreenHoldRuntime {
    var job: Job? = null
    var lock: PowerManager.WakeLock? = null
}

/** Follow the setting and the radios; hold the screen on while both say so. */
internal fun ScanningService.startUsbRadioScreenHold() {
    UsbRadioScreenHoldRuntime.job?.cancel()
    val repository = EspSnifferSettingsRepository(applicationContext)
    UsbRadioScreenHoldRuntime.job = serviceScope.launch {
        combine(
            repository.settings.map { it.keepScreenOnWithUsbRadio },
            ScanningServiceState.espSnifferStatus,
            ScanningServiceState.adsbLive
        ) { wanted, esp, adsb -> wanted && usbRadioInUse(esp, adsb) }
            .distinctUntilChanged()
            // collectLatest: the renew loop below is cancelled when the value changes
            .collectLatest { hold ->
                if (hold) {
                    Log.i(TAG, "USB radio in use: keeping the screen on")
                    while (true) { acquireScreenHold(); delay(HOLD_RENEW_MS) }
                } else {
                    releaseUsbRadioScreenHold()
                }
            }
    }
}

@Suppress("DEPRECATION") // see the file header: no window to put FLAG_KEEP_SCREEN_ON on
private fun ScanningService.acquireScreenHold() {
    val lock = UsbRadioScreenHoldRuntime.lock ?: powerManager.newWakeLock(
        PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE,
        SCREEN_HOLD_TAG
    ).apply { setReferenceCounted(false) }.also { UsbRadioScreenHoldRuntime.lock = it }
    try {
        lock.acquire(HOLD_TIMEOUT_MS)
    } catch (e: Exception) {
        Log.e(TAG, "Failed to hold the screen on", e)
    }
}

/** Lets the screen time out again. Safe to call when nothing is held. */
internal fun releaseUsbRadioScreenHold() {
    try {
        UsbRadioScreenHoldRuntime.lock?.takeIf { it.isHeld }?.let {
            it.release()
            Log.i(TAG, "Screen hold released")
        }
    } catch (e: Exception) {
        Log.e(TAG, "Error releasing the screen hold", e)
    }
}

/** Stops following the radios and releases the hold (service stop / destroy). */
internal fun stopUsbRadioScreenHold() {
    UsbRadioScreenHoldRuntime.job?.cancel()
    UsbRadioScreenHoldRuntime.job = null
    releaseUsbRadioScreenHold()
}
