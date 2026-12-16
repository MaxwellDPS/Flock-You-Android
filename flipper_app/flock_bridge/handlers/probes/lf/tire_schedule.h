#pragma once

#include "../../../protocol/flock_protocol.h"
#include "../../../scanners/subghz/subghz_scanner.h"

typedef struct FlockBridgeApp FlockBridgeApp;

/**
 * Testable dependency seam for the bounded Tire Kicker pre/LF/post worker schedule.
 * Production supplies the real SubGhzScanner, RFID HAL and ProbeRuntime helpers.
 */
typedef enum {
    TireScheduleStopRunning = 0,
    TireScheduleStopCancelled = 1,
    TireScheduleStopDisarmed = 2,
    TireScheduleStopDeadline = 3,
    TireScheduleStopInterrupted = 4,
} TireScheduleStopReason;

typedef struct {
    bool (*radio_acquire)(void* context);
    void (*radio_release)(void* context, bool was_parked);
    SubGhzScanner* (*receiver_alloc)(void* context);
    void (*receiver_free)(void* context, SubGhzScanner* receiver);
    bool (*receiver_start)(
        void* context, SubGhzScanner* receiver, uint32_t frequency_hz, SubGhzPresetType preset,
        SubGhzDecodedCallback decoded_callback, void* callback_context);
    void (*receiver_stop)(void* context, SubGhzScanner* receiver);
    uint8_t (*decoder_coverage)(
        void* context, SubGhzScanner* receiver, uint32_t frequency_hz, uint16_t* preset_mask);
    bool (*lf_start)(void* context);
    void (*lf_stop)(void* context);
    TireScheduleStopReason (*stop_reason)(void* context);
    void (*delay_ms)(void* context, uint32_t duration_ms);
    uint32_t (*now_ms)(void* context);
    bool (*emit_observation)(
        void* context, FlockProbeObservationType type, const uint8_t* data, uint16_t data_len);
} TireScheduleHooks;

/** Execute a validated schema-2 plan. Returns false only when LF hardware start fails. */
bool tire_schedule_run_with_hooks(
    const FlockLfProbeV2Payload* payload, void* context, const TireScheduleHooks* hooks);

/** Execute against the real FlockBridgeApp radios and operation-correlated runtime. */
bool tire_schedule_execute(FlockBridgeApp* app, const FlockLfProbeV2Payload* payload);
