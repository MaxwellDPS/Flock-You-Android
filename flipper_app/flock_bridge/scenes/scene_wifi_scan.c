#include "scenes.h"

#define TAG "SceneWifiScan"

// ============================================================================
// WiFi Scan Scene
// ============================================================================

static void flock_bridge_wifi_scan_draw(FlockBridgeApp* app) {
    char buf[48];

    widget_reset(app->widget_main);

    // WiFi comes from the external ESP32 only
    bool board = (flock_scene_ext_radio_caps(app) & EXT_RADIO_CAP_WIFI_SCAN) != 0;
    bool enabled = app->radio_settings.enable_wifi;

    // Title with status indicator
    snprintf(buf, sizeof(buf), "WiFi Scanner [%s]", (board && enabled) ? "ON" : "OFF");
    widget_add_string_element(app->widget_main, 64, 0, AlignCenter, AlignTop, FontPrimary, buf);

    if (board) {
        snprintf(buf, sizeof(buf), "Networks Found: %lu", (unsigned long)app->wifi_scan_count);
        widget_add_string_element(app->widget_main, 64, 14, AlignCenter, AlignTop, FontSecondary, buf);

        widget_add_string_element(app->widget_main, 64, 26, AlignCenter, AlignTop, FontSecondary,
            "ESP32 Board: Connected");

        // Show WIPS integration status
        snprintf(buf, sizeof(buf), "WIPS Alerts: %lu", (unsigned long)app->wips_alert_count);
        widget_add_string_element(app->widget_main, 64, 38, AlignCenter, AlignTop, FontSecondary, buf);

        widget_add_string_element(app->widget_main, 64, 52, AlignCenter, AlignTop, FontSecondary,
            enabled ? "Scanning..." : "(enable in Settings)");
    } else {
        widget_add_string_element(app->widget_main, 64, 16, AlignCenter, AlignTop, FontSecondary,
            "ESP32 Board Required");
        widget_add_string_element(app->widget_main, 64, 30, AlignCenter, AlignTop, FontSecondary,
            "Connect WiFi Dev Board");
        widget_add_string_element(app->widget_main, 64, 44, AlignCenter, AlignTop, FontSecondary,
            "to GPIO header pins");
    }
}

void flock_bridge_scene_wifi_scan_on_enter(void* context) {
    FlockBridgeApp* app = context;

    flock_bridge_wifi_scan_draw(app);
    // Counters change while the screen is open: redraw periodically
    flock_bridge_scene_refresh_timer_start(app);

    view_dispatcher_switch_to_view(app->view_dispatcher, FlockBridgeViewMain);
}

bool flock_bridge_scene_wifi_scan_on_event(void* context, SceneManagerEvent event) {
    FlockBridgeApp* app = context;
    bool consumed = false;

    if (event.type == SceneManagerEventTypeCustom) {
        if (event.event == FlockBridgeEventRefreshStatus) {
            flock_bridge_wifi_scan_draw(app);
            consumed = true;
        }
    }

    return consumed;
}

void flock_bridge_scene_wifi_scan_on_exit(void* context) {
    FlockBridgeApp* app = context;
    flock_bridge_scene_refresh_timer_stop(app);
    widget_reset(app->widget_main);
}
