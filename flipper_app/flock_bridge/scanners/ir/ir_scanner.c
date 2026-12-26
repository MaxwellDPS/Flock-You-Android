#include "ir_scanner.h"
#include "ir_strobe_detect.h"
#include <infrared.h>
#include <furi_hal_infrared.h>
#include <string.h>
#include <stdlib.h>

#define TAG "IrScanner"

// ============================================================================
// Receive path
// ============================================================================
// The scanner reads the IR receiver itself instead of going through the SDK's
// InfraredWorker, because the Opticom strobe detector needs every mark / space
// as it happens and the worker only hands over finished signals (a strobe
// train never "finishes": its 70-100 ms gaps are shorter than the 150 ms
// end-of-signal timeout). One path feeds both consumers:
//
//   TIM2 capture ISR --(level, duration)--> stream buffer --> FlockIrRx thread
//        |-> infrared_decode()      remote-control protocols (as before)
//        |-> raw timing count       undecodable signals, reported as "RAW"
//        '-> ir_strobe_feed()       Opticom strobe rate, when enabled
//
// The decode / raw logic mirrors infrared_worker.c of the firmware (1.5.1):
// same decoder, same 150 ms timeout, same "at least 2 timings" rule, same
// 1024-timing cap for a raw signal. It needs about 1 KB for the stream where
// the worker allocates about 16 KB.
//
// Reviewed against infrared_worker.c and furi_hal_infrared.c (1.5.1) when the
// listeners were integrated; kept as the one receive path, for normal
// decoding too, rather than switching between the SDK worker and this at run
// time (a switch would need its own stop/start hand-over on the IR timer,
// which furi_check()s every misstep). What was compared:
//  - ISR side: the same two calls the worker makes per edge (stream send with
//    no wait, thread flag); nothing else runs in interrupt context.
//  - Queue full: the worker and this both raise OVERRUN, drain what is queued,
//    then drop the signal in progress. The queue here is 256 timings where
//    the worker's holds 1024; an overrun costs the signal being received, not
//    more. The log line for it is rate limited (the worker prints one '#').
//  - Silence: the HAL raises the timeout once, 150 ms after the last edge,
//    and only while the receiver output is idle. Spaces are measured by the
//    timer from the end of the previous mark (it is reset on that edge), so
//    they stay exact however long the silence was.
//  - Longer than 1024 timings without a 150 ms pause: the worker stops
//    decoding until the next timeout; this keeps decoding and only withholds
//    the RAW report.
//  - Start / stop: same order of HAL calls as the worker. Start and stop are
//    serialised by the scheduler's radio control lock (the IR strobe probe
//    parks the scanner through detection_scheduler_pause_ir()).
//
// Opticom and the receiver. The Flipper's IR receiver is a remote-control
// module (TSOP type): it has a band-pass filter around the 38 kHz carrier and
// an AGC that suppresses unmodulated light. An Opticom emitter is a xenon
// flash tube or LED flashing at 10 / 14 Hz without such a carrier. The module
// only answers the fast edge of a strong flash, if at all: range is far below
// that of a real preemption detector, flashes are dropped, and a train that
// is not reported proves nothing. Nothing here is tested against an emitter.

#define IR_RX_EVENT_RECEIVED 0x01
#define IR_RX_EVENT_TIMEOUT  0x02
#define IR_RX_EVENT_OVERRUN  0x04
#define IR_RX_EVENT_EXIT     0x08
#define IR_RX_EVENT_ALL \
    (IR_RX_EVENT_RECEIVED | IR_RX_EVENT_TIMEOUT | IR_RX_EVENT_OVERRUN | IR_RX_EVENT_EXIT)

// One timing in the stream: duration in microseconds, bit 31 = mark.
// (The receive timer's period is 0x7FFFFFFE us, so bit 31 is free.)
#define IR_RX_LEVEL_MARK 0x80000000UL
// ISR -> thread queue. The thread normally runs within a few ms; 256 timings
// are more than 100 ms of the densest remote-control protocol.
#define IR_RX_STREAM_TIMINGS 256
#define IR_RX_THREAD_STACK 2048
// A raw signal longer than this is not reported (InfraredWorker's MAX_TIMINGS_AMOUNT)
#define IR_RX_RAW_TIMINGS_MAX 1024

// An Opticom train is reported when recognised and then at most this often
#define IR_OPTICOM_REPORT_INTERVAL_MS 1000
#define IR_OPTICOM_PROTOCOL_NAME "OPTICOM"

