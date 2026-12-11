#pragma once

#include "../flock_bridge_app.h"
#include "../helpers/external_radio.h"
#include "../scanners/scheduler/detection_scheduler.h"

// ============================================================================
// Shared scene helpers (implemented in scene_status.c)
// ============================================================================

// Screens show live counters, so each scene redraws itself periodically:
// start the timer in on_enter, stop it in on_exit, and redraw on
// FlockBridgeEventRefreshStatus. Only one scene is active at a time (on_exit
// of the old scene runs before on_enter of the new one), so the scenes share
// app->status_timer.
#define FLOCK_SCENE_REFRESH_INTERVAL_MS 500

void flock_bridge_scene_refresh_timer_start(FlockBridgeApp* app);
void flock_bridge_scene_refresh_timer_stop(FlockBridgeApp* app);

// Live state of the external radio (the app struct's *_connected flags for it
// are not maintained)
static inline bool flock_scene_ext_radio_connected(FlockBridgeApp* app) {
    return app->external_radio && external_radio_is_connected(app->external_radio);
}

static inline uint32_t flock_scene_ext_radio_caps(FlockBridgeApp* app) {
    return flock_scene_ext_radio_connected(app) ?
        external_radio_get_capabilities(app->external_radio) : 0;
}

// ============================================================================
// Scene Handler Declarations
// ============================================================================
// Each scene has three handlers: on_enter, on_event, on_exit
// These are implemented in individual scene_*.c files

// Main scene - Navigation menu
void flock_bridge_scene_main_on_enter(void* context);
bool flock_bridge_scene_main_on_event(void* context, SceneManagerEvent event);
void flock_bridge_scene_main_on_exit(void* context);

// Status scene - Real-time status display
void flock_bridge_scene_status_on_enter(void* context);
bool flock_bridge_scene_status_on_event(void* context, SceneManagerEvent event);
void flock_bridge_scene_status_on_exit(void* context);

// WiFi Scan scene
void flock_bridge_scene_wifi_scan_on_enter(void* context);
bool flock_bridge_scene_wifi_scan_on_event(void* context, SceneManagerEvent event);
void flock_bridge_scene_wifi_scan_on_exit(void* context);

// SubGHz Scan scene
void flock_bridge_scene_subghz_scan_on_enter(void* context);
bool flock_bridge_scene_subghz_scan_on_event(void* context, SceneManagerEvent event);
void flock_bridge_scene_subghz_scan_on_exit(void* context);

// BLE Scan scene
void flock_bridge_scene_ble_scan_on_enter(void* context);
bool flock_bridge_scene_ble_scan_on_event(void* context, SceneManagerEvent event);
void flock_bridge_scene_ble_scan_on_exit(void* context);

// IR Scan scene
void flock_bridge_scene_ir_scan_on_enter(void* context);
bool flock_bridge_scene_ir_scan_on_event(void* context, SceneManagerEvent event);
void flock_bridge_scene_ir_scan_on_exit(void* context);

// NFC Scan scene
void flock_bridge_scene_nfc_scan_on_enter(void* context);
bool flock_bridge_scene_nfc_scan_on_event(void* context, SceneManagerEvent event);
void flock_bridge_scene_nfc_scan_on_exit(void* context);

// WIPS scene - Wireless Intrusion Prevention
void flock_bridge_scene_wips_on_enter(void* context);
bool flock_bridge_scene_wips_on_event(void* context, SceneManagerEvent event);
void flock_bridge_scene_wips_on_exit(void* context);

// Settings scene
void flock_bridge_scene_settings_on_enter(void* context);
bool flock_bridge_scene_settings_on_event(void* context, SceneManagerEvent event);
void flock_bridge_scene_settings_on_exit(void* context);

// Connection scene
void flock_bridge_scene_connection_on_enter(void* context);
bool flock_bridge_scene_connection_on_event(void* context, SceneManagerEvent event);
void flock_bridge_scene_connection_on_exit(void* context);
