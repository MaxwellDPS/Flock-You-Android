/**
 * How a probe operation ends - the decision only, without the Flipper SDK, so
 * it is tested on the host (tests/unit/test_probe_terminal_c.py).
 *
 * The arm switch counts only for an operation whose handler asked for it
 * (flock_probe_check_armed() passed). A command that is allowed without the
 * arm - switching BLE scanning back to passive (0x11 with active_mode = 0) -
 * completes normally on a disarmed Flipper; before, every positive reply on a
 * disarmed Flipper was turned into "cancelled".
 */

#pragma once

#include "../../../protocol/flock_protocol.h"

#include <stdbool.h>
#include <stdint.h>

/** True when the operation must stop: cancelled by the phone, or it needed the arm and lost it. */
static inline bool flock_probe_terminal_cancelled(
    bool cancel_requested, bool arm_required, bool armed) {
    return cancel_requested || (arm_required && !armed);
}

/**
 * Result of an operation whose handler finished without an error reply.
 * @param cancel_requested the phone sent a cancel for it
 * @param arm_required     its handler passed the arm gate, i.e. it transmits
 * @param armed            the Flipper is armed now
 * @param deadline_passed  the execution deadline has passed
 * @param stopping         the app is exiting
 * @param error_code       out: FLOCK_ERR_* that goes with the result
 */
static inline FlockProbeResult flock_probe_terminal_result(
    bool cancel_requested,
    bool arm_required,
    bool armed,
    bool deadline_passed,
    bool stopping,
    uint8_t* error_code) {
    FlockProbeResult result = FlockProbeResultCompleted;
    uint8_t error = FLOCK_ERR_NONE;
    if(flock_probe_terminal_cancelled(cancel_requested, arm_required, armed)) {
        result = FlockProbeResultCancelled;
    } else if(deadline_passed) {
        result = FlockProbeResultTimeout;
        error = FLOCK_ERR_TIMEOUT;
    }
    if(stopping) {
        result = FlockProbeResultInterrupted;
        error = FLOCK_ERR_NONE;
    }
    if(error_code) *error_code = error;
    return result;
}

/**
 * The legacy reply (no operation id) has two frames only: ProbeDone and
 * Error. Everything that is not "completed" becomes an Error, and an Error
 * must carry a code: 0 means "no error" to a reader.
 * @return the code for the Error frame; *detail gets a text when the caller
 *         has none.
 */
static inline uint8_t flock_probe_legacy_error_code(
    FlockProbeResult result, uint8_t error_code, const char** detail) {
    if(error_code != FLOCK_ERR_NONE) return error_code;
    if(detail && !*detail) {
        *detail = result == FlockProbeResultInterrupted ? "Probe interrupted: app exiting" :
                                                          "Probe cancelled";
    }
    return FLOCK_ERR_BUSY;
}
