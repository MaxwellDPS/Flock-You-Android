import ctypes
import os
from pathlib import Path
import struct
import subprocess
import sys
import time

import pytest


SUPPORT = r'''
#include "flock_bridge_app.h"
#include "handlers/probes/runtime/probe_runtime.h"
#include "handlers/handlers.h"
#include <pthread.h>
#include <time.h>

#define HOST_EVENTS 64
#define HOST_FRAME 512

struct FuriMutex { pthread_mutex_t value; };
struct FuriThread {
    pthread_t thread;
    int32_t (*callback)(void* context);
    void* context;
};

typedef struct {
    FlockConnectionMode source;
    uint16_t len;
    uint8_t frame[HOST_FRAME];
} HostEvent;

static HostEvent host_events[HOST_EVENTS];
static size_t host_event_count;
static pthread_mutex_t host_event_mutex = PTHREAD_MUTEX_INITIALIZER;
static volatile int host_handler_mode;
static volatile bool host_release;
static volatile uint32_t host_started;
static volatile int host_last_stop = -1;

static uint32_t monotonic_ms(void) {
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return (uint32_t)((uint64_t)now.tv_sec * 1000ULL + (uint64_t)now.tv_nsec / 1000000ULL);
}

uint32_t furi_get_tick(void) { return monotonic_ms(); }
uint32_t furi_kernel_get_tick_frequency(void) { return 1000; }
void furi_delay_ms(uint32_t duration) {
    struct timespec delay = { duration / 1000, (long)(duration % 1000) * 1000000L };
    while (nanosleep(&delay, &delay) != 0) {}
}
FuriMutex* furi_mutex_alloc(FuriMutexType type) {
    (void)type;
    FuriMutex* mutex = malloc(sizeof(*mutex));
    if (mutex) pthread_mutex_init(&mutex->value, NULL);
    return mutex;
}
void furi_mutex_free(FuriMutex* mutex) {
    if (!mutex) return;
    pthread_mutex_destroy(&mutex->value);
    free(mutex);
}
void furi_mutex_acquire(FuriMutex* mutex, uint32_t wait) {
    (void)wait;
    pthread_mutex_lock(&mutex->value);
}
void furi_mutex_release(FuriMutex* mutex) { pthread_mutex_unlock(&mutex->value); }
FuriThread* furi_thread_alloc_ex(
    const char* name, uint32_t stack, int32_t (*callback)(void*), void* context) {
    (void)name;
    (void)stack;
    FuriThread* thread = calloc(1, sizeof(*thread));
    if (thread) {
        thread->callback = callback;
        thread->context = context;
    }
    return thread;
}
void* host_thread_entry(void* context) {
    FuriThread* thread = context;
    return (void*)(intptr_t)thread->callback(thread->context);
}
void furi_thread_start(FuriThread* thread) {
    pthread_create(&thread->thread, NULL, host_thread_entry, thread);
}
void furi_thread_join(FuriThread* thread) { pthread_join(thread->thread, NULL); }
void furi_thread_free(FuriThread* thread) { free(thread); }

bool flock_bridge_probes_armed(FlockBridgeApp* app) {
    return app->probes_armed && (int32_t)(app->probes_armed_until - furi_get_tick()) > 0;
}

bool flock_bridge_send_data_to(
    FlockBridgeApp* app, FlockConnectionMode source, const uint8_t* data, size_t len) {
    (void)app;
    if (!data || len > HOST_FRAME) return false;
    pthread_mutex_lock(&host_event_mutex);
    if (host_event_count < HOST_EVENTS) {
        HostEvent* event = &host_events[host_event_count++];
        event->source = source;
        event->len = (uint16_t)len;
        memcpy(event->frame, data, len);
    }
    pthread_mutex_unlock(&host_event_mutex);
    return true;
}

void flock_bridge_execute_probe(
    FlockBridgeApp* app, uint8_t type, const uint8_t* buffer, size_t buffer_len) {
    (void)type;
    (void)buffer;
    (void)buffer_len;
    host_started++;
    if (host_handler_mode == 1) {
        for (uint32_t waited = 0; waited < 9500 && !host_release; waited += 5) {
            int reason = probe_runtime_stop_reason(app);
            host_last_stop = reason;
            if (reason != FlockProbeStopRunning) break;
            furi_delay_ms(5);
        }
    }
    if (host_handler_mode == 2) {
        uint8_t body[2] = {1, 2};
        probe_runtime_emit_observation(app, FlockProbeObservationRunLogText,
            FLOCK_PROBE_OBSERVATION_FLAG_OPERATION_TAGGED, body, sizeof(body));
    }
    if (host_handler_mode != 3) probe_runtime_send_ok(app);
}

static void host_reset_events(void) {
    pthread_mutex_lock(&host_event_mutex);
    memset(host_events, 0, sizeof(host_events));
    host_event_count = 0;
    pthread_mutex_unlock(&host_event_mutex);
    host_handler_mode = 0;
    host_release = false;
    host_started = 0;
    host_last_stop = -1;
}

FlockBridgeApp* host_app_create(void) {
    host_reset_events();
    FlockBridgeApp* app = calloc(1, sizeof(*app));
    app->mutex = furi_mutex_alloc(FuriMutexTypeNormal);
    app->probes_armed = true;
    app->probes_armed_until = furi_get_tick() + 60000;
    app->probe_runtime = probe_runtime_alloc(app);
    return app;
}

ProbeRuntime* host_runtime(FlockBridgeApp* app) { return app->probe_runtime; }

void host_app_destroy(FlockBridgeApp* app) {
    if (!app) return;
    probe_runtime_free(app->probe_runtime);
    furi_mutex_free(app->mutex);
    free(app);
}

size_t host_wait_events(size_t wanted, uint32_t timeout_ms) {
    uint32_t started = monotonic_ms();
    size_t count;
    do {
        pthread_mutex_lock(&host_event_mutex);
        count = host_event_count;
        pthread_mutex_unlock(&host_event_mutex);
        if (count >= wanted) break;
        furi_delay_ms(5);
    } while ((uint32_t)(monotonic_ms() - started) < timeout_ms);
    return count;
}

size_t host_read_event(size_t index, uint8_t* source, uint8_t* output, size_t capacity) {
    pthread_mutex_lock(&host_event_mutex);
    if (index >= host_event_count) {
        pthread_mutex_unlock(&host_event_mutex);
        return 0;
    }
    HostEvent* event = &host_events[index];
    size_t len = event->len < capacity ? event->len : capacity;
    *source = (uint8_t)event->source;
    memcpy(output, event->frame, len);
    pthread_mutex_unlock(&host_event_mutex);
    return len;
}

void host_set_mode(int mode) { host_handler_mode = mode; }
void host_release_handler(void) { host_release = true; }
uint32_t host_handler_started(void) { return host_started; }
int host_stop_reason(void) { return host_last_stop; }
void host_set_armed(FlockBridgeApp* app, bool armed) {
    app->probes_armed = armed;
    app->probes_armed_until = armed ? furi_get_tick() + 60000 : 0;
}
'''


