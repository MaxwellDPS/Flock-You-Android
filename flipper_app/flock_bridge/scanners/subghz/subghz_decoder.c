/**
 * Sub-GHz Protocol Decoder
 *
 * Handles protocol decoding and signal analysis for the Sub-GHz scanner:
 * - Protocol identification and name mapping
 * - Replay attack detection via signal history
 * - Jamming detection based on RSSI patterns
 * - Raw pulse data processing
 */

#include "subghz_internal.h"
#include "subghz_identity.h"
#include "protocols/flock_subghz_decoders.h"

// ============================================================================
// Protocol Name Table
// ============================================================================

static const char* PROTOCOL_NAMES[] = {
    [SubGhzProtoUnknown] = "Unknown",
    [SubGhzProtoKeeloq] = "KeeLoq",
    [SubGhzProtoPrinceton] = "Princeton",
    [SubGhzProtoNiceFlo] = "Nice Flo",
    [SubGhzProtoNiceFlorS] = "Nice FlorS",
    [SubGhzProtoCame] = "CAME",
    [SubGhzProtoCameTwee] = "CAME Twee",
    [SubGhzProtoFaacSlh] = "FAAC SLH",
    [SubGhzProtoGateTx] = "GateTX",
    [SubGhzProtoHormann] = "Hormann",
    [SubGhzProtoLinear] = "Linear",
    [SubGhzProtoMegacode] = "Megacode",
    [SubGhzProtoSecuritPlus] = "Security+",
    [SubGhzProtoHoltek] = "Holtek",
    [SubGhzProtoChamberlain] = "Chamberlain",
    [SubGhzProtoTPMS] = "TPMS",
    [SubGhzProtoOregon] = "Unknown", // Reserved id: no decoder
    [SubGhzProtoAcurite] = "Acurite",
    [SubGhzProtoLaCrosse] = "LaCrosse",
};

// ============================================================================
// Protocol Identification
// ============================================================================

const char* subghz_decoder_get_protocol_name(SubGhzProtocolId proto_id) {
    if (proto_id < sizeof(PROTOCOL_NAMES) / sizeof(PROTOCOL_NAMES[0])) {
        return PROTOCOL_NAMES[proto_id];
    }
    return "Unknown";
}

// Decoder name -> SubGhzProtocolId. The names are those of the decoders the
// receiver really has: the SDK registry (API 88.2; read from the SDK's
// firmware.elf, each subghz_protocol_*.name) and protocols/. A decoder that is
// not listed keeps id 0 and is identified by its name alone.
typedef struct {
    const char* name;
    bool prefix;             // Match the start of the name instead of all of it
    SubGhzProtocolId id;
} SubGhzProtocolNameMap;

static const SubGhzProtocolNameMap PROTOCOL_NAME_MAP[] = {
    // SDK registry
    {"KeeLoq", false, SubGhzProtoKeeloq},
    {"Princeton", false, SubGhzProtoPrinceton},
    {"Nice FLO", false, SubGhzProtoNiceFlo},
    {"Nice FloR-S", false, SubGhzProtoNiceFlorS},
    {"CAME TWEE", false, SubGhzProtoCameTwee},
    {"CAME", true, SubGhzProtoCame},              // "CAME", "CAME Atomo"
    {"Faac SLH", false, SubGhzProtoFaacSlh},
    {"GateTX", false, SubGhzProtoGateTx},
    {"Hormann HSM", false, SubGhzProtoHormann},
    {"Linear", true, SubGhzProtoLinear},          // "Linear", "LinearDelta3"
    {"MegaCode", false, SubGhzProtoMegacode},
    {"Security+", true, SubGhzProtoSecuritPlus},  // "Security+ 1.0", "Security+ 2.0"
    {"Holtek", true, SubGhzProtoHoltek},          // "Holtek", "Holtek_HT12X"
    {"Cham_Code", false, SubGhzProtoChamberlain},
    // protocols/ (flock_subghz_decoders.h)
    {"TPMS", true, SubGhzProtoTPMS},
    {"Acurite", true, SubGhzProtoAcurite},
    {"LaCrosse", true, SubGhzProtoLaCrosse},
};

