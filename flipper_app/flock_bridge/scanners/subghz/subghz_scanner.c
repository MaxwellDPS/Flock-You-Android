/**
 * Sub-GHz Scanner - Core Lifecycle
 * Handles: allocation, start/stop, frequency control, hardware device control.
 * Protocol decoding and signal analysis are in subghz_decoder.c
 */

#include "subghz_internal.h"
#include "protocols/flock_subghz_decoders.h"

// ============================================================================
// Worker Thread
// ============================================================================

static int32_t subghz_scanner_worker(void* context) {
    SubGhzScanner* scanner = context;

    FURI_LOG_I(TAG, "Sub-GHz worker started at %lu Hz", scanner->current_frequency);

    uint32_t last_rssi_check = 0;
    uint32_t last_activity_sample = 0;
    while (!scanner->should_stop) {
        // Decode pulses queued by the capture ISR. Decoding, logging and all
        // detection callbacks run here in thread context, never in the ISR.
        subghz_decoder_process_pulses(scanner, 10);

        // Check RSSI for jamming detection every ~50ms
        uint32_t now = furi_get_tick();
        if (now - last_rssi_check >= 50) {
            last_rssi_check = now;
            subghz_decoder_check_jamming(scanner);
        }

        // Activity profile: feed the RSSI to the detector. The reading and
        // the hand-over are one step under the mutex a retune takes (and
        // under which the sink is attached and detached), so a reading taken
        // on one frequency can never be counted in the window of the next:
        // the scheduler closes the window, retunes, then opens the next one.
        // (Lock order: scanner mutex, then the detector's own. The scheduler
        // never holds the detector's lock while it calls into the scanner.)
        if (scanner->activity &&
            (now - last_activity_sample) >= furi_ms_to_ticks(SUBGHZ_ACTIVITY_SAMPLE_MS)) {
            last_activity_sample = now;
            furi_mutex_acquire(scanner->mutex, FuriWaitForever);
            SubGhzActivity* activity = scanner->activity;
            if (activity) {
                // Time of the reading, not of the loop start: the mutex may
                // have been held for a retune in between
                subghz_activity_sample(
                    activity, subghz_scanner_get_rssi(scanner), furi_get_tick());
            }
            furi_mutex_release(scanner->mutex);
        }
    }

    FURI_LOG_I(TAG, "Sub-GHz worker stopped");
    return 0;
}

// ============================================================================
// Public API - Protocol Name (wrapper for decoder function)
// ============================================================================

const char* subghz_scanner_get_protocol_name(SubGhzProtocolId proto_id) {
    return subghz_decoder_get_protocol_name(proto_id);
}

// ============================================================================
// Public API - Allocation
// ============================================================================

// ============================================================================
// Preset Helper Functions
// ============================================================================

FuriHalSubGhzPreset subghz_get_furi_preset(SubGhzPresetType preset) {
    switch (preset) {
    case SubGhzPresetOok650:
        return FuriHalSubGhzPresetOok650Async;
    case SubGhzPresetOok270:
        return FuriHalSubGhzPresetOok270Async;
    case SubGhzPreset2FSKDev238:
        return FuriHalSubGhzPreset2FSKDev238Async;
    case SubGhzPreset2FSKDev476:
        return FuriHalSubGhzPreset2FSKDev476Async;
    default:
        return FuriHalSubGhzPresetOok650Async;
    }
}

// Load the scanner's preset into the (idle) radio: the profile's custom
// register table when there is one, else the stock preset.
static void subghz_scanner_load_preset(SubGhzScanner* scanner) {
    if (scanner->custom_preset_data) {
        // The SDK takes a non-const pointer but only reads the table
        subghz_devices_load_preset(
            scanner->device, FuriHalSubGhzPresetCustom, (uint8_t*)scanner->custom_preset_data);
    } else {
        subghz_devices_load_preset(
            scanner->device, subghz_get_furi_preset(scanner->current_preset), NULL);
    }
}

