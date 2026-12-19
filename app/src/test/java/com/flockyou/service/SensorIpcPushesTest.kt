package com.flockyou.service

import com.flockyou.service.IpcPushCoalescer.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorIpcPushesTest {
    @Test
    fun `five requests of one poll are one send now and one at the end of the window`() {
        var now = 10_000L
        val pushes = SensorIpcPushes { now }
        // 2026-12-19: five collectors asked for the cellular message within 25 ms
        val actions = listOf(0L, 3L, 16L, 19L, 25L).map { now = 10_000L + it; pushes.of(3).request() }
        assertEquals(1, actions.count { it is Action.SendNow })
        assertEquals(1, actions.count { it is Action.SendLater })
        assertEquals(3, actions.count { it is Action.Covered })
        val later = actions.filterIsInstance<Action.SendLater>().single()
        now = 10_000L + SensorIpcPushes.WINDOW_MS
        assertTrue(pushes.of(3).trailingDue(later.token))
    }

    @Test
    fun `each message has its own window`() {
        val pushes = SensorIpcPushes { 0L }
        assertSame(pushes.of(1), pushes.of(1))
        assertNotSame(pushes.of(1), pushes.of(2))
    }

    @Test
    fun `three lists of a message share its budget`() {
        assertEquals(32_000, IpcPayloadLimits.perList(3))
        assertEquals(IpcPayloadLimits.MAX_JSON_CHARS, IpcPayloadLimits.perList(1))
    }
}
