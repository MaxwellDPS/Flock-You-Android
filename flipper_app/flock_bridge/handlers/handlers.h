/**
 * Handlers Master Header
 *
 * Includes all handler declarations for the Flock Bridge application.
 */

#pragma once

#include "../flock_bridge_app.h"
#include "../protocol/flock_protocol.h"

// Include active probe handlers (organized by radio type)
#include "probes/probes.h"

// ============================================================================
// Detection Callbacks - Send detections to connected device
// ============================================================================

// Note: FlockSubGhzDetection, FlockBleDevice, FlockIrDetection, FlockNfcDetection
// are defined in protocol/flock_protocol.h which is included above.

void on_subghz_detection(
    const FlockSubGhzDetection* detection,
    uint8_t signal_type,
    const FlockSubGhzIdentity* identity,
    void* context);
void on_subghz_scan_status(
    const FlockSubGhzScanStatus* status,
    const FlockSubGhzFloor* floor,
    void* context);
void on_subghz_decoded(const FlockSubGhzDetection* detection, const char* decoded_text, void* context);
void on_subghz_activity(const FlockSubGhzActivity* activity, void* context);
void on_ble_detection(const FlockBleDevice* device, void* context);
bool on_wifi_detection(const FlockWifiNetwork* network, void* context);
void on_wifi_deauth(const uint8_t* bssid, const uint8_t* target, uint8_t reason, uint32_t count, void* context);
void on_wips_alert(const FlockWipsAlert* alert, void* context);
void on_ir_detection(const FlockIrDetection* detection, void* context);
void on_nfc_detection(const FlockNfcDetection* detection, void* context);

// ============================================================================
// Message Handler - Processes incoming protocol messages
// ============================================================================

/**
 * Data received callbacks - handle incoming serial data (context is the
 * FlockBridgeApp). The USB CDC RX thread and the BT serial RX worker each use
 * their own entry point so that replies are routed to the transport the
 * request arrived on; flock_bridge_data_received() is for callers that do not
 * know the transport. They may block for as long as a probe handler runs.
 */
void flock_bridge_data_received(void* context, uint8_t* data, size_t length);
void flock_bridge_usb_data_received(void* context, uint8_t* data, size_t length);
void flock_bridge_bt_data_received(void* context, uint8_t* data, size_t length);

/** Runtime-worker entry point; unlike RX dispatch this may run for the bounded operation duration. */
void flock_bridge_execute_probe(
    FlockBridgeApp* app, uint8_t type, const uint8_t* buffer, size_t buffer_len);

// ============================================================================
// Settings - Persistence and configuration
// ============================================================================

// Settings file path and constants
#define FLOCK_SETTINGS_PATH APP_DATA_PATH("settings.bin")
#define FLOCK_SETTINGS_MAGIC 0x464C4F43  // "FLOC"
#define FLOCK_SETTINGS_VERSION 3  // v2 prefix + appended background_wifi_active_policy (default OFF)

// Settings file structure
typedef struct __attribute__((packed)) {
    uint32_t magic;
    uint32_t version;
    FlockRadioSettings settings;
} FlockSettingsFile;
