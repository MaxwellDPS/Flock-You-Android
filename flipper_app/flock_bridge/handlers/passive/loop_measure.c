/**
 * Inductive-loop listener arithmetic. See loop_measure.h.
 */

#include "loop_measure.h"

uint8_t loop_subwindow_count(uint16_t window_ms) {
    uint32_t n = ((uint32_t)window_ms + LOOP_SUBWINDOW_MAX_MS - 1) / LOOP_SUBWINDOW_MAX_MS;
    if(n < LOOP_SUBWINDOWS_MIN) n = LOOP_SUBWINDOWS_MIN;
    if(n > LOOP_SUBWINDOWS_MAX) n = LOOP_SUBWINDOWS_MAX;
    return (uint8_t)n;
}

uint16_t loop_counter_delta(uint16_t previous, uint16_t current) {
    return (uint16_t)(current - previous);
}

uint32_t loop_frequency_hz(uint32_t edges, uint32_t duration_us) {
    if(duration_us == 0) return 0;
    uint64_t hz = ((uint64_t)edges * 1000000ULL + duration_us / 2) / duration_us;
    return hz > UINT32_MAX ? UINT32_MAX : (uint32_t)hz;
}

void loop_compute(const LoopSubWindow* sub, uint8_t count, LoopResult* out) {
    if(!out) return;
    out->frequency_hz = 0;
    out->edge_count = 0;
    out->window_ms = 0;
    out->stable = false;
    if(!sub || count == 0) return;

    uint64_t edges = 0;
    uint64_t duration_us = 0;
    for(uint8_t i = 0; i < count; i++) {
        edges += sub[i].edges;
        duration_us += sub[i].duration_us;
    }
    if(duration_us == 0) return;

    uint64_t hz = (edges * 1000000ULL + duration_us / 2) / duration_us;
    uint64_t window_ms = (duration_us + 500) / 1000;
    out->frequency_hz = hz > UINT32_MAX ? UINT32_MAX : (uint32_t)hz;
    out->edge_count = edges > UINT32_MAX ? UINT32_MAX : (uint32_t)edges;
    out->window_ms = window_ms > UINT16_MAX ? UINT16_MAX : (uint16_t)window_ms;

    // Stable: at least two estimates, in band, and every sub-window agrees
    if(count < 2) return;
    if(out->frequency_hz < LOOP_FREQ_MIN_HZ || out->frequency_hz > LOOP_FREQ_MAX_HZ) return;

    for(uint8_t i = 0; i < count; i++) {
        if(sub[i].duration_us == 0) return;
        // Compare edge counts instead of frequencies (no division): the edges
        // this sub-window would hold at the window's frequency.
        uint64_t expected = (edges * sub[i].duration_us + duration_us / 2) / duration_us;
        uint64_t tolerance = (expected * LOOP_STABLE_TOLERANCE_PPM) / 1000000ULL;
        if(tolerance < LOOP_STABLE_QUANT_EDGES) tolerance = LOOP_STABLE_QUANT_EDGES;
        uint64_t got = sub[i].edges;
        uint64_t diff = got > expected ? got - expected : expected - got;
        if(diff > tolerance) return;
    }
    out->stable = true;
}
