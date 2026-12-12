package com.flockyou.security

import com.flockyou.data.NukeSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A wipe is done only when every requested step succeeded. */
class NukeOutcomeTest {

    private val all = NukeSettings(wipeDatabase = true, wipeSettings = true, wipeCache = true)

    @Test
    fun `all requested steps wiped is success`() {
        assertTrue(NukeOutcome.isSuccess(all, databaseWiped = true, settingsWiped = true, cacheWiped = true))
        assertEquals(emptyList<String>(), NukeOutcome.failedSteps(all, true, true, true))
        assertNull(NukeOutcome.errorMessage(all, emptyList(), null))
    }

    @Test
    fun `one successful step out of three is not success`() {
        assertFalse(NukeOutcome.isSuccess(all, databaseWiped = true, settingsWiped = false, cacheWiped = false))
        assertFalse(NukeOutcome.isSuccess(all, databaseWiped = false, settingsWiped = true, cacheWiped = false))
        assertFalse(NukeOutcome.isSuccess(all, databaseWiped = false, settingsWiped = false, cacheWiped = true))
    }

    @Test
    fun `a single failed step fails the wipe and is named`() {
        assertFalse(NukeOutcome.isSuccess(all, databaseWiped = true, settingsWiped = true, cacheWiped = false))
        val failed = NukeOutcome.failedSteps(all, databaseWiped = true, settingsWiped = true, cacheWiped = false)
        assertEquals(listOf(NukeOutcome.STEP_CACHE), failed)
        assertEquals("Wipe incomplete: cache not wiped", NukeOutcome.errorMessage(all, failed, null))
    }

    @Test
    fun `failed steps are listed in wipe order with the exception text`() {
        val failed = NukeOutcome.failedSteps(all, databaseWiped = false, settingsWiped = true, cacheWiped = false)
        assertEquals(listOf(NukeOutcome.STEP_DATABASE, NukeOutcome.STEP_CACHE), failed)
        assertEquals(
            "Wipe incomplete: database, cache not wiped - disk error",
            NukeOutcome.errorMessage(all, failed, "disk error")
        )
    }

    @Test
    fun `steps that were not requested do not count against the wipe`() {
        val databaseOnly = NukeSettings(wipeDatabase = true, wipeSettings = false, wipeCache = false)
        assertTrue(NukeOutcome.isSuccess(databaseOnly, databaseWiped = true, settingsWiped = false, cacheWiped = false))
        assertFalse(NukeOutcome.isSuccess(databaseOnly, databaseWiped = false, settingsWiped = false, cacheWiped = false))
    }

    @Test
    fun `nothing requested is not a successful wipe`() {
        val nothing = NukeSettings(wipeDatabase = false, wipeSettings = false, wipeCache = false)
        assertFalse(NukeOutcome.isSuccess(nothing, databaseWiped = false, settingsWiped = false, cacheWiped = false))
        assertEquals("Nothing is selected to wipe", NukeOutcome.errorMessage(nothing, emptyList(), null))
    }
}