// Free the environment and the registry it used (in that order).
static void subghz_scanner_free_environment(SubGhzScanner* scanner) {
    if (scanner->environment) {
        subghz_environment_free(scanner->environment);
        scanner->environment = NULL;
    }
    if (scanner->registry) {
        flock_subghz_registry_release(scanner->registry);
        scanner->registry = NULL;
    }
    scanner->protocol_registry_loaded = false;
}

static const char* subghz_preset_name(SubGhzPresetType preset) {
    switch (preset) {
    case SubGhzPresetOok650:
        return "OOK 650kHz";
    case SubGhzPresetOok270:
        return "OOK 270kHz";
    case SubGhzPreset2FSKDev238:
        return "2-FSK 2.38kHz";
    case SubGhzPreset2FSKDev476:
        return "2-FSK 4.76kHz";
    default:
        return "Unknown";
    }
}

// ============================================================================
// Public API - Allocation
// ============================================================================

SubGhzScanner* subghz_scanner_alloc(void) {
    SubGhzScanner* scanner = malloc(sizeof(SubGhzScanner));
    if (!scanner) return NULL;

    memset(scanner, 0, sizeof(SubGhzScanner));

    scanner->mutex = furi_mutex_alloc(FuriMutexTypeNormal);
    if (!scanner->mutex) {
        free(scanner);
        return NULL;
    }

    // Default config
    scanner->config.rssi_threshold = -90;
    scanner->config.detect_replays = true;
    scanner->config.detect_jamming = true;
    scanner->config.min_signal_duration = 100;

    // Default preset settings
    scanner->current_preset = SubGhzPresetOok650;
    scanner->multi_preset_mode = true;  // Enable multi-preset by default
    scanner->decoder_filter = SubGhzProtocolFlag_Decodable;

    // Initialize status flags
    scanner->protocol_registry_loaded = false;
    scanner->settings_loaded = false;

    // Get internal CC1101 device
    subghz_devices_init();
    scanner->device = subghz_devices_get_by_name(SUBGHZ_DEVICE_CC1101_INT_NAME);
    if (!scanner->device) {
        FURI_LOG_E(TAG, "CRITICAL: Failed to get CC1101 device - hardware not available");
        furi_mutex_free(scanner->mutex);
        free(scanner);
        return NULL;
    }
    FURI_LOG_I(TAG, "CC1101 device handle acquired: %p", (void*)scanner->device);
    scanner->device_begun = false;           // Will be set true when we attempt device access
    scanner->device_begin_succeeded = false;  // Will be set true only if begin() succeeds

    // Defer heavy allocations (environment, receiver) to start() to reduce peak memory
    scanner->environment = NULL;
    scanner->receiver = NULL;
    scanner->setting = NULL;
    scanner->settings_loaded = false;
    scanner->protocol_registry_loaded = false;

    FURI_LOG_I(TAG, "Sub-GHz scanner allocated (deferred init for memory savings)");

    return scanner;
}

// ============================================================================
// Public API - Deallocation
// ============================================================================

void subghz_scanner_free(SubGhzScanner* scanner) {
    if (!scanner) return;

    subghz_scanner_stop(scanner);

    if (scanner->receiver) {
        subghz_receiver_free(scanner->receiver);
    }
    if (scanner->setting) {
        subghz_setting_free(scanner->setting);
    }
    subghz_scanner_free_environment(scanner);
    if (scanner->mutex) {
        furi_mutex_free(scanner->mutex);
    }

    // Deinitialize devices
    subghz_devices_deinit();

    free(scanner);
    FURI_LOG_I(TAG, "Sub-GHz scanner freed");
}

// ============================================================================
// Public API - Configuration
// ============================================================================

void subghz_scanner_configure(SubGhzScanner* scanner, const SubGhzScannerConfig* config) {
    if (!scanner || !config) return;

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    memcpy(&scanner->config, config, sizeof(SubGhzScannerConfig));
    furi_mutex_release(scanner->mutex);
}

// ============================================================================
// Public API - Start
// ============================================================================

