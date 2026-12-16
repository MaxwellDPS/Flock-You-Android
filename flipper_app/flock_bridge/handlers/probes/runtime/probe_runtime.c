/** Bounded, correlated active-probe reassembly, serialization, and worker dispatch. */
#include "probe_runtime.h"
#include "probe_terminal.h"
#include "../probes.h"
#include "../../handlers.h"
#include <furi.h>

#define TAG "ProbeRuntime"
#define WORKER_POLL_MS 20
#define RECENT_TERMINAL_IDS 16

typedef struct {
    bool used;
    uint8_t* frame;
    size_t frame_len;
    uint32_t op_id; // zero only for legacy dispatch
    uint8_t schema;
    uint8_t inner_type;
    FlockConnectionMode source;
    bool cancel_requested;
    bool arm_required; // Its handler passed the arm gate: losing the arm cancels it
    bool terminal_sent;
    bool accepted_sent;
    uint16_t observation_count;
    uint32_t observation_bytes;
    bool observations_dropped;
    uint32_t accepted_tick;
    uint32_t deadline_tick;
} ProbeOperation;

typedef struct {
    bool used;
    uint8_t* frame;
    uint16_t total_len;
    uint16_t copied_len;
    uint16_t chunk_count;
    uint16_t next_chunk;
    uint32_t op_id;
    uint8_t schema;
    uint8_t inner_type;
    FlockConnectionMode source;
    uint32_t first_tick;
    uint32_t last_tick;
} ProbeAssembly;

struct ProbeRuntime {
    FlockBridgeApp* app;
    FuriMutex* mutex;
    FuriThread* worker;
    volatile bool should_stop;
    ProbeOperation operations[2];
    ProbeOperation* executing;
    ProbeOperation* queued;
    ProbeAssembly assembly;
    uint32_t recent_ids[RECENT_TERMINAL_IDS];
    uint8_t recent_schema[RECENT_TERMINAL_IDS];
    uint8_t recent_inner[RECENT_TERMINAL_IDS];
    uint8_t recent_next;
};

static void check_assembly_timeout(ProbeRuntime* runtime);

static void operation_clear(ProbeOperation* op) {
    if (!op || !op->used) return;
    free(op->frame);
    memset(op, 0, sizeof(*op));
}

static void assembly_clear(ProbeAssembly* assembly) {
    if (!assembly || !assembly->used) return;
    free(assembly->frame);
    memset(assembly, 0, sizeof(*assembly));
}

static void remember_terminal(ProbeRuntime* runtime, uint32_t op_id, uint8_t schema, uint8_t inner_type) {
    if (op_id == 0) return;
    runtime->recent_ids[runtime->recent_next] = op_id;
    runtime->recent_schema[runtime->recent_next] = schema;
    runtime->recent_inner[runtime->recent_next] = inner_type;
    runtime->recent_next = (runtime->recent_next + 1) % RECENT_TERMINAL_IDS;
}

static void send_result_to(
    FlockBridgeApp* app,
    FlockConnectionMode source,
    uint32_t op_id,
    uint8_t schema,
    uint8_t inner_type,
    FlockProbeResult result,
    uint8_t error_code,
    const char* detail) {
    furi_mutex_acquire(app->mutex, FuriWaitForever);
    size_t len = 0;
    if (op_id == 0) {
        if (result == FlockProbeResultCompleted) {
            len = flock_protocol_create_probe_done(inner_type, app->tx_buffer, sizeof(app->tx_buffer));
        } else {
            // Never an Error frame with code 0
            error_code = flock_probe_legacy_error_code(result, error_code, &detail);
            len = flock_protocol_create_error(error_code, detail, app->tx_buffer, sizeof(app->tx_buffer));
        }
    } else {
        uint32_t uptime_ms = (uint32_t)(
            (uint64_t)furi_get_tick() * 1000ULL / furi_kernel_get_tick_frequency());
        len = flock_protocol_create_probe_result(
            op_id, schema, inner_type, result, error_code, uptime_ms, detail,
            app->tx_buffer, sizeof(app->tx_buffer));
    }
    if (len > 0) flock_bridge_send_data_to(app, source, app->tx_buffer, len);
    furi_mutex_release(app->mutex);
}

