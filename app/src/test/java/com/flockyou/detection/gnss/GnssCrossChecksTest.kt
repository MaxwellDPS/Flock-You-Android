package com.flockyou.detection.gnss

import com.flockyou.data.GnssPattern
import com.flockyou.data.model.DetectionMethod
import com.flockyou.detection.gnss.GnssPositionCrossCheck.State
import com.flockyou.service.DetectionSettingsGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * The independent GNSS cross-checks in `detection/gnss/` (network position, raw measurements,
 * dual frequency, barometer) on synthetic inputs, without Android.
 */
class GnssCrossChecksTest {

    // ==================== GNSS against network position ====================

    private fun gnssFix(timeMs: Long, lat: Double = 52.0, accuracy: Float? = 5f, speed: Float? = 1f) =
        GnssPositionCrossCheck.Fix(timeMs, lat, 13.0, accuracy, speed)

    /** One degree of latitude is about 111 km. */
    private fun networkFix(timeMs: Long, offsetM: Double, accuracy: Float? = 30f) =
        GnssPositionCrossCheck.Fix(timeMs, 52.0 + offsetM / 111_195.0, 13.0, accuracy)

    @Test
    fun `positions within both accuracies are consistent`() {
        val check = GnssPositionCrossCheck()
        check.onGnssFix(gnssFix(10_000L))
        val comparison = check.onNetworkFix(networkFix(10_500L, offsetM = 80.0))

        assertNotNull(comparison)
        assertFalse(comparison!!.divergent)
        // 3 x (5 + 30) m of accuracy plus 0.5 s at the assumed 35 m/s
        assertEquals(105.0 + 17.5, comparison.allowanceM, 0.01)
        assertEquals(80.0, comparison.distanceM, 1.0)
        val assessment = check.assess(11_000L)
        assertEquals(State.CONSISTENT, assessment.state)
        assertTrue(assessment.agreedBefore)
    }

    @Test
    fun `a coarse cell-only network fix allows a distance of kilometres`() {
        val check = GnssPositionCrossCheck()
        check.onGnssFix(gnssFix(10_000L))
        // 5 km off, but the network fix only claims 2 km: 3 x 2005 m is allowed
        assertFalse(check.onNetworkFix(networkFix(10_000L, offsetM = 5_000.0, accuracy = 2_000f))!!.divergent)
    }

    @Test
    fun `one divergent comparison is not sustained, three over a minute are`() {
        val check = GnssPositionCrossCheck()
        var t = 10_000L
        check.onGnssFix(gnssFix(t))
        assertTrue(check.onNetworkFix(networkFix(t, offsetM = 6_000.0))!!.divergent)
        assertEquals(State.DIVERGENT, check.assess(t).state)

        t += 30_000L
        check.onGnssFix(gnssFix(t))
        check.onNetworkFix(networkFix(t, offsetM = 6_100.0))
        assertEquals("two comparisons, 30 s", State.DIVERGENT, check.assess(t).state)

        t += 30_000L
        check.onGnssFix(gnssFix(t))
        check.onNetworkFix(networkFix(t, offsetM = 6_200.0))
        val assessment = check.assess(t)
        assertEquals(State.SUSTAINED, assessment.state)
        assertEquals(3, assessment.divergentComparisons)
        assertEquals(60_000L, assessment.divergentForMs)
        assertFalse("the two never agreed in this session", assessment.agreedBefore)
        assertTrue(assessment.latest!!.excessM > 5_000.0)
    }

    @Test
    fun `three quick divergent comparisons are not yet sustained`() {
        val check = GnssPositionCrossCheck()
        for (i in 0 until 3) {
            val t = 10_000L + i * 5_000L
            check.onGnssFix(gnssFix(t))
            check.onNetworkFix(networkFix(t, offsetM = 6_000.0))
        }
        assertEquals(State.DIVERGENT, check.assess(20_000L).state)
    }

    @Test
    fun `an agreeing comparison ends the divergent run and is remembered`() {
        val check = GnssPositionCrossCheck()
        var t = 10_000L
        check.onGnssFix(gnssFix(t))
        check.onNetworkFix(networkFix(t, offsetM = 20.0))
        for (i in 0 until 3) {
            t += 30_000L
            check.onGnssFix(gnssFix(t))
            check.onNetworkFix(networkFix(t, offsetM = 6_000.0))
        }
        val sustained = check.assess(t)
        assertEquals(State.SUSTAINED, sustained.state)
        assertTrue(sustained.agreedBefore)

        t += 30_000L
        check.onGnssFix(gnssFix(t))
        check.onNetworkFix(networkFix(t, offsetM = 20.0))
        assertEquals(State.CONSISTENT, check.assess(t).state)
    }

    /** Agree at the start, then from [divergeAtMs] three comparisons a minute apart. */
    private fun agreeThenDiverge(
        divergeAtMs: Long,
        gnssLat: Double,
        networkOffsetM: Double
    ): GnssPositionCrossCheck.Assessment {
        val check = GnssPositionCrossCheck()
        check.onGnssFix(gnssFix(10_000L))
        check.onNetworkFix(networkFix(10_000L, offsetM = 20.0))
        var t = divergeAtMs
        for (i in 0 until 3) {
            check.onGnssFix(gnssFix(t, lat = gnssLat))
            check.onNetworkFix(networkFix(t, offsetM = networkOffsetM))
            t += 30_000L
        }
        return check.assess(t - 30_000L)
    }