bool subghz_scanner_start(SubGhzScanner* scanner, uint32_t frequency) {
    if (!scanner || scanner->running || !scanner->device) return false;

    FURI_LOG_I(TAG, "Starting Sub-GHz scanner at %lu Hz with preset %s",
        frequency, subghz_preset_name(scanner->current_preset));

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);

    scanner->current_frequency = frequency;

    // Reset per-frequency signal state (decode protection, jamming streak)
    subghz_decoder_reset_signal_state(scanner);

    // Deferred allocation: allocate environment and receiver BEFORE device access
    // This ensures we have all resources ready before touching hardware
    if (!scanner->environment) {
        FURI_LOG_I(TAG, "Allocating SubGHz environment (deferred)");
        scanner->environment = subghz_environment_alloc();
        if (!scanner->environment) {
            FURI_LOG_E(TAG, "Failed to allocate SubGHz environment - OOM");
            furi_mutex_release(scanner->mutex);
            return false;
        }

        // The environment takes one registry: the SDK's built-in protocols,
        // merged with the extra decoders when there are any
        // (protocols/flock_subghz_protocols.h).
        scanner->registry = flock_subghz_registry_acquire();
        subghz_environment_set_protocol_registry(scanner->environment, scanner->registry);
        scanner->protocol_registry_loaded = true;
        FURI_LOG_I(TAG, "Protocol registry set (%u protocols, %u extra)",
            (unsigned)scanner->registry->size, (unsigned)flock_subghz_protocols_count());
    }

    if (!scanner->receiver) {
        FURI_LOG_I(TAG, "Allocating SubGHz receiver (deferred)");
        scanner->receiver = subghz_receiver_alloc_init(scanner->environment);
        if (!scanner->receiver) {
            FURI_LOG_E(TAG, "Failed to allocate SubGHz receiver - OOM");
            subghz_scanner_free_environment(scanner);
            furi_mutex_release(scanner->mutex);
            return false;
        }

        subghz_receiver_set_filter(scanner->receiver, scanner->decoder_filter);
        subghz_receiver_set_rx_callback(
            scanner->receiver, subghz_decoder_receiver_callback, scanner);
        FURI_LOG_I(TAG, "SubGHz receiver initialized with callback");
    }

    // Begin device access (if not already begun)
    // NOTE: On mntm firmware, begin() may fail due to different device locking.
    // We try to continue anyway since the device handle is valid.
    if (!scanner->device_begun) {
        if (subghz_devices_begin(scanner->device)) {
            scanner->device_begun = true;
            scanner->device_begin_succeeded = true;
            FURI_LOG_I(TAG, "CC1101 device begun successfully");
        } else {
            // On mntm firmware, begin() often fails but we can still use the device
            // Try proceeding without it - mntm may handle device access differently
            FURI_LOG_W(TAG, "begin() failed - continuing anyway (mntm firmware mode)");
            scanner->device_begun = true;  // Mark as begun to avoid retry loops
            scanner->device_begin_succeeded = false;  // Remember begin() failed for cleanup
        }
    }

    // Check frequency validity
    if (!subghz_devices_is_frequency_valid(scanner->device, frequency)) {
        FURI_LOG_E(TAG, "Invalid frequency: %lu Hz - check regional settings", frequency);
        furi_mutex_release(scanner->mutex);
        return false;
    }

    // Reset and configure device
    subghz_devices_reset(scanner->device);
    subghz_devices_idle(scanner->device);

    // Load preset - use current preset type for modulation diversity
    subghz_scanner_load_preset(scanner);
    FURI_LOG_D(TAG, "Loaded preset: %s%s", subghz_preset_name(scanner->current_preset),
        scanner->custom_preset_data ? " (custom registers)" : "");

    // Set frequency
    subghz_devices_set_frequency(scanner->device, frequency);

    // Reset receiver (no worker thread and no ISR running yet, so this is safe)
    subghz_receiver_reset(scanner->receiver);
    scanner->reset_requested = false;

    // ISR -> worker pulse stream must exist before async RX starts
    if (!scanner->pulse_stream) {
        scanner->pulse_stream = furi_stream_buffer_alloc(
            SUBGHZ_PULSE_STREAM_ENTRIES * sizeof(uint32_t), sizeof(uint32_t));
    }
    scanner->pulse_overrun = false;
    if (!scanner->pulse_stream) {
        FURI_LOG_E(TAG, "Failed to allocate SubGHz pulse stream");
        furi_mutex_release(scanner->mutex);
        subghz_scanner_stop(scanner);
        return false;
    }

    scanner->running = true;
    scanner->should_stop = false;

    // Start async RX with capture callback (ISR only queues pulses)
    FURI_LOG_I(TAG, "Starting async RX at %lu Hz", frequency);
    subghz_devices_start_async_rx(scanner->device, subghz_decoder_capture_callback, scanner);
    FURI_LOG_I(TAG, "Async RX started - radio should now be receiving");

    // Start worker thread (runs the decoder and the whole callback chain)
    scanner->worker_thread = furi_thread_alloc_ex(
        "SubGhzScanWorker", SUBGHZ_WORKER_STACK_SIZE, subghz_scanner_worker, scanner);
    if (!scanner->worker_thread) {
        FURI_LOG_E(TAG, "Failed to allocate SubGHz decoder worker");
        furi_mutex_release(scanner->mutex);
        subghz_scanner_stop(scanner);
        return false;
    }
    furi_thread_start(scanner->worker_thread);

    furi_mutex_release(scanner->mutex);

    FURI_LOG_I(TAG, "Sub-GHz scanner started successfully");
    return true;
}