static const char* terminal_detail(
    const ProbeOperation* op, const char* supplied, char buffer[FLOCK_PROBE_RESULT_DETAIL_MAX + 1]) {
    if (!op->observations_dropped) return supplied;
    if (!supplied || supplied[0] == '\0') return "observations dropped";
    size_t supplied_len = 0;
    while (supplied_len < 40 && supplied[supplied_len] != '\0') supplied_len++;
    memcpy(buffer, supplied, supplied_len);
    memcpy(buffer + supplied_len, "; observations dropped", 23);
    buffer[supplied_len + 22] = '\0';
    return buffer;
}

static void operation_set_arm_requirement(ProbeOperation* op) {
    op->arm_required = true;
    // Passive BLE restoration stops SCAN_REQ and is deliberately legal after arm expiry.
    if (op->inner_type == FlockMsgTypeBleActiveScan && op->frame_len >= FLOCK_HEADER_SIZE + 1 &&
        op->frame[FLOCK_HEADER_SIZE] == 0) {
        op->arm_required = false;
    }
}

static ProbeOperation* operation_slot(ProbeRuntime* runtime) {
    for (size_t i = 0; i < 2; i++) {
        if (!runtime->operations[i].used) return &runtime->operations[i];
    }
    return NULL;
}

static ProbeOperation* queued_or_executing(ProbeRuntime* runtime, uint32_t op_id, FlockConnectionMode source) {
    if (runtime->executing && runtime->executing->op_id == op_id && runtime->executing->source == source) {
        return runtime->executing;
    }
    if (runtime->queued && runtime->queued->op_id == op_id && runtime->queued->source == source) {
        return runtime->queued;
    }
    return NULL;
}

static bool enqueue_operation(ProbeRuntime* runtime, ProbeOperation* op) {
    op->accepted_tick = furi_get_tick();
    op->deadline_tick = op->accepted_tick + furi_ms_to_ticks(FLOCK_PROBE_EXECUTION_MS);
    if (!runtime->executing) {
        runtime->executing = op;
    } else if (!runtime->queued) {
        runtime->queued = op;
    } else {
        return false;
    }
    return true;
}

static void receive_legacy(
    ProbeRuntime* runtime, const FlockMessageHeader* header, const uint8_t* frame,
    size_t frame_len, FlockConnectionMode source) {
    ProbeOperation* op = NULL;
    furi_mutex_acquire(runtime->mutex, FuriWaitForever);
    if (runtime->executing && runtime->queued) {
        furi_mutex_release(runtime->mutex);
        send_result_to(runtime->app, source, 0, 0, header->type, FlockProbeResultRefused,
            FLOCK_ERR_BUSY, "Probe refused: worker busy");
        return;
    }
    op = operation_slot(runtime);
    if (!op) {
        furi_mutex_release(runtime->mutex);
        return;
    }
    op->used = true;
    op->frame = malloc(frame_len);
    if (!op->frame) {
        op->used = false;
        furi_mutex_release(runtime->mutex);
        send_result_to(runtime->app, source, 0, 0, header->type, FlockProbeResultRefused,
            FLOCK_ERR_HARDWARE_FAIL, "Probe allocation failed");
        return;
    }
    memcpy(op->frame, frame, frame_len);
    op->frame_len = frame_len;
    op->inner_type = header->type;
    op->source = source;
    operation_set_arm_requirement(op);
    enqueue_operation(runtime, op);
    furi_mutex_release(runtime->mutex);
}

static void assembly_refuse(
    ProbeRuntime* runtime, FlockProbeResult result, uint8_t error, const char* detail) {
    ProbeAssembly failed = runtime->assembly;
    runtime->assembly.used = false;
    send_result_to(runtime->app, failed.source, failed.op_id, failed.schema,
        failed.inner_type, result, error, detail);
    free(failed.frame);
    memset(&runtime->assembly, 0, sizeof(runtime->assembly));
}

