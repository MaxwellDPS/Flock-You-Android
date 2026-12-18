package com.flockyou.ui.screens.settings

import com.flockyou.adsb.history.AircraftPhotoResult
import com.flockyou.adsb.history.AircraftPhotoSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AircraftPhotoTextTest {

    @Test
    fun `the note says what is sent, to whom, and that it waits for a tap`() {
        val note = AircraftPhotoText.NOTE
        assertTrue(note.contains("planespotters.net") && note.contains("hexdb.io"))
        assertTrue(note.contains("aircraft address") && note.contains("network address"))
        assertTrue(note.contains("until you tap") && note.contains("not saved"))
    }

    @Test
    fun `outcomes`() {
        assertEquals(
            "Picture from planespotters.net, loaded over Tor",
            AircraftPhotoText.credit(AircraftPhotoResult.Found(ByteArray(1), AircraftPhotoSource.PLANESPOTTERS, viaTor = true))
        )
        assertEquals(
            "Picture from hexdb.io",
            AircraftPhotoText.credit(AircraftPhotoResult.Found(ByteArray(1), AircraftPhotoSource.HEXDB, viaTor = false))
        )
        assertTrue(AircraftPhotoText.message(AircraftPhotoResult.Refused).contains("browser check"))
        assertTrue(AircraftPhotoText.message(AircraftPhotoResult.TorUnavailable("Orbot is not running")).contains("nothing was sent"))
        assertTrue(AircraftPhotoText.message(AircraftPhotoResult.NoPicture).contains("Neither site"))
    }
}
