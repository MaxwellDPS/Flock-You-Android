package com.flockyou.security

import java.security.MessageDigest

/**
 * What the lock screen does with the result of a PIN check.
 *
 * The duress PIN used to be handled exactly like the real one: the app was marked unlocked
 * and the lock screen removed, so the real detection history was on screen for the two
 * seconds the wipe waits for the scanning service plus the wipe itself, and then the app
 * visibly died. Now the duress PIN never unlocks. The PIN is accepted without an error and
 * the screen goes to a plain, empty surface (the same thing the app shows while it starts)
 * until the wipe has finished and the app is restarted with empty data. If the wipe fails,
 * the surface stays for the rest of the process: real data is not shown in that session.
 */
internal object DuressUnlockPolicy {

    enum class Action {
        /** Real PIN: remove the lock screen. */
        UNLOCK,
        /** Duress PIN: accept silently, keep the app covered by the neutral surface. */
        HOLD_NEUTRAL,
        /** Wrong PIN, lockout or error: show the rejection. */
        REJECT
    }

    fun actionFor(result: AppLockManager.PinVerificationResult): Action = when (result) {
        is AppLockManager.PinVerificationResult.Success -> Action.UNLOCK
        is AppLockManager.PinVerificationResult.DuressTriggered -> Action.HOLD_NEUTRAL
        is AppLockManager.PinVerificationResult.InvalidPin,
        is AppLockManager.PinVerificationResult.LockedOut,
        is AppLockManager.PinVerificationResult.Error -> Action.REJECT
    }

    /**
     * Whether the app content has to be covered. The duress hold wins over everything else,
     * including lock settings that read as "no lock" once the wipe has deleted them.
     */
    fun mustCoverApp(duressHold: Boolean, lockScreenWanted: Boolean): Boolean =
        duressHold || lockScreenWanted

    /** Whether an unlock (PIN, biometric, device credential) may remove the cover. */
    fun mayUncover(duressHold: Boolean): Boolean = !duressHold
}

/**
 * Compares an entered PIN with the stored duress and unlock PINs.
 *
 * When both are stored, both PBKDF2 derivations are always made before anything is decided,
 * so the duress PIN, the real PIN and a wrong PIN all cost the same two derivations. Before,
 * the duress PIN returned after one derivation and the real PIN after two, which made the
 * two distinguishable by the time the check took.
 */
internal object PinMatcher {

    enum class Match { DURESS, NORMAL, NONE }

    /** A stored PIN: PBKDF2 output and its salt. */
    class Stored(val hash: ByteArray, val salt: ByteArray)

    /**
     * @param derive PBKDF2 of (pin, salt)
     */
    fun classify(
        pin: String,
        duress: Stored?,
        normal: Stored?,
        derive: (String, ByteArray) -> ByteArray
    ): Match {
        val isDuress = duress != null && matches(pin, duress, derive)
        val isNormal = normal != null && matches(pin, normal, derive)
        return when {
            // The duress PIN takes precedence (the two are never allowed to be equal)
            isDuress -> Match.DURESS
            isNormal -> Match.NORMAL
            else -> Match.NONE
        }
    }

    private fun matches(pin: String, stored: Stored, derive: (String, ByteArray) -> ByteArray): Boolean {
        val entered = derive(pin, stored.salt)
        return try {
            // Constant-time comparison
            MessageDigest.isEqual(entered, stored.hash)
        } finally {
            entered.fill(0)
        }
    }
}
