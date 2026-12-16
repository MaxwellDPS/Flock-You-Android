#include "scenes.h"
#include "../helpers/external_radio.h"

#define TAG "SceneSettings"

// Menu item indices
enum SettingsMenuIndex {
    SettingsMenuExtRadio = 0,
    SettingsMenuSubGhz,
    SettingsMenuBle,
    SettingsMenuWifi,
    SettingsMenuIr,
    SettingsMenuNfc,
    SettingsMenuBackgroundWifiActive,
    SettingsMenuProbes,
    SettingsMenuSave,
    SettingsMenuCount,
};

// ============================================================================
// Settings Scene
// ============================================================================

// Check if external radio (ESP32) is connected
static bool is_esp32_connected(FlockBridgeApp* app) {
    return app->external_radio && external_radio_is_connected(app->external_radio);
}

// Label of one menu item (with its current value)
static void flock_bridge_settings_item_label(
    FlockBridgeApp* app, uint32_t index, char* buf, size_t size) {

    bool esp32_connected = is_esp32_connected(app);

    switch (index) {
    case SettingsMenuExtRadio:
        // ESP32/External Radio status (info item)
        snprintf(buf, size, "ESP32: %s", esp32_connected ? "Connected" : "Not Found");
        break;
    case SettingsMenuSubGhz:
        snprintf(buf, size, "Sub-GHz: %s", app->radio_settings.enable_subghz ? "ON" : "OFF");
        break;
    case SettingsMenuBle:
        // BLE scanning needs an external radio (the Flipper's own radio
        // cannot scan); the preference can still be set beforehand.
        snprintf(buf, size, "BLE: %s%s",
            app->radio_settings.enable_ble ? "ON" : "OFF",
            esp32_connected ? "" : " (no ESP32)");
        break;
    case SettingsMenuWifi:
        // Show status and requirement
        // (Do not force the saved preference off just because the ESP32 has not
        // been detected yet - that would be auto-saved on exit.)
        snprintf(buf, size, "WiFi: %s%s",
            app->radio_settings.enable_wifi ? "ON" : "OFF",
            esp32_connected ? "" : " (no ESP32)");
        break;
    case SettingsMenuIr:
        snprintf(buf, size, "IR: %s", app->radio_settings.enable_ir ? "ON" : "OFF");
        break;
    case SettingsMenuNfc:
        snprintf(buf, size, "NFC: %s", app->radio_settings.enable_nfc ? "ON" : "OFF");
        break;
    case SettingsMenuBackgroundWifiActive: {
        bool armed = flock_bridge_probes_armed(app);
        bool active = app->radio_settings.background_wifi_active_policy && armed;
        // Visible policy name and effective behavior, including a disarmed ON policy.
        snprintf(buf, size, "Background WiFi active TX: %s/%s/%s",
            app->radio_settings.background_wifi_active_policy ? "ON" : "OFF",
            active ? "Active" : "Passive", armed ? "armed" : "disarmed");
        break;
    }
    case SettingsMenuProbes:
        // Active probes arm/disarm (transmitting probes are refused unless armed)
        if (flock_bridge_probes_armed(app)) {
            uint32_t left_ms = (app->probes_armed_until - furi_get_tick()) * 1000 /
                               furi_kernel_get_tick_frequency();
            snprintf(buf, size, "Active Probes: ARMED %lum", (unsigned long)(left_ms / 60000 + 1));
        } else {
            snprintf(buf, size, "Active Probes: OFF");
        }
        break;
    case SettingsMenuSave:
    default:
        snprintf(buf, size, "Save Settings");
        break;
    }
}

// Update the labels in place. The menu is NOT rebuilt (submenu_reset would
// throw the cursor back to the first item after every toggle).
static void flock_bridge_settings_refresh(FlockBridgeApp* app) {
    char buf[64];
    for (uint32_t index = 0; index < SettingsMenuCount; index++) {
        flock_bridge_settings_item_label(app, index, buf, sizeof(buf));
        submenu_change_item_label(app->submenu_settings, index, buf);
    }
}

// Submenu callback for settings
static void flock_bridge_settings_submenu_callback(void* context, uint32_t index) {
    FlockBridgeApp* app = context;

    // Toggle settings based on index
    switch (index) {
    case SettingsMenuExtRadio:
        // Info only - no action, or could trigger a rescan
        notification_message(app->notifications, &sequence_blink_blue_10);
        break;
    case SettingsMenuSubGhz:
        app->radio_settings.enable_subghz = !app->radio_settings.enable_subghz;
        break;
    case SettingsMenuBle:
        app->radio_settings.enable_ble = !app->radio_settings.enable_ble;
        break;
    case SettingsMenuWifi:
        // The preference can be set before the ESP32 is detected; the WiFi
        // scanner starts once an ESP32 with WiFi connects.
        app->radio_settings.enable_wifi = !app->radio_settings.enable_wifi;
        break;
    case SettingsMenuIr:
        app->radio_settings.enable_ir = !app->radio_settings.enable_ir;
        break;
    case SettingsMenuNfc:
        app->radio_settings.enable_nfc = !app->radio_settings.enable_nfc;
        break;
    case SettingsMenuBackgroundWifiActive:
        app->radio_settings.background_wifi_active_policy =
            !app->radio_settings.background_wifi_active_policy;
        break;
    case SettingsMenuProbes:
        // The only way to arm transmitting probes: on-device, with auto-timeout
        if (flock_bridge_probes_armed(app)) {
            flock_bridge_probes_disarm(app);
            notification_message(app->notifications, &sequence_blink_green_100);
        } else {
            flock_bridge_probes_arm(app);
            notification_message(app->notifications, &sequence_blink_red_100);
        }
        break;
    case SettingsMenuSave:
        flock_bridge_save_settings(app);
        notification_message(app->notifications, &sequence_blink_green_100);
        break;
    }

    // Show the new values; the cursor stays on the item just toggled
    flock_bridge_settings_refresh(app);
}

void flock_bridge_scene_settings_on_enter(void* context) {
    FlockBridgeApp* app = context;

    submenu_reset(app->submenu_settings);
    submenu_set_header(app->submenu_settings, "Radio Settings");

    char buf[64];
    for (uint32_t index = 0; index < SettingsMenuCount; index++) {
        flock_bridge_settings_item_label(app, index, buf, sizeof(buf));
        submenu_add_item(
            app->submenu_settings, buf, index, flock_bridge_settings_submenu_callback, app);
    }

    // ESP32 presence and the probe-arming countdown change while this is open
    flock_bridge_scene_refresh_timer_start(app);

    view_dispatcher_switch_to_view(app->view_dispatcher, FlockBridgeViewSettings);
}

bool flock_bridge_scene_settings_on_event(void* context, SceneManagerEvent event) {
    FlockBridgeApp* app = context;
    bool consumed = false;

    if (event.type == SceneManagerEventTypeCustom) {
        if (event.event == FlockBridgeEventRefreshStatus) {
            flock_bridge_settings_refresh(app);
            consumed = true;
        }
    } else if (event.type == SceneManagerEventTypeBack) {
        // Apply settings to the detection scheduler when leaving settings
        flock_bridge_apply_radio_settings(app);
        // Don't consume - let scene manager handle back navigation
    }

    return consumed;
}

void flock_bridge_scene_settings_on_exit(void* context) {
    FlockBridgeApp* app = context;
    flock_bridge_scene_refresh_timer_stop(app);
    submenu_reset(app->submenu_settings);
}