class Header(ctypes.Structure):
    _pack_ = 1
    _fields_ = [('version', ctypes.c_uint8), ('type', ctypes.c_uint8),
                ('payload_length', ctypes.c_uint16)]


@pytest.fixture(scope='module')
def runtime_lib(tmp_path_factory):
    root = Path(__file__).parents[2]
    work = tmp_path_factory.mktemp('probe_runtime_c')
    include = work / 'include'
    include.mkdir()
    headers = {
        'furi.h': '''#pragma once
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
typedef struct FuriMutex FuriMutex;
typedef struct FuriThread FuriThread;
typedef struct FuriStreamBuffer FuriStreamBuffer;
typedef struct FuriSemaphore FuriSemaphore;
typedef struct FuriTimer FuriTimer;
typedef enum { FuriMutexTypeNormal } FuriMutexType;
#define FuriWaitForever UINT32_MAX
FuriMutex* furi_mutex_alloc(FuriMutexType type);
void furi_mutex_free(FuriMutex* mutex);
void furi_mutex_acquire(FuriMutex* mutex, uint32_t wait);
void furi_mutex_release(FuriMutex* mutex);
FuriThread* furi_thread_alloc_ex(const char*, uint32_t, int32_t (*)(void*), void*);
void furi_thread_start(FuriThread* thread);
void furi_thread_join(FuriThread* thread);
void furi_thread_free(FuriThread* thread);
uint32_t furi_get_tick(void);
uint32_t furi_kernel_get_tick_frequency(void);
void furi_delay_ms(uint32_t duration);
#define furi_ms_to_ticks(ms) (ms)
#define furi_check(value) do { if (!(value)) abort(); } while (0)
#define FURI_LOG_I(tag, ...) ((void)0)
#define FURI_LOG_W(tag, ...) ((void)0)
#define FURI_LOG_E(tag, ...) ((void)0)
''',
        'furi_hal.h': '#pragma once\n',
        'furi_hal_subghz.h': '#pragma once\ntypedef int FuriHalSubGhzAsyncTxStatus; typedef void (*FuriHalSubGhzAsyncTxCallback)(FuriHalSubGhzAsyncTxStatus, void*);\n',
        'furi_hal_serial.h': '#pragma once\ntypedef enum { FuriHalSerialIdUsart } FuriHalSerialId;\n',
        'furi_hal_usb.h': '#pragma once\ntypedef struct FuriHalUsbInterface FuriHalUsbInterface;\n',
        'furi_hal_usb_cdc.h': '#pragma once\n',
    }
    for name, text in headers.items():
        (include / name).write_text(text)
    gui = {
        'gui.h': 'typedef struct Gui Gui; typedef struct ViewDispatcher ViewDispatcher;\n',
        'view_dispatcher.h': '',
        'scene_manager.h': 'typedef struct SceneManager SceneManager; typedef uint32_t SceneManagerEvent; typedef struct SceneManagerHandlers SceneManagerHandlers;\n',
        'modules/widget.h': 'typedef struct Widget Widget;\n',
        'modules/submenu.h': 'typedef struct Submenu Submenu;\n',
        'modules/popup.h': 'typedef struct Popup Popup;\n',
    }
    for name, text in gui.items():
        target = include / 'gui' / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text('#pragma once\n' + text)
    notification = include / 'notification' / 'notification_messages.h'
    notification.parent.mkdir()
    notification.write_text('#pragma once\ntypedef struct NotificationApp NotificationApp;\n')
    support = work / 'runtime_support.c'
    support.write_text(SUPPORT)
    suffix = 'dylib' if sys.platform == 'darwin' else 'so'
    output = work / f'libruntime.{suffix}'
    subprocess.run([
        os.environ.get('CC', 'cc'), '-std=c11', '-shared', '-fPIC', '-pthread',
        '-Wall', '-Wextra', '-Werror', f'-I{include}', f'-I{work}', f'-I{root}',
        str(root / 'handlers' / 'probes' / 'runtime' / 'probe_runtime.c'),
        str(root / 'protocol' / 'proto_parse.c'),
        str(root / 'protocol' / 'proto_serialize.c'),
        str(root / 'protocol' / 'proto_probe_envelope.c'),
        str(root / 'protocol' / 'proto_parse_probes.c'),
        str(support), '-o', str(output),
    ], check=True)
    lib = ctypes.CDLL(str(output))
    lib.host_app_create.restype = ctypes.c_void_p
    lib.host_app_destroy.argtypes = [ctypes.c_void_p]
    lib.host_runtime.argtypes = [ctypes.c_void_p]
    lib.host_runtime.restype = ctypes.c_void_p
    lib.host_wait_events.argtypes = [ctypes.c_size_t, ctypes.c_uint32]
    lib.host_wait_events.restype = ctypes.c_size_t
    lib.host_read_event.argtypes = [
        ctypes.c_size_t, ctypes.POINTER(ctypes.c_uint8), ctypes.c_void_p, ctypes.c_size_t]
    lib.host_read_event.restype = ctypes.c_size_t
    lib.host_set_mode.argtypes = [ctypes.c_int]
    lib.host_handler_started.restype = ctypes.c_uint32
    lib.host_stop_reason.restype = ctypes.c_int
    lib.host_set_armed.argtypes = [ctypes.c_void_p, ctypes.c_bool]
    lib.probe_runtime_receive.argtypes = [
        ctypes.c_void_p, ctypes.POINTER(Header), ctypes.c_void_p, ctypes.c_size_t, ctypes.c_int]
    return lib


