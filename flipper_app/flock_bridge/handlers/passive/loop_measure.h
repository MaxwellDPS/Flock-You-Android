/**
 * Inductive-loop listener: frequency and stability arithmetic.
 *
 * Pure logic (no Flipper headers) so it can be host-tested
 * (tests/unit/test_passive_logic.c). passive_gpio.c supplies the edge counts
 * and durations.
 *
 * A measurement window is split into sub-windows. Each sub-window is one
 * frequency estimate; the window's frequency is total edges / total time, and
 * the window is "stable" when every sub-window agrees with it.
 */

#pragma once

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/** Band the listener is specified for. Outside it a window is never "stable". */
#define LOOP_FREQ_MIN_HZ 20000U
#define LOOP_FREQ_MAX_HZ 150000U

#define LOOP_SUBWINDOWS_MIN 4
#define LOOP_SUBWINDOWS_MAX 20
/** Longest sub-window. A 16-bit edge counter read this often cannot wrap twice below 655 kHz. */
#define LOOP_SUBWINDOW_MAX_MS 100U

/**
 * Agreement needed between a sub-window and the whole window: 0.5 % of the
 * frequency, or the quantisation of the sub-window (2 edges) when that is
 * larger. 0.5 % is well above the counting error (see passive_gpio.c) and
 * below the shift a vehicle causes on a loop, so a window during which the
 * frequency moved is reported as not stable.
 */
#define LOOP_STABLE_TOLERANCE_PPM 5000U
#define LOOP_STABLE_QUANT_EDGES 2U

typedef struct {
    uint32_t edges; // rising edges counted in the sub-window
    uint32_t duration_us; // its measured length
} LoopSubWindow;

typedef struct {
    uint32_t frequency_hz; // rounded; 0 when no time elapsed
    uint32_t edge_count; // all sub-windows
    uint16_t window_ms; // measured length, rounded (saturates at 65535)
    bool stable;
} LoopResult;

/** Sub-windows for a window: one per 100 ms, at least 4, at most 20. */
uint8_t loop_subwindow_count(uint16_t window_ms);

/** Edges between two reads of a free-running 16-bit counter. */
uint16_t loop_counter_delta(uint16_t previous, uint16_t current);

/** edges / duration in Hz, rounded to nearest. 0 when duration_us is 0. */
uint32_t loop_frequency_hz(uint32_t edges, uint32_t duration_us);

/** Combine the sub-windows of one window. */
void loop_compute(const LoopSubWindow* sub, uint8_t count, LoopResult* out);

#ifdef __cplusplus
}
#endif
