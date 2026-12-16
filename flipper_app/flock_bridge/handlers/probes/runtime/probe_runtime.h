#pragma once

#include "../../../flock_bridge_app.h"
#include "../../../protocol/flock_protocol.h"

#define FLOCK_PROBE_ASSEMBLY_INTER_CHUNK_MS 2000
#define FLOCK_PROBE_ASSEMBLY_TOTAL_MS 5000
#define FLOCK_PROBE_EXECUTION_MS 9000

typedef struct ProbeRuntime ProbeRuntime;

/** Allocates and starts the one runtime worker. Existing FlockBridgeApp owns it. */
ProbeRuntime* probe_runtime_alloc(FlockBridgeApp* app);
/** Cancels, joins, then frees. Call after RX stops and before radio/scheduler teardown. */
void probe_runtime_free(ProbeRuntime* runtime);

/** Handle one legacy/envelope/cancel frame. Nonblocking; frame is copied or moved to bounded storage. */
void probe_runtime_receive(
    ProbeRuntime* runtime,
    const FlockMessageHeader* header,
    const uint8_t* frame,
    size_t frame_len,
    FlockConnectionMode source);

/** The current worker operation's legacy or correlated terminal reply. First terminal wins. */
void probe_runtime_send_ok(FlockBridgeApp* app);
void probe_runtime_send_error(FlockBridgeApp* app, uint8_t error_code, const char* detail);

/**
 * The current operation's handler passed the arm gate (it transmits). From
 * then on losing the arm cancels it; an operation that never asked for the arm
 * is not cancelled by a disarmed Flipper.
 */
void probe_runtime_note_arm_required(FlockBridgeApp* app);

/** Cooperative cancellation, disarm (if the arm was required), and the 9000 ms execution deadline. */
bool probe_runtime_cancel_requested(FlockBridgeApp* app);

typedef enum {
    FlockProbeStopRunning = 0,
    FlockProbeStopCancelled = 1,
    FlockProbeStopDisarmed = 2,
    FlockProbeStopDeadline = 3,
    FlockProbeStopInterrupted = 4,
} FlockProbeStopReason;

FlockProbeStopReason probe_runtime_stop_reason(FlockBridgeApp* app);

/** Exact schema/identity of the executing request; zero denotes legacy/no executing request. */
uint8_t probe_runtime_current_schema(FlockBridgeApp* app);

/** Emit before terminal; old legacy runs deliberately emit no observations. */
bool probe_runtime_emit_observation(
    FlockBridgeApp* app, FlockProbeObservationType type, uint8_t flags,
    const uint8_t* data, uint16_t data_len);
