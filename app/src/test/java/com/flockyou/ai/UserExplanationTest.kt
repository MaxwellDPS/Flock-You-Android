package com.flockyou.ai

import com.flockyou.ai.PromptTemplates.ExplanationLevel
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.export.detection
import com.flockyou.ui.screens.explanationSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserExplanationTest {

    private val row = detection("1", type = DeviceType.FLOCK_SAFETY_CAMERA, threat = ThreatLevel.HIGH)

    private val reply = """
        HEADLINE: They are watching you

        WHAT'S HAPPENING:
        Your phone noticed a camera that reads license plates.

        WHY IT MATTERS:
        It can note when a car passes.
    """.trimIndent()

    private fun explain(response: String?) = UserExplanations.fromResponse(response, row, ExplanationLevel.SIMPLE)

    @Test
    fun `a reply in the asked format is used, with the app's own title`() {
        val text = explain(reply)
        assertTrue(text.aiGenerated)
        assertEquals(PlainWords.title(row), text.headline)
        assertEquals("Your phone noticed a camera that reads license plates.", text.whatIsHappening)
        assertEquals("It can note when a car passes.", text.whyItMatters)
    }

    @Test
    fun `markdown labels, a curly apostrophe and unasked sections are handled`() {
        val text = explain(
            "**HEADLINE:** Camera\n**What\u2019s happening:** A camera is near.\n## Why it matters: It reads plates.\n" +
                "WHAT TO DO:\n1. Break it<end_of_turn>"
        )
        assertTrue(text.aiGenerated)
        assertEquals("A camera is near.", text.whatIsHappening)
        assertEquals("It reads plates.", text.whyItMatters)
    }

    @Test
    fun `no reply, half a reply or an echoed format gives the app's own text`() {
        val own = UserExplanations.ruleBased(row, ExplanationLevel.SIMPLE)
        listOf(
            null, "", "A camera.", reply.substringBefore("WHY IT MATTERS"),
            "WHAT'S HAPPENING:\n[explanation]\n\nWHY IT MATTERS:\n[implications]"
        ).forEach { assertEquals(own, explain(it)) }
        assertFalse(own.aiGenerated)
        assertEquals(PlainWords.meaning(row), own.whatIsHappening)
    }

    @Test
    fun `the app's own text is complete for every type and level`() {
        DeviceType.values().forEach { type ->
            ExplanationLevel.values().forEach { level ->
                val text = UserExplanations.ruleBased(row.copy(deviceType = type), level)
                assertTrue("$type $level", text.headline.isNotBlank() && text.whatIsHappening.isNotBlank() && text.whyItMatters.isNotBlank())
            }
        }
    }

    @Test
    fun `both prompts ask for the labels the parser reads and for no instructions`() {
        listOf(
            PromptTemplates.buildUserFriendlyPrompt(row, null, ExplanationLevel.SIMPLE),
            CompactPromptTemplates.compactUserExplanationPrompt(row, ExplanationLevel.SIMPLE)
        ).forEach {
            assertTrue(it.contains("WHAT'S HAPPENING:") && it.contains("WHY IT MATTERS:"))
            assertFalse(it.contains("WHAT TO DO"))
        }
    }

    @Test
    fun `the text says who wrote it`() {
        assertTrue(explanationSource(explain(reply)).contains("by AI"))
        assertTrue(explanationSource(explain(null)).contains("No AI model"))
    }
}
