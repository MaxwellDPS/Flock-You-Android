/**
 * Sub-GHz activity detector - FOUNDATION PLACEHOLDER.
 *
 * Every function here is a stub. The activity agent replaces the bodies (and
 * the struct) with the real detector described in subghz_activity.h and makes
 * subghz_activity_is_implemented() return true; nothing else has to change:
 * the scanner worker already feeds samples and the scheduler already opens and
 * closes windows and sends the records.
 */

#include "subghz_activity.h"
#include <stdlib.h>

struct SubGhzActivity {
    uint8_t unused;
};

bool subghz_activity_is_implemented(void) {
    return false;
}

SubGhzActivity* subghz_activity_alloc(void) {
    return calloc(1, sizeof(SubGhzActivity));
}

void subghz_activity_free(SubGhzActivity* activity) {
    free(activity);
}

void subghz_activity_begin(
    SubGhzActivity* activity,
    uint8_t probe_type,
    uint32_t frequency,
    int8_t threshold_dbm,
    uint32_t now_tick) {
    UNUSED(activity);
    UNUSED(probe_type);
    UNUSED(frequency);
    UNUSED(threshold_dbm);
    UNUSED(now_tick);
}

void subghz_activity_sample(SubGhzActivity* activity, int8_t rssi_dbm, uint32_t now_tick) {
    UNUSED(activity);
    UNUSED(rssi_dbm);
    UNUSED(now_tick);
}

bool subghz_activity_end(SubGhzActivity* activity, uint32_t now_tick, FlockSubGhzActivity* out) {
    UNUSED(activity);
    UNUSED(now_tick);
    UNUSED(out);
    return false;
}
