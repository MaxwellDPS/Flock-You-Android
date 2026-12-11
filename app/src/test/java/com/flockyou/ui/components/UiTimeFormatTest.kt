package com.flockyou.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

class UiTimeFormatTest {

    // 2023-11-14T22:13:20Z
    private val epoch = 1_700_000_000_000L
    private val utc: ZoneId = ZoneOffset.UTC

    @Test
    fun `formats fixed epoch in UTC`() {
        assertEquals("22:13:20", UiTimeFormat.format(epoch, "HH:mm:ss", Locale.US, utc))
    }

    @Test
    fun `same pattern twice gives equal output`() {
        val first = UiTimeFormat.format(epoch, "HH:mm:ss", Locale.US, utc)
        val second = UiTimeFormat.format(epoch, "HH:mm:ss", Locale.US, utc)
        assertEquals(first, second)
    }

    @Test
    fun `date pattern uses zone`() {
        assertEquals("2023-11-14", UiTimeFormat.format(epoch, "yyyy-MM-dd", Locale.US, utc))
    }
}
