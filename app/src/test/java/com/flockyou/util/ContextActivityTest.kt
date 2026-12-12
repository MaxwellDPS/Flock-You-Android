package com.flockyou.util

import android.content.Context
import android.content.ContextWrapper
import android.view.ContextThemeWrapper
import androidx.fragment.app.FragmentActivity
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * The lock screen lives in a Compose Dialog, where the context is a wrapper around the
 * activity. The biometric prompt needs the activity itself.
 */
class ContextActivityTest {

    private val activity = mockk<FragmentActivity>()

    private fun wrapper(base: Context?): ContextWrapper =
        mockk<ContextThemeWrapper> { every { baseContext } returns base }

    @Test
    fun `the activity itself is returned`() {
        assertSame(activity, activity.findFragmentActivity())
    }

    @Test
    fun `a dialog theme wrapper around the activity is unwrapped`() {
        assertSame(activity, wrapper(activity).findFragmentActivity())
    }

    @Test
    fun `several nested wrappers are unwrapped`() {
        assertSame(activity, wrapper(wrapper(wrapper(activity))).findFragmentActivity())
    }

    @Test
    fun `a context with no activity behind it gives null`() {
        assertNull(mockk<Context>().findFragmentActivity())
        assertNull(wrapper(mockk<Context>()).findFragmentActivity())
        assertNull(wrapper(null).findFragmentActivity())
    }

    @Test
    fun `a wrapper that returns itself does not loop forever`() {
        val self = mockk<ContextWrapper>()
        every { self.baseContext } returns self
        assertNull(self.findFragmentActivity())
    }
}
