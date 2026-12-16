#pragma once

/**
 * Sub-GHz activity statistics: the arithmetic of the activity detector.
 *
 * Pure C (no Furi, no heap, no locking) so that it also compiles on a host:
 * tests/unit/test_subghz_activity.py builds it with the system compiler and
 * checks it against synthetic RSSI traces. subghz_activity.c wraps it with
 * the lock the two firmware threads need.
 *
 * All times are milliseconds on one monotonic clock that may wrap (uint32).
 * RSSI values are dBm as the CC1101 driver reports them.
 */

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

// Nominal spacing of the RSSI samples
#define SUBGHZ_ACTIVITY_SAMPLE_MS 10

// Readings taken sooner than this after the window was opened are dropped:
// the radio has just been retuned.
#define SUBGHZ_ACTIVITY_SETTLE_MS 5

// A burst ends when the RSSI has stayed below the threshold this long.
// Shorter dips are part of the burst: the off-periods of an OOK frame and a
// single low reading must not split one transmission into many.
#define SUBGHZ_ACTIVITY_BURST_GAP_MS 30

// Once a burst is open the RSSI may drop this far below the threshold without
// counting as "below" (hysteresis against chatter around the threshold).
#define SUBGHZ_ACTIVITY_HYSTERESIS_DB 3

// Noise-floor-relative threshold: signal = this far above the noise floor ...
#define SUBGHZ_ACTIVITY_NOISE_MARGIN_DB 10
// ... but the threshold is never raised more than this above the profile's
// own (absolute) threshold, so a strong carrier is always reported, even if
// the noise estimate is wrong (e.g. carriers on every frequency of the list).
#define SUBGHZ_ACTIVITY_MAX_RAISE_DB 15

// Burst starts remembered per window for the period estimate
#define SUBGHZ_ACTIVITY_MAX_STARTS 24
// Bursts needed before a period is reported (3 equal intervals)
#define SUBGHZ_ACTIVITY_PERIOD_MIN_BURSTS 4
// Intervals may differ from their mean by this many percent, or by two sample
// periods if that is more, and still count as regular
#define SUBGHZ_ACTIVITY_PERIOD_TOLERANCE_PCT 20

// RSSI histogram of a window: 2 dB bins from -128 dBm (the last bin collects
// everything above). Used for the low percentile = noise estimate.
#define SUBGHZ_ACTIVITY_HIST_BINS 48
#define SUBGHZ_ACTIVITY_HIST_MIN_DBM (-128)
#define SUBGHZ_ACTIVITY_HIST_STEP_DB 2
// Percentile of a window's samples taken as "the level when nothing is on the air"
#define SUBGHZ_ACTIVITY_LOW_PERCENTILE 20
#define SUBGHZ_ACTIVITY_HIGH_PERCENTILE 90

// Windows remembered for the noise floor
#define SUBGHZ_ACTIVITY_NOISE_SLOTS 8

// Value the scanner returns when the radio is not running: not a sample
#define SUBGHZ_ACTIVITY_RSSI_INVALID (-128)

/** One measurement window (one dwell on one frequency). */
typedef struct {
    bool open;
    int8_t threshold_dbm;        // Effective threshold of this window
    uint32_t start_ms;
    uint32_t first_sample_ms;
    uint32_t last_sample_ms;

    int32_t rssi_sum;
    uint16_t sample_count;
    int8_t rssi_peak;

    bool in_burst;
    uint32_t burst_start_ms;
    uint32_t burst_last_above_ms;
    uint16_t burst_count;
    uint32_t burst_total_ms;

    uint8_t start_count;
    uint16_t start_offset_ms[SUBGHZ_ACTIVITY_MAX_STARTS]; // Burst starts, from start_ms
    uint16_t hist[SUBGHZ_ACTIVITY_HIST_BINS];
} SubGhzActivityWindow;

/** What a closed window measured (the fields of FlockSubGhzActivity). */
typedef struct {
    int8_t rssi_avg;          // Mean of the dBm readings
    int8_t rssi_peak;
    uint8_t duty_pct;         // Share of the observed time spent in bursts
    uint16_t burst_count;
    uint16_t burst_mean_ms;
    uint16_t burst_period_ms; // 0 = bursts were not regular
    uint16_t window_ms;
    // Not sent: used for the noise floor
    int8_t rssi_low;          // SUBGHZ_ACTIVITY_LOW_PERCENTILE of the readings
    int8_t rssi_high;         // SUBGHZ_ACTIVITY_HIGH_PERCENTILE of the readings
} SubGhzActivityResult;

/** Noise floor memory across the windows of one profile. */
typedef struct {
    uint8_t count;
    uint8_t head;
    uint32_t frequency[SUBGHZ_ACTIVITY_NOISE_SLOTS];
    int8_t low[SUBGHZ_ACTIVITY_NOISE_SLOTS];
    bool bursty[SUBGHZ_ACTIVITY_NOISE_SLOTS];
} SubGhzActivityNoise;

void subghz_activity_noise_reset(SubGhzActivityNoise* noise);

/** Remember what a closed window on `frequency` measured. */
void subghz_activity_noise_update(
    SubGhzActivityNoise* noise,
    uint32_t frequency,
    const SubGhzActivityResult* result);

/**
 * Noise floor estimate: the lowest "low percentile" of the remembered windows.
 *
 * A window's low percentile is the noise only if the channel was idle for
 * part of it; on a continuous carrier it is the carrier. So an estimate
 * exists only when there is something to compare with: windows on at least
 * two different frequencies, or a window in which the level clearly moved
 * (high percentile at least the noise margin above the low one).
 * @return false when there is no usable estimate
 */
bool subghz_activity_noise_floor(const SubGhzActivityNoise* noise, int8_t* floor_dbm);

/**
 * Threshold of the next window: the profile's absolute threshold, raised to
 * noise floor + SUBGHZ_ACTIVITY_NOISE_MARGIN_DB when that is higher, by at
 * most SUBGHZ_ACTIVITY_MAX_RAISE_DB. Never lowered below the profile's value.
 */
int8_t subghz_activity_effective_threshold(
    int8_t profile_threshold_dbm,
    bool noise_valid,
    int8_t noise_floor_dbm);

void subghz_activity_window_begin(SubGhzActivityWindow* window, int8_t threshold_dbm, uint32_t now_ms);

/** One reading. Ignored when the window is closed or the reading is invalid. */
void subghz_activity_window_sample(SubGhzActivityWindow* window, int8_t rssi_dbm, uint32_t now_ms);

/**
 * Close the window.
 * @return false (result untouched) if it was not open or took no sample
 */
bool subghz_activity_window_end(
    SubGhzActivityWindow* window,
    uint32_t now_ms,
    SubGhzActivityResult* result);

/**
 * Period of a series of burst starts, or 0 if they are not regular: at least
 * SUBGHZ_ACTIVITY_PERIOD_MIN_BURSTS starts and every interval within the
 * tolerance of the mean interval.
 */
uint16_t subghz_activity_burst_period(const uint16_t* start_offset_ms, size_t count);
