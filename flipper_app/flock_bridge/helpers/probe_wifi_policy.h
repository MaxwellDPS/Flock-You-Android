#pragma once

#include <stdbool.h>

/** Visible background policy permits TX but does not force it; the five-minute arm is also required. */
static inline bool flock_probe_background_wifi_active_allowed(bool policy_enabled, bool probes_armed) {
    return policy_enabled && probes_armed;
}
