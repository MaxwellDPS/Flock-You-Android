package com.flockyou.service.telephony

import android.telephony.CellInfo
import android.telephony.ServiceState
import android.telephony.TelephonyDisplayInfo
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Issue #211: Android 12 can deliver a null cell list although the SDK says it is non-null.
 */
class NullSafeCellCallbackTest {

    private val received = mutableListOf<Any>()

    // The android.jar constructors are stubs, so the objects are built by mockk; the final
    // callback methods under test run their real code.
    private val pushed = mockk<NullSafeCellCallback> {
        every { onCellInfoChanged(any()) } answers { callOriginal() }
        every { onServiceStateChanged(any()) } answers { callOriginal() }
        every { onDisplayInfoChanged(any()) } answers { callOriginal() }
        every { this@mockk["onCells"](any<List<CellInfo>>()) } answers { received += firstArg<Any>(); Unit }
        every { this@mockk["onService"](any<ServiceState>()) } answers { received += firstArg<Any>(); Unit }
        every { this@mockk["onDisplay"](any<TelephonyDisplayInfo>()) } answers { received += firstArg<Any>(); Unit }
    }
    private val answered = mockk<NullSafeCellInfoCallback> {
        every { onCellInfo(any()) } answers { callOriginal() }
        every { this@mockk["onCells"](any<List<CellInfo>>()) } answers { received += firstArg<Any>(); Unit }
    }

    @Test
    fun `null payloads are ignored`() {
        pushed.onCellInfoChanged(null)
        pushed.onServiceStateChanged(null)
        pushed.onDisplayInfoChanged(null)
        answered.onCellInfo(null)
        assertEquals(emptyList<Any>(), received)
    }

    @Test
    fun `real payloads are forwarded, an empty list included`() {
        val cells = listOf(mockk<CellInfo>())
        val state = mockk<ServiceState>()
        val display = mockk<TelephonyDisplayInfo>()
        pushed.onCellInfoChanged(cells)
        pushed.onCellInfoChanged(emptyList())
        pushed.onServiceStateChanged(state)
        pushed.onDisplayInfoChanged(display)
        answered.onCellInfo(cells)
        assertEquals(listOf(cells, emptyList<CellInfo>(), state, display, cells), received)
    }
}