SubGhzProtocolId subghz_decoder_identify_protocol(const char* name) {
    if (!name) return SubGhzProtoUnknown;

    for (size_t i = 0; i < sizeof(PROTOCOL_NAME_MAP) / sizeof(PROTOCOL_NAME_MAP[0]); i++) {
        const SubGhzProtocolNameMap* entry = &PROTOCOL_NAME_MAP[i];
        bool match = entry->prefix ?
            strncmp(name, entry->name, strlen(entry->name)) == 0 :
            strcmp(name, entry->name) == 0;
        if (match) return entry->id;
    }
    return SubGhzProtoUnknown;
}

// ============================================================================
// Signal Analysis Helpers
// ============================================================================

uint32_t subghz_decoder_compute_signal_hash(uint32_t frequency, uint8_t modulation, uint16_t duration) {
    // Simple hash combining signal characteristics
    return (frequency / 1000) ^ ((uint32_t)modulation << 16) ^ ((uint32_t)duration << 8);
}

// ============================================================================
// Replay Attack Detection
// ============================================================================

uint32_t subghz_decoder_compute_data_hash(uint32_t frequency, const char* data) {
    // FNV-1a over the decoded protocol string, mixed with the frequency (kHz)
    uint32_t hash = 2166136261UL;
    if (data) {
        for (const char* p = data; *p; p++) {
            hash ^= (uint8_t)*p;
            hash *= 16777619UL;
        }
    }
    return hash ^ (frequency / 1000);
}

bool subghz_decoder_check_replay_attack(SubGhzScanner* scanner, uint32_t hash) {
    uint32_t now = furi_get_tick();

    for (int i = 0; i < MAX_SIGNAL_HISTORY; i++) {
        SignalHistoryEntry* entry = &scanner->signal_history[i];
        if (entry->valid && entry->hash == hash) {
            uint32_t age = now - entry->timestamp;
            if (age >= REPLAY_WINDOW_MS) {
                // Stale entry: start counting afresh
                entry->count = 1;
                entry->timestamp = now;
                entry->frequency = scanner->current_frequency;
                return false;
            }
            if (age < REPLAY_SAME_TX_MS) {
                // Repeat frame of the same transmission - not a new
                // occurrence. Anchor the window to this (latest) frame: a
                // transmission ends REPLAY_SAME_TX_MS after its LAST frame,
                // so one long button hold is not counted again every
                // REPLAY_SAME_TX_MS.
                entry->timestamp = now;
                return false;
            }
            entry->timestamp = now;
            if (entry->count < 255) entry->count++;

            // Identical decoded code seen in 3+ separate transmissions within
            // the window: likely a capture-and-replay.
            return entry->count >= 3;
        }
    }

    // Add to history
    SignalHistoryEntry* entry = &scanner->signal_history[scanner->history_head];
    entry->frequency = scanner->current_frequency;
    entry->hash = hash;
    entry->timestamp = now;
    entry->count = 1;
    entry->valid = true;

    scanner->history_head = (scanner->history_head + 1) % MAX_SIGNAL_HISTORY;
    return false;
}

// ============================================================================
// Jamming Detection + mid-frame tracking (worker thread, every ~50 ms)
// ============================================================================
// Jamming = a strong carrier (RSSI above SUBGHZ_JAM_RSSI_DBM) for longer than
// SUBGHZ_JAM_CONFIRM_MS with no valid decode in that time.
//
// The scheduler's dwell per frequency can be as short as the confirmation
// time, so the streak could never complete by itself. While a streak is
// running the scanner therefore asks the scheduler to stay on the frequency
// (subghz_scanner_hop_hold_requested()); the request is bounded by
// SUBGHZ_JAM_HOLD_MAX_MS per visit so a strong legitimate transmitter cannot
// pin the scanner to one frequency.
//
// A valid decode restarts the streak (subghz_decoder_receiver_callback), so
// time during which frames are being decoded is never counted, and a hop
// clears the whole state (subghz_decoder_reset_signal_state), so a reading
// cannot carry over to another frequency.