// ============================================================================
// Brute Force / Replay Detection
// ============================================================================

#define MAX_COMMAND_HISTORY 32
#define BRUTE_FORCE_WINDOW_MS 1000  // 1 second window

typedef struct {
    uint32_t address;
    uint32_t command;
    IrProtocolId protocol;
    uint32_t timestamp;
    bool valid;
} CommandHistoryEntry;

// ============================================================================
// Scanner Structure
// ============================================================================

#define IR_RAW_REPORT_INTERVAL_MS 1000

struct IrScanner {
    IrScannerConfig config;
    IrScannerStats stats;

    // Receive path (allocated on first start)
    FuriThread* rx_thread;
    FuriThreadId rx_thread_id;
    FuriStreamBuffer* rx_stream;
    InfraredDecoderHandler* decoder;
    // Timings of the signal in progress that the decoder did not consume
    // (FlockIrRx thread only)
    uint32_t raw_timings;
    bool raw_overflow;

    // Opticom strobe detector (FlockIrRx thread only, except the enable flag)
    volatile bool opticom_enabled;
    bool opticom_was_enabled;
    IrStrobeDetector strobe;
    bool opticom_reported;
    uint32_t opticom_last_report;

    // State
    volatile bool running;

    // Command history for attack detection
    CommandHistoryEntry command_history[MAX_COMMAND_HISTORY];
    uint8_t history_head;
    uint32_t commands_this_second;
    uint32_t last_second_start;

    // Raw (undecodable) signals are reported at most once per
    // IR_RAW_REPORT_INTERVAL_MS: IR noise (sunlight, fluorescent lamps) would
    // otherwise produce an unbounded stream. A burst that trips the brute-force
    // rate check is always reported.
    uint32_t last_raw_report;
    bool raw_reported;

    // Sync
    FuriMutex* mutex;
};

// ============================================================================
// Protocol Names
// ============================================================================

static const char* PROTOCOL_NAMES[] = {
    [IrProtoUnknown] = "Unknown",
    [IrProtoNEC] = "NEC",
    [IrProtoNECext] = "NECext",
    [IrProtoSamsung32] = "Samsung32",
    [IrProtoRC5] = "RC5",
    [IrProtoRC5X] = "RC5X",
    [IrProtoRC6] = "RC6",
    [IrProtoSIRC] = "SIRC",
    [IrProtoSIRC15] = "SIRC15",
    [IrProtoSIRC20] = "SIRC20",
    [IrProtoKaseikyo] = "Kaseikyo",
    [IrProtoRCA] = "RCA",
};

const char* ir_scanner_get_protocol_name(IrProtocolId proto_id) {
    if (proto_id < sizeof(PROTOCOL_NAMES) / sizeof(PROTOCOL_NAMES[0])) {
        return PROTOCOL_NAMES[proto_id];
    }
    return "Unknown";
}

// ============================================================================
// Helper Functions
// ============================================================================

static IrProtocolId map_infrared_protocol(InfraredProtocol protocol) {
    switch (protocol) {
    case InfraredProtocolNEC: return IrProtoNEC;
    case InfraredProtocolNECext: return IrProtoNECext;
    case InfraredProtocolSamsung32: return IrProtoSamsung32;
    case InfraredProtocolRC5: return IrProtoRC5;
    case InfraredProtocolRC5X: return IrProtoRC5X;
    case InfraredProtocolRC6: return IrProtoRC6;
    case InfraredProtocolSIRC: return IrProtoSIRC;
    case InfraredProtocolSIRC15: return IrProtoSIRC15;
    case InfraredProtocolSIRC20: return IrProtoSIRC20;
    case InfraredProtocolKaseikyo: return IrProtoKaseikyo;
    case InfraredProtocolRCA: return IrProtoRCA;
    default: return IrProtoUnknown;
    }
}

static bool check_brute_force(IrScanner* scanner) {
    if (!scanner->config.detect_brute_force) return false;

    uint32_t now = furi_get_tick();

    // Reset counter every second
    if ((now - scanner->last_second_start) >= BRUTE_FORCE_WINDOW_MS) {
        scanner->last_second_start = now;
        scanner->commands_this_second = 0;
    }

    scanner->commands_this_second++;

    // Check if exceeds threshold
    if (scanner->commands_this_second >= scanner->config.brute_force_threshold) {
        scanner->stats.brute_force_detected++;
        return true;
    }

    return false;
}