    @Test
    fun `agreement counts only when recent and at the place of the divergence`() {
        val sixKmNorth = 52.0 + 6_000.0 / 111_195.0
        // Spoofer: the GNSS position walks off, the network position stays where they agreed
        val spoof = agreeThenDiverge(70_000L, gnssLat = sixKmNorth, networkOffsetM = 20.0)
        assertEquals(State.SUSTAINED, spoof.state)
        assertTrue(spoof.agreedBefore)

        // The same, but they last agreed an hour earlier: says nothing about now
        val stale = agreeThenDiverge(10_000L + 3_600_000L, gnssLat = sixKmNorth, networkOffsetM = 20.0)
        assertEquals(State.SUSTAINED, stale.state)
        assertFalse(stale.agreedBefore)

        // Agreed at home, a few minutes later at a cafe 5 km away whose access point the
        // database still places 6 km further on: neither position is where they agreed
        val fiveKm = 52.0 + 5_000.0 / 111_195.0
        val cafe = agreeThenDiverge(310_000L, gnssLat = fiveKm, networkOffsetM = 11_000.0)
        assertEquals(State.SUSTAINED, cafe.state)
        assertFalse(cafe.agreedBefore)
    }

    @Test
    fun `fixes that cannot be compared are not compared`() {
        val check = GnssPositionCrossCheck()
        assertNull("no GNSS fix at all", check.onNetworkFix(networkFix(1_000L, 6_000.0)))

        check.onGnssFix(gnssFix(10_000L))
        assertNull("network accuracy not reported", check.onNetworkFix(networkFix(10_100L, 6_000.0, accuracy = null)))
        assertNull("network fix too coarse", check.onNetworkFix(networkFix(10_200L, 60_000.0, accuracy = 5_000f)))
        assertNull("too far apart in time", check.onNetworkFix(networkFix(40_000L, 6_000.0)))
        assertEquals(State.NOT_ASSESSABLE, check.assess(40_000L).state)

        check.onGnssFix(gnssFix(50_000L, accuracy = 500f))
        assertNull("GNSS fix too coarse", check.onNetworkFix(networkFix(50_000L, 6_000.0)))

        check.onGnssFix(gnssFix(60_000L))
        assertNotNull(check.onNetworkFix(networkFix(60_000L, 6_000.0)))
        assertNull("the same network fix delivered twice", check.onNetworkFix(networkFix(60_000L, 6_000.0)))
        assertEquals(1, check.assess(60_000L).divergentComparisons)
    }

    @Test
    fun `a comparison ages out`() {
        val check = GnssPositionCrossCheck()
        check.onGnssFix(gnssFix(10_000L))
        check.onNetworkFix(networkFix(10_000L, 6_000.0))
        assertEquals(State.DIVERGENT, check.assess(10_000L + GnssPositionCrossCheck.RESULT_FRESH_MS).state)
        assertEquals(State.NOT_ASSESSABLE, check.assess(10_001L + GnssPositionCrossCheck.RESULT_FRESH_MS).state)
    }

    @Test
    fun `a larger divergence threshold needs a larger distance`() {
        val check = GnssPositionCrossCheck()
        check.minDivergenceM = 10_000.0
        check.onGnssFix(gnssFix(10_000L))
        assertFalse(check.onNetworkFix(networkFix(10_000L, 6_000.0))!!.divergent)
    }

    @Test
    fun `without a network fix nothing is assessed - no finding and no agreement`() {
        val check = GnssPositionCrossCheck()
        // GNSS fixes alone, for minutes: the check only takes network fixes it is handed
        for (t in 0..300) check.onGnssFix(gnssFix(10_000L + t * 1_000L))
        val assessment = check.assess(310_000L)
        assertEquals(State.NOT_ASSESSABLE, assessment.state)
        assertNull(assessment.latest)
        assertEquals(0, assessment.divergentComparisons)
        assertFalse(assessment.agreedBefore)
        // and it does not reach spoofing evidence
        assertEquals(0f, GnssSpoofingScorer.score(GnssSpoofingScorer.Evidence(networkPosition = assessment.state)), 0f)
    }

    // ==================== Raw measurements ====================

    private val satelliteCount = 8
    private fun azimuthDeg(i: Int) = i * 45.0
    private fun elevationDeg(i: Int) = 15.0 + i * 9.0

    /** Unit vector to satellite [i]: east, north, up. */
    private fun unit(i: Int): DoubleArray {
        val az = Math.toRadians(azimuthDeg(i))
        val el = Math.toRadians(elevationDeg(i))
        return doubleArrayOf(cos(el) * sin(az), cos(el) * cos(az), sin(el))
    }

    /** The satellite's own range rate: a different value and slow change per satellite, m/s. */
    private fun satelliteRate(i: Int, tS: Double): Double = 100.0 * (i - 3) + 0.05 * i * tS

    /** A velocity that keeps changing (period 3.3 s, amplitude 1.5 m/s). */
    private fun wobble(tS: Double): Double = 1.5 * sin(2 * PI / 3.3 * tS)

