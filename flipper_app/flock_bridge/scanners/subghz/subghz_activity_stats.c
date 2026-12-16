/**
 * Sub-GHz activity statistics. See subghz_activity_stats.h.
 *
 * Pure C: no Furi, no heap, no locking.
 */

#include "subghz_activity_stats.h"
#include <string.h>

// ============================================================================
// Helpers
// ============================================================================

static uint16_t clamp_u16(uint32_t value) {
    return value > UINT16_MAX ? UINT16_MAX : (uint16_t)value;
}

static size_t hist_bin(int8_t rssi_dbm) {
    int32_t bin = ((int32_t)rssi_dbm - SUBGHZ_ACTIVITY_HIST_MIN_DBM) / SUBGHZ_ACTIVITY_HIST_STEP_DB;
    if (bin < 0) bin = 0;
    if (bin >= SUBGHZ_ACTIVITY_HIST_BINS) bin = SUBGHZ_ACTIVITY_HIST_BINS - 1;
    return (size_t)bin;
}

// Centre of the histogram bin in which the given percentile of the samples lies
static int8_t hist_percentile(const uint16_t* hist, uint32_t total, uint8_t percentile) {
    if (total == 0) return SUBGHZ_ACTIVITY_HIST_MIN_DBM;
    // Rank of the sample looked for, 1-based, rounded up
    uint32_t rank = (total * percentile + 99) / 100;
    if (rank == 0) rank = 1;
    uint32_t seen = 0;
    size_t bin = 0;
    for (; bin < SUBGHZ_ACTIVITY_HIST_BINS; bin++) {
        seen += hist[bin];
        if (seen >= rank) break;
    }
    if (bin >= SUBGHZ_ACTIVITY_HIST_BINS) bin = SUBGHZ_ACTIVITY_HIST_BINS - 1;
    int32_t dbm = SUBGHZ_ACTIVITY_HIST_MIN_DBM + (int32_t)bin * SUBGHZ_ACTIVITY_HIST_STEP_DB +
                  SUBGHZ_ACTIVITY_HIST_STEP_DB / 2;
    return (int8_t)(dbm > INT8_MAX ? INT8_MAX : dbm);
}

static void window_close_burst(SubGhzActivityWindow* window) {
    if (!window->in_burst) return;
    // The burst lasted from its first to its last reading above the threshold;
    // one sample period is added because a reading stands for a period.
    uint32_t length =
        (window->burst_last_above_ms - window->burst_start_ms) + SUBGHZ_ACTIVITY_SAMPLE_MS;
    window->burst_total_ms += length;
    if (window->burst_count < UINT16_MAX) window->burst_count++;
    window->in_burst = false;
}

// ============================================================================
// Noise floor
// ============================================================================

void subghz_activity_noise_reset(SubGhzActivityNoise* noise) {
    if (!noise) return;
    memset(noise, 0, sizeof(*noise));
}

void subghz_activity_noise_update(
    SubGhzActivityNoise* noise,
    uint32_t frequency,
    const SubGhzActivityResult* result) {
    if (!noise || !result) return;

    size_t slot = noise->head;
    noise->frequency[slot] = frequency;
    noise->low[slot] = result->rssi_low;
    noise->bursty[slot] =
        ((int32_t)result->rssi_high - (int32_t)result->rssi_low) >= SUBGHZ_ACTIVITY_NOISE_MARGIN_DB;
    noise->head = (uint8_t)((slot + 1) % SUBGHZ_ACTIVITY_NOISE_SLOTS);
    if (noise->count < SUBGHZ_ACTIVITY_NOISE_SLOTS) noise->count++;
}

bool subghz_activity_noise_floor(const SubGhzActivityNoise* noise, int8_t* floor_dbm) {
    if (!noise || noise->count == 0) return false;

    bool comparable = false;
    int8_t lowest = INT8_MAX;
    for (size_t i = 0; i < noise->count; i++) {
        if (noise->low[i] < lowest) lowest = noise->low[i];
        if (noise->bursty[i] || noise->frequency[i] != noise->frequency[0]) comparable = true;
    }
    if (!comparable) return false;

    if (floor_dbm) *floor_dbm = lowest;
    return true;
}

int8_t subghz_activity_effective_threshold(
    int8_t profile_threshold_dbm,
    bool noise_valid,
    int8_t noise_floor_dbm) {
    int32_t threshold = profile_threshold_dbm;
    if (noise_valid) {
        int32_t relative = (int32_t)noise_floor_dbm + SUBGHZ_ACTIVITY_NOISE_MARGIN_DB;
        if (relative > threshold) threshold = relative;
    }
    int32_t ceiling = (int32_t)profile_threshold_dbm + SUBGHZ_ACTIVITY_MAX_RAISE_DB;
    if (threshold > ceiling) threshold = ceiling;
    if (threshold > INT8_MAX) threshold = INT8_MAX;
    return (int8_t)threshold;
}

// ============================================================================
// Window
// ============================================================================

