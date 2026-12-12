package com.flockyou.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FpVerdictParserTest {

    @Test
    fun `plain verdicts are read`() {
        assertEquals(true, FpVerdictParser.parse("FALSE_POSITIVE: YES\nCONFIDENCE: 80"))
        assertEquals(false, FpVerdictParser.parse("FALSE_POSITIVE: NO\nCONFIDENCE: 95"))
        assertEquals(true, FpVerdictParser.parse("false_positive:yes"))
        assertEquals(false, FpVerdictParser.parse("FALSE_POSITIVE: No."))
    }

    @Test
    fun `an echoed format line is not a verdict`() {
        // The prompt's own format line, repeated by the model
        assertNull(FpVerdictParser.parse("FALSE_POSITIVE: YES or NO\nCONFIDENCE: number 0-100"))
        assertNull(FpVerdictParser.parse("FALSE_POSITIVE: YES/NO"))
        assertNull(FpVerdictParser.parse("FALSE_POSITIVE: yes | no"))
        assertNull(FpVerdictParser.parse("FALSE_POSITIVE: NO or YES"))
    }

    @Test
    fun `the answer after an echoed format line is used`() {
        val reply = """
            Respond in this format:
            FALSE_POSITIVE: YES or NO
            CONFIDENCE: number 0-100

            FALSE_POSITIVE: NO
            CONFIDENCE: 90
            REASON: matches a known ALPR signature
        """.trimIndent()
        assertEquals(false, FpVerdictParser.parse(reply))
        assertEquals(true, FpVerdictParser.parse("FALSE_POSITIVE: YES or NO\nFALSE_POSITIVE: YES"))
    }

    @Test
    fun `words that only start with yes or no are not verdicts`() {
        assertNull(FpVerdictParser.parse("FALSE_POSITIVE: NOT SURE"))
        assertNull(FpVerdictParser.parse("FALSE_POSITIVE: NONE"))
        assertNull(FpVerdictParser.parse("FALSE_POSITIVE: YESTERDAY"))
        assertNull(FpVerdictParser.parse("I cannot tell."))
        assertNull(FpVerdictParser.parse(""))
    }

    @Test
    fun `a verdict followed by other text still counts`() {
        assertEquals(true, FpVerdictParser.parse("FALSE_POSITIVE: YES, this is a home router"))
        assertEquals(false, FpVerdictParser.parse("FALSE_POSITIVE: NO - or so the signature suggests"))
    }
}