void subghz_decoder_check_jamming(SubGhzScanner* scanner) {
    if (!scanner) return;

    bool report = false;
    FlockSubGhzDetection detection = {0};
    SubGhzScanCallback callback = NULL;
    void* callback_context = NULL;

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);

    // RSSI is read under the mutex so it is never sampled in the middle of a
    // retune (subghz_scanner_set_frequency holds the same mutex).
    int8_t rssi = subghz_scanner_get_rssi(scanner);
    uint32_t now = furi_get_tick();

    // --- Mid-frame tracking (hop deferral) ---
    // "A frame is being received" = pulses arrived since the last check AND
    // the RSSI is above the reporting threshold. Pulses alone are not enough:
    // the async OOK output toggles on noise all the time.
    uint32_t pulses = scanner->pulses_since_check;
    scanner->pulses_since_check = 0;
    if (pulses > 0 && rssi >= scanner->config.rssi_threshold && !scanner->decode_defer_exhausted) {
        if (scanner->decode_start_time == 0) {
            // First signal of this visit: the deferral budget starts here
            scanner->decode_start_time = now ? now : 1;
        }
        scanner->last_signal_time = now;
        scanner->decode_in_progress = true;
    }

    // --- Noise floor of this visit ---
    // The lowest reading of the visit. The first sample after a retune is
    // skipped (the AGC may still be settling), and -128 is "no reading".
    if (rssi > -128) {
        if (!scanner->visit_settled) {
            scanner->visit_settled = true;
        } else {
            if (scanner->visit_samples == 0 || rssi < scanner->visit_floor_dbm) {
                scanner->visit_floor_dbm = rssi;
            }
            if (scanner->visit_samples < UINT8_MAX) scanner->visit_samples++;
        }
    }

    // --- Jamming ---
    // Not while an activity profile is measuring: a continuous strong carrier
    // is what such a profile looks for, and it must not hold the hop either.
    if (scanner->activity) {
        scanner->high_rssi_start = 0;
        scanner->high_rssi_first = 0;
        scanner->jamming_detected = false;
    } else if (scanner->config.detect_jamming) {
        if (rssi > SUBGHZ_JAM_RSSI_DBM) {
            if (scanner->high_rssi_first == 0) {
                scanner->high_rssi_first = now ? now : 1;
            }
            if (scanner->high_rssi_start == 0) {
                scanner->high_rssi_start = now ? now : 1;
            } else if ((now - scanner->high_rssi_start) > furi_ms_to_ticks(SUBGHZ_JAM_CONFIRM_MS) &&
                       !scanner->jamming_detected) {
                scanner->jamming_detected = true;
                FURI_LOG_W(TAG, "Jamming detected at %lu Hz", scanner->current_frequency);

                if (scanner->config.callback) {
                    uint32_t duration = now - scanner->high_rssi_start;
                    detection.frequency = scanner->current_frequency;
                    detection.rssi = rssi;
                    detection.modulation = ModulationUnknown;
                    detection.duration_ms = (uint16_t)(duration > UINT16_MAX ? UINT16_MAX : duration);
                    detection.bandwidth = 0;
                    detection.protocol_id = 0;
                    strncpy(detection.protocol_name, "JAMMING", sizeof(detection.protocol_name) - 1);
                    callback = scanner->config.callback;
                    callback_context = scanner->config.callback_context;
                    report = true;
                }
            }
        } else {
            scanner->high_rssi_start = 0;
            scanner->high_rssi_first = 0;
            scanner->jamming_detected = false;
        }
    }

    furi_mutex_release(scanner->mutex);

    // Callback outside the mutex (it takes the scheduler's and the app's locks)
    if (report && callback) {
        callback(&detection, SubGhzSignalJamming, NULL, callback_context);
    }
}

bool subghz_scanner_get_visit_floor(SubGhzScanner* scanner, FlockSubGhzFloor* out) {
    if (!scanner || !out || !scanner->running) return false;

    bool valid = false;
    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    if (scanner->visit_samples > 0 && !scanner->listener_active && !scanner->activity &&
        !scanner->custom_preset_data) {
        out->frequency = scanner->current_frequency;
        out->floor_dbm = scanner->visit_floor_dbm;
        out->samples = scanner->visit_samples;
        out->decodes = scanner->visit_decodes;
        out->preset = (uint8_t)scanner->current_preset;
        valid = true;
    }
    furi_mutex_release(scanner->mutex);
    return valid;
}