// ============================================================================
// Public API - Stop
// ============================================================================

void subghz_scanner_stop(SubGhzScanner* scanner) {
    if (!scanner || (!scanner->running && !scanner->worker_thread &&
                     !scanner->device_begun && !scanner->pulse_stream)) return;

    FURI_LOG_I(TAG, "Stopping Sub-GHz scanner");

    scanner->should_stop = true;

    // Stop worker thread
    if (scanner->worker_thread) {
        furi_thread_join(scanner->worker_thread);
        furi_thread_free(scanner->worker_thread);
        scanner->worker_thread = NULL;
    }

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);

    // Stop radio
    if (scanner->device) {
        subghz_devices_stop_async_rx(scanner->device);
        subghz_devices_idle(scanner->device);
        subghz_devices_sleep(scanner->device);
        // Only call end() if begin() actually succeeded - on mntm firmware begin()
        // may fail but device still works, calling end() without successful begin() crashes
        if (scanner->device_begun && scanner->device_begin_succeeded) {
            subghz_devices_end(scanner->device);
            FURI_LOG_I(TAG, "CC1101 device released");
        }
        scanner->device_begun = false;
        scanner->device_begin_succeeded = false;
    }

    scanner->running = false;

    // Async RX is stopped and the worker joined: nothing touches the stream now
    if (scanner->pulse_stream) {
        furi_stream_buffer_free(scanner->pulse_stream);
        scanner->pulse_stream = NULL;
    }
    scanner->pulse_overrun = false;
    scanner->reset_requested = false;

    furi_mutex_release(scanner->mutex);

    FURI_LOG_I(TAG, "Sub-GHz scanner stopped");
}

// ============================================================================
// Public API - Frequency Control
// ============================================================================