static void complete_assembly(ProbeRuntime* runtime) {
    ProbeAssembly* assembly = &runtime->assembly;
    ProbeOperation* op = operation_slot(runtime);
    if (!op) {
        assembly_refuse(runtime, FlockProbeResultRefused, FLOCK_ERR_BUSY, "worker busy");
        return;
    }
    bool queued = runtime->executing && runtime->queued;
    if (queued) {
        assembly_refuse(runtime, FlockProbeResultRefused, FLOCK_ERR_BUSY, "worker busy");
        return;
    }
    op->used = true;
    op->frame = assembly->frame;
    op->frame_len = FLOCK_HEADER_SIZE + assembly->total_len;
    op->op_id = assembly->op_id;
    op->schema = assembly->schema;
    op->inner_type = assembly->inner_type;
    op->source = assembly->source;
    operation_set_arm_requirement(op);
    enqueue_operation(runtime, op);
    assembly->frame = NULL;
    assembly->used = false;
    memset(assembly, 0, sizeof(*assembly));
    FuriMutex* mutex = runtime->mutex;
    furi_mutex_release(mutex);
    send_result_to(runtime->app, op->source, op->op_id, op->schema, op->inner_type,
        FlockProbeResultAccepted, FLOCK_ERR_NONE, "accepted");
    furi_mutex_acquire(mutex, FuriWaitForever);
    op->accepted_sent = true;
    furi_mutex_release(mutex);
}

static void receive_request(
    ProbeRuntime* runtime, const FlockMessageHeader* header, const uint8_t* frame,
    size_t frame_len, FlockConnectionMode source) {
    // RX can arrive while the worker is inside a long handler; do not leave an
    // expired assembly open until that handler returns.
    furi_mutex_acquire(runtime->mutex, FuriWaitForever);
    check_assembly_timeout(runtime);
    furi_mutex_release(runtime->mutex);
    FlockProbeRequest request;
    if (!flock_protocol_parse_probe_request(frame, frame_len, &request)) {
        // Enough identity for an immediate correlated refusal; malformed schema/type
        // mismatches still do not settle an app operation.
        if (header && header->payload_length >= 10) {
            const uint8_t* p = frame + FLOCK_HEADER_SIZE;
            request.op_id = (uint32_t)p[0] | ((uint32_t)p[1] << 8) |
                ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
            request.schema = p[4];
            request.inner_type = p[5];
            if (request.op_id != 0) {
                furi_mutex_acquire(runtime->mutex, FuriWaitForever);
                bool cleared = false;
                if (runtime->assembly.used && runtime->assembly.op_id == request.op_id &&
                    runtime->assembly.source == source) {
                    assembly_refuse(runtime, FlockProbeResultRefused, FLOCK_ERR_INVALID_MSG,
                        "invalid probe request");
                    cleared = true;
                }
                furi_mutex_release(runtime->mutex);
                if (!cleared) {
                    send_result_to(runtime->app, source, request.op_id, request.schema,
                        request.inner_type, FlockProbeResultRefused, FLOCK_ERR_INVALID_MSG,
                        "invalid probe request");
                }
            }
        }
        return;
    }
    furi_mutex_acquire(runtime->mutex, FuriWaitForever);
    if (queued_or_executing(runtime, request.op_id, source)) {
        send_result_to(runtime->app, source, request.op_id, request.schema, request.inner_type,
            FlockProbeResultRefused, FLOCK_ERR_BUSY, "operation ID active");
        furi_mutex_release(runtime->mutex);
        return;
    }
    if (runtime->assembly.used) {
        // Even a duplicate op gets BUSY; preserve the original assembly so its own
        // first correlated terminal is not followed by a newly accepted duplicate run.
        send_result_to(runtime->app, source, request.op_id, request.schema, request.inner_type,
            FlockProbeResultRefused, FLOCK_ERR_BUSY,
            runtime->assembly.op_id == request.op_id ? "duplicate request" : "assembly busy");
        furi_mutex_release(runtime->mutex);
        return;
    }
    if (!runtime->assembly.used) {
        ProbeAssembly* assembly = &runtime->assembly;
        assembly->frame = malloc(FLOCK_HEADER_SIZE + request.total_param_len);
        if (!assembly->frame) {
            furi_mutex_release(runtime->mutex);
            send_result_to(runtime->app, source, request.op_id, request.schema, request.inner_type,
                FlockProbeResultRefused, FLOCK_ERR_HARDWARE_FAIL, "assembly allocation failed");
            return;
        }
        assembly->used = true;
        assembly->total_len = request.total_param_len;
        assembly->copied_len = header->payload_length - 10;
        assembly->chunk_count = request.chunk_count;
        assembly->next_chunk = 1;
        assembly->op_id = request.op_id;
        assembly->schema = request.schema;
        assembly->inner_type = request.inner_type;
        assembly->source = source;
        assembly->first_tick = furi_get_tick();
        assembly->last_tick = assembly->first_tick;
        assembly->frame[0] = FLOCK_PROTOCOL_VERSION;
        assembly->frame[1] = request.inner_type;
        assembly->frame[2] = request.total_param_len & 0xff;
        assembly->frame[3] = request.total_param_len >> 8;
        memcpy(assembly->frame + FLOCK_HEADER_SIZE,
            frame + FLOCK_HEADER_SIZE + 10, assembly->copied_len);
        if (assembly->chunk_count == 1) {
            furi_check(assembly->copied_len == assembly->total_len);
            complete_assembly(runtime);
            return;
        }
    }
    furi_mutex_release(runtime->mutex);
}