bool subghz_scanner_hop_hold_requested(SubGhzScanner* scanner) {
    if (!scanner || !scanner->running) return false;

    // A strong-carrier streak is running and not yet confirmed: stay until it
    // is confirmed or the carrier goes away, but never longer than
    // SUBGHZ_JAM_HOLD_MAX_MS after the carrier first appeared on this visit.
    uint32_t first = scanner->high_rssi_first;
    if (first == 0 || scanner->high_rssi_start == 0 || scanner->jamming_detected) return false;
    return (furi_get_tick() - first) <= furi_ms_to_ticks(SUBGHZ_JAM_HOLD_MAX_MS);
}

bool subghz_scanner_is_jamming(SubGhzScanner* scanner) {
    if (!scanner || !scanner->running) return false;
    return scanner->jamming_detected;
}

void subghz_decoder_reset_signal_state(SubGhzScanner* scanner) {
    // Caller holds scanner->mutex (or the worker is not running).
    scanner->high_rssi_start = 0;
    scanner->high_rssi_first = 0;
    scanner->jamming_detected = false;

    scanner->last_pulse_time = 0;
    scanner->pulses_since_check = 0;
    scanner->last_signal_time = 0;
    scanner->decode_in_progress = false;
    scanner->decode_start_time = 0;
    scanner->decode_defer_exhausted = false;

    scanner->visit_floor_dbm = 0;
    scanner->visit_samples = 0;
    scanner->visit_decodes = 0;
    scanner->visit_settled = false;
}

// ============================================================================
// Transmitter identity
// ============================================================================

// Static or rolling code, for subghz_identity_compute(): from the id table
// first (the SDK marks some rolling-code decoders "static"), then from the
// decoder's own type. A pager has no transmitter identity at all: its text
// carries the address of the receiver being called.
static bool identity_code_kind(
    const SubGhzProtocol* protocol,
    SubGhzProtocolId protocol_id,
    SubGhzIdentityCodeKind* kind) {
    if (protocol && (protocol->flag & FLOCK_SUBGHZ_FLAG_POCSAG)) return false;

    switch (protocol_id) {
    case SubGhzProtoKeeloq:
    case SubGhzProtoNiceFlorS:
    case SubGhzProtoFaacSlh:
    case SubGhzProtoSecuritPlus:
    case SubGhzProtoCameTwee:
        *kind = SubGhzIdentityCodeRolling;
        return true;
    default:
        break;
    }

    if (protocol && protocol->type == SubGhzProtocolTypeDynamic) {
        *kind = SubGhzIdentityCodeRolling;
    } else if (protocol && protocol->type == SubGhzProtocolTypeStatic) {
        *kind = SubGhzIdentityCodeStatic;
    } else {
        *kind = SubGhzIdentityCodeUnknown;
    }
    return true;
}

// ============================================================================
// Signal Type Classification
// ============================================================================

// Flags of the decoders in protocols/ (flock_subghz_decoders.h). None of the
// SDK's decoders has one.
#ifdef FLOCK_SUBGHZ_FLAG_TPMS
#define FLOCK_SUBGHZ_FLAG_SENSORS \
    (FLOCK_SUBGHZ_FLAG_ERT | FLOCK_SUBGHZ_FLAG_WEATHER | FLOCK_SUBGHZ_FLAG_ALARM | \
     FLOCK_SUBGHZ_FLAG_TPMS)
#else
#define FLOCK_SUBGHZ_FLAG_SENSORS \
    (FLOCK_SUBGHZ_FLAG_ERT | FLOCK_SUBGHZ_FLAG_WEATHER | FLOCK_SUBGHZ_FLAG_ALARM)
#endif
#define FLOCK_SUBGHZ_FLAG_OWN (FLOCK_SUBGHZ_FLAG_POCSAG | FLOCK_SUBGHZ_FLAG_SENSORS)

