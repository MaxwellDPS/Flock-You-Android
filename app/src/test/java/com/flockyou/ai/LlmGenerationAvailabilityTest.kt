package com.flockyou.ai

import android.content.Context
import android.util.Log
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * v0.0.5 test drive: "Text generation timed out after 95000ms" logged twice a minute although
 * only the rule-based engine existed and nothing waited.
 */
class LlmGenerationAvailabilityTest {

    private val gemini = mockk<GeminiNanoClient>(relaxed = true)
    // Never stubbed: MediaPipeLlmClient holds MediaPipe types and its methods are not
    // intercepted on every JVM (stubbing it fails on the CI JDK). An untouched instance
    // reports "not ready" either way, so the tests drive the Gemini client instead.
    private val mediaPipe = mockk<MediaPipeLlmClient>(relaxed = true)
    private lateinit var manager: LlmEngineManager

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        manager = LlmEngineManager(mockk<Context>(relaxed = true), gemini, mediaPipe)
    }

    @After
    fun tearDown() = unmockkStatic(Log::class)

    @Test
    fun `no LLM loaded - nothing is generated and no timeout is logged`() = runTest {
        every { gemini.isReady() } returns false
        assertFalse(manager.isGenerationAvailable())
        assertNull(manager.generateResponse("prompt"))
        coVerify(exactly = 0) { gemini.generateResponse(any()) }
        verify(exactly = 0) { Log.w(any(), match<String> { it.contains("timed out") }) }
    }

    @Test
    fun `loaded engine that returns nothing is not reported as a timeout`() = runTest {
        every { gemini.isReady() } returns true
        coEvery { gemini.generateResponse(any()) } returns null
        assertTrue(manager.isGenerationAvailable())
        assertNull(manager.generateResponse("prompt"))
        verify(exactly = 0) { Log.w(any(), match<String> { it.contains("timed out") }) }
        verify { Log.w(any(), match<String> { it.contains("no response") }) }
    }

    @Test
    fun `loaded engine response is returned`() = runTest {
        every { gemini.isReady() } returns true
        coEvery { gemini.generateResponse(any()) } returns "answer"
        assertEquals("answer", manager.generateResponse("prompt"))
    }
}