static void receive_chunk(
    ProbeRuntime* runtime, const uint8_t* frame, size_t frame_len, FlockConnectionMode source) {
    furi_mutex_acquire(runtime->mutex, FuriWaitForever);
    check_assembly_timeout(runtime);
    furi_mutex_release(runtime->mutex);
    FlockProbeChunk chunk;
    if (!flock_protocol_parse_probe_chunk(frame, frame_len, &chunk)) {
        furi_mutex_acquire(runtime->mutex, FuriWaitForever);
        if (runtime->assembly.used && runtime->assembly.source == source) {
            assembly_refuse(runtime, FlockProbeResultRefused, FLOCK_ERR_INVALID_MSG,
                "invalid probe chunk");
        }
        furi_mutex_release(runtime->mutex);
        return;
    }
    furi_mutex_acquire(runtime->mutex, FuriWaitForever);
    ProbeAssembly* assembly = &runtime->assembly;
    if (!assembly->used) {
        furi_mutex_release(runtime->mutex);
        return;
    }
    if (assembly->op_id != chunk.op_id) {
        furi_mutex_release(runtime->mutex);
        return; // unknown/old op is late and cannot settle the current op
    }
    if (assembly->source != source) {
        assembly_refuse(runtime, FlockProbeResultRefused, FLOCK_ERR_INVALID_MSG,
            "chunk from wrong transport");
        furi_mutex_release(runtime->mutex);
        return;
    }
    const FlockMessageHeader* header = (const FlockMessageHeader*)frame;
    const uint16_t fragment_len = header->payload_length - 6;
    const uint32_t remaining = assembly->total_len - assembly->copied_len;
    bool valid = chunk.chunk_index == assembly->next_chunk &&
        chunk.chunk_index < assembly->chunk_count && fragment_len > 0 && fragment_len <= remaining;
    if (valid) {
        if (chunk.chunk_index + 1 == assembly->chunk_count) {
            valid = fragment_len == remaining;
        } else {
            valid = fragment_len < remaining;
        }
    }
    if (!valid) {
        assembly_refuse(runtime, FlockProbeResultRefused, FLOCK_ERR_INVALID_MSG, "invalid chunk sequence/length");
        furi_mutex_release(runtime->mutex);
        return;
    }
    memcpy(assembly->frame + FLOCK_HEADER_SIZE + assembly->copied_len,
        frame + FLOCK_HEADER_SIZE + 6, fragment_len);
    assembly->copied_len += fragment_len;
    assembly->next_chunk++;
    assembly->last_tick = furi_get_tick();
    if (assembly->next_chunk == assembly->chunk_count && assembly->copied_len == assembly->total_len) {
        complete_assembly(runtime);
        return;
    }
    furi_mutex_release(runtime->mutex);
}