    /**
     * Feed [seconds] one-second epochs of [satelliteCount] signals.
     *
     * @param rate pseudorange rate of satellite i at time t (m/s)
     * @param extraCodeRate rate (m/s) at which the code-derived range grows beyond the carrier
     * @param codeJumpM added to every pseudorange from [codeJumpAtS] on
     */
    private fun feed(
        check: GnssRawConsistency,
        seconds: Int,
        rate: (Int, Double) -> Double,
        extraCodeRate: Double = 0.0,
        /** Code rate apart from the carrier by a different amount per satellite: i times this (m/s). */
        codeSpread: Double = 0.0,
        codeJumpM: Double = 0.0,
        codeJumpAtS: Int = Int.MAX_VALUE,
        discontinuityAtS: Int = Int.MAX_VALUE,
        timeValid: Boolean = true,
        rateUncertainty: Double = 0.05,
        elevation: (Int) -> Double = { i -> elevationDeg(i) },
        driftNanosPerSecond: Double? = null,
        /** Stated drift per second of the run (ns/s); overrides [driftNanosPerSecond]. */
        driftAt: ((Double) -> Double)? = null
    ): GnssRawConsistency.Result {
        val pseudorange = DoubleArray(satelliteCount) { 2.0e7 + it * 1.0e5 }
        var result = check.assess(0L)
        for (t in 0..seconds) {
            if (t > 0) {
                for (i in 0 until satelliteCount) {
                    // exact trapezoid of the rate, as a coherent signal would give
                    pseudorange[i] += 0.5 * (rate(i, t - 1.0) + rate(i, t.toDouble())) + extraCodeRate + codeSpread * i
                    if (t == codeJumpAtS) pseudorange[i] += codeJumpM
                }
            }
            val timeNanos = 1_000_000_000L * (t + 100)
            val measurements = List(satelliteCount) { i ->
                GnssRawConsistency.Measurement(
                    key = "G${i + 1} L1",
                    receivedSvTimeNanos = timeNanos -
                        (pseudorange[i] / GnssRawConsistency.SPEED_OF_LIGHT_MPS * 1e9).roundToLong(),
                    receivedSvTimeUncertaintyNanos = 10L,
                    timeOffsetNanos = 0.0,
                    pseudorangeRateMps = rate(i, t.toDouble()),
                    pseudorangeRateUncertaintyMps = rateUncertainty,
                    timeValid = timeValid,
                    azimuthDeg = azimuthDeg(i),
                    elevationDeg = elevation(i)
                )
            }
            result = check.addEpoch(
                GnssRawConsistency.Epoch(
                    nowMs = 1_000L * (t + 100),
                    timeNanos = timeNanos,
                    discontinuityCount = if (t >= discontinuityAtS) 1 else 0,
                    measurements = measurements,
                    driftNanosPerSecond = driftAt?.invoke(t.toDouble()) ?: driftNanosPerSecond
                )
            )
        }
        return result
    }

    // A receiver that removes its clock drift from the reported rate: the code-derived range
    // still grows with the hardware clock, so every satellite shows c * drift (here 45 m/s)
    private val driftNs = 150.0
    private val driftMps = GnssRawConsistency.SPEED_OF_LIGHT_MPS * 1e-9 * driftNs

    @Test
    fun `a receiver that removes its clock drift from the rate is not a code-carrier mismatch`() {
        val result = feed(
            GnssRawConsistency(), 25, rate = { i, t -> satelliteRate(i, t) },
            extraCodeRate = driftMps, driftNanosPerSecond = driftNs
        )
        assertEquals(GnssRawConsistency.CodeRate.CONSISTENT, result.codeRate.verdict)
        assertEquals(0, result.codeRate.mismatched)
        assertEquals(GnssRawConsistency.RateConvention.DRIFT_REMOVED, result.codeRate.convention)
        assertEquals(driftMps, result.codeRate.rawMedianResidualMps, 0.2)
        assertEquals(driftMps, result.codeRate.clockTermMps!!, 0.01)
        assertTrue(kotlin.math.abs(result.codeRate.medianResidualMps) < 0.2)

        // The same with the drift sign the other way round
        val inverted = feed(
            GnssRawConsistency(), 25, rate = { i, t -> satelliteRate(i, t) },
            extraCodeRate = -driftMps, driftNanosPerSecond = driftNs
        )
        assertEquals(GnssRawConsistency.CodeRate.CONSISTENT, inverted.codeRate.verdict)
        assertEquals(GnssRawConsistency.RateConvention.DRIFT_REMOVED_INVERTED, inverted.codeRate.convention)
    }

