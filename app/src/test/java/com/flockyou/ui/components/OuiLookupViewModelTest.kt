package com.flockyou.ui.components

import com.flockyou.data.oui.OuiLookupService
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OuiLookupViewModelTest {

    private val service = mockk<OuiLookupService>()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        io.mockk.mockkStatic(android.util.Log::class)
        io.mockk.every { android.util.Log.w(any<String>(), any<String>()) } returns 0
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        io.mockk.unmockkStatic(android.util.Log::class)
    }

    @Test
    fun `unknown maker does not crash and is not looked up twice`() {
        coEvery { service.getManufacturer(any()) } returns null
        val viewModel = OuiLookupViewModel(service)

        // Used to throw NullPointerException from ConcurrentHashMap.put
        assertNull(viewModel.lookupManufacturer("02:00:00:12:34:56"))
        assertNull(viewModel.lookupManufacturer("02:00:00:12:34:56"))
        assertNull(viewModel.getCachedManufacturer("02:00:00:12:34:56"))

        coVerify(exactly = 1) { service.getManufacturer(any()) }
    }

    @Test
    fun `known maker is cached and published`() {
        coEvery { service.getManufacturer(any()) } returns "Example Corp"
        val viewModel = OuiLookupViewModel(service)

        viewModel.lookupManufacturer("00:00:5E:00:53:01")

        assertEquals("Example Corp", viewModel.lookupManufacturer("00-00-5E-00-53-01"))
        assertEquals("Example Corp", viewModel.lookupResults.value["00005E"])
        coVerify(exactly = 1) { service.getManufacturer(any()) }
    }

    @Test
    fun `a failed lookup can be tried again`() {
        coEvery { service.getManufacturer(any()) } throws IllegalStateException("database closed") andThen "Example Corp"
        val viewModel = OuiLookupViewModel(service)

        assertNull(viewModel.lookupManufacturer("00:00:5E:00:53:01"))
        viewModel.lookupManufacturer("00:00:5E:00:53:01")

        assertEquals("Example Corp", viewModel.getCachedManufacturer("00:00:5E:00:53:01"))
    }
}