@pytest.fixture
def runtime(runtime_lib):
    app = runtime_lib.host_app_create()
    assert app
    yield runtime_lib, app
    runtime_lib.host_app_destroy(app)


def request(op_id, inner=0x0e, schema=1, params=b'\xe8\x03', chunks=1, total_len=None):
    prefix = struct.pack('<IBBHH', op_id, schema, inner, len(params) if total_len is None else total_len, chunks)
    return bytes((1, 0x23)) + struct.pack('<H', len(prefix) + len(params)) + prefix + params


def legacy(inner=0x0e, params=b'\xe8\x03'):
    return bytes((1, inner)) + struct.pack('<H', len(params)) + params


def cancel(op_id):
    return bytes((1, 0x25)) + struct.pack('<HI', 4, op_id)


def chunk(op_id, index, fragment):
    return bytes((1, 0x24)) + struct.pack('<HIH', 6 + len(fragment), op_id, index) + fragment


def receive(lib, app, frame, source=2):
    header = Header(frame[0], frame[1], struct.unpack_from('<H', frame, 2)[0])
    body = ctypes.create_string_buffer(frame, len(frame))
    lib.probe_runtime_receive(lib.host_runtime(app), ctypes.byref(header), body, len(frame), source)


def events(lib, expected, timeout_ms=2000):
    count = lib.host_wait_events(expected, timeout_ms)
    assert count >= expected, f'wanted {expected} events, got {count}'
    result = []
    for index in range(count):
        source = ctypes.c_uint8()
        output = ctypes.create_string_buffer(512)
        size = lib.host_read_event(index, ctypes.byref(source), output, len(output))
        result.append((source.value, output.raw[:size]))
    return result


