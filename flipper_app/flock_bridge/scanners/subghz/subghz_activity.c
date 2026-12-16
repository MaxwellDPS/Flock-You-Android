/**
 * Sub-GHz activity detector. See subghz_activity.h.
 *
 * This file is only the firmware side: the object, its lock and the mapping
 * to FlockSubGhzActivity. The statistics are in subghz_activity_stats.c.
 */

#include "subghz_activity.h"
#include <stdlib.h>

struct SubGhzActivity {
    // Serialises begin()/end() (scheduler thread) with sample() (scanner
    // worker). Nothing is called with it held.
    FuriMutex* mutex;
    uint8_t probe_type;
    bool profile_known;        // probe_type holds the profile of the noise memory
    uint32_t frequency;
    SubGhzActivityWindow window;
    SubGhzActivityNoise noise;
};

// Furi ticks to milliseconds (the tick is 1 ms on the Flipper; the conversion
// keeps this correct should that change). Wraps like the tick counter.
static uint32_t activity_tick_to_ms(uint32_t tick) {
    uint32_t hz = furi_kernel_get_tick_frequency();
    if (hz == 1000U) return tick;
    return (uint32_t)(((uint64_t)tick * 1000U) / hz);
}

bool subghz_activity_is_implemented(void) {
    return true;
}

SubGhzActivity* subghz_activity_alloc(void) {
    SubGhzActivity* activity = calloc(1, sizeof(SubGhzActivity));
    if (!activity) return NULL;
    activity->mutex = furi_mutex_alloc(FuriMutexTypeNormal);
    subghz_activity_noise_reset(&activity->noise);
    return activity;
}

void subghz_activity_free(SubGhzActivity* activity) {
    if (!activity) return;
    if (activity->mutex) furi_mutex_free(activity->mutex);
    free(activity);
}

void subghz_activity_begin(
    SubGhzActivity* activity,
    uint8_t probe_type,
    uint32_t frequency,
    int8_t threshold_dbm,
    uint32_t now_tick) {
    if (!activity) return;

    furi_mutex_acquire(activity->mutex, FuriWaitForever);

    // Another profile: what was learned about the noise does not carry over
    // (other band, other receiver bandwidth)
    if (!activity->profile_known || activity->probe_type != probe_type) {
        subghz_activity_noise_reset(&activity->noise);
        activity->probe_type = probe_type;
        activity->profile_known = true;
    }
    activity->frequency = frequency;

    int8_t noise_floor = 0;
    bool noise_valid = subghz_activity_noise_floor(&activity->noise, &noise_floor);
    subghz_activity_window_begin(
        &activity->window,
        subghz_activity_effective_threshold(threshold_dbm, noise_valid, noise_floor),
        activity_tick_to_ms(now_tick));

    furi_mutex_release(activity->mutex);
}

void subghz_activity_sample(SubGhzActivity* activity, int8_t rssi_dbm, uint32_t now_tick) {
    if (!activity) return;

    furi_mutex_acquire(activity->mutex, FuriWaitForever);
    subghz_activity_window_sample(&activity->window, rssi_dbm, activity_tick_to_ms(now_tick));
    furi_mutex_release(activity->mutex);
}

bool subghz_activity_end(SubGhzActivity* activity, uint32_t now_tick, FlockSubGhzActivity* out) {
    if (!activity) return false;

    SubGhzActivityResult result;
    uint8_t probe_type;
    uint32_t frequency;

    furi_mutex_acquire(activity->mutex, FuriWaitForever);
    bool measured = subghz_activity_window_end(
        &activity->window, activity_tick_to_ms(now_tick), &result);
    if (measured) {
        subghz_activity_noise_update(&activity->noise, activity->frequency, &result);
    }
    probe_type = activity->probe_type;
    frequency = activity->frequency;
    furi_mutex_release(activity->mutex);

    if (!measured || !out) return false;

    out->probe_type = probe_type;
    out->frequency = frequency;
    out->rssi_avg = result.rssi_avg;
    out->rssi_peak = result.rssi_peak;
    out->duty_pct = result.duty_pct;
    out->burst_count = result.burst_count;
    out->burst_mean_ms = result.burst_mean_ms;
    out->burst_period_ms = result.burst_period_ms;
    out->window_ms = result.window_ms;
    return true;
}