static bool subghz_scanner_set_frequency_impl(SubGhzScanner* scanner, uint32_t frequency, bool force) {
    if (!scanner || !scanner->device) return false;

    // Log if scanner is not running - indicates a problem
    if (!scanner->running) {
        // Don't try to auto-start - the scheduler should do that
        FURI_LOG_W(TAG, "set_frequency called but scanner not running! (freq=%lu)", frequency);
        return false;
    }

    if (!subghz_devices_is_frequency_valid(scanner->device, frequency)) {
        FURI_LOG_E(TAG, "Invalid frequency: %lu Hz", frequency);
        return false;
    }

    // Check if we should delay the frequency change to protect active decoding
    if (!force && subghz_decoder_is_active(scanner)) {
        FURI_LOG_D(TAG, "Decode in progress - deferring frequency change from %lu to %lu Hz",
            scanner->current_frequency, frequency);
        // Not retuned: report that, so the caller does not count a hop that
        // did not happen. The deferral is bounded (SUBGHZ_DECODE_MAX_DEFER_MS
        // per visit), so a retry succeeds soon.
        return false;
    }

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);

    if (scanner->running) {
        // Stop RX, switch frequency, restart
        subghz_devices_stop_async_rx(scanner->device);
        subghz_devices_idle(scanner->device);

        scanner->current_frequency = frequency;
        subghz_devices_set_frequency(scanner->device, frequency);

        // New frequency: nothing measured on the old one may carry over
        // (jamming streak, mid-frame state, deferral budget)
        subghz_decoder_reset_signal_state(scanner);

        // Receiver reset is performed by the worker thread (it owns decoding)
        scanner->reset_requested = true;
        subghz_devices_start_async_rx(scanner->device, subghz_decoder_capture_callback, scanner);

        FURI_LOG_I(TAG, "Async RX restarted at %lu Hz", frequency);
    } else {
        scanner->current_frequency = frequency;
    }

    furi_mutex_release(scanner->mutex);

    return true;
}

bool subghz_scanner_set_frequency(SubGhzScanner* scanner, uint32_t frequency) {
    return subghz_scanner_set_frequency_impl(scanner, frequency, false);
}

bool subghz_scanner_retune(SubGhzScanner* scanner, uint32_t frequency) {
    return subghz_scanner_set_frequency_impl(scanner, frequency, true);
}

bool subghz_scanner_frequency_allowed(SubGhzScanner* scanner, uint32_t frequency) {
    if (!scanner || !scanner->device) return false;
    return subghz_devices_is_frequency_valid(scanner->device, frequency);
}

void subghz_scanner_set_activity(SubGhzScanner* scanner, struct SubGhzActivity* activity) {
    if (!scanner) return;
    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    scanner->activity = activity;
    // Whatever was measured for jamming does not apply to the other mode
    subghz_decoder_reset_signal_state(scanner);
    furi_mutex_release(scanner->mutex);
}

void subghz_scanner_set_listener(
    SubGhzScanner* scanner,
    bool active,
    uint16_t decoder_filter,
    bool forward_all_text) {
    if (!scanner) return;

    SubGhzProtocolFlag filter = (active && decoder_filter != 0) ?
        (SubGhzProtocolFlag)decoder_filter : SubGhzProtocolFlag_Decodable;

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    scanner->listener_active = active;
    scanner->forward_all_text = active && forward_all_text;
    if (scanner->decoder_filter != filter) {
        scanner->decoder_filter = filter;
        if (scanner->receiver) {
            // One word, read by the worker for every pulse: the decoders that
            // are no longer fed keep a half-parsed frame, so they are reset
            // (by the worker, which owns decoding).
            subghz_receiver_set_filter(scanner->receiver, filter);
            scanner->reset_requested = true;
        }
        FURI_LOG_I(TAG, "Decoder filter: 0x%04X", (unsigned)filter);
    }
    // Sightings counted for one listener say nothing about the next, and
    // nothing counted while a listener ran is a replay (see
    // subghz_decoder_receiver_callback)
    memset(scanner->signal_history, 0, sizeof(scanner->signal_history));
    scanner->history_head = 0;
    furi_mutex_release(scanner->mutex);
}

uint32_t subghz_scanner_get_frequency(SubGhzScanner* scanner) {
    if (!scanner) return 0;
    return scanner->current_frequency;
}

// ============================================================================
// Public API - State Queries
// ============================================================================

bool subghz_scanner_is_running(SubGhzScanner* scanner) {
    if (!scanner) return false;
    return scanner->running;
}

int8_t subghz_scanner_get_rssi(SubGhzScanner* scanner) {
    if (!scanner || !scanner->running || !scanner->device) return -128;
    return (int8_t)subghz_devices_get_rssi(scanner->device);
}

uint32_t subghz_scanner_get_detection_count(SubGhzScanner* scanner) {
    if (!scanner) return 0;
    return scanner->detection_count;
}