static SubGhzSignalType classify_signal_type(
    const SubGhzProtocol* protocol,
    SubGhzProtocolId protocol_id) {
    // Our own decoders say what they are: POCSAG is a pager; ERT-SCM (utility
    // meter), the weather sensors, Honeywell-5800 (alarm sensor) and the tyre
    // sensors are sensors.
    if (protocol) {
        if (protocol->flag & FLOCK_SUBGHZ_FLAG_POCSAG) return SubGhzSignalPager;
        if ((protocol->flag & FLOCK_SUBGHZ_FLAG_SENSORS) ||
            protocol->type == SubGhzProtocolWeatherStation) {
            return SubGhzSignalSensor;
        }
    }

    switch (protocol_id) {
    case SubGhzProtoKeeloq:
    case SubGhzProtoPrinceton:
    case SubGhzProtoNiceFlo:
    case SubGhzProtoNiceFlorS:
    case SubGhzProtoCame:
    case SubGhzProtoCameTwee:
    case SubGhzProtoFaacSlh:
    case SubGhzProtoGateTx:
    case SubGhzProtoHormann:
    case SubGhzProtoLinear:
    case SubGhzProtoMegacode:
    case SubGhzProtoSecuritPlus:
    case SubGhzProtoHoltek:
    case SubGhzProtoChamberlain:
        return SubGhzSignalRemote;

    case SubGhzProtoTPMS:
    case SubGhzProtoAcurite:
    case SubGhzProtoLaCrosse:
        return SubGhzSignalSensor;

    default:
        return SubGhzSignalUnknown;
    }
}

// True for a frame that repeats by design, so that seeing it again is not a
// replay: everything our own decoders read (a sensor's periodic report, a
// meter's interval message, a pager's repeated call).
static bool signal_repeats_by_design(const SubGhzProtocol* protocol) {
    return protocol && ((protocol->flag & FLOCK_SUBGHZ_FLAG_OWN) ||
                        protocol->type == SubGhzProtocolWeatherStation);
}

// ============================================================================
// Modulation of the active receiver preset
// ============================================================================

// A profile's custom register table (custom_preset_data) is not one of the
// four presets, so its modulation is not known here.
static uint8_t subghz_decoder_preset_modulation(const SubGhzScanner* scanner) {
    if (scanner->custom_preset_data) return ModulationUnknown;
    switch (scanner->current_preset) {
    case SubGhzPresetOok650:
    case SubGhzPresetOok270:
        return ModulationOOK;
    case SubGhzPreset2FSKDev238:
    case SubGhzPreset2FSKDev476:
        return ModulationFSK;
    default:
        return ModulationUnknown;
    }
}

// ============================================================================
// Receiver Callback - called when protocol is decoded
// ============================================================================

