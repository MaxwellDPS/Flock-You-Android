#pragma once

/**
 * Sub-GHz activity detector: RSSI sampling per dwell -> FlockSubGhzActivity.
 *
 * Used by activity-mode listener profiles (subghz_profiles.h), where nothing
 * can be decoded and the result is "how busy was this frequency": average and
 * peak RSSI, duty cycle, burst count, mean burst length and, when the bursts
 * are regular, their period.
 *
 * Who calls what (see sched_thread.c and subghz_scanner.c):
 *  - scheduler thread: subghz_activity_begin() after the radio was tuned to a
 *    frequency of the profile, subghz_activity_end() when the dwell is over.
 *    The record filled by end() is sent as FlockMsgTypeSubGhzActivity by the
 *    scheduler thread, after it has released its locks.
 *  - Sub-GHz scanner worker thread: subghz_activity_sample() about every
 *    SUBGHZ_ACTIVITY_SAMPLE_MS while the scanner runs, with the RSSI read at
 *    the tuned frequency. The worker reads the RSSI and calls sample() in one
 *    piece under the scanner's mutex, the same mutex a retune takes, so a
 *    reading can never land in the window of another frequency: the scheduler
 *    closes the window, retunes, then opens the next one.
 * The detector serialises begin/sample/end itself (its own mutex, taken last:
 * it never calls out while holding it). Samples that arrive while no window is
 * open (between end() and the next begin(), i.e. during a retune) are dropped.
 *
 * Threshold: the profile's activity_threshold_dbm is the lowest level that
 * counts as signal. The detector raises it to "noise floor + 10 dB" when that
 * is higher (by at most 15 dB), where the noise floor is the quietest level
 * seen in the last windows; see subghz_activity_stats.h for the rules and for
 * how bursts, duty cycle and period are defined. The arithmetic lives there
 * (pure C, tested on the host by tests/unit/test_subghz_activity.py).
 *
 * Limits: with a 10 ms sample period a burst shorter than that can be missed
 * and burst lengths are multiples of about 10 ms. Nothing is demodulated.
 */

#include "../../protocol/flock_protocol.h"
#include "subghz_activity_stats.h"
#include <furi.h>

typedef struct SubGhzActivity SubGhzActivity;

// SUBGHZ_ACTIVITY_SAMPLE_MS (nominal spacing of subghz_activity_sample()
// calls) is defined in subghz_activity_stats.h.

/** True: the detector is implemented (activity profiles are accepted). */
bool subghz_activity_is_implemented(void);

/** Allocate a detector (heap is tight: keep the state small). NULL on failure. */
SubGhzActivity* subghz_activity_alloc(void);

void subghz_activity_free(SubGhzActivity* activity);

/**
 * Open a measurement window.
 * @param probe_type     FlockSubGhzProbeType of the running profile (copied into the record)
 * @param frequency      tuned frequency in Hz
 * @param threshold_dbm  SubGhzProfile.activity_threshold_dbm: the lowest RSSI that counts
 *                       as signal; raised relative to the noise floor (see above)
 * @param now_tick       furi_get_tick()
 */
void subghz_activity_begin(
    SubGhzActivity* activity,
    uint8_t probe_type,
    uint32_t frequency,
    int8_t threshold_dbm,
    uint32_t now_tick);

/** One RSSI sample of the open window. Dropped when no window is open. */
void subghz_activity_sample(SubGhzActivity* activity, int8_t rssi_dbm, uint32_t now_tick);

/**
 * Close the window and fill `out` (burst_period_ms = 0 when no regular period
 * was found).
 * @return true if a window was open and at least one sample was taken;
 *         false if there is nothing to report (`out` is then untouched).
 */
bool subghz_activity_end(SubGhzActivity* activity, uint32_t now_tick, FlockSubGhzActivity* out);