// ============================================================================
// Public API - Memory Management
// ============================================================================

void subghz_scanner_reset_decoder(SubGhzScanner* scanner) {
    if (!scanner || !scanner->running || !scanner->receiver) return;

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);

    // Reset the receiver to clear all accumulated decoder state
    // This is critical for preventing memory growth from RF noise.
    // The worker thread performs the actual reset so it never races decoding.
    scanner->reset_requested = true;

    // Clear signal history to free any accumulated entries
    memset(scanner->signal_history, 0, sizeof(scanner->signal_history));
    scanner->history_head = 0;

    // Reset jamming detection and decode protection state
    subghz_decoder_reset_signal_state(scanner);

    FURI_LOG_D(TAG, "Decoder state reset (memory cleanup)");

    furi_mutex_release(scanner->mutex);
}

// ============================================================================
// Public API - Preset Management
// ============================================================================

bool subghz_scanner_set_preset(SubGhzScanner* scanner, SubGhzPresetType preset) {
    return subghz_scanner_set_preset_ex(scanner, preset, NULL, false);
}

bool subghz_scanner_set_preset_ex(
    SubGhzScanner* scanner,
    SubGhzPresetType preset,
    const uint8_t* preset_data,
    bool force) {
    if (!scanner || preset >= SubGhzPresetTypeCount) return false;

    // Don't switch if decode is in progress
    if (!force && scanner->running && subghz_decoder_is_active(scanner)) {
        FURI_LOG_D(TAG, "Decode in progress - deferring preset change");
        return false;
    }

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);

    if (scanner->current_preset == preset && scanner->custom_preset_data == preset_data) {
        // Nothing to load: do not interrupt reception
        furi_mutex_release(scanner->mutex);
        return true;
    }

    scanner->current_preset = preset;
    scanner->custom_preset_data = preset_data;

    if (scanner->running && scanner->device) {
        // Hot-switch the preset while running
        subghz_devices_stop_async_rx(scanner->device);
        subghz_devices_idle(scanner->device);

        subghz_scanner_load_preset(scanner);

        // RSSI and pulses of the old preset say nothing about the new one
        subghz_decoder_reset_signal_state(scanner);

        // Receiver reset is performed by the worker thread (it owns decoding)
        scanner->reset_requested = true;
        subghz_devices_start_async_rx(scanner->device, subghz_decoder_capture_callback, scanner);

        FURI_LOG_I(TAG, "Preset switched to %s", subghz_preset_name(preset));
    }

    furi_mutex_release(scanner->mutex);
    return true;
}

SubGhzPresetType subghz_scanner_get_preset(SubGhzScanner* scanner) {
    if (!scanner) return SubGhzPresetOok650;
    return scanner->current_preset;
}

void subghz_scanner_cycle_preset(SubGhzScanner* scanner) {
    if (!scanner) return;

    // Cycle to next preset
    SubGhzPresetType next = (scanner->current_preset + 1) % SubGhzPresetTypeCount;
    subghz_scanner_set_preset(scanner, next);
}

static bool ascii_name_contains(const char* name, const char* token) {
    if (!name || !token) return false;
    size_t token_len = strlen(token);
    for (const char* p = name; *p; p++) {
        size_t i = 0;
        while (i < token_len && p[i]) {
            char a = p[i];
            char b = token[i];
            if (a >= 'A' && a <= 'Z') a = (char)(a - 'A' + 'a');
            if (b >= 'A' && b <= 'Z') b = (char)(b - 'A' + 'a');
            if (a != b) break;
            i++;
        }
        if (i == token_len) return true;
    }
    return false;
}