    @Test
    fun `a stated drift does not hide a code-carrier offset that is not the clock`() {
        // Documented convention, rate uncorrected: the drift is in both sides and cancels
        val honest = feed(
            GnssRawConsistency(), 25, rate = { i, t -> satelliteRate(i, t) + driftMps },
            driftNanosPerSecond = driftNs
        )
        assertEquals(GnssRawConsistency.CodeRate.CONSISTENT, honest.codeRate.verdict)
        assertEquals(GnssRawConsistency.RateConvention.UNCORRECTED, honest.codeRate.convention)

        // An incoherent generator: code and carrier apart by 0, 8, 16 ... m/s
        val spoof = feed(
            GnssRawConsistency(), 25, rate = { i, t -> satelliteRate(i, t) },
            codeSpread = 8.0, driftNanosPerSecond = driftNs
        )
        assertEquals(GnssRawConsistency.CodeRate.MISMATCH, spoof.codeRate.verdict)
        assertEquals(satelliteCount, spoof.codeRate.mismatched)   // the median lies between two satellites

        // ... also on top of a drift-removing receiver
        val spoofOnRemoved = feed(
            GnssRawConsistency(), 25, rate = { i, t -> satelliteRate(i, t) },
            extraCodeRate = driftMps, codeSpread = 8.0, driftNanosPerSecond = driftNs
        )
        assertEquals(GnssRawConsistency.CodeRate.MISMATCH, spoofOnRemoved.codeRate.verdict)

        // No stated drift: only the documented convention is tried; the common offset stays visible
        val noDrift = feed(GnssRawConsistency(), 25, rate = { i, t -> satelliteRate(i, t) }, extraCodeRate = driftMps)
        assertEquals(GnssRawConsistency.CodeRate.CONSISTENT, noDrift.codeRate.verdict)
        assertEquals(driftMps, noDrift.codeRate.medianResidualMps, 0.2)
        assertEquals(null, noDrift.codeRate.clockTermMps)
    }

    @Test
    fun `a real sky with the receiver moving is consistent on both checks`() {
        // Receiver velocity wobbling eastwards: each satellite sees it through its own direction
        val result = feed(GnssRawConsistency(), 40, rate = { i, t -> satelliteRate(i, t) - unit(i)[0] * wobble(t) })

        assertEquals(GnssRawConsistency.CodeRate.CONSISTENT, result.codeRate.verdict)
        assertEquals(satelliteCount, result.codeRate.assessed)
        assertEquals(0, result.codeRate.mismatched)
        assertTrue("residual ${result.codeRate.maxResidualMps} m/s", result.codeRate.maxResidualMps < 0.2)

        assertEquals(GnssRawConsistency.CommonMode.NORMAL, result.commonMode.verdict)
        assertTrue("motion part ${result.commonMode.motionMps2}", result.commonMode.motionMps2 > 1.0)
        assertTrue("common part ${result.commonMode.commonMps2}", result.commonMode.commonMps2 < 0.05)
    }

    @Test
    fun `one transmitter gives every satellite the same Doppler change`() {
        // The same wobble on every satellite, whatever direction it is claimed to be in
        val result = feed(GnssRawConsistency(), 40, rate = { i, t -> satelliteRate(i, t) + wobble(t) })

        assertEquals(GnssRawConsistency.CommonMode.COMMON_ONLY, result.commonMode.verdict)
        assertTrue("common part ${result.commonMode.commonMps2}", result.commonMode.commonMps2 > 1.0)
        assertTrue("motion part ${result.commonMode.motionMps2}", result.commonMode.motionMps2 < 0.05)
        assertEquals(satelliteCount, result.commonMode.satellites)
        // The generator here is coherent: code and carrier still agree
        assertEquals(GnssRawConsistency.CodeRate.CONSISTENT, result.codeRate.verdict)
    }

    @Test
    fun `a common Doppler change the receiver states as its own clock drift is not a finding`() {
        // The oscillator's drift wobbles; the uncorrected rate carries c * drift on every satellite
        val nsPerMps = 1.0 / (GnssRawConsistency.SPEED_OF_LIGHT_MPS * 1e-9)
        val result = feed(
            GnssRawConsistency(), 40,
            rate = { i, t -> satelliteRate(i, t) + wobble(t) },
            driftAt = { t -> wobble(t) * nsPerMps }
        )
        assertEquals(GnssRawConsistency.CommonMode.NORMAL, result.commonMode.verdict)
        assertTrue("common part ${result.commonMode.commonMps2}", result.commonMode.commonMps2 < 0.05)

        // The receiver stating the drift with the other sign is read the same way
        val inverted = feed(
            GnssRawConsistency(), 40,
            rate = { i, t -> satelliteRate(i, t) + wobble(t) },
            driftAt = { t -> -wobble(t) * nsPerMps }
        )
        assertEquals(GnssRawConsistency.CommonMode.NORMAL, inverted.commonMode.verdict)
    }

    @Test
    fun `a common Doppler change the stated clock drift does not explain is still a finding`() {
        // Steady stated drift: one transmitter's common Doppler is not the clock
        val result = feed(
            GnssRawConsistency(), 40,
            rate = { i, t -> satelliteRate(i, t) + wobble(t) },
            driftNanosPerSecond = driftNs
        )
        assertEquals(GnssRawConsistency.CommonMode.COMMON_ONLY, result.commonMode.verdict)
        assertTrue("common part ${result.commonMode.commonMps2}", result.commonMode.commonMps2 > 1.0)
    }

    @Test
    fun `a phone at rest shows no common Doppler change to judge`() {
        val result = feed(GnssRawConsistency(), 40, rate = { i, t -> satelliteRate(i, t) })
        assertEquals(GnssRawConsistency.CommonMode.NORMAL, result.commonMode.verdict)
    }

