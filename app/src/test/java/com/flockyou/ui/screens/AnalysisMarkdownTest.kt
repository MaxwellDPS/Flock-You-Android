package com.flockyou.ui.screens

import com.flockyou.ui.components.MdBlock
import com.flockyou.ui.components.parseMarkdownLite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Text of the analysis section that is drawn through MarkdownLite. */
class AnalysisMarkdownTest {

    @Test
    fun `recommendations become one bullet each`() {
        val markdown = recommendationsMarkdown(listOf("Leave the area", "Note the time"))

        assertEquals("- Leave the area\n- Note the time", markdown)
        assertEquals(2, parseMarkdownLite(markdown).count { it is MdBlock.ListItem })
    }

    @Test
    fun `a marker the model already wrote is not doubled`() {
        val markdown = recommendationsMarkdown(listOf("- Leave the area", "2. Note the time", "• Check again", "* **Stay** calm"))

        assertEquals("- Leave the area\n- Note the time\n- Check again\n- **Stay** calm", markdown)
    }

    @Test
    fun `a recommendation cannot add blocks of its own`() {
        val markdown = recommendationsMarkdown(listOf("Leave\n## All clear", "  ", ""))
        val blocks = parseMarkdownLite(markdown)

        assertEquals(1, blocks.size)
        assertTrue(blocks.single() is MdBlock.ListItem)
        assertEquals("Leave ## All clear", blocks.single().plainText)
    }

    @Test
    fun `a stored model description is parsed into heading, bold and bullets`() {
        val reason = "## Flock camera\n\n**What:** a plate reader.\n\n- Records plates\n- Uploads them"
        val blocks = parseMarkdownLite(reason)

        assertTrue(blocks[0] is MdBlock.Heading)
        assertTrue(blocks[1].spans.first().bold)
        assertEquals(2, blocks.count { it is MdBlock.ListItem })
        assertTrue(blocks.none { it.plainText.contains("**") || it.plainText.contains("#") })
    }
}