static bool check_replay(IrScanner* scanner, uint32_t address, uint32_t command, IrProtocolId protocol) {
    if (!scanner->config.detect_replay) return false;

    uint32_t now = furi_get_tick();
    uint32_t window = scanner->config.replay_window_ms;
    uint8_t same_command_count = 0;

    // Count occurrences of this exact command in recent history
    for (int i = 0; i < MAX_COMMAND_HISTORY; i++) {
        CommandHistoryEntry* entry = &scanner->command_history[i];
        if (entry->valid &&
            entry->address == address &&
            entry->command == command &&
            entry->protocol == protocol &&
            (now - entry->timestamp) < window) {
            same_command_count++;
        }
    }

    // Add to history
    CommandHistoryEntry* entry = &scanner->command_history[scanner->history_head];
    entry->address = address;
    entry->command = command;
    entry->protocol = protocol;
    entry->timestamp = now;
    entry->valid = true;
    scanner->history_head = (scanner->history_head + 1) % MAX_COMMAND_HISTORY;

    // More than 5 identical commands in window = suspicious
    if (same_command_count >= 5) {
        scanner->stats.replay_detected++;
        return true;
    }

    return false;
}

// ============================================================================
// Reporting (FlockIrRx thread)
// ============================================================================

// Runs the user callback under scanner->mutex, like the rest of the scanner
// state; ir_scanner_stop() clears `running` under the same mutex.
static void ir_report(
    IrScanner* scanner,
    const FlockIrDetection* detection,
    IrSignalType signal_type) {
    if (scanner->config.callback) {
        scanner->config.callback(detection, signal_type, scanner->config.callback_context);
    }
}

static void ir_report_decoded(IrScanner* scanner, const InfraredMessage* message) {
    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    if (!scanner->running) {
        furi_mutex_release(scanner->mutex);
        return;
    }

    FlockIrDetection detection = {
        .timestamp = furi_get_tick() / 1000,
        .signal_strength = 0,  // IR doesn't have RSSI
    };
    IrSignalType signal_type = IrSignalNormal;

    detection.protocol_id = map_infrared_protocol(message->protocol);
    detection.address = message->address;
    detection.command = message->command;
    detection.repeat = message->repeat;

    // infrared_get_protocol_name() on an invalid protocol is a furi_check() crash
    const char* name = infrared_is_protocol_valid(message->protocol) ?
        infrared_get_protocol_name(message->protocol) : "Unknown";
    strncpy(detection.protocol_name, name, sizeof(detection.protocol_name) - 1);

    if (message->repeat) {
        signal_type = IrSignalRepeat;
    } else if (check_brute_force(scanner)) {
        signal_type = IrSignalBruteForce;
        FURI_LOG_W(TAG, "IR brute force detected!");
    } else if (check_replay(scanner, message->address, message->command, detection.protocol_id)) {
        signal_type = IrSignalReplay;
        FURI_LOG_W(TAG, "IR replay detected!");
    }

    scanner->stats.total_signals++;
    if (!message->repeat) {
        scanner->stats.unique_commands++;
    }

    ir_report(scanner, &detection, signal_type);

    FURI_LOG_D(TAG, "IR: %s addr=0x%08lX cmd=0x%08lX %s",
        detection.protocol_name,
        (unsigned long)detection.address,
        (unsigned long)detection.command,
        message->repeat ? "(repeat)" : "");

    furi_mutex_release(scanner->mutex);
}

// Raw signal: an IR emitter using a protocol the firmware cannot decode.
// Still a detection - reported as protocol "RAW".
static void ir_report_raw(IrScanner* scanner, uint32_t timings_cnt) {
    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    if (!scanner->running) {
        furi_mutex_release(scanner->mutex);
        return;
    }

    FlockIrDetection detection = {
        .timestamp = furi_get_tick() / 1000,
        .signal_strength = 0,
        .protocol_id = IrProtoUnknown,
        .address = 0,
        // No address/command exists for a raw signal; the command field
        // carries the number of captured timings (mark/space durations).
        .command = timings_cnt,
        .repeat = 0,
    };
    strncpy(detection.protocol_name, "RAW", sizeof(detection.protocol_name) - 1);

    // Raw signals have no code to compare, so only the rate check applies
    IrSignalType signal_type = IrSignalNormal;
    if (check_brute_force(scanner)) {
        signal_type = IrSignalBruteForce;
        FURI_LOG_W(TAG, "IR brute force detected (raw signals)!");
    }

    scanner->stats.total_signals++;
    scanner->stats.unique_commands++;

    bool report = true;
    if (signal_type == IrSignalNormal) {
        uint32_t now_tick = furi_get_tick();
        if (scanner->raw_reported &&
            (now_tick - scanner->last_raw_report) < furi_ms_to_ticks(IR_RAW_REPORT_INTERVAL_MS)) {
            report = false;
        } else {
            scanner->raw_reported = true;
            scanner->last_raw_report = now_tick;
        }
    }

    if (report) {
        ir_report(scanner, &detection, signal_type);
    }

    FURI_LOG_D(TAG, "IR: RAW, %lu timings", (unsigned long)timings_cnt);

    furi_mutex_release(scanner->mutex);
}

