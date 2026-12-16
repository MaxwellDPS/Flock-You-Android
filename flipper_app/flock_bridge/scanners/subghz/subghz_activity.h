#pragma once

/**
 * Sub-GHz activity detector: RSSI sampling per dwell -> FlockSubGhzActivity.
 *
 * Used by activity-mode listener profiles (subghz_profiles.h), where nothing
 * can be decoded and the result is "how busy was this frequency": average and
 * peak RSSI, duty cycle, burst count, mean burst length and, when the bursts
 * are regular, their period.
 *
 * Who calls what (already wired, see sched_thread.c and subghz_scanner.c):
 *  - scheduler thread: subghz_activity_begin() after the radio was tuned to a
 *    frequency of the profile, subghz_activity_end() when the dwell is over.
 *    The record filled by end() is sent as FlockMsgTypeSubGhzActivity.
 *  - Sub-GHz scanner worker thread: subghz_activity_sample() about every
 *    SUBGHZ_ACTIVITY_SAMPLE_MS while the scanner runs, with the RSSI read at
 *    the tuned frequency.
 * The two threads are not synchronised by the callers: the implementation
 * serialises begin/sample/end itself. Samples that arrive while no window is
 * open (between end() and the next begin(), i.e. during a retune) must be
 * dropped.
 *
 * FOUNDATION PLACEHOLDER: subghz_activity.c holds stubs.
 * subghz_activity_is_implemented() returns false, and while it does the
 * firmware answers "not implemented" to activity profiles.
 */

#include "../../protocol/flock_protocol.h"
#include <furi.h>

typedef struct SubGhzActivity SubGhzActivity;

// Nominal spacing of subghz_activity_sample() calls
#define SUBGHZ_ACTIVITY_SAMPLE_MS 10

/** False while the detector is a stub. */
bool subghz_activity_is_implemented(void);

/** Allocate a detector (heap is tight: keep the state small). NULL on failure. */
SubGhzActivity* subghz_activity_alloc(void);

void subghz_activity_free(SubGhzActivity* activity);

/**
 * Open a measurement window.
 * @param probe_type     FlockSubGhzProbeType of the running profile (copied into the record)
 * @param frequency      tuned frequency in Hz
 * @param threshold_dbm  RSSI above this counts as signal (SubGhzProfile.activity_threshold_dbm)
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
