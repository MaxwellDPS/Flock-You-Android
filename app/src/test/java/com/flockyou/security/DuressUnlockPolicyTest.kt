package com.flockyou.security

import com.flockyou.security.AppLockManager.PinVerificationResult
import com.flockyou.security.DuressUnlockPolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The duress PIN must not put the real app on screen, and must not be recognisable by how
 * long the check takes.
 */
class DuressUnlockPolicyTest {

    // ---- what the lock screen does ----

    @Test
    fun `only the real PIN unlocks`() {
        assertEquals(Action.UNLOCK, DuressUnlockPolicy.actionFor(PinVerificationResult.Success))
    }

    @Test
    fun `the duress PIN does not unlock and is not rejected`() {
        assertEquals(Action.HOLD_NEUTRAL, DuressUnlockPolicy.actionFor(PinVerificationResult.DuressTriggered))
    }

    @Test
    fun `wrong PIN, lockout and errors are rejected`() {
        assertEquals(Action.REJECT, DuressUnlockPolicy.actionFor(PinVerificationResult.InvalidPin))
        assertEquals(Action.REJECT, DuressUnlockPolicy.actionFor(PinVerificationResult.LockedOut))
        assertEquals(Action.REJECT, DuressUnlockPolicy.actionFor(PinVerificationResult.Error("x")))
    }

    @Test
    fun `the duress hold covers the app even when no lock screen is wanted`() {
        // After the wipe deleted the settings the lock check says "no lock configured"
        assertTrue(DuressUnlockPolicy.mustCoverApp(duressHold = true, lockScreenWanted = false))
        assertTrue(DuressUnlockPolicy.mustCoverApp(duressHold = true, lockScreenWanted = true))
        assertTrue(DuressUnlockPolicy.mustCoverApp(duressHold = false, lockScreenWanted = true))
        assertFalse(DuressUnlockPolicy.mustCoverApp(duressHold = false, lockScreenWanted = false))
    }

    @Test
    fun `nothing uncovers the app during the duress hold`() {
        assertFalse(DuressUnlockPolicy.mayUncover(duressHold = true))
        assertTrue(DuressUnlockPolicy.mayUncover(duressHold = false))
    }

    // ---- PIN comparison ----

    private var derivations = 0

    /** Stand-in for PBKDF2: deterministic, and counts how often it is called. */
    private fun derive(pin: String, salt: ByteArray): ByteArray {
        derivations++
        return (pin + ":" + salt.joinToString(",")).toByteArray()
    }

    private fun stored(pin: String, saltByte: Byte): PinMatcher.Stored {
        val salt = byteArrayOf(saltByte, 2, 3)
        return PinMatcher.Stored(hash = (pin + ":" + salt.joinToString(",")).toByteArray(), salt = salt)
    }

    private val duress = stored("9999", 1)
    private val normal = stored("5937", 7)

    private fun classify(pin: String, duress: PinMatcher.Stored? = this.duress, normal: PinMatcher.Stored? = this.normal): PinMatcher.Match {
        derivations = 0
        return PinMatcher.classify(pin, duress, normal, ::derive)
    }

    @Test
    fun `duress, real and wrong PIN are told apart`() {
        assertEquals(PinMatcher.Match.DURESS, classify("9999"))
        assertEquals(PinMatcher.Match.NORMAL, classify("5937"))
        assertEquals(PinMatcher.Match.NONE, classify("0000"))
    }

    @Test
    fun `duress, real and wrong PIN cost the same number of derivations`() {
        classify("9999")
        val duressCost = derivations
        classify("5937")
        val normalCost = derivations
        classify("0000")
        val wrongCost = derivations
        assertEquals(2, duressCost)
        assertEquals(duressCost, normalCost)
        assertEquals(duressCost, wrongCost)
    }

    @Test
    fun `the duress PIN works without a stored unlock PIN`() {
        assertEquals(PinMatcher.Match.DURESS, classify("9999", normal = null))
        assertEquals(PinMatcher.Match.NONE, classify("5937", normal = null))
    }

    @Test
    fun `a PIN hashed with the other salt does not match`() {
        // Same digits as the duress PIN but stored as the unlock PIN's hash for another salt
        val other = PinMatcher.Stored(hash = duress.hash, salt = normal.salt)
        assertEquals(PinMatcher.Match.NONE, classify("9999", duress = null, normal = other))
    }

    @Test
    fun `the derived value is wiped after the comparison`() {
        var last: ByteArray? = null
        PinMatcher.classify("0000", duress, null) { pin, salt -> derive(pin, salt).also { last = it } }
        assertTrue(last!!.all { it == 0.toByte() })
    }
}