// Opticom strobe train: reported through the normal IR path with
//   protocol_name = "OPTICOM", command = rate in Hz x 10, address = flashes
//   counted in this train (the phone reads these fields; see flock_protocol.h).
static void ir_report_opticom(IrScanner* scanner, const IrStrobeHit* hit) {
    uint32_t now_tick = furi_get_tick();
    if (scanner->opticom_reported &&
        (now_tick - scanner->opticom_last_report) <
            furi_ms_to_ticks(IR_OPTICOM_REPORT_INTERVAL_MS)) {
        return;
    }

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    if (!scanner->running) {
        furi_mutex_release(scanner->mutex);
        return;
    }

    scanner->opticom_reported = true;
    scanner->opticom_last_report = now_tick;

    FlockIrDetection detection = {
        .timestamp = furi_get_tick() / 1000,
        .signal_strength = 0,
        .protocol_id = IrProtoUnknown,
        .address = hit->pulse_count,
        .command = hit->rate_hz_x10,
        .repeat = 0,
    };
    strncpy(
        detection.protocol_name, IR_OPTICOM_PROTOCOL_NAME, sizeof(detection.protocol_name) - 1);

    scanner->stats.total_signals++;
    ir_report(scanner, &detection, IrSignalNormal);

    FURI_LOG_I(TAG, "Opticom strobe: %u.%u Hz, %u flashes",
        hit->rate_hz_x10 / 10, hit->rate_hz_x10 % 10, hit->pulse_count);

    furi_mutex_release(scanner->mutex);
}

// ============================================================================
// Receive ISR callbacks (TIM2 interrupt) and thread
// ============================================================================

static void ir_rx_capture_isr(void* context, bool level, uint32_t duration) {
    IrScanner* scanner = context;
    uint32_t timing = (duration & ~IR_RX_LEVEL_MARK) | (level ? IR_RX_LEVEL_MARK : 0);
    size_t sent = furi_stream_buffer_send(scanner->rx_stream, &timing, sizeof(timing), 0);
    furi_thread_flags_set(
        scanner->rx_thread_id,
        (sent == sizeof(timing)) ? IR_RX_EVENT_RECEIVED : IR_RX_EVENT_OVERRUN);
}

static void ir_rx_timeout_isr(void* context) {
    IrScanner* scanner = context;
    furi_thread_flags_set(scanner->rx_thread_id, IR_RX_EVENT_TIMEOUT);
}

// The detector starts from scratch whenever the listener is switched on
static bool ir_rx_opticom_active(IrScanner* scanner) {
    bool enabled = scanner->opticom_enabled;
    if (enabled && !scanner->opticom_was_enabled) {
        ir_strobe_reset(&scanner->strobe);
        scanner->opticom_reported = false;
    }
    scanner->opticom_was_enabled = enabled;
    return enabled;
}

static void ir_rx_process_timing(IrScanner* scanner, bool level, uint32_t duration) {
    if (ir_rx_opticom_active(scanner)) {
        IrStrobeHit hit;
        if (ir_strobe_feed(&scanner->strobe, level, duration, &hit)) {
            ir_report_opticom(scanner, &hit);
        }
    }

    const InfraredMessage* message = infrared_decode(scanner->decoder, level, duration);
    if (message) {
        scanner->raw_timings = 0;
        ir_report_decoded(scanner, message);
        return;
    }

    // A signal starts with a mark: skip a leading space
    if (scanner->raw_timings == 0 && !level) return;

    if (scanner->raw_timings < IR_RX_RAW_TIMINGS_MAX) {
        scanner->raw_timings++;
    } else {
        // Longer than a raw signal may be (e.g. a strobe that never pauses
        // for 150 ms): keep decoding, but do not report it as RAW
        scanner->raw_overflow = true;
    }
}

