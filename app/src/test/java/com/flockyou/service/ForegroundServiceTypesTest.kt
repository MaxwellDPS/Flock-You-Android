package com.flockyou.service

import android.content.pm.ServiceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundServiceTypesTest {

    private val loc = ForegroundServiceTypes.LOCATION
    private val mic = ForegroundServiceTypes.MICROPHONE
    private val special = ForegroundServiceTypes.SPECIAL_USE

    @Test
    fun `constants match the platform`() {
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION, loc)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE, mic)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE, special)
    }

    @Test
    fun `ultrasonic on asks for the microphone first and can always fall back without it`() {
        assertEquals(listOf(loc or mic, loc, special or mic, special), ForegroundServiceTypes.attempts(34, wantMicrophone = true))
        assertEquals(listOf(loc or mic, loc), ForegroundServiceTypes.attempts(31, wantMicrophone = true))
        for (sdk in 30..35) {
            val attempts = ForegroundServiceTypes.attempts(sdk, wantMicrophone = true)
            assertTrue(ForegroundServiceTypes.includesMicrophone(attempts.first()))
            assertTrue("sdk $sdk needs a fallback without microphone",
                attempts.any { !ForegroundServiceTypes.includesMicrophone(it) })
        }
    }

    @Test
    fun `ultrasonic off never claims the microphone`() {
        assertEquals(listOf(loc, special), ForegroundServiceTypes.attempts(34, wantMicrophone = false))
        assertEquals(listOf(loc), ForegroundServiceTypes.attempts(29, wantMicrophone = true)) // type exists from API 30
        assertEquals(listOf(ForegroundServiceTypes.NONE), ForegroundServiceTypes.attempts(28, wantMicrophone = true))
    }
}
