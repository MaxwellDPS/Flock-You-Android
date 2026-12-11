package com.flockyou.ui.screens

import app.cash.turbine.test
import com.flockyou.scanner.esp.EspSnifferStatus
import com.flockyou.service.ServiceFlags
import com.flockyou.service.SubsystemStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class HardwareStateSliceTest {

    private val sniffer = EspSnifferStatus(
        running = true,
        waitingForPermission = true,
        zigbeeThreadDevices = 3
    )

    @Test
    fun `hardwareStateOf maps the sniffer and wifi monitor fields`() {
        val paused = SubsystemStatus.Paused("device idle")
        val state = hardwareStateOf(
            ServiceFlags(espSnifferStatus = sniffer, wifiMonitorStatus = paused)
        )
        assertEquals(sniffer, state.espSnifferStatus)
        assertEquals(paused, state.wifiMonitorStatus)
    }

    @Test
    fun `default flags give the default hardware state`() {
        assertEquals(HardwareState(), hardwareStateOf(ServiceFlags()))
    }

    @Test
    fun `equal hardware values are not emitted again`() = runTest {
        val flags = MutableStateFlow(ServiceFlags())
        hardwareStateFlow(flags).test {
            assertEquals(HardwareState(), awaitItem())

            // An unrelated flag changes: no new hardware state.
            flags.value = flags.value.copy(databaseAvailable = false)
            flags.value = flags.value.copy(shannonDiagStatus = SubsystemStatus.Active)
            expectNoEvents()

            flags.value = flags.value.copy(wifiMonitorStatus = SubsystemStatus.Active)
            assertEquals(HardwareState(wifiMonitorStatus = SubsystemStatus.Active), awaitItem())

            flags.value = flags.value.copy(espSnifferStatus = sniffer)
            assertEquals(
                HardwareState(espSnifferStatus = sniffer, wifiMonitorStatus = SubsystemStatus.Active),
                awaitItem()
            )

            // Same sniffer status by value: suppressed.
            flags.value = flags.value.copy(espSnifferStatus = sniffer.copy())
            expectNoEvents()
        }
    }
}