    @Test
    fun `shaking a phone under a real sky is not a common-mode finding`() {
        // Vertical shaking, with the oscillator frequency shifting in step with it
        val result = feed(
            GnssRawConsistency(), 40,
            rate = { i, t -> satelliteRate(i, t) - unit(i)[2] * wobble(t) + 0.4 * wobble(t) }
        )
        assertTrue("the common part is there", result.commonMode.commonMps2 >= GnssRawConsistency.COMMON_MODE_MIN_MPS2)
        assertEquals(GnssRawConsistency.CommonMode.NORMAL, result.commonMode.verdict)
    }

    @Test
    fun `a steady clock drift ramp is not a common-mode finding`() {
        // Oscillator warming up: the drift changes at a constant rate, on every satellite
        val result = feed(GnssRawConsistency(), 40, rate = { i, t -> satelliteRate(i, t) + 2.0 * t })
        assertEquals(GnssRawConsistency.CommonMode.NORMAL, result.commonMode.verdict)
        assertTrue(result.commonMode.commonMps2 < 0.05)
    }

    @Test
    fun `satellites all overhead cannot separate up from common and are skipped`() {
        val result = feed(
            GnssRawConsistency(), 40,
            rate = { i, t -> satelliteRate(i, t) + wobble(t) },
            elevation = { i -> 70.0 + i * 2.0 }
        )
        assertEquals(GnssRawConsistency.CommonMode.NOT_ASSESSABLE, result.commonMode.verdict)
    }

    @Test
    fun `imprecise Doppler is not used for the common-mode check`() {
        val result = feed(
            GnssRawConsistency(), 40,
            rate = { i, t -> satelliteRate(i, t) + wobble(t) },
            rateUncertainty = 0.5
        )
        assertEquals(GnssRawConsistency.CommonMode.NOT_ASSESSABLE, result.commonMode.verdict)
        // still good enough for the ten-second code against carrier comparison
        assertEquals(GnssRawConsistency.CodeRate.CONSISTENT, result.codeRate.verdict)
    }

    @Test
    fun `code range drifting away from the carrier is a mismatch`() {
        val result = feed(GnssRawConsistency(), 25, rate = { i, t -> satelliteRate(i, t) }, codeSpread = 8.0)

        assertEquals(GnssRawConsistency.CodeRate.MISMATCH, result.codeRate.verdict)
        assertEquals(satelliteCount, result.codeRate.mismatched)
        assertEquals(28.0, result.codeRate.medianResidualMps, 0.2)
        assertEquals(16.0, result.codeRate.spreadMps, 0.2)
    }

    @Test
    fun `an offset common to every satellite is the phone's oscillator, not a mismatch`() {
        // -423 m/s on 9 of 9 satellites was recorded on a phone lying still
        val result = feed(GnssRawConsistency(), 25, rate = { i, t -> satelliteRate(i, t) }, extraCodeRate = -423.0)
        assertEquals(GnssRawConsistency.CodeRate.CONSISTENT, result.codeRate.verdict)
        assertEquals(0, result.codeRate.mismatched)
        assertEquals(-423.0, result.codeRate.medianResidualMps, 0.2)
    }

    @Test
    fun `a small code drift within the noise is not a mismatch`() {
        val result = feed(GnssRawConsistency(), 25, rate = { i, t -> satelliteRate(i, t) }, extraCodeRate = 1.0)
        assertEquals(GnssRawConsistency.CodeRate.CONSISTENT, result.codeRate.verdict)
        assertEquals(1.0, result.codeRate.medianResidualMps, 0.2)
    }

    @Test
    fun `signals without a valid transmit time are not assessed`() {
        val result = feed(
            GnssRawConsistency(), 25,
            rate = { i, t -> satelliteRate(i, t) }, extraCodeRate = 8.0, timeValid = false
        )
        assertEquals(GnssRawConsistency.CodeRate.NOT_ASSESSABLE, result.codeRate.verdict)
        assertEquals(0, result.codeRate.assessed)
    }

    @Test
    fun `a millisecond code ambiguity step is discarded, not reported`() {
        // 1 ms = 299.79 km on every pseudorange at second 5, inside the first window
        val result = feed(
            GnssRawConsistency(), 12,
            rate = { i, t -> satelliteRate(i, t) },
            codeJumpM = GnssRawConsistency.SPEED_OF_LIGHT_MPS * 1e-3, codeJumpAtS = 5
        )
        assertEquals(GnssRawConsistency.CodeRate.NOT_ASSESSABLE, result.codeRate.verdict)
        assertEquals(0, result.codeRate.mismatched)
    }

    @Test
    fun `a hardware clock discontinuity restarts the windows`() {
        // A 3 km range step the receiver announces through its discontinuity count
        val result = feed(
            GnssRawConsistency(), 14,
            rate = { i, t -> satelliteRate(i, t) },
            codeJumpM = 3_000.0, codeJumpAtS = 5, discontinuityAtS = 5
        )
        assertEquals(0, result.codeRate.mismatched)

        // The same step without the announcement stays visible (300 m/s over the window), but it is
        // common to every satellite: the clock check judges it, not this one
        val unannounced = feed(
            GnssRawConsistency(), 14,
            rate = { i, t -> satelliteRate(i, t) },
            codeJumpM = 3_000.0, codeJumpAtS = 5
        )
        assertEquals(GnssRawConsistency.CodeRate.CONSISTENT, unannounced.codeRate.verdict)
        assertEquals(300.0, unannounced.codeRate.medianResidualMps, 1.0)
    }