void subghz_decoder_receiver_callback(
    SubGhzReceiver* receiver,
    SubGhzProtocolDecoderBase* decoder_base,
    void* context) {

    UNUSED(receiver);
    SubGhzScanner* scanner = context;
    if (!scanner || !scanner->running) return;

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);

    // Get protocol info
    FuriString* protocol_data = furi_string_alloc();
    subghz_protocol_decoder_base_get_string(decoder_base, protocol_data);

    // Get protocol name from decoder base
    const SubGhzProtocol* protocol = decoder_base->protocol;
    const char* name = protocol->name;

    // Get signal characteristics
    int8_t rssi = subghz_scanner_get_rssi(scanner);

    // Create detection
    SubGhzProtocolId protocol_id = subghz_decoder_identify_protocol(name);
    // modulation: that of the receiver preset the frame was decoded with (a
    // decoder only produces a frame from the demodulator that is running).
    // duration_ms and bandwidth are not measured for a decoded frame: 0.
    FlockSubGhzDetection detection = {
        .frequency = scanner->current_frequency,
        .rssi = rssi,
        .modulation = subghz_decoder_preset_modulation(scanner),
        .duration_ms = 0,
        .bandwidth = 0,
        .protocol_id = protocol_id,
    };

    if (name) {
        strncpy(detection.protocol_name, name, sizeof(detection.protocol_name) - 1);
    }

    // Check for replay attack: hash the decoded key/data, not just the
    // frequency. The real protocol name is kept; only the type is changed.
    uint32_t hash = subghz_decoder_compute_data_hash(
        scanner->current_frequency, furi_string_get_cstr(protocol_data));
    SubGhzSignalType signal_type = classify_signal_type(protocol, protocol_id);

    // Not for frames that repeat by design, and not while a listener profile
    // is set: a listener waits for exactly the transmitters that send the
    // same frame again and again (an alarm sensor's supervision message, a
    // remote used as a panic button). Those are not counted either, so they
    // cannot complete a replay count after the listener is stopped.
    bool replay_applies = scanner->config.detect_replays && !scanner->listener_active &&
                          !signal_repeats_by_design(protocol);
    if (replay_applies && subghz_decoder_check_replay_attack(scanner, hash)) {
        signal_type = SubGhzSignalReplay;
        FURI_LOG_W(TAG, "Replay attack detected (%s)!", detection.protocol_name);
    }
    bool forward_text = scanner->forward_all_text ||
                        classify_signal_type(protocol, protocol_id) != SubGhzSignalRemote;

    // Stable identity of the transmitter: a hash of the decoder name and the
    // part of the frame that does not change between transmissions. Computed
    // here because a remote's text never leaves the Flipper (see below); only
    // the hash is sent.
    FlockSubGhzIdentity identity = {0};
    SubGhzIdentityCodeKind code_kind = SubGhzIdentityCodeUnknown;
    if (name && identity_code_kind(protocol, protocol_id, &code_kind)) {
        SubGhzIdentity computed;
        if (subghz_identity_compute(
                name, furi_string_get_cstr(protocol_data), code_kind, &computed)) {
            identity.flags = computed.flags;
            identity.hash = computed.hash;
        } else if (code_kind == SubGhzIdentityCodeRolling) {
            // No stable part to hash, but the phone still needs to know the
            // code rolls: a repeated rolling code is a replay, a repeated
            // fixed code is normal use. Flag only, no PRESENT bit, hash 0.
            identity.flags = SUBGHZ_IDENTITY_FLAG_ROLLING;
        }
    }

    scanner->detection_count++;
    if (scanner->visit_decodes < UINT8_MAX) scanner->visit_decodes++;

    // Mark decode as complete - we successfully decoded a signal
    // This allows frequency hopping to proceed
    subghz_decoder_mark_complete(scanner);

    // A valid frame was just decoded: whatever is strong on this frequency
    // is a working transmitter, not a jammer. Restart the jamming streak so
    // time with valid decodes is never counted towards it.
    scanner->high_rssi_start = 0;
    scanner->jamming_detected = false;

    // Copy callback info before releasing mutex to avoid deadlock
    // (user callback might call back into scanner API)
    SubGhzScanCallback callback = scanner->config.callback;
    SubGhzDecodedCallback decoded_callback = scanner->config.decoded_callback;
    void* callback_context = scanner->config.callback_context;

    // Release mutex BEFORE invoking callback to prevent deadlock
    furi_mutex_release(scanner->mutex);

    // Now invoke callback outside of mutex protection
    if (callback) {
        callback(&detection, signal_type, identity.flags ? &identity : NULL, callback_context);
    }

    // Pass the decoder's text on for sensor-type and unclassified protocols
    // (e.g. tyre pressure sensors, whose ID is only in this text). Remote
    // control protocols are left out: their codes are not needed by the
    // phone - except while a listener profile asks for them (BlindSpotter
    // reads the serial number of alarm remotes and sensors from this text).
    if (decoded_callback && forward_text) {
        decoded_callback(&detection, furi_string_get_cstr(protocol_data), callback_context);
    }

    furi_string_free(protocol_data);

    FURI_LOG_I(TAG, "Detection #%lu: %s @ %lu Hz (RSSI: %d, preset: active)",
        scanner->detection_count, detection.protocol_name, detection.frequency, detection.rssi);
}

// ============================================================================
// Decode State Management
// ============================================================================

// decode_in_progress is set by the worker (subghz_decoder_check_jamming) while
// a signal is on the air: pulses arriving with RSSI above the reporting
// threshold. It is cleared when
//  - a frame was decoded (subghz_decoder_mark_complete),
//  - the signal has been gone for SUBGHZ_DECODE_COOLDOWN_MS, or
//  - SUBGHZ_DECODE_MAX_DEFER_MS have passed since the first signal of this
//    visit. After that it cannot be set again until the next hop, so a busy
//    frequency delays a hop by a bounded time, once per visit, and can never
//    stick.
bool subghz_decoder_is_active(SubGhzScanner* scanner) {
    if (!scanner) return false;
    if (!scanner->decode_in_progress) return false;

    uint32_t now = furi_get_tick();
    uint32_t start = scanner->decode_start_time;

    if (start != 0 && (now - start) > furi_ms_to_ticks(SUBGHZ_DECODE_MAX_DEFER_MS)) {
        scanner->decode_defer_exhausted = true;
        scanner->decode_in_progress = false;
        return false;
    }

    if ((now - scanner->last_signal_time) >= furi_ms_to_ticks(SUBGHZ_DECODE_COOLDOWN_MS)) {
        // Signal ended without a decode
        scanner->decode_in_progress = false;
        return false;
    }

    return true;
}

