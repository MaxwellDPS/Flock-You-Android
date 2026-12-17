package com.flockyou.service

import android.util.Log
import com.flockyou.adsb.live.AdsbPipeline
import com.flockyou.adsb.live.AdsbReceiverState
import com.flockyou.adsb.live.AdsbSourceKind
import com.flockyou.adsb.source.RtlSdrDevice
import com.flockyou.adsb.source.RtlSdrReceiverState
import com.flockyou.adsb.source.RtlSdrUsbAccess
import com.flockyou.adsb.source.RtlSdrUsbSource
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * The aircraft receiver on an RTL-SDR stick (docs/ADSB_RECEIVER.md, phase 2), run by
 * AdsbSubsystem while the switch is on. It loops through:
 *
 * - no stick attached: "No receiver attached", waits for a plug-in
 * - stick attached, no USB permission: "USB permission needed", waits; the dialog opens only
 *   when the user taps "Allow USB access" (MSG_ADSB_REQUEST_USB_PERMISSION)
 * - permitted: opens the stick and receives; snapshots as with the demo source
 * - the stick failed while still attached: "Receiver error" with the reason, until it is
 *   replugged or the user taps "Try again" (which restarts this worker)
 * - unplugged while receiving: back to "No receiver attached"; aircraft are forgotten
 *
 * Plug, unplug and permission answers wake the loop at once; it also looks every few seconds.
 */
private const val TAG = "AdsbUsbReceiver"
private const val USB_POLL_MS = 3_000L

internal suspend fun ScanningService.runAdsbUsbReceiver(wants: AdsbWants) {
    val access = RtlSdrUsbAccess(applicationContext)
    AdsbRuntime.usbAccess = access
    try {
        coroutineScope {
            val wake = Channel<Unit>(Channel.CONFLATED)
            val listener = launch { access.changes().collect { wake.trySend(Unit) } }
            val pipeline = AdsbPipeline()
            var failedAttachId: Int? = null
            var failure: String? = null
            var lastPublished: AdsbReceiverState? = null
            while (isActive) {
                val stick = access.find()
                if (stick == null || stick.attachId != failedAttachId) {
                    failedAttachId = null
                    failure = null
                }
                val state = RtlSdrReceiverState.of(stick, failedAttachId)
                if (state == AdsbReceiverState.RECEIVING && stick != null) {
                    lastPublished = null
                    val source = RtlSdrUsbSource(openSamples = { openStick(access, stick, wants.gainStep) })
                    val error = RtlSdrUsbAccess.owner.withLock { runAdsbSource(source, pipeline) }
                    pipeline.clear()
                    if (access.find()?.attachId == stick.attachId) {
                        // Still plugged in: the stick itself failed (or ended, which it should not)
                        failedAttachId = stick.attachId
                        failure = error?.message ?: "The stick stopped sending samples"
                        Log.w(TAG, "Stick failed: $failure")
                    } else {
                        Log.i(TAG, "Stick unplugged")
                    }
                    continue
                }
                if (state != lastPublished) {
                    publishAdsb(adsbStateSnapshot(state, AdsbSourceKind.USB.takeIf { stick != null }, failure))
                    lastPublished = state
                }
                withTimeoutOrNull(USB_POLL_MS) { wake.receive() }
            }
            listener.cancel()
        }
    } finally {
        if (AdsbRuntime.usbAccess === access) AdsbRuntime.usbAccess = null
    }
}

private fun openStick(access: RtlSdrUsbAccess, stick: RtlSdrUsbAccess.Stick, gainStep: Int): RtlSdrDevice {
    val connection = access.openConnection(stick.device)
        ?: throw IOException("Android did not open the stick")
    return RtlSdrDevice.open(connection, gainStep)
}