    @Test
    fun `raw results age out`() {
        val check = GnssRawConsistency()
        feed(check, 25, rate = { i, t -> satelliteRate(i, t) + wobble(t) }, extraCodeRate = 8.0)
        val later = check.assess(1_000L * 125 + 60_000L)
        assertEquals(GnssRawConsistency.CodeRate.NOT_ASSESSABLE, later.codeRate.verdict)
        assertEquals(GnssRawConsistency.CommonMode.NOT_ASSESSABLE, later.commonMode.verdict)
    }

    // ==================== Dual frequency ====================

    private fun signal(constellation: String, svid: Int, band: String, cn0: Double) =
        GnssDualBandCheck.Signal(constellation, svid, band, cn0)

    /** [count] GPS satellites; L5 at [l5] dB-Hz, or L1 only when null. */
    private fun gpsSky(count: Int = 5, l1: Double = 40.0, l5: Double? = 36.0): List<GnssDualBandCheck.Signal> =
        (1..count).flatMap { svid ->
            listOfNotNull(signal("GPS", svid, "L1", l1), l5?.let { signal("GPS", svid, "L5", it) })
        }

    @Test
    fun `band names follow the carrier frequency`() {
        assertEquals("L1", GnssAgcTracker.bandOf(1_575_420_000.0))
        assertEquals("L5", GnssAgcTracker.bandOf(1_176_450_000.0))
    }

    @Test
    fun `a single-band receiver is never assessed`() {
        val check = GnssDualBandCheck()
        repeat(40) {
            assertEquals(GnssDualBandCheck.Verdict.NOT_ASSESSABLE, check.assess(gpsSky(l5 = null)).verdict)
        }
    }

    @Test
    fun `satellites seen on both bands and then strong on L1 only are missing their second band`() {
        val check = GnssDualBandCheck()
        repeat(40) { assertEquals(GnssDualBandCheck.Verdict.CONSISTENT, check.assess(gpsSky()).verdict) }

        val result = check.assess(gpsSky(l1 = 44.0, l5 = null))
        assertEquals(GnssDualBandCheck.Verdict.SECOND_BAND_MISSING, result.verdict)
        assertEquals(5, result.expectedSecondBand)
        assertEquals(0, result.trackedSecondBand)
        assertTrue(result.isSuspicious)
    }

    @Test
    fun `one satellite still on the second band or a weak L1 is not a finding`() {
        val check = GnssDualBandCheck()
        repeat(40) { check.assess(gpsSky()) }

        val oneLeft = gpsSky(l5 = null) + signal("GPS", 3, "L5", 30.0)
        assertEquals(GnssDualBandCheck.Verdict.CONSISTENT, check.assess(oneLeft).verdict)

        // Under trees: L1 weak, L5 gone - nothing to expect
        assertFalse(check.assess(gpsSky(l1 = 24.0, l5 = null)).isSuspicious)
    }

    @Test
    fun `satellites never seen on a second band are not expected to have one`() {
        val check = GnssDualBandCheck()
        repeat(40) { check.assess(gpsSky(count = 2)) }
        // GPS 11-16 were never on L5 (older satellites have no L5)
        val older = (11..16).map { signal("GPS", it, "L1", 45.0) }
        assertFalse(check.assess(older).isSuspicious)
    }

    @Test
    fun `Galileo counts from the first frame only when the platform states its lower band`() {
        val galileoL1Only = (1..5).map { signal("Galileo", it, "L1", 42.0) }

        assertEquals(
            GnssDualBandCheck.Verdict.NOT_ASSESSABLE,
            GnssDualBandCheck().assess(galileoL1Only).verdict
        )
        assertEquals(
            GnssDualBandCheck.Verdict.SECOND_BAND_MISSING,
            GnssDualBandCheck().assess(galileoL1Only, setOf("Galileo")).verdict
        )
        // GPS satellites are not assumed to have L5 even then
        val gpsL1Only = (1..5).map { signal("GPS", it, "L1", 42.0) }
        assertFalse(GnssDualBandCheck().assess(gpsL1Only, setOf("GPS", "Galileo")).isSuspicious)
    }

    @Test
    fun `L1 rising against the second band across the sky is a shift`() {
        val check = GnssDualBandCheck()
        repeat(40) { check.assess(gpsSky(l1 = 40.0, l5 = 36.0)) }

        assertEquals(GnssDualBandCheck.Verdict.CONSISTENT, check.assess(gpsSky(l1 = 45.0, l5 = 36.0)).verdict)

        val result = check.assess(gpsSky(l1 = 51.0, l5 = 36.0))
        assertEquals(GnssDualBandCheck.Verdict.BAND_GAP_SHIFT, result.verdict)
        assertEquals(15.0, result.gapDb!!, 0.01)
        assertEquals(4.0, result.baselineGapDb!!, 0.5)
        // and the baseline did not follow it
        repeat(40) { check.assess(gpsSky(l1 = 51.0, l5 = 36.0)) }
        assertEquals(GnssDualBandCheck.Verdict.BAND_GAP_SHIFT, check.assess(gpsSky(l1 = 51.0, l5 = 36.0)).verdict)
    }