static void receive_cancel(ProbeRuntime* runtime, const uint8_t* frame, size_t frame_len, FlockConnectionMode source) {
    uint32_t op_id;
    if (!flock_protocol_parse_probe_cancel(frame, frame_len, &op_id)) return;
    furi_mutex_acquire(runtime->mutex, FuriWaitForever);
    ProbeAssembly* assembly = &runtime->assembly;
    if (assembly->used && assembly->op_id == op_id && assembly->source == source) {
        assembly_refuse(runtime, FlockProbeResultCancelled, FLOCK_ERR_NONE, NULL);
        furi_mutex_release(runtime->mutex);
        return;
    }
    ProbeOperation* op = queued_or_executing(runtime, op_id, source);
    uint8_t schema = FLOCK_PROBE_SCHEMA_VERSION;
    uint8_t inner_type = FlockMsgTypeLfProbeTx;
    bool found = op != NULL;
    bool reply_now = true;
    if (op) {
        schema = op->schema;
        inner_type = op->inner_type;
        if (op == runtime->executing) {
            // The executing handler/run_operation path owns the sole terminal so it
            // follows ACCEPTED and is sent only after its ordinary cleanup finishes.
            op->cancel_requested = true;
            reply_now = false;
        } else {
            runtime->queued = NULL;
            operation_clear(op);
        }
    } else {
        for (size_t i = 0; i < RECENT_TERMINAL_IDS; i++) {
            if (runtime->recent_ids[i] == op_id) {
                schema = runtime->recent_schema[i];
                inner_type = runtime->recent_inner[i];
                found = true;
                break;
            }
        }
    }
    furi_mutex_release(runtime->mutex);
    if (reply_now) {
        send_result_to(runtime->app, source, op_id, schema, inner_type,
            FlockProbeResultCancelled, FLOCK_ERR_NONE, found ? NULL : "not running");
    }
}

void probe_runtime_receive(
    ProbeRuntime* runtime, const FlockMessageHeader* header, const uint8_t* frame,
    size_t frame_len, FlockConnectionMode source) {
    if (!runtime || !header || !frame || runtime->should_stop) return;
    switch (header->type) {
    case FlockMsgTypeProbeRequest:
        receive_request(runtime, header, frame, frame_len, source);
        break;
    case FlockMsgTypeProbeChunk:
        receive_chunk(runtime, frame, frame_len, source);
        break;
    case FlockMsgTypeProbeCancel:
        receive_cancel(runtime, frame, frame_len, source);
        break;
    default:
        receive_legacy(runtime, header, frame, frame_len, source);
        break;
    }
}

void probe_runtime_send_ok(FlockBridgeApp* app) {
    ProbeRuntime* runtime = app->probe_runtime;
    if (!runtime) return;
    furi_mutex_acquire(runtime->mutex, FuriWaitForever);
    ProbeOperation* op = runtime->executing;
    if (op && !op->terminal_sent) {
        op->terminal_sent = true;
        remember_terminal(runtime, op->op_id, op->schema, op->inner_type);
        // The arm counts only for a handler that asked for it: a command that
        // is allowed disarmed (BLE back to passive) completes normally.
        uint8_t error_code = FLOCK_ERR_NONE;
        FlockProbeResult result = flock_probe_terminal_result(
            op->cancel_requested, op->arm_required, flock_bridge_probes_armed(app),
            (int32_t)(op->deadline_tick - furi_get_tick()) <= 0, runtime->should_stop, &error_code);
        char detail_buffer[FLOCK_PROBE_RESULT_DETAIL_MAX + 1];
        const char* detail = terminal_detail(op, NULL, detail_buffer);
        furi_mutex_release(runtime->mutex);
        send_result_to(app, op->source, op->op_id, op->schema, op->inner_type,
            result, error_code, detail);
    } else {
        furi_mutex_release(runtime->mutex);
    }
}

void probe_runtime_send_error(FlockBridgeApp* app, uint8_t error_code, const char* detail) {
    ProbeRuntime* runtime = app->probe_runtime;
    if (!runtime) return;
    furi_mutex_acquire(runtime->mutex, FuriWaitForever);
    ProbeOperation* op = runtime->executing;
    if (op && !op->terminal_sent) {
        op->terminal_sent = true;
        remember_terminal(runtime, op->op_id, op->schema, op->inner_type);
        FlockProbeResult result = error_code == FLOCK_ERR_TIMEOUT ? FlockProbeResultTimeout : FlockProbeResultRefused;
        if (runtime->should_stop) {
            result = FlockProbeResultInterrupted;
            error_code = FLOCK_ERR_NONE;
        }
        char detail_buffer[FLOCK_PROBE_RESULT_DETAIL_MAX + 1];
        const char* bounded_detail = terminal_detail(op, detail, detail_buffer);
        furi_mutex_release(runtime->mutex);
        send_result_to(app, op->source, op->op_id, op->schema, op->inner_type,
            result, error_code, bounded_detail);
    } else {
        furi_mutex_release(runtime->mutex);
    }
}

