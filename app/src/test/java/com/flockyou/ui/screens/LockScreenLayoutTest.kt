package com.flockyou.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LockScreenLayoutTest {

    @Test
    fun `pin dots show at least four placeholders and grow with the entered digits`() {
        assertEquals(4, pinDotCount(0))
        assertEquals(4, pinDotCount(3))
        assertEquals(4, pinDotCount(4))
        assertEquals(6, pinDotCount(6))
        assertEquals(8, pinDotCount(8))
    }

    @Test
    fun `pin dots never pad beyond the entered length`() {
        for (n in MIN_PIN_LENGTH..MAX_PIN_LENGTH) {
            assertEquals(n, pinDotCount(n))
        }
    }

    @Test
    fun `digits entered description handles singular and plural`() {
        assertEquals("0 digits entered", digitsEnteredDescription(0))
        assertEquals("1 digit entered", digitsEnteredDescription(1))
        assertEquals("5 digits entered", digitsEnteredDescription(5))
    }

    @Test
    fun `portrait phone is single pane with the largest key`() {
        val layout = lockScreenLayout(411f, 891f)
        assertFalse(layout.twoPane)
        assertEquals(LOCK_KEY_MAX_DP, layout.keySizeDp, 0.001f)
    }

    @Test
    fun `landscape phone is two pane with keys fitted to the height`() {
        val layout = lockScreenLayout(891f, 411f)
        assertTrue(layout.twoPane)
        assertEquals((411f - LOCK_TWO_PANE_CHROME_DP) / 5f, layout.keySizeDp, 0.001f)
        assertTrue(layout.keySizeDp in LOCK_KEY_MIN_TWO_PANE_DP..LOCK_KEY_MAX_DP)
    }

    @Test
    fun `two pane key size is clamped to the touch target minimum`() {
        val layout = lockScreenLayout(700f, 200f)
        assertTrue(layout.twoPane)
        assertEquals(LOCK_KEY_MIN_TWO_PANE_DP, layout.keySizeDp, 0.001f)
    }

    @Test
    fun `portrait key size is clamped between 64 and 80`() {
        assertEquals(LOCK_KEY_MIN_PORTRAIT_DP, lockScreenLayout(360f, 640f).keySizeDp, 0.001f)
        assertEquals(LOCK_KEY_MAX_DP, lockScreenLayout(800f, 1280f).keySizeDp, 0.001f)
    }

    @Test
    fun `two pane threshold edges`() {
        // Height exactly at the limit stays single pane; just below switches.
        assertFalse(lockScreenLayout(1000f, 600f).twoPane)
        assertTrue(lockScreenLayout(1000f, 599f).twoPane)
        // Square windows are not landscape.
        assertFalse(lockScreenLayout(500f, 500f).twoPane)
        assertTrue(lockScreenLayout(501f, 500f).twoPane)
        // Tall landscape tablets keep the single column.
        assertFalse(lockScreenLayout(1280f, 800f).twoPane)
    }
}
