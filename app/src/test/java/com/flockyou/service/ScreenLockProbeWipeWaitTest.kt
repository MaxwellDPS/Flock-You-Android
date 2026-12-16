package com.flockyou.service

import androidx.work.WorkInfo
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** The screen-lock purge waits on work that finishes in another process, so it must re-read. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScreenLockProbeWipeWaitTest {
    private fun info(state: WorkInfo.State): WorkInfo = mockk { every { this@mockk.state } returns state }

    @Test
    fun `a state change made elsewhere is seen on a later read`() = runTest {
        val done = info(WorkInfo.State.SUCCEEDED)
        val reads = ArrayDeque(listOf(null, info(WorkInfo.State.ENQUEUED), info(WorkInfo.State.RUNNING), done))
        val result = awaitFinished(timeoutMs = 15_000, pollMs = 250) { reads.removeFirst() }
        assertSame(done, result)
        assertEquals(750, currentTime)
    }

    @Test
    fun `a failed worker is returned rather than waited out`() = runTest {
        val failed = info(WorkInfo.State.FAILED)
        assertSame(failed, awaitFinished(timeoutMs = 15_000, pollMs = 250) { failed })
        assertEquals(0, currentTime)
    }

    @Test
    fun `work that never finishes times out`() = runTest {
        val running = info(WorkInfo.State.RUNNING)
        assertNull(awaitFinished(timeoutMs = 15_000, pollMs = 250) { running })
        assertEquals(15_000, currentTime)
    }
}
