#pragma once

#include "../../protocol/flock_protocol.h"
#include <furi.h>
#include <furi_hal.h>

// ============================================================================
// IR Scanner (Passive)
// ============================================================================
// Passive IR receiver that detects and decodes infrared signals.
// Can run continuously alongside other scanners.
// Detects:
// - Remote control signals (TV, AC, etc.)
// - IR communication
// - Potential IR-based attacks (brute force, replay)

typedef struct IrScanner IrScanner;

// ============================================================================
// IR Protocol IDs
// ============================================================================

typedef enum {
    IrProtoUnknown = 0,
    IrProtoNEC,
    IrProtoNECext,
    IrProtoSamsung32,
    IrProtoRC5,
    IrProtoRC5X,
    IrProtoRC6,
    IrProtoSIRC,
    IrProtoSIRC15,
    IrProtoSIRC20,
    IrProtoKaseikyo,
    IrProtoRCA,
} IrProtocolId;

// ============================================================================
// Detection Types
// ============================================================================

typedef enum {
    IrSignalNormal,
    IrSignalRepeat,        // Repeated signal (button held)
    IrSignalBruteForce,    // Rapid different codes (attack)
    IrSignalReplay,        // Same code repeated suspiciously
} IrSignalType;

// ============================================================================
// Callback
// ============================================================================

typedef void (*IrScanCallback)(
    const FlockIrDetection* detection,
    IrSignalType signal_type,
    void* context);

// ============================================================================
// Configuration
// ============================================================================

typedef struct {
    bool detect_brute_force;
    bool detect_replay;
    uint32_t brute_force_threshold;  // Codes per second threshold
    uint32_t replay_window_ms;       // Window for replay detection

    IrScanCallback callback;
    void* callback_context;
} IrScannerConfig;

// ============================================================================
// Statistics
// ============================================================================

typedef struct {
    uint32_t total_signals;
    uint32_t unique_commands;
    uint32_t brute_force_detected;
    uint32_t replay_detected;
} IrScannerStats;

// ============================================================================
// API
// ============================================================================

/**
 * Allocate IR scanner.
 */
IrScanner* ir_scanner_alloc(void);

/**
 * Free IR scanner.
 */
void ir_scanner_free(IrScanner* scanner);

/**
 * Configure the scanner.
 */
void ir_scanner_configure(
    IrScanner* scanner,
    const IrScannerConfig* config);

/**
 * Start passive IR reception.
 */
bool ir_scanner_start(IrScanner* scanner);

/**
 * Stop IR reception.
 */
void ir_scanner_stop(IrScanner* scanner);

/**
 * Check if scanner is running.
 */
bool ir_scanner_is_running(IrScanner* scanner);

/**
 * The app's IR scanner, or NULL when none is allocated (IR scanning is off in
 * the app configuration). There is one per app, owned by the detection
 * scheduler.
 */
IrScanner* ir_scanner_get_instance(void);

/**
 * Switch the Opticom strobe-rate detector on or off (passive listener 0x21).
 * It runs on the same receive path as the remote-control decoding and does
 * not disturb it. While on, a recognised ~10 Hz / ~14 Hz flash train is
 * reported through the scan callback as a FlockIrDetection with
 *   protocol_name = "OPTICOM", command = rate in Hz x 10 (e.g. 140),
 *   address = flashes counted in the train so far,
 * when the train is recognised and then at most once per second. The setting
 * survives stop / start (e.g. the pause around an IR transmission); the
 * detector itself starts over. See ir_scanner.c for what the receiver can
 * and cannot see.
 */
void ir_scanner_set_opticom(IrScanner* scanner, bool enable);
bool ir_scanner_get_opticom(IrScanner* scanner);

/**
 * Get scanner statistics.
 */
void ir_scanner_get_stats(IrScanner* scanner, IrScannerStats* stats);

/**
 * Get protocol name from ID.
 */
const char* ir_scanner_get_protocol_name(IrProtocolId proto_id);