void subghz_decoder_mark_complete(SubGhzScanner* scanner) {
    if (!scanner) return;

    // decode_start_time is kept: the deferral budget is per visit
    scanner->decode_in_progress = false;
    FURI_LOG_D(TAG, "Decode marked complete");
}

// ============================================================================
// Capture Callback - receives raw pulse data from radio
// ============================================================================

void subghz_decoder_capture_callback(bool level, uint32_t duration, void* context) {
    // ISR context: no logging, no mutexes, no decoding. Just queue the pulse.
    SubGhzScanner* scanner = context;
    if (!scanner) return;
    FuriStreamBuffer* stream = scanner->pulse_stream;
    if (!stream) return;

    uint32_t word;
    if (scanner->pulse_overrun) {
        // Tell the worker that pulses were lost so it resets the decoders
        word = SUBGHZ_PULSE_OVERRUN;
        scanner->pulse_overrun = false;
    } else {
        if (duration == 0) duration = 1;
        if (duration > SUBGHZ_PULSE_DURATION_MASK) duration = SUBGHZ_PULSE_DURATION_MASK;
        word = (duration & SUBGHZ_PULSE_DURATION_MASK) | (level ? SUBGHZ_PULSE_LEVEL_BIT : 0);
    }

    if (furi_stream_buffer_send(stream, &word, sizeof(word), 0) != sizeof(word)) {
        scanner->pulse_overrun = true;
    }
}

// ============================================================================
// Worker-thread pulse processing
// ============================================================================

void subghz_decoder_process_pulses(SubGhzScanner* scanner, uint32_t timeout_ms) {
    if (!scanner || !scanner->pulse_stream) return;

    uint32_t word;
    uint32_t wait = timeout_ms;
    // Bound the batch so the worker still services jamming checks and stop requests
    for (uint32_t n = 0; n < SUBGHZ_PULSE_STREAM_ENTRIES; n++) {
        if (scanner->should_stop) break;

        if (scanner->reset_requested) {
            scanner->reset_requested = false;
            if (scanner->receiver) subghz_receiver_reset(scanner->receiver);
        }

        size_t got = furi_stream_buffer_receive(scanner->pulse_stream, &word, sizeof(word), wait);
        if (got != sizeof(word)) break;
        wait = 0;

        if (!scanner->running || !scanner->receiver) continue;

        if (word == SUBGHZ_PULSE_OVERRUN) {
            FURI_LOG_D(TAG, "Pulse stream overrun - resetting decoders");
            subghz_receiver_reset(scanner->receiver);
            continue;
        }

        bool level = (word & SUBGHZ_PULSE_LEVEL_BIT) != 0;
        uint32_t duration = word & SUBGHZ_PULSE_DURATION_MASK;

        scanner->pulse_log_count++;
        if (scanner->pulse_log_count % 10000 == 1) {
            FURI_LOG_D(TAG, "Pulse #%lu: %lu us @ %lu Hz",
                scanner->pulse_log_count, duration, scanner->current_frequency);
        }

        // Track pulse activity. decode_in_progress is not set here: pulses
        // alone are mostly noise. The worker's periodic check combines this
        // count with the RSSI (see subghz_decoder_check_jamming).
        if (duration > 100 && duration < 10000) {
            scanner->last_pulse_time = furi_get_tick();
            scanner->pulses_since_check++;
        }

        // Decode in thread context. On a successful decode this synchronously
        // invokes subghz_decoder_receiver_callback (mutex, RSSI, app callbacks).
        subghz_receiver_decode(scanner->receiver, level, duration);
    }
}
