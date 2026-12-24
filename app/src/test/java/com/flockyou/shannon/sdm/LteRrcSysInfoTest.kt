package com.flockyou.shannon.sdm

import com.flockyou.shannon.sdm.NasSignalingEvent.LegacyReselectionPriority
import com.flockyou.shannon.sdm.NasSignalingEvent.NoReselectionInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Message names are those of `named_cases` in tools/rrc_schema/gen_rrc_schema.py. */
class LteRrcSysInfoTest {

    private val info = LteRrcSysInfo()

    private fun bcch(name: String) = info.onBcchDlSch(RrcVectors.named(name), 5L)
    private fun dcch(name: String) = info.onDlDcch(RrcVectors.named(name), 5L)

    // ---- reselection priorities

    @Test
    fun `2G ranked above the cell's own frequency is reported once SIB3 is known`() {
        assertTrue(bcch("sib1_a_3_7").isEmpty())
        assertTrue(bcch("si_sib7_p7").isEmpty()) // nothing to compare with yet
        val event = bcch("si_sib3_p6").single() as LegacyReselectionPriority
        assertEquals(LteRrcSysInfo.RAT_2G, event.targetRat)
        assertEquals(7, event.legacyPriority) // highest of the two listed frequency groups
        assertEquals(6, event.servingPriority)
        assertEquals(5L, event.timestamp)
    }

    @Test
    fun `order of the two SIBs does not matter`() {
        bcch("si_sib3_p6")
        assertEquals(7, (bcch("si_sib7_p7").single() as LegacyReselectionPriority).legacyPriority)
    }

    @Test
    fun `equal priority is reported`() {
        bcch("si_sib3_p6")
        assertEquals(6, (bcch("si_sib7_p6").single() as LegacyReselectionPriority).legacyPriority)
    }

    @Test
    fun `2G below the cell's own frequency is ordinary`() {
        bcch("si_sib3_p6")
        assertTrue(bcch("si_sib7_p2").isEmpty())
        assertTrue(bcch("si_sib6_p4").isEmpty())
    }

    @Test
    fun `frequencies listed without a priority are not ranked`() {
        bcch("si_sib3_p3")
        assertTrue(bcch("si_sib7_none").isEmpty())
    }

    @Test
    fun `3G is reported as 3G, from the FDD or the TDD list`() {
        bcch("si_sib3_p6")
        val fdd = bcch("si_sib6_p6").single() as LegacyReselectionPriority
        assertEquals(LteRrcSysInfo.RAT_3G, fdd.targetRat)
        assertEquals(6, fdd.legacyPriority)

        val other = LteRrcSysInfo()
        other.onBcchDlSch(RrcVectors.named("si_sib3_p6"), 0L)
        val tdd = other.onBcchDlSch(RrcVectors.named("si_sib6_tdd7_sib7_p1"), 0L).single() as LegacyReselectionPriority
        assertEquals(LteRrcSysInfo.RAT_3G, tdd.targetRat) // the 2G entry in the same message has priority 1
        assertEquals(7, tdd.legacyPriority)
    }

    @Test
    fun `SIB3 is found behind SIB2 in the same message`() {
        bcch("si_sib7_p6")
        val event = bcch("si_sib2_sib3_p5").single() as LegacyReselectionPriority
        assertEquals(5, event.servingPriority)
    }

    @Test
    fun `each cell and technology is reported once`() {
        bcch("sib1_a_3_7")
        bcch("si_sib3_p3")
        assertEquals(1, bcch("si_sib7_p6").size)
        assertTrue(bcch("si_sib7_p7").isEmpty()) // 2G already reported for this cell
        assertEquals(LteRrcSysInfo.RAT_3G, (bcch("si_sib6_p4").single() as LegacyReselectionPriority).targetRat)
    }

    @Test
    fun `a repeated message is looked at once`() {
        bcch("si_sib3_p6")
        assertEquals(1, bcch("si_sib7_p7").size)
        val before = info.decoded
        assertTrue(bcch("si_sib7_p7").isEmpty())
        assertEquals(before, info.decoded)
    }

    @Test
    fun `another cell starts over`() {
        bcch("sib1_a_3_7")
        bcch("si_sib3_p3")
        assertEquals(1, bcch("si_sib7_p6").size)
        bcch("sib1_b_3")
        // The old cell's SIB3 must not be paired with the new cell's SIB7
        assertTrue(bcch("si_sib7_p7").isEmpty())
        assertEquals(1, bcch("si_sib3_p6").size)
    }

    @Test
    fun `the same cell seen again does not start over`() {
        bcch("sib1_a_3_7")
        bcch("si_sib3_p3")
        assertEquals(1, bcch("si_sib7_p6").size)
        info.onBcchDlSch(RrcVectors.named("sib1_a_3_7") + byteArrayOf(0), 0L) // same SIB1, not byte-identical
        assertTrue(bcch("si_sib7_p7").isEmpty())
    }

    @Test
    fun `a new cell that sends the old cell's SIBs byte for byte is judged on its own`() {
        bcch("sib1_a_3_7")
        assertTrue(bcch("si_sib3_p6").isEmpty())
        bcch("sib1_b_3") // for example a clone of A that adds a 2G list
        assertTrue(bcch("si_sib3_p6").isEmpty())
        assertEquals(6, (bcch("si_sib7_p7").single() as LegacyReselectionPriority).servingPriority)
    }