void subghz_activity_window_begin(SubGhzActivityWindow* window, int8_t threshold_dbm, uint32_t now_ms) {
    if (!window) return;
    memset(window, 0, sizeof(*window));
    window->open = true;
    window->threshold_dbm = threshold_dbm;
    window->start_ms = now_ms;
    window->rssi_peak = INT8_MIN;
}

void subghz_activity_window_sample(SubGhzActivityWindow* window, int8_t rssi_dbm, uint32_t now_ms) {
    if (!window || !window->open) return;
    if (rssi_dbm == SUBGHZ_ACTIVITY_RSSI_INVALID) return;
    // Unsigned difference: also correct across a wrap of the clock. A reading
    // stamped before the window opened shows up as a huge difference.
    uint32_t since_start = now_ms - window->start_ms;
    if (since_start < SUBGHZ_ACTIVITY_SETTLE_MS || since_start > (uint32_t)INT32_MAX) return;
    if (window->sample_count == UINT16_MAX) return;

    if (window->sample_count == 0) window->first_sample_ms = now_ms;
    window->last_sample_ms = now_ms;
    window->sample_count++;
    window->rssi_sum += rssi_dbm;
    if (rssi_dbm > window->rssi_peak) window->rssi_peak = rssi_dbm;
    window->hist[hist_bin(rssi_dbm)]++;

    int32_t threshold = window->threshold_dbm;
    if (window->in_burst) threshold -= SUBGHZ_ACTIVITY_HYSTERESIS_DB;

    if ((int32_t)rssi_dbm >= threshold) {
        if (!window->in_burst) {
            window->in_burst = true;
            window->burst_start_ms = now_ms;
            if (window->start_count < SUBGHZ_ACTIVITY_MAX_STARTS) {
                window->start_offset_ms[window->start_count++] = clamp_u16(since_start);
            }
        }
        window->burst_last_above_ms = now_ms;
    } else if (window->in_burst &&
               (now_ms - window->burst_last_above_ms) >= SUBGHZ_ACTIVITY_BURST_GAP_MS) {
        window_close_burst(window);
    }
}

bool subghz_activity_window_end(
    SubGhzActivityWindow* window,
    uint32_t now_ms,
    SubGhzActivityResult* result) {
    if (!window || !window->open) return false;
    window->open = false;
    if (window->sample_count == 0 || !result) return false;

    // A burst still on the air when the window closes is counted in it (and
    // again in the next window: a continuous carrier is one burst per window)
    window_close_burst(window);

    // Rounded mean of the dBm readings
    int32_t count = window->sample_count;
    int32_t sum = window->rssi_sum;
    int32_t avg = (sum >= 0) ? (sum + count / 2) / count : -((-sum + count / 2) / count);

    // Time the readings cover; the duty cycle refers to it, not to the window
    // length, so the settle time after a retune does not count as "idle"
    uint32_t observed_ms =
        (window->last_sample_ms - window->first_sample_ms) + SUBGHZ_ACTIVITY_SAMPLE_MS;
    uint32_t duty = (window->burst_total_ms * 100U + observed_ms / 2) / observed_ms;
    if (duty > 100) duty = 100;
    if (duty == 0 && window->burst_count > 0) duty = 1;

    result->rssi_avg = (int8_t)avg;
    result->rssi_peak = window->rssi_peak;
    result->duty_pct = (uint8_t)duty;
    result->burst_count = window->burst_count;
    result->burst_mean_ms = window->burst_count ?
        clamp_u16(window->burst_total_ms / window->burst_count) : 0;
    result->burst_period_ms =
        subghz_activity_burst_period(window->start_offset_ms, window->start_count);
    result->window_ms = clamp_u16(now_ms - window->start_ms);
    result->rssi_low = hist_percentile(
        window->hist, window->sample_count, SUBGHZ_ACTIVITY_LOW_PERCENTILE);
    result->rssi_high = hist_percentile(
        window->hist, window->sample_count, SUBGHZ_ACTIVITY_HIGH_PERCENTILE);
    return true;
}

uint16_t subghz_activity_burst_period(const uint16_t* start_offset_ms, size_t count) {
    if (!start_offset_ms || count < SUBGHZ_ACTIVITY_PERIOD_MIN_BURSTS) return 0;

    size_t intervals = count - 1;
    uint32_t span = (uint32_t)start_offset_ms[count - 1] - start_offset_ms[0];
    uint32_t mean = (span + intervals / 2) / intervals;
    if (mean == 0) return 0;

    uint32_t tolerance = mean * SUBGHZ_ACTIVITY_PERIOD_TOLERANCE_PCT / 100;
    if (tolerance < 2 * SUBGHZ_ACTIVITY_SAMPLE_MS) tolerance = 2 * SUBGHZ_ACTIVITY_SAMPLE_MS;
    // With a tolerance as large as the period anything would pass
    if (tolerance * 2 >= mean) return 0;

    for (size_t i = 1; i < count; i++) {
        if (start_offset_ms[i] < start_offset_ms[i - 1]) return 0;
        uint32_t interval = (uint32_t)start_offset_ms[i] - start_offset_ms[i - 1];
        uint32_t diff = interval > mean ? interval - mean : mean - interval;
        if (diff > tolerance) return 0;
    }
    return clamp_u16(mean);
}