def result_frame(event):
    source, frame = event
    assert source == 2
    assert frame[0] == 1 and frame[1] == 0x43
    assert len(frame) >= 17
    op_id, schema, inner, result = struct.unpack_from('<IBBB', frame, 4)
    return op_id, schema, inner, result, frame


def wait_started(lib, expected=1):
    deadline = time.monotonic() + 2
    while lib.host_handler_started() < expected and time.monotonic() < deadline:
        time.sleep(0.005)
    assert lib.host_handler_started() >= expected


def test_correlated_accepted_and_one_completed_no_probe_done(runtime):
    lib, app = runtime
    receive(lib, app, request(0x11223344))
    rows = events(lib, 2)
    assert result_frame(rows[0])[:4] == (0x11223344, 1, 0x0e, 0)
    assert result_frame(rows[1])[:4] == (0x11223344, 1, 0x0e, 1)
    time.sleep(0.03)
    assert len(events(lib, 2)) == 2
    assert all(frame[1] != 0x42 for _, frame in rows)


def test_legacy_done_is_legacy_only_and_unarmed_passive_completes(runtime):
    lib, app = runtime
    lib.host_set_armed(app, False)
    receive(lib, app, legacy(0x11, b'\x00'))
    rows = events(lib, 1)
    assert rows[0][1] == bytes((1, 0x42, 1, 0, 0x11))
    receive(lib, app, request(0x55667788, inner=0x11, params=b'\x00'))
    rows = events(lib, 3)
    assert result_frame(rows[2])[:4] == (0x55667788, 1, 0x11, 1)


def test_disarm_cancels_arm_gated_positive_reply(runtime):
    lib, app = runtime
    lib.host_set_armed(app, False)
    receive(lib, app, request(0x10203040))
    rows = events(lib, 2)
    assert result_frame(rows[1])[:4] == (0x10203040, 1, 0x0e, 3)
    assert len(rows) == 2


def test_queued_cancel_does_not_transmit_queued_operation(runtime):
    lib, app = runtime
    lib.host_set_mode(1)
    receive(lib, app, request(0x11111111))
    events(lib, 1)
    wait_started(lib)
    receive(lib, app, request(0x22222222))
    events(lib, 2)
    receive(lib, app, cancel(0x22222222))
    rows = events(lib, 3)
    assert result_frame(rows[2])[:4] == (0x22222222, 1, 0x0e, 3)
    assert lib.host_handler_started() == 1
    lib.host_release_handler()
    rows = events(lib, 4)
    assert result_frame(rows[3])[:4] == (0x11111111, 1, 0x0e, 1)


def test_running_cancel_stops_once_and_unknown_cancel_is_idempotent(runtime):
    lib, app = runtime
    lib.host_set_mode(1)
    receive(lib, app, request(0x33333333))
    events(lib, 1)
    wait_started(lib)
    receive(lib, app, cancel(0x33333333))
    rows = events(lib, 2)
    assert result_frame(rows[1])[:4] == (0x33333333, 1, 0x0e, 3)
    assert lib.host_stop_reason() != 0
    receive(lib, app, cancel(0x33333333))
    rows = events(lib, 3)
    assert result_frame(rows[2])[:4] == (0x33333333, 1, 0x0e, 3)
    assert lib.host_handler_started() == 1


def test_expired_assembly_refuses_before_chunk_without_execution(runtime):
    lib, app = runtime
    receive(lib, app, request(0x44444444, params=b'\xe8', chunks=2, total_len=2))
    time.sleep(2.05)
    receive(lib, app, chunk(0x44444444, 1, b'\x00'))
    rows = events(lib, 1)
    assert result_frame(rows[0])[:4] == (0x44444444, 1, 0x0e, 4)
    assert lib.host_handler_started() == 0


def test_observation_precedes_terminal(runtime):
    lib, app = runtime
    lib.host_set_mode(2)
    receive(lib, app, request(0x55555555))
    rows = events(lib, 3)
    assert rows[1][1][1] == 0x44
    assert result_frame(rows[2])[:4] == (0x55555555, 1, 0x0e, 1)


def test_teardown_interrupts_once_without_retransmitting(runtime_lib):
    lib = runtime_lib
    app = lib.host_app_create()
    lib.host_set_mode(1)
    receive(lib, app, request(0x66666666))
    events(lib, 1)
    wait_started(lib)
    lib.host_app_destroy(app)
    rows = events(lib, 2)
    assert result_frame(rows[1])[:4] == (0x66666666, 1, 0x0e, 5)
    assert len(rows) == 2
    assert lib.host_handler_started() == 1