// 150 ms of silence: the signal in progress is complete
static void ir_rx_process_timeout(IrScanner* scanner) {
    if (ir_rx_opticom_active(scanner)) {
        IrStrobeHit hit;
        if (ir_strobe_flush(&scanner->strobe, &hit)) {
            ir_report_opticom(scanner, &hit);
        }
    }

    if (scanner->raw_timings >= 2 && !scanner->raw_overflow) {
        const InfraredMessage* message = infrared_check_decoder_ready(scanner->decoder);
        if (message) {
            ir_report_decoded(scanner, message);
        } else {
            ir_report_raw(scanner, scanner->raw_timings);
        }
    }
    scanner->raw_timings = 0;
    scanner->raw_overflow = false;
}

static int32_t ir_rx_thread(void* context) {
    IrScanner* scanner = context;
    uint32_t last_overrun_log = furi_get_tick() - furi_ms_to_ticks(1000);
    uint32_t overruns = 0;

    while (true) {
        uint32_t events = furi_thread_flags_wait(IR_RX_EVENT_ALL, FuriFlagWaitAny, FuriWaitForever);
        if (events & FuriFlagError) continue;

        if (events & IR_RX_EVENT_RECEIVED) {
            uint32_t timing;
            while (furi_stream_buffer_receive(scanner->rx_stream, &timing, sizeof(timing), 0) ==
                   sizeof(timing)) {
                ir_rx_process_timing(
                    scanner, (timing & IR_RX_LEVEL_MARK) != 0, timing & ~IR_RX_LEVEL_MARK);
            }
        }
        if (events & IR_RX_EVENT_OVERRUN) {
            // Timings were lost (the queue was full; it has been drained
            // above): what was received no longer forms a signal.
            // Logged at most once a second: logging is slow, and a log line
            // per overrun would keep this thread behind the ISR for good
            // when the cause is a flood of edges (IR noise).
            uint32_t now_tick = furi_get_tick();
            overruns++;
            if ((now_tick - last_overrun_log) >= furi_ms_to_ticks(1000)) {
                FURI_LOG_W(TAG, "IR RX overrun (%lu since last report)", (unsigned long)overruns);
                last_overrun_log = now_tick;
                overruns = 0;
            }
            infrared_reset_decoder(scanner->decoder);
            ir_strobe_reset(&scanner->strobe);
            scanner->raw_timings = 0;
            scanner->raw_overflow = false;
        }
        if (events & IR_RX_EVENT_TIMEOUT) {
            ir_rx_process_timeout(scanner);
        }
        if (events & IR_RX_EVENT_EXIT) break;
    }

    return 0;
}

// ============================================================================
// Public API
// ============================================================================

// The app has one IR scanner (owned by the detection scheduler). The passive
// listener handler reaches it through this instead of through the scheduler.
static IrScanner* ir_scanner_instance = NULL;

IrScanner* ir_scanner_get_instance(void) {
    return ir_scanner_instance;
}

IrScanner* ir_scanner_alloc(void) {
    IrScanner* scanner = malloc(sizeof(IrScanner));
    if (!scanner) return NULL;

    memset(scanner, 0, sizeof(IrScanner));

    scanner->mutex = furi_mutex_alloc(FuriMutexTypeNormal);

    // Default config
    scanner->config.detect_brute_force = true;
    scanner->config.detect_replay = true;
    scanner->config.brute_force_threshold = 20;  // 20 codes/second
    scanner->config.replay_window_ms = 5000;     // 5 second window

    // The receive path is allocated lazily in ir_scanner_start() (saves
    // memory when IR is never started)

    ir_scanner_instance = scanner;

    FURI_LOG_I(TAG, "IR scanner allocated (receive path deferred)");
    return scanner;
}

void ir_scanner_free(IrScanner* scanner) {
    if (!scanner) return;

    ir_scanner_stop(scanner);

    if (ir_scanner_instance == scanner) ir_scanner_instance = NULL;

    if (scanner->rx_thread) {
        furi_thread_free(scanner->rx_thread);
    }
    if (scanner->rx_stream) {
        furi_stream_buffer_free(scanner->rx_stream);
    }
    if (scanner->decoder) {
        infrared_free_decoder(scanner->decoder);
    }
    if (scanner->mutex) {
        furi_mutex_free(scanner->mutex);
    }

    free(scanner);
    FURI_LOG_I(TAG, "IR scanner freed");
}

