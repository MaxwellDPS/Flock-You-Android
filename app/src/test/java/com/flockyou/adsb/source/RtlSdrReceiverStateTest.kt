package com.flockyou.adsb.source

import com.flockyou.adsb.live.AdsbReceiverState
import org.junit.Assert.assertEquals
import org.junit.Test

class RtlSdrReceiverStateTest {
    @Test
    fun `states in the order the receiver goes through them`() {
        assertEquals(AdsbReceiverState.NO_RECEIVER, RtlSdrReceiverState.of(present = false, permitted = false, failed = false))
        // Permission and failure only mean something with a stick attached
        assertEquals(AdsbReceiverState.NO_RECEIVER, RtlSdrReceiverState.of(present = false, permitted = true, failed = true))
        assertEquals(AdsbReceiverState.PERMISSION_NEEDED, RtlSdrReceiverState.of(present = true, permitted = false, failed = false))
        assertEquals(AdsbReceiverState.PERMISSION_NEEDED, RtlSdrReceiverState.of(present = true, permitted = false, failed = true))
        assertEquals(AdsbReceiverState.RECEIVING, RtlSdrReceiverState.of(present = true, permitted = true, failed = false))
        assertEquals(AdsbReceiverState.ERROR, RtlSdrReceiverState.of(present = true, permitted = true, failed = true))
    }

    @Test
    fun `no stick is no receiver whatever failed before`() {
        assertEquals(AdsbReceiverState.NO_RECEIVER, RtlSdrReceiverState.of(stick = null, failedAttachId = 7))
    }

    @Test
    fun `without the driver the USB source is not offered`() {
        // JVM unit tests have no native library: the receiver pages must not offer a stick
        assertEquals(false, AdsbSources.USB_DRIVER_AVAILABLE)
    }
}