bool probe_runtime_cancel_requested(FlockBridgeApp* app) {
    return probe_runtime_stop_reason(app) != FlockProbeStopRunning;
}

FlockProbeStopReason probe_runtime_stop_reason(FlockBridgeApp* app) {
    ProbeRuntime* runtime = app->probe_runtime;
    if (!runtime) return FlockProbeStopRunning;
    furi_mutex_acquire(runtime->mutex, FuriWaitForever);
    ProbeOperation* op = runtime->executing;
    FlockProbeStopReason reason = FlockProbeStopRunning;
    if (runtime->should_stop) {
        reason = FlockProbeStopInterrupted;
    } else if (!op || op->cancel_requested) {
        reason = FlockProbeStopCancelled;
    } else if (op->arm_required && !flock_bridge_probes_armed(app)) {
        reason = FlockProbeStopDisarmed;
    } else if ((int32_t)(op->deadline_tick - furi_get_tick()) <= 0) {
        reason = FlockProbeStopDeadline;
    }
    furi_mutex_release(runtime->mutex);
    return reason;
}

uint8_t probe_runtime_current_schema(FlockBridgeApp* app) {
    if (!app || !app->probe_runtime) return 0;
    ProbeRuntime* runtime = app->probe_runtime;
    furi_mutex_acquire(runtime->mutex, FuriWaitForever);
    uint8_t schema = runtime->executing ? runtime->executing->schema : 0;
    furi_mutex_release(runtime->mutex);
    return schema;
}

bool probe_runtime_emit_observation(
    FlockBridgeApp* app, FlockProbeObservationType type, uint8_t flags,
    const uint8_t* data, uint16_t data_len) {
    if (!app || !app->probe_runtime || (data_len > 0 && !data)) return false;
    ProbeRuntime* runtime = app->probe_runtime;
    furi_mutex_acquire(runtime->mutex, FuriWaitForever);
    ProbeOperation* op = runtime->executing;
    if (!op || op->op_id == 0 || op->terminal_sent ||
        !flock_protocol_probe_observation_fits(op->observation_count, op->observation_bytes, data_len)) {
        if (op && op->op_id != 0 && !op->terminal_sent) op->observations_dropped = true;
        furi_mutex_release(runtime->mutex);
        return false;
    }

    furi_mutex_acquire(app->mutex, FuriWaitForever);
    uint32_t uptime_ms = (uint32_t)(
        (uint64_t)furi_get_tick() * 1000ULL / furi_kernel_get_tick_frequency());
    size_t len = flock_protocol_create_probe_observation(
        op->op_id, op->schema, op->inner_type, type, flags, uptime_ms,
        data, data_len, app->tx_buffer, sizeof(app->tx_buffer));
    if (len == 0) {
        op->observations_dropped = true;
    } else {
        op->observation_count++;
        op->observation_bytes += data_len;
        flock_bridge_send_data_to(app, op->source, app->tx_buffer, len);
    }
    furi_mutex_release(app->mutex);
    furi_mutex_release(runtime->mutex);
    return len > 0;
}

void probe_runtime_note_arm_required(FlockBridgeApp* app) {
    ProbeRuntime* runtime = app->probe_runtime;
    if (!runtime) return;
    furi_mutex_acquire(runtime->mutex, FuriWaitForever);
    if (runtime->executing) runtime->executing->arm_required = true;
    furi_mutex_release(runtime->mutex);
}

static void check_assembly_timeout(ProbeRuntime* runtime) {
    if (!runtime->assembly.used) return;
    uint32_t now = furi_get_tick();
    bool expired = (uint32_t)(now - runtime->assembly.last_tick) >
                       furi_ms_to_ticks(FLOCK_PROBE_ASSEMBLY_INTER_CHUNK_MS) ||
                   (uint32_t)(now - runtime->assembly.first_tick) >
                       furi_ms_to_ticks(FLOCK_PROBE_ASSEMBLY_TOTAL_MS);
    if (expired) assembly_refuse(runtime, FlockProbeResultTimeout, FLOCK_ERR_TIMEOUT, "assembly timeout");
}

