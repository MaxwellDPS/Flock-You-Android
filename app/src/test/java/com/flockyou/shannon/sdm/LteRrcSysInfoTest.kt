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
        assertTrue(bcch("si_sib5_p2").isEmpty())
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
        bcch("si_sib5_p2") // scheduled by SIB1 A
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
        bcch("si_sib5_p2") // scheduled by SIB1 A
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
        bcch("si_sib5_p2") // scheduled by SIB1 A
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
        bcch("si_sib5_p2") // scheduled by SIB1 A
        bcch("si_sib3_p3")
        assertEquals(1, bcch("si_sib7_p6").size)
        bcch("sib1_b_3")
        assertTrue(bcch("si_sib3_p6").isEmpty())
        bcch("sib1_a_3_7") // A again, byte-identical
        bcch("si_sib5_p2")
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

    // ---- other LTE frequencies (SIB5)

    @Test
    fun `2G below another LTE frequency is not reported although it is above the cell's own`() {
        bcch("sib1_a_3_7")
        bcch("si_sib3_p3")
        assertTrue(bcch("si_sib7_p6").isEmpty()) // SIB5 is scheduled and still to come
        assertTrue(bcch("si_sib5_p7").isEmpty()) // phones go to the LTE layer with priority 7
        assertTrue(info.flush(Long.MAX_VALUE).isEmpty())
    }

    @Test
    fun `2G equal to the highest LTE frequency is reported when SIB5 completes the set`() {
        bcch("sib1_a_3_7")
        bcch("si_sib3_p3")
        assertTrue(bcch("si_sib7_p7").isEmpty())
        val event = bcch("si_sib5_p7").single() as LegacyReselectionPriority
        assertEquals(7, event.legacyPriority)
        assertEquals(3, event.servingPriority)
        assertEquals(7, event.otherLtePriority)
    }

    @Test
    fun `SIB5 without priorities leaves the cell's own frequency to compare with`() {
        bcch("sib1_a_3_7")
        bcch("si_sib3_p3")
        bcch("si_sib7_p6")
        assertNull((bcch("si_sib5_none").single() as LegacyReselectionPriority).otherLtePriority)
    }

    @Test
    fun `a scheduled SIB5 that never comes does not silence the finding`() {
        fun at(name: String, now: Long) = info.onBcchDlSch(RrcVectors.named(name), 5L, now)
        at("sib1_a_3_7", 1_000L)
        at("si_sib3_p3", 1_000L)
        assertTrue(at("si_sib7_p6", 2_000L).isEmpty())
        assertTrue(info.flush(2_000L + LteRrcSysInfo.SIB5_WAIT_MS).isEmpty())
        assertEquals(6, (info.flush(2_001L + LteRrcSysInfo.SIB5_WAIT_MS).single() as LegacyReselectionPriority).legacyPriority)
        assertTrue(info.flush(Long.MAX_VALUE).isEmpty())
    }

    @Test
    fun `leaving the cell before its SIB5 came decides on what was received`() {
        bcch("sib1_a_3_7")
        bcch("si_sib3_p3")
        assertTrue(bcch("si_sib7_p6").isEmpty())
        assertEquals(3, (bcch("sib1_b_3").single() as LegacyReselectionPriority).servingPriority)
        // B is judged on its own
        assertTrue(bcch("si_sib3_p6").isEmpty())
        assertEquals(1, bcch("si_sib7_p7").size)
    }

    // ---- networks of the cell

    @Test
    fun `networks are read from SIB1, an entry without MCC takes the one before it`() {
        assertTrue(info.towerPlmns.isEmpty())
        bcch("sib1_shared")
        assertEquals(setOf("90170", "90101", "00101"), info.towerPlmns)
        bcch("sib1_home")
        assertEquals(setOf("00101"), info.towerPlmns)
        // the same cell identity with another network code, then a list that cannot be read
        bcch("sib1_home_id_other_plmn")
        assertEquals(setOf("90170"), info.towerPlmns)
        bcch("sib1_no_mcc")
        assertTrue(info.towerPlmns.isEmpty())
        bcch("sib1_home")
        info.reset()
        assertTrue(info.towerPlmns.isEmpty())
    }

    @Test
    fun `a SIB1 that cannot be read does not leave the last cell's networks standing`() {
        bcch("sib1_shared")
        assertTrue(info.towerPlmns.isNotEmpty())
        info.onBcchDlSch(byteArrayOf(0x40), 5L) // another cell's SIB1, cut short
        assertTrue(info.towerPlmns.isEmpty())
    }

    @Test
    fun `priorities of the last cell are not compared after a SIB1 that cannot be read`() {
        bcch("sib1_b_3")
        bcch("si_sib3_p3")
        info.onBcchDlSch(byteArrayOf(0x40), 5L)
        assertTrue(bcch("si_sib7_p6").isEmpty())
        assertEquals(6, (bcch("si_sib3_p6").single() as LegacyReselectionPriority).servingPriority)
    }

    @Test
    fun `a finding waiting for SIB5 is decided when the next SIB1 cannot be read`() {
        bcch("sib1_a_3_7")
        bcch("si_sib3_p3")
        assertTrue(bcch("si_sib7_p6").isEmpty())
        assertEquals(3, (info.onBcchDlSch(byteArrayOf(0x40), 5L).single() as LegacyReselectionPriority).servingPriority)
    }

    @Test
    fun `the end of a session forgets the cell but not what was reported for it`() {
        bcch("sib1_shared")
        bcch("si_sib3_p3")
        info.endSession()
        assertTrue(info.towerPlmns.isEmpty())
        assertTrue(bcch("si_sib7_p6").isEmpty()) // nothing to compare with any more

        assertTrue(bcch("sib1_c_none").single() is NoReselectionInfo)
        info.endSession()
        assertTrue(bcch("sib1_c_none").isEmpty()) // read again, not reported again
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
    fun `cipher of the secondary cell group is read from the release 12 extension`() {
        val found = handoverSecurity("rc_scg_eea0")
        assertEquals(CipherAlgorithm.EEA0, found.cipherAlgorithm)
        assertNull(found.integrityAlgorithm)
        assertEquals(SecurityLayer.RRC_SECONDARY, found.layer)
        assertEquals(CipherAlgorithm.EEA2, handoverSecurity("rc_scg_eea2").cipherAlgorithm)
        assertNull(dcch("rc_scg_noalg"))
    }

    @Test
    fun `handover security of release 15 is read for all three kinds of handover`() {
        for (name in listOf("rc_v1530_intra_eea0", "rc_v1530_toepc_eea0", "rc_v1530_to5gc_eea0")) {
            val found = handoverSecurity(name)
            assertEquals(name, CipherAlgorithm.EEA0, found.cipherAlgorithm)
            assertEquals(name, SecurityLayer.RRC_HANDOVER, found.layer)
        }
        val normal = handoverSecurity("rc_v1530_intra_eea2")
        assertEquals(CipherAlgorithm.EEA2, normal.cipherAlgorithm)
        assertEquals(IntegrityAlgorithm.EIA2, normal.integrityAlgorithm)
    }

    @Test
    fun `a null cipher in the extension is not hidden by a normal one for the handover`() {
        val found = handoverSecurity("rc_ho_eea2_scg_eea0")
        assertEquals(CipherAlgorithm.EEA0, found.cipherAlgorithm)
        assertEquals(SecurityLayer.RRC_SECONDARY, found.layer)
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
