package com.flockyou.service.nuke

import android.telephony.TelephonyManager

/**
 * Pure decision logic for the SIM-removal wipe trigger.
 *
 * A wipe must be caused by a removal, never by the app starting, the modem restarting,
 * airplane mode or a device that simply has no SIM. The receiver feeds this function the
 * SETTLED state of one slot (an ABSENT has already been re-confirmed through
 * TelephonyManager.getSimState after a short delay; anything not confirmed arrives as
 * [STATE_UNSETTLED]).
 */
object SimRemovalPolicy {

    /** No usable state (telephony unavailable, ABSENT not confirmed on re-check). */
    const val STATE_UNSETTLED = -1

    /** Card-level "present" reported by SIM_CARD_STATE_CHANGED (API 29+). */
    const val SIM_STATE_PRESENT = 11

    /** What is remembered about one slot between deliveries. */
    data class SlotRecord(
        /** Last settled state worth remembering, or [STATE_UNSETTLED] if none yet. */
        val lastState: Int = STATE_UNSETTLED,
        /** A SIM has been seen READY/PRESENT in this slot at some point. */
        val wasPresent: Boolean = false
    )

    data class Decision(
        val record: SlotRecord,
        /** Start the wipe (subject to the trigger's delay). */
        val trigger: Boolean,
        /** A SIM is in the slot: a wipe pending for this slot may be cancelled. */
        val simPresent: Boolean
    )

    private fun isPresent(state: Int) =
        state == TelephonyManager.SIM_STATE_READY || state == SIM_STATE_PRESENT

    /**
     * States that prove a card is physically in the slot although it was never READY
     * (locked SIM). Used only for the user's "trigger even if never present" option.
     */
    private fun isCardInsertedButNotReady(state: Int) =
        state == TelephonyManager.SIM_STATE_PIN_REQUIRED ||
            state == TelephonyManager.SIM_STATE_PUK_REQUIRED ||
            state == TelephonyManager.SIM_STATE_NETWORK_LOCKED ||
            state == TelephonyManager.SIM_STATE_PERM_DISABLED ||
            state == TelephonyManager.SIM_STATE_CARD_IO_ERROR ||
            state == TelephonyManager.SIM_STATE_CARD_RESTRICTED

    /**
     * @param previous what was recorded for this slot
     * @param newState the settled state of the slot
     * @param initialDelivery the delivery only reports the current state (initial sticky
     *   broadcast, or a state read at startup / arming) rather than a live transition
     * @param armed nuke enabled and SIM-removal trigger enabled
     * @param onlyIfPreviouslyPresent the user's "only trigger if a SIM was previously
     *   present" option
     */
    fun decide(
        previous: SlotRecord,
        newState: Int,
        initialDelivery: Boolean,
        armed: Boolean,
        onlyIfPreviouslyPresent: Boolean
    ): Decision {
        return when {
            isPresent(newState) -> Decision(
                record = SlotRecord(lastState = newState, wasPresent = true),
                trigger = false,
                simPresent = true
            )

            newState == TelephonyManager.SIM_STATE_ABSENT -> {
                val record = previous.copy(lastState = TelephonyManager.SIM_STATE_ABSENT)
                val alreadyAbsent = previous.lastState == TelephonyManager.SIM_STATE_ABSENT
                val removal = when {
                    !armed || alreadyAbsent -> false
                    // Startup / sticky / arming: only a SIM recorded as present before
                    // (removed while the app was not running) counts, whatever the option
                    initialDelivery -> previous.wasPresent
                    previous.wasPresent -> true
                    // Live transition, SIM never seen READY: the option may allow it, but
                    // only from a state proving a card was inserted (never a SIM-less or
                    // eSIM-only device, never NOT_READY/UNKNOWN noise)
                    else -> !onlyIfPreviouslyPresent && isCardInsertedButNotReady(previous.lastState)
                }
                Decision(record, trigger = removal, simPresent = false)
            }

            // Locked card: remember it (it proves a card is inserted)
            isCardInsertedButNotReady(newState) ->
                Decision(previous.copy(lastState = newState), trigger = false, simPresent = false)

            // NOT_READY, UNKNOWN, unsettled: transient, keep the last settled record
            else -> Decision(previous, trigger = false, simPresent = false)
        }
    }
}
