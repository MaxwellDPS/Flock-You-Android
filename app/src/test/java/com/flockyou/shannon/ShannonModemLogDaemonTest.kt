package com.flockyou.shannon

import com.flockyou.shannon.ShannonModemLogDaemon.Claim
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShannonModemLogDaemonTest {

    private var property = ""
    private var remembered: String? = null
    private var settable = true
    private var storable = true

    /** A new object is a new process: only [property] and [remembered] survive. */
    private fun daemon(wanted: Boolean = true) = ShannonModemLogDaemon(
        getProperty = { property },
        setProperty = { _, value -> if (settable) property = value; settable },
        load = { remembered },
        save = { value -> if (storable) remembered = value; storable }
    ).also { it.wanted = wanted }

    @Test
    fun `an unset property is stock behaviour and is put back as running`() {
        assertEquals(Claim.JUST_STOPPED, daemon().claim())
        assertEquals("0", property)
        // Killed and started again: the earlier value is not overwritten
        assertEquals(Claim.STOPPED, daemon().claim())
        assertTrue(daemon(wanted = false).restore())
        assertEquals("1", property)
        assertNull(remembered)
    }

    @Test
    fun `a daemon that was off before stays off`() {
        property = "0"
        assertEquals(Claim.STOPPED, daemon().claim())
        assertFalse(daemon(wanted = false).restore())
        assertEquals("0", property)
    }

    @Test
    fun `an image without the switch is reported as shared and left alone`() {
        settable = false
        assertEquals(Claim.SHARED, daemon().claim())
        assertNull(remembered)
        settable = true
        storable = false
        assertEquals(Claim.SHARED, daemon().claim())
        assertEquals("", property)
    }

    @Test
    fun `claim and restore follow the last wish, whatever order they run in`() {
        assertNull(daemon(wanted = false).claim())
        assertEquals("", property)
        val on = daemon()
        on.claim()
        assertFalse(on.restore())
        assertEquals("0", property)
    }

    @Test
    fun `a daemon somebody else switched on is not touched, a failed restore is tried again`() {
        daemon().claim()
        property = "1"
        assertFalse(daemon(wanted = false).restore())
        assertNull(remembered)

        daemon().claim()
        settable = false
        assertFalse(daemon(wanted = false).restore())
        settable = true
        assertTrue(daemon(wanted = false).restore())
        assertEquals("1", property)
    }
}
