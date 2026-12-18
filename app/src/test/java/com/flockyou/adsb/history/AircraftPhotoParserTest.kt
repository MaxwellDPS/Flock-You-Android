package com.flockyou.adsb.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AircraftPhotoParserTest {

    @Test
    fun `request addresses are built only from an aircraft address`() {
        assertEquals("https://www.planespotters.net/hex/AC2320", AircraftPhotoParser.planespottersPage("ac2320"))
        assertEquals("https://hexdb.io/hex-image?hex=ac2320", AircraftPhotoParser.hexdbLookup("AC2320"))
        assertNull(AircraftPhotoParser.planespottersPage("AC2320/../x"))
        assertNull(AircraftPhotoParser.hexdbLookup("ac2320&x=1"))
        assertNull(AircraftPhotoParser.planespottersPage(""))
    }

    @Test
    fun `the first picture of the page is taken at the size for a phone`() {
        val html = """
            <a href="/photo/1"><img src="https://t.plnspttrs.net/12345/1700001_abc123_280.jpg"></a>
            <img data-src="https://cdn.plnspttrs.net/12345/1700001_abc123_o.jpg" />
            <img src="https://cdn.plnspttrs.net/12345/1700001_abc123_l.jpg" />
            <img src="https://t.plnspttrs.net/99999/1600002_zzz_280.jpg" />
        """
        // Same stem as the first picture, large size; not the other aircraft's picture further down
        assertEquals("https://cdn.plnspttrs.net/12345/1700001_abc123_l.jpg", AircraftPhotoParser.planespottersImage(html))
        // Only a thumbnail on the page: that one
        assertEquals(
            "https://t.plnspttrs.net/12345/1700001_abc123_280.jpg",
            AircraftPhotoParser.planespottersImage("""<img src="https://t.plnspttrs.net/12345/1700001_abc123_280.jpg">""")
        )
        assertEquals(
            "https://cdn.plnspttrs.net/12345/photo_o.jpg",
            AircraftPhotoParser.planespottersImage("""<img src="https://cdn.plnspttrs.net/12345/photo_o.jpg" />""")
        )
        assertNull(AircraftPhotoParser.planespottersImage("<html>No photos found</html>"))
    }

    @Test
    fun `a picture address from another host or with extras is not used`() {
        assertNull(AircraftPhotoParser.planespottersImage("""<img src="https://cdn.plnspttrs.net.evil.example/1/a_l.jpg">"""))
        assertNull(AircraftPhotoParser.planespottersImage("""<img src="http://cdn.plnspttrs.net/1/a_l.jpg">"""))
        assertFalse(AircraftPhotoParser.isAllowedImage("https://evil.example/a.jpg"))
        assertFalse(AircraftPhotoParser.isAllowedImage("https://hexdb.io/static/a.jpg?next=https://evil.example"))
        assertFalse(AircraftPhotoParser.isAllowedImage("https://user@hexdb.io/static/a.jpg"))
        assertFalse(AircraftPhotoParser.isAllowedImage("https://hexdb.io:8443/static/a.jpg"))
        assertFalse(AircraftPhotoParser.isAllowedImage("https://hexdb.io/static/../../a.jpg"))
        assertFalse(AircraftPhotoParser.isAllowedImage("https://hexdb.io/static/a.svg"))
        assertTrue(AircraftPhotoParser.isAllowedImage("https://hexdb.io/static/aircraft-images/EI-EFZ.jpg"))
    }

    @Test
    fun `hexdb answers`() {
        assertEquals(
            "https://hexdb.io/static/aircraft-images/EI-EFZ.jpg",
            AircraftPhotoParser.hexdbImage("https://hexdb.io/static/aircraft-images/EI-EFZ.jpg\n")
        )
        assertNull(AircraftPhotoParser.hexdbImage("n/a"))
        assertNull(AircraftPhotoParser.hexdbImage("<html>error</html>"))
        assertNull(AircraftPhotoParser.hexdbImage("https://elsewhere.example/a.jpg"))
    }

    @Test
    fun `the browser check is told from an aircraft page`() {
        assertTrue(AircraftPhotoParser.isChallenge(403, "<title>Just a moment...</title>"))
        assertTrue(AircraftPhotoParser.isChallenge(200, "<title>Just a moment...</title>"))
        assertFalse(AircraftPhotoParser.isChallenge(200, "<title>N881SD</title>"))
        assertFalse(AircraftPhotoParser.isChallenge(404, "Not found"))
    }

    @Test
    fun `the request says nothing about the app`() {
        assertFalse(AircraftPhotoFetcher.USER_AGENT.contains("flock", ignoreCase = true))
        assertFalse(AircraftPhotoFetcher.USER_AGENT.contains("github", ignoreCase = true))
    }
}
