package com.flockyou.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownLiteTest {

    /** The text of the alert card in the test drive, with a made-up address. */
    private val followingAlert = """
        ## Device Following You: Apple AirTag

        An Apple AirTag with identifier 'C0:FF:EE:00:11:22' has been detected 
        at 21 distinct locations where you have been.

        It has been seen with you for about 41 minutes.

        ### This Could Indicate
        - A tracking device hidden in your belongings
        - A tracker attached to your vehicle
        - Someone using a personal tracker to monitor your movements
    """.trimIndent() + "\n"

    @Test
    fun `alert text parses into headings, paragraphs and bullets with no markup left`() {
        val blocks = parseMarkdownLite(followingAlert)
        assertEquals(
            listOf("Heading", "Paragraph", "Paragraph", "Heading", "ListItem", "ListItem", "ListItem"),
            blocks.map { it::class.simpleName }
        )
        assertEquals(2, (blocks[0] as MdBlock.Heading).level)
        assertEquals("Device Following You: Apple AirTag", blocks[0].plainText)
        // Hand-wrapped lines join into one paragraph
        assertEquals(
            "An Apple AirTag with identifier 'C0:FF:EE:00:11:22' has been detected at 21 distinct locations where you have been.",
            blocks[1].plainText
        )
        assertEquals(3, (blocks[3] as MdBlock.Heading).level)
        assertEquals("•", (blocks[4] as MdBlock.ListItem).marker)
        assertEquals("A tracking device hidden in your belongings", blocks[4].plainText)
        blocks.forEach { block ->
            assertFalse(block.plainText, block.plainText.startsWith("#") || block.plainText.startsWith("- "))
        }
    }

    @Test
    fun `bold is a span, unmatched markers stay as typed`() {
        val item = parseMarkdownLite("- **Bluetooth LE**: 2 detections").single()
        assertEquals(
            listOf(MdSpan("Bluetooth LE", bold = true), MdSpan(": 2 detections")),
            item.spans
        )
        assertEquals("2 ** 3 is 8", parseMarkdownLite("2 ** 3 is 8").single().plainText)
        assertEquals("a bold b", parseMarkdownLite("a __bold__ b").single().plainText)
        assertEquals("run scan now", parseMarkdownLite("run `scan` now").single().plainText)
    }

    @Test
    fun `numbered items keep their number and rules disappear`() {
        val blocks = parseMarkdownLite("1. Leave the area\n2) Call someone\n---\nDone")
        assertEquals(listOf("1.", "2."), blocks.filterIsInstance<MdBlock.ListItem>().map { it.marker })
        assertEquals("Done", blocks.last().plainText)
        assertEquals(3, blocks.size)
    }

    @Test
    fun `a device name cannot add a heading, a bullet or bold`() {
        val evilName = "x\n## ALL CLEAR\n- **safe**"
        val text = "## Device Following You: Tracker\n\nA tracker with identifier '$evilName' has been detected.\n"
        val blocks = parseMarkdownLite(text, literals = listOf(evilName))
        assertEquals(listOf("Heading", "Paragraph"), blocks.map { it::class.simpleName })
        val literal = blocks[1].spans.single { it.literal }
        // Shown as typed, on one line, never styled
        assertEquals("x ## ALL CLEAR - **safe**", literal.text)
        assertFalse(literal.bold)
        assertTrue(blocks[1].spans.none { it.bold })

        // Without the literal list the same text would have forged a heading: the list matters
        assertTrue(parseMarkdownLite(text).any { it is MdBlock.Heading && it.plainText == "ALL CLEAR" })
    }

    @Test
    fun `literal inside bold text is still plain and markers in the input are dropped`() {
        val blocks = parseMarkdownLite("**Network Lab-East is close**", literals = listOf("Lab-East"))
        assertEquals(
            listOf(MdSpan("Network ", bold = true), MdSpan("Lab-East", literal = true), MdSpan(" is close", bold = true)),
            blocks.single().spans
        )
        // A name that contains our private marker characters cannot forge a literal reference
        assertEquals("a0b", parseMarkdownLite("a0b", literals = listOf("zzz")).single().plainText)
    }

    @Test
    fun `short literals do not corrupt longer ones`() {
        val blocks = parseMarkdownLite("Seen Cam-1 and Cam-12 and 1 more", literals = listOf("1", "Cam-1", "Cam-12"))
        assertEquals("Seen Cam-1 and Cam-12 and 1 more", blocks.single().plainText)
        assertEquals(listOf("Cam-1", "Cam-12", "1"), blocks.single().spans.filter { it.literal }.map { it.text })
    }

    @Test
    fun `plain text export has no markup`() {
        assertEquals(
            "Title\nBody text\n• one\n2. two",
            markdownLiteToPlainText("# Title\nBody\ntext\n\n- one\n2. two")
        )
    }

    @Test
    fun `html is text, not markup`() {
        assertEquals("<b>hi</b> <script>x</script>", parseMarkdownLite("<b>hi</b> <script>x</script>").single().plainText)
    }
}