static void run_operation(ProbeRuntime* runtime, ProbeOperation* op) {
    bool already_expired = (int32_t)(op->deadline_tick - furi_get_tick()) <= 0;
    if (!already_expired) {
        if (op->schema == 2 && op->inner_type != FlockMsgTypeLfProbeTx) {
            probe_runtime_send_error(runtime->app, FLOCK_ERR_INVALID_PARAM,
                "Schema 2 only allocated for LF");
        } else {
            flock_bridge_execute_probe(runtime->app, op->inner_type, op->frame, op->frame_len);
        }
    }
    furi_mutex_acquire(runtime->mutex, FuriWaitForever);
    if (!op->terminal_sent) {
        uint8_t error = FLOCK_ERR_NONE;
        FlockProbeResult result = flock_probe_terminal_result(
            op->cancel_requested, op->arm_required, flock_bridge_probes_armed(runtime->app),
            (int32_t)(op->deadline_tick - furi_get_tick()) <= 0, runtime->should_stop, &error);
        op->terminal_sent = true;
        remember_terminal(runtime, op->op_id, op->schema, op->inner_type);
        char detail_buffer[FLOCK_PROBE_RESULT_DETAIL_MAX + 1];
        const char* detail = terminal_detail(op, NULL, detail_buffer);
        furi_mutex_release(runtime->mutex);
        send_result_to(runtime->app, op->source, op->op_id, op->schema, op->inner_type,
            result, error, detail);
    } else {
        furi_mutex_release(runtime->mutex);
    }
    operation_clear(op);
}

static int32_t probe_runtime_worker(void* context) {
    ProbeRuntime* runtime = context;
    while (!runtime->should_stop) {
        furi_mutex_acquire(runtime->mutex, FuriWaitForever);
        check_assembly_timeout(runtime);
        ProbeOperation* op = runtime->executing;
        furi_mutex_release(runtime->mutex);
        if (op) {
            if (op->op_id != 0 && !op->accepted_sent) {
                furi_delay_ms(1);
                continue;
            }
            run_operation(runtime, op);
            furi_mutex_acquire(runtime->mutex, FuriWaitForever);
            runtime->executing = runtime->queued;
            runtime->queued = NULL;
            furi_mutex_release(runtime->mutex);
        } else {
            furi_delay_ms(WORKER_POLL_MS);
        }
    }
    return 0;
}

ProbeRuntime* probe_runtime_alloc(FlockBridgeApp* app) {
    if (!app) return NULL;
    ProbeRuntime* runtime = malloc(sizeof(ProbeRuntime));
    if (!runtime) return NULL;
    memset(runtime, 0, sizeof(ProbeRuntime));
    runtime->app = app;
    runtime->mutex = furi_mutex_alloc(FuriMutexTypeNormal);
    runtime->worker = furi_thread_alloc_ex("ProbeWorker", 6144, probe_runtime_worker, runtime);
    if (!runtime->mutex || !runtime->worker) {
        if (runtime->worker) furi_thread_free(runtime->worker);
        if (runtime->mutex) furi_mutex_free(runtime->mutex);
        free(runtime);
        return NULL;
    }
    furi_thread_start(runtime->worker);
    return runtime;
}

void probe_runtime_free(ProbeRuntime* runtime) {
    if (!runtime) return;
    furi_mutex_acquire(runtime->mutex, FuriWaitForever);
    runtime->should_stop = true;
    if (runtime->executing) runtime->executing->cancel_requested = true;
    furi_mutex_release(runtime->mutex);
    furi_thread_join(runtime->worker);
    furi_thread_free(runtime->worker);
    assembly_clear(&runtime->assembly);
    if (runtime->executing && runtime->executing->used && !runtime->executing->terminal_sent) {
        ProbeOperation interrupted = *runtime->executing;
        send_result_to(runtime->app, interrupted.source, interrupted.op_id, interrupted.schema,
            interrupted.inner_type, FlockProbeResultInterrupted, FLOCK_ERR_NONE, "FAP stopped");
    }
    if (runtime->queued) {
        ProbeOperation interrupted = *runtime->queued;
        send_result_to(runtime->app, interrupted.source, interrupted.op_id, interrupted.schema,
            interrupted.inner_type, FlockProbeResultInterrupted, FLOCK_ERR_NONE, "FAP stopped");
        operation_clear(runtime->queued);
    }
    operation_clear(&runtime->operations[0]);
    operation_clear(&runtime->operations[1]);
    furi_mutex_free(runtime->mutex);
    free(runtime);
    FURI_LOG_I(TAG, "probe runtime stopped");
}
