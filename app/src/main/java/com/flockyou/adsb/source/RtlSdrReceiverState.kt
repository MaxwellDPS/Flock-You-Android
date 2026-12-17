package com.flockyou.adsb.source

import com.flockyou.adsb.live.AdsbReceiverState

/**
 * What the receiver reports while it waits for, asks for or reads from a stick. [RECEIVING]
 * here means "open the stick and read"; the service then publishes snapshots as they come.
 */
object RtlSdrReceiverState {
    /**
     * @param stick the attached stick, or null
     * @param failedAttachId attach id of a stick that failed and was not replugged since, or null
     */
    fun of(stick: RtlSdrUsbAccess.Stick?, failedAttachId: Int?): AdsbReceiverState =
        of(present = stick != null, permitted = stick?.permitted == true, failed = stick != null && stick.attachId == failedAttachId)

    fun of(present: Boolean, permitted: Boolean, failed: Boolean): AdsbReceiverState = when {
        !present -> AdsbReceiverState.NO_RECEIVER
        !permitted -> AdsbReceiverState.PERMISSION_NEEDED
        failed -> AdsbReceiverState.ERROR
        else -> AdsbReceiverState.RECEIVING
    }
}
