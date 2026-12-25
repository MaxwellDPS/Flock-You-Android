package com.flockyou.service.telephony

import android.telephony.ServiceState
import android.telephony.SignalStrength
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test

/** The satellite monitor's callback has the same protection as the cell watchers' (issue #211). */
class NullSafeSignalCallbackTest {

    private val received = mutableListOf<Any>()

    private val callback = mockk<NullSafeSignalCallback> {
        every { onServiceStateChanged(any()) } answers { callOriginal() }
        every { onSignalStrengthsChanged(any()) } answers { callOriginal() }
        every { this@mockk["onService"](any<ServiceState>()) } answers { received += firstArg<Any>(); Unit }
        every { this@mockk["onSignal"](any<SignalStrength>()) } answers { received += firstArg<Any>(); Unit }
    }

    @Test
    fun `null payloads are ignored and real ones forwarded`() {
        callback.onServiceStateChanged(null)
        callback.onSignalStrengthsChanged(null)
        assertEquals(emptyList<Any>(), received)
        val state = mockk<ServiceState>()
        val signal = mockk<SignalStrength>()
        callback.onServiceStateChanged(state)
        callback.onSignalStrengthsChanged(signal)
        assertEquals(listOf<Any>(state, signal), received)
    }
}
