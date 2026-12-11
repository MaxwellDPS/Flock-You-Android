package com.flockyou.ui.components

import android.util.Log
import com.flockyou.data.oui.OuiLookupService
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Unknown OUIs must not crash: ConcurrentHashMap rejects null values (crash on the Detections screen). */
@OptIn(ExperimentalCoroutinesApi::class)
class OuiLookupViewModelTest {

    @Before
    fun setUp() {
        // android.util.Log is not available in local unit tests; the failure path logs.
        mockkStatic(Log::class)
        every { Log.w(any<String>(), any<String>()) } returns 0
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
    }

    @Test
    fun `unknown manufacturer is remembered as a miss without crashing`() {
        val service = mockk<OuiLookupService>()
        coEvery { service.getManufacturer(any()) } returns null
        val vm = OuiLookupViewModel(service)

        assertNull(vm.lookupManufacturer("B4:1E:52:09:14:09"))
        assertNull(vm.lookupManufacturer("B4:1E:52:09:14:09"))
        assertTrue(vm.lookupResults.value.containsKey(vm.lookupResults.value.keys.single()))
        assertNull(vm.lookupResults.value.values.single())
    }

    @Test
    fun `known manufacturer is cached`() {
        val service = mockk<OuiLookupService>()
        coEvery { service.getManufacturer(any()) } returns "Acme"
        val vm = OuiLookupViewModel(service)

        vm.lookupManufacturer("00:11:22:33:44:55")
        assertEquals("Acme", vm.lookupManufacturer("00:11:22:33:44:55"))
    }

    @Test
    fun `failing lookup does not crash and is retried`() {
        val service = mockk<OuiLookupService>()
        var calls = 0
        coEvery { service.getManufacturer(any()) } answers {
            if (calls++ == 0) throw IllegalStateException("db closed") else "Acme"
        }
        val vm = OuiLookupViewModel(service)

        assertNull(vm.lookupManufacturer("00:11:22:33:44:55"))
        vm.lookupManufacturer("00:11:22:33:44:55")
        assertEquals("Acme", vm.lookupManufacturer("00:11:22:33:44:55"))
    }
}