    @Test
    fun `coming back to a cell is a cell change, and each cell is reported once`() {
        bcch("sib1_a_3_7")
        bcch("si_sib3_p3")
        assertEquals(1, bcch("si_sib7_p6").size)
        bcch("sib1_b_3")
        assertTrue(bcch("si_sib3_p6").isEmpty())
        bcch("sib1_a_3_7") // A again, byte-identical
        // B's SIB3 (priority 6) must not be compared with A's list
        assertTrue(bcch("si_sib6_p4").isEmpty())
        val threeG = bcch("si_sib3_p3").single() as LegacyReselectionPriority
        assertEquals(LteRrcSysInfo.RAT_3G, threeG.targetRat)
        assertEquals(3, threeG.servingPriority)
        assertTrue(bcch("si_sib7_p6").isEmpty()) // 2G was reported for A before
    }

    @Test
    fun `a repeated SIB1 is decoded once`() {
        bcch("sib1_a_3_7")
        val before = info.decoded
        assertTrue(bcch("sib1_a_3_7").isEmpty())
        assertEquals(before, info.decoded)
    }

    // ---- SIB1 schedule

    @Test
    fun `SIB1 that schedules no SIB3 is reported once per cell`() {
        assertTrue(bcch("sib1_c_none").single() is NoReselectionInfo)
        assertTrue(info.onBcchDlSch(RrcVectors.named("sib1_c_none") + byteArrayOf(0), 0L).isEmpty())
        assertTrue(bcch("sib1_d_only2").single() is NoReselectionInfo) // another cell, SIB2 only
        assertTrue(bcch("sib1_b_3").isEmpty())
    }

    @Test
    fun `other system information gives nothing`() {
        assertTrue(bcch("si_sib5").isEmpty())
        assertTrue(info.onBcchDlSch(ByteArray(0), 0L).isEmpty())
        assertTrue(info.onBcchDlSch(RrcVectors.hex("ffffffff"), 0L).isEmpty())
    }

    // ---- handover

    private fun handoverSecurity(name: String) = dcch(name) as NasSignalingEvent.SecurityModeCommand

    @Test
    fun `handover security algorithms are read from behind the rest of the reconfiguration`() {
        val nullCipher = handoverSecurity("rc_intra_eea0_eia2") // after measConfig, mobilityControlInfo, NAS list, radio config
        assertEquals(CipherAlgorithm.EEA0, nullCipher.cipherAlgorithm)
        assertEquals(IntegrityAlgorithm.EIA2, nullCipher.integrityAlgorithm)
        assertEquals(SecurityLayer.RRC_HANDOVER, nullCipher.layer)

        val normal = handoverSecurity("rc_intra_eea2_eia2")
        assertEquals(CipherAlgorithm.EEA2, normal.cipherAlgorithm)
        assertEquals(IntegrityAlgorithm.EIA2, normal.integrityAlgorithm)

        val nullIntegrity = handoverSecurity("rc_intra_eea1_eia0")
        assertEquals(CipherAlgorithm.EEA1, nullIntegrity.cipherAlgorithm)
        assertEquals(IntegrityAlgorithm.EIA0, nullIntegrity.integrityAlgorithm)

        val fromOtherRat = handoverSecurity("rc_inter_eea0_eia1")
        assertEquals(CipherAlgorithm.EEA0, fromOtherRat.cipherAlgorithm)
        assertEquals(IntegrityAlgorithm.EIA1, fromOtherRat.integrityAlgorithm)
    }

    @Test
    fun `reconfiguration that names no algorithms gives nothing`() {
        assertNull(dcch("rc_intra_noalg")) // handover keeping the current algorithms
        assertNull(dcch("rc_nosec"))       // no handover
    }

    @Test
    fun `handover or cell change order to 2G is a forced move to 2G`() {
        assertEquals("handover", (dcch("mob_r8_ho_geran") as NasSignalingEvent.Forced2gRedirect).releaseCause)
        assertEquals("handover", (dcch("mob_r9_ho_geran") as NasSignalingEvent.Forced2gRedirect).releaseCause)
        assertEquals("cellChangeOrder", (dcch("mob_r8_cco") as NasSignalingEvent.Forced2gRedirect).releaseCause)
        val callFallback = dcch("mob_r8_ho_geran_csfb") as NasSignalingEvent.Forced2gRedirect
        assertEquals(LteRrcParser.RELEASE_CAUSE_CS_FALLBACK, callFallback.releaseCause)
        assertTrue(callFallback.csFallbackIndicated)
        assertEquals(false, (dcch("mob_r8_ho_geran") as NasSignalingEvent.Forced2gRedirect).csFallbackIndicated)
        assertNull(dcch("mob_r8_ho_utra"))
    }

    @Test
    fun `without a schema nothing is decoded and nothing throws`() {
        val none = LteRrcSysInfo(decoder = null)
        assertTrue(none.onBcchDlSch(RrcVectors.named("si_sib7_p7"), 0L).isEmpty())
        assertNull(none.onDlDcch(RrcVectors.named("mob_r8_ho_geran"), 0L))
        assertEquals(false, none.available)
    }
}