SubGhzTpmsCoverage subghz_scanner_get_tpms_coverage(
    SubGhzScanner* scanner, uint32_t frequency_hz, uint16_t* preset_mask) {
    if (preset_mask) *preset_mask = 0;
    if (!scanner || !scanner->environment) return SubGhzTpmsCoverageUnknown;
    const SubGhzProtocolRegistry* registry =
        subghz_environment_get_protocol_registry(scanner->environment);
    if (!registry || !registry->items) return SubGhzTpmsCoverageUnknown;

    const uint32_t frequency_flag = frequency_hz == 315000000 ? SubGhzProtocolFlag_315 :
        (frequency_hz == 433920000 ? SubGhzProtocolFlag_433 : 0);
    bool found_name = false;
    bool inconclusive = false;
    bool available = false;
    uint16_t compatible = 0;

    for (size_t i = 0; i < registry->size; i++) {
        const SubGhzProtocol* protocol = registry->items[i];
        if (!protocol) {
            inconclusive = true;
            continue;
        }
        const char* name = protocol->name;
        if (!ascii_name_contains(name, "tpms") && !ascii_name_contains(name, "schrader")) {
            if (!name) inconclusive = true;
            continue;
        }
        found_name = true;
        const uint32_t flags = (uint32_t)protocol->flag;
        if (!protocol->decoder || !(flags & SubGhzProtocolFlag_Decodable)) {
            if (!protocol->decoder) inconclusive = true;
            continue;
        }

        const uint32_t known_frequencies =
            flags & (SubGhzProtocolFlag_315 | SubGhzProtocolFlag_433 | SubGhzProtocolFlag_868);
        if (frequency_flag == 0 || (known_frequencies != 0 && !(flags & frequency_flag))) {
            if (frequency_flag == 0) inconclusive = true;
            continue;
        }
        if (known_frequencies == 0) inconclusive = true;

        uint16_t protocol_presets = 0;
        if (flags & SubGhzProtocolFlag_AM) {
            protocol_presets |= (1U << SubGhzPresetOok650) | (1U << SubGhzPresetOok270);
        }
        if (flags & FLOCK_SUBGHZ_FLAG_TPMS) {
            // This app's own decoders work only with flock_subghz_preset_tpms, which is
            // loaded in the place of the 47.6 kHz preset
            protocol_presets |= 1U << SubGhzPreset2FSKDev476;
        } else if (flags & SubGhzProtocolFlag_FM) {
            protocol_presets |= (1U << SubGhzPreset2FSKDev238) |
                (1U << SubGhzPreset2FSKDev476);
        }
        if (protocol_presets == 0) {
            inconclusive = true;
            continue;
        }
        compatible |= protocol_presets;
        if (known_frequencies != 0) available = true;
    }

    if (preset_mask) *preset_mask = compatible;
    if (available) return SubGhzTpmsCoverageAvailable;
    if (inconclusive) return SubGhzTpmsCoverageUnknown;
    if (!found_name || registry->size == 0) return SubGhzTpmsCoverageNone;
    return SubGhzTpmsCoverageNone;
}

void subghz_scanner_recreate_receiver(SubGhzScanner* scanner) {
    if (!scanner) return;

    bool was_running = scanner->running;
    uint32_t freq = scanner->current_frequency;

    // Stop if running
    if (was_running) {
        subghz_scanner_stop(scanner);
    }

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);

    // Free old receiver
    if (scanner->receiver) {
        subghz_receiver_free(scanner->receiver);
        scanner->receiver = NULL;
    }

    // Create new receiver - this frees all internal decoder allocations
    scanner->receiver = subghz_receiver_alloc_init(scanner->environment);
    if (scanner->receiver) {
        subghz_receiver_set_filter(scanner->receiver, scanner->decoder_filter);
        subghz_receiver_set_rx_callback(scanner->receiver, subghz_decoder_receiver_callback, scanner);
        FURI_LOG_I(TAG, "SubGHz receiver recreated (memory freed)");
    } else {
        FURI_LOG_E(TAG, "Failed to recreate SubGHz receiver!");
    }

    // Clear history
    memset(scanner->signal_history, 0, sizeof(scanner->signal_history));
    scanner->history_head = 0;
    subghz_decoder_reset_signal_state(scanner);

    furi_mutex_release(scanner->mutex);

    // Restart if was running
    if (was_running && scanner->receiver) {
        subghz_scanner_start(scanner, freq);
    }
}