    @Test
    fun `no shift is reported before the baseline has formed`() {
        val check = GnssDualBandCheck()
        repeat(5) { check.assess(gpsSky(l1 = 40.0, l5 = 36.0)) }
        assertEquals(GnssDualBandCheck.Verdict.CONSISTENT, check.assess(gpsSky(l1 = 55.0, l5 = 36.0)).verdict)
    }

    // ==================== Barometer ====================

    @Test
    fun `pressure altitude follows the barometric formula`() {
        assertEquals(0.0, GnssBaroAltitudeCheck.pressureAltitudeM(1013.25), 1e-6)
        val perHpa = GnssBaroAltitudeCheck.pressureAltitudeM(1012.25) - GnssBaroAltitudeCheck.pressureAltitudeM(1013.25)
        assertEquals(8.3, perHpa, 0.2)
        assertEquals(1000.0, GnssBaroAltitudeCheck.pressureAltitudeM(898.76), 3.0)
    }

    /**
     * One fix and one pressure sample a second for [seconds] seconds.
     *
     * @return the result at the end
     */
    private fun feedAltitude(
        check: GnssBaroAltitudeCheck,
        seconds: Int,
        gnssAltitude: (Int) -> Double,
        pressure: ((Int) -> Double)? = { 1000.0 },
        speed: Float? = 1f
    ): GnssBaroAltitudeCheck.Result {
        var result = check.onAltitude(0L, gnssAltitude(0), 5f, speed)
        for (t in 0..seconds) {
            val timeMs = 1_000L * t
            if (pressure != null) check.onPressure(timeMs, pressure(t))
            result = check.onAltitude(timeMs, gnssAltitude(t), 5f, speed)
        }
        return result
    }

    @Test
    fun `GNSS altitude stepping with a flat barometer is a mismatch`() {
        val check = GnssBaroAltitudeCheck()
        val result = feedAltitude(check, 80, gnssAltitude = { t -> if (t < 60) 100.0 else 180.0 })

        assertEquals(GnssBaroAltitudeCheck.Verdict.MISMATCH, result.verdict)
        assertEquals(80.0, result.gnssChangeM, 0.01)
        assertEquals(0.0, result.baroChangeM, 0.01)
        // 2 x (5 + 5) m of vertical accuracy plus the 30 m margin
        assertEquals(50.0, result.allowanceM, 0.01)
        assertEquals(result, check.current(80_000L))
        assertNull("the result ages out", check.current(80_000L + 60_000L))
    }

    @Test
    fun `a real climb is seen by both`() {
        // 80 m up between second 50 and 70: about 9.6 hPa down
        val climb = { t: Int -> 80.0 * ((t - 50).coerceIn(0, 20) / 20.0) }
        val result = feedAltitude(
            GnssBaroAltitudeCheck(), 90,
            gnssAltitude = { t -> 100.0 + climb(t) },
            pressure = { t -> 1000.0 - climb(t) / 8.4 }
        )
        assertEquals(GnssBaroAltitudeCheck.Verdict.CONSISTENT, result.verdict)
        assertEquals(80.0, result.gnssChangeM, 0.01)
        assertEquals(80.0, result.baroChangeM, 4.0)
    }

    @Test
    fun `pressure changing without a GNSS height change is not reported`() {
        // A lift indoors, or a car's ventilation: 8 hPa in a few seconds
        val result = feedAltitude(
            GnssBaroAltitudeCheck(), 80,
            gnssAltitude = { 100.0 },
            pressure = { t -> if (t < 60) 1000.0 else 992.0 }
        )
        assertEquals(GnssBaroAltitudeCheck.Verdict.CONSISTENT, result.verdict)
        assertTrue(result.baroChangeM > 60.0)
    }

    @Test
    fun `GNSS height wander within its stated accuracy is not a mismatch`() {
        val result = feedAltitude(GnssBaroAltitudeCheck(), 80, gnssAltitude = { t -> if (t < 60) 100.0 else 140.0 })
        assertEquals(GnssBaroAltitudeCheck.Verdict.CONSISTENT, result.verdict)
    }

    @Test
    fun `not assessed without pressure, at aircraft speed or before a minute of history`() {
        val step = { t: Int -> if (t < 60) 100.0 else 180.0 }
        assertEquals(
            GnssBaroAltitudeCheck.Verdict.NOT_ASSESSABLE,
            feedAltitude(GnssBaroAltitudeCheck(), 80, step, pressure = null).verdict
        )
        assertEquals(
            GnssBaroAltitudeCheck.Verdict.NOT_ASSESSABLE,
            feedAltitude(GnssBaroAltitudeCheck(), 80, step, speed = 120f).verdict
        )
        assertEquals(
            GnssBaroAltitudeCheck.Verdict.NOT_ASSESSABLE,
            feedAltitude(GnssBaroAltitudeCheck(), 20, { t -> if (t < 10) 100.0 else 180.0 }).verdict
        )
        // an impossible pressure reading is ignored
        val check = GnssBaroAltitudeCheck()
        check.onPressure(0L, 0.0)
        assertEquals(GnssBaroAltitudeCheck.Verdict.NOT_ASSESSABLE, check.onAltitude(0L, 100.0, 5f, 1f).verdict)
    }