void ir_scanner_configure(IrScanner* scanner, const IrScannerConfig* config) {
    if (!scanner || !config) return;

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    memcpy(&scanner->config, config, sizeof(IrScannerConfig));
    furi_mutex_release(scanner->mutex);
}

bool ir_scanner_start(IrScanner* scanner) {
    if (!scanner || scanner->running) return false;

    // furi_hal_infrared_async_rx_start() furi_check()s that the IR hardware
    // is idle: do not start while something else (an IR transmission, another
    // receiver) holds it.
    if (furi_hal_infrared_is_busy()) {
        FURI_LOG_W(TAG, "IR hardware busy - scanner not started");
        return false;
    }

    FURI_LOG_I(TAG, "Starting IR scanner");

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);

    // Lazy allocation of the receive path
    if (!scanner->rx_stream) {
        scanner->rx_stream = furi_stream_buffer_alloc(
            IR_RX_STREAM_TIMINGS * sizeof(uint32_t), sizeof(uint32_t));
    }
    if (!scanner->decoder) {
        scanner->decoder = infrared_alloc_decoder();
    }
    if (!scanner->rx_thread) {
        scanner->rx_thread =
            furi_thread_alloc_ex("FlockIrRx", IR_RX_THREAD_STACK, ir_rx_thread, scanner);
    }
    if (!scanner->rx_stream || !scanner->decoder || !scanner->rx_thread) {
        FURI_LOG_E(TAG, "Failed to allocate IR receive path");
        furi_mutex_release(scanner->mutex);
        return false;
    }

    furi_stream_buffer_reset(scanner->rx_stream);
    infrared_reset_decoder(scanner->decoder);
    scanner->raw_timings = 0;
    scanner->raw_overflow = false;
    // Nothing was received while stopped: the strobe detector starts over
    ir_strobe_reset(&scanner->strobe);
    scanner->opticom_reported = false;
    scanner->opticom_was_enabled = false;

    scanner->running = true;
    scanner->last_second_start = furi_get_tick();

    furi_thread_start(scanner->rx_thread);
    scanner->rx_thread_id = furi_thread_get_id(scanner->rx_thread);

    // Same order as infrared_worker_rx_start(): callbacks, start, timeout
    furi_hal_infrared_async_rx_set_capture_isr_callback(ir_rx_capture_isr, scanner);
    furi_hal_infrared_async_rx_set_timeout_isr_callback(ir_rx_timeout_isr, scanner);
    furi_hal_infrared_async_rx_start();
    furi_hal_infrared_async_rx_set_timeout(INFRARED_RAW_RX_TIMING_DELAY_US);

    furi_mutex_release(scanner->mutex);

    FURI_LOG_I(TAG, "IR scanner started");
    return true;
}

void ir_scanner_stop(IrScanner* scanner) {
    if (!scanner || !scanner->running) return;

    FURI_LOG_I(TAG, "Stopping IR scanner");

    // Clear running under the mutex, but join the receive thread without
    // holding it: the thread's report functions take scanner->mutex - holding
    // it here would deadlock.
    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    scanner->running = false;
    furi_mutex_release(scanner->mutex);

    // Same order as infrared_worker_rx_stop(): the ISR is gone before the
    // thread it signals
    furi_hal_infrared_async_rx_set_timeout_isr_callback(NULL, NULL);
    furi_hal_infrared_async_rx_set_capture_isr_callback(NULL, NULL);
    furi_hal_infrared_async_rx_stop();

    furi_thread_flags_set(scanner->rx_thread_id, IR_RX_EVENT_EXIT);
    furi_thread_join(scanner->rx_thread);

    FURI_LOG_I(TAG, "IR scanner stopped");
}

bool ir_scanner_is_running(IrScanner* scanner) {
    if (!scanner) return false;
    return scanner->running;
}

void ir_scanner_set_opticom(IrScanner* scanner, bool enable) {
    if (!scanner) return;
    scanner->opticom_enabled = enable;
}

bool ir_scanner_get_opticom(IrScanner* scanner) {
    if (!scanner) return false;
    return scanner->opticom_enabled;
}

void ir_scanner_get_stats(IrScanner* scanner, IrScannerStats* stats) {
    if (!scanner || !stats) return;

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    memcpy(stats, &scanner->stats, sizeof(IrScannerStats));
    furi_mutex_release(scanner->mutex);
}
