package com.flockyou.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorRadioHandoverTest {
    private var now = 1_000L
    private val handover = MonitorRadioHandover { now }

    @Test
    fun `without monitor mode a failed scan is a real failure`() {
        assertFalse(handover.explainsScanFailure())
        handover.ownsRadio = false
        assertFalse(handover.explainsScanFailure())
    }

    @Test
    fun `a scan that fails while capture takes the radio or has it is explained`() {
        handover.connecting = true
        assertTrue(handover.explainsScanFailure())
        handover.ownsRadio = true
        handover.connecting = false
        now += 3_600_000L
        assertTrue(handover.explainsScanFailure())
    }

    @Test
    fun `after capture ends failures are explained only for the settle time`() {
        handover.ownsRadio = true
        handover.ownsRadio = false
        now += MonitorRadioHandover.SETTLE_MS
        assertTrue(handover.explainsScanFailure())
        // a repeated stop does not prolong it
        handover.ownsRadio = false
        now += 1
        assertFalse(handover.explainsScanFailure())
    }

    @Test
    fun `a daemon that cannot be reached does not hide failures`() {
        handover.connecting = true
        handover.connecting = false
        assertFalse(handover.explainsScanFailure())
    }
}