    // ==================== Scoring and settings ====================

    private fun score(e: GnssSpoofingScorer.Evidence) = GnssSpoofingScorer.score(e)

    @Test
    fun `a sustained position disagreement after agreement reports spoofing alone`() {
        val alone = GnssSpoofingScorer.Evidence(networkPosition = State.SUSTAINED, networkAgreedBefore = true)
        assertTrue(score(alone) >= GnssSpoofingScorer.HIGH_THRESHOLD)
        assertTrue(score(alone) < GnssSpoofingScorer.CRITICAL_THRESHOLD)
        // and corroborates flat signal strength to critical
        assertTrue(
            score(alone.copy(flatness = GnssCn0Flatness.Verdict.FLAT)) >= GnssSpoofingScorer.CRITICAL_THRESHOLD
        )
    }

    @Test
    fun `a disagreement there from the start needs a second indicator`() {
        val fromStart = GnssSpoofingScorer.Evidence(networkPosition = State.SUSTAINED)
        assertTrue(score(fromStart) < GnssSpoofingScorer.HIGH_THRESHOLD)
        assertTrue(score(fromStart) >= GnssSpoofingScorer.MEDIUM_THRESHOLD)
        assertTrue(score(fromStart.copy(dopplerCommonMode = true)) >= GnssSpoofingScorer.HIGH_THRESHOLD)
        assertTrue(
            score(fromStart.copy(dualBand = GnssDualBandCheck.Verdict.SECOND_BAND_MISSING)) >=
                GnssSpoofingScorer.HIGH_THRESHOLD
        )
    }

    @Test
    fun `no weak cross-check reports spoofing by itself`() {
        val weak = listOf(
            GnssSpoofingScorer.Evidence(networkPosition = State.DIVERGENT),
            GnssSpoofingScorer.Evidence(dopplerCommonMode = true),
            GnssSpoofingScorer.Evidence(codeCarrierMismatch = true),
            GnssSpoofingScorer.Evidence(dualBand = GnssDualBandCheck.Verdict.SECOND_BAND_MISSING),
            GnssSpoofingScorer.Evidence(dualBand = GnssDualBandCheck.Verdict.BAND_GAP_SHIFT),
            GnssSpoofingScorer.Evidence(altitudeMismatch = true)
        )
        for (e in weak) {
            assertTrue("$e", score(e) > 0f)
            assertTrue("$e", score(e) < GnssSpoofingScorer.MEDIUM_THRESHOLD)
        }
        assertEquals(0f, score(GnssSpoofingScorer.Evidence(networkPosition = State.CONSISTENT)), 0f)
        // Near-flat strength plus both raw-measurement findings: three weak indicators, each
        // with an ordinary cause under a roof or in a car (scrambled strengths, oscillator
        // drift, multipath). Together they are capped at MEDIUM risk (WEAK_INDICATORS_MAX),
        // shown but not reported; this used to add up to a HIGH spoofing alert (75).
        val weakOnly = GnssSpoofingScorer.Evidence(
            flatness = GnssCn0Flatness.Verdict.NEAR_FLAT,
            dopplerCommonMode = true,
            codeCarrierMismatch = true
        )
        assertEquals(GnssSpoofingScorer.WEAK_INDICATORS_MAX, score(weakOnly), 0.001f)
        assertTrue(score(weakOnly) >= GnssSpoofingScorer.MEDIUM_THRESHOLD)
        assertTrue(score(weakOnly) < GnssSpoofingScorer.HIGH_THRESHOLD)
        // Any strong indicator on top is added in full and reports
        assertTrue(score(weakOnly.copy(recentClockStep = true)) >= GnssSpoofingScorer.HIGH_THRESHOLD)
        assertTrue(score(weakOnly.copy(networkPosition = State.SUSTAINED)) >= GnssSpoofingScorer.HIGH_THRESHOLD)
    }

    @Test
    fun `each cross-check has its own toggle`() {
        assertEquals(
            GnssPattern.NETWORK_POSITION_CROSSCHECK,
            DetectionSettingsGate.gnssPatternForMethod(DetectionMethod.GNSS_POSITION_MISMATCH)
        )
        assertEquals(
            GnssPattern.RAW_MEASUREMENT_CONSISTENCY,
            DetectionSettingsGate.gnssPatternForMethod(DetectionMethod.GNSS_MEASUREMENT_INCONSISTENCY)
        )
        assertEquals(
            GnssPattern.DUAL_FREQUENCY,
            DetectionSettingsGate.gnssPatternForMethod(DetectionMethod.GNSS_DUAL_BAND_MISMATCH)
        )
        assertEquals(
            GnssPattern.BARO_ALTITUDE,
            DetectionSettingsGate.gnssPatternForMethod(DetectionMethod.GNSS_ALTITUDE_MISMATCH)
        )
        assertEquals(GnssPattern.NETWORK_POSITION_CROSSCHECK, DetectionSettingsGate.gnssAnomalyPattern("POSITION_MISMATCH"))
        assertEquals(GnssPattern.BARO_ALTITUDE, DetectionSettingsGate.gnssAnomalyPattern("ALTITUDE_MISMATCH"))
    }
}
