#include "scenes.h"

#define TAG "SceneWips"

// ============================================================================
// WIPS Scene (Wireless Intrusion Prevention System)
// ============================================================================

static void flock_bridge_wips_draw(FlockBridgeApp* app) {
    char buf[48];

    widget_reset(app->widget_main);

    // Title with status indicator
    snprintf(buf, sizeof(buf), "WIPS Engine [%s]", app->wips_engine ? "ON" : "OFF");
    widget_add_string_element(app->widget_main, 64, 0, AlignCenter, AlignTop, FontPrimary, buf);

    // Show alert count prominently
    snprintf(buf, sizeof(buf), "Security Alerts: %lu", (unsigned long)app->wips_alert_count);
    widget_add_string_element(app->widget_main, 64, 14, AlignCenter, AlignTop, FontSecondary, buf);

    // Show WIPS status
    if (app->wips_engine) {
        // WiFi detection capability
        snprintf(buf, sizeof(buf), "WiFi Analyzed: %lu", (unsigned long)app->wifi_scan_count);
        widget_add_string_element(app->widget_main, 64, 26, AlignCenter, AlignTop, FontSecondary, buf);

        // Threat detection types
        widget_add_string_element(app->widget_main, 64, 38, AlignCenter, AlignTop, FontSecondary,
            "Evil Twin/Deauth/Karma");

        // WIPS has input only while an ESP32 with WiFi is connected
        widget_add_string_element(app->widget_main, 64, 50, AlignCenter, AlignTop, FontSecondary,
            (flock_scene_ext_radio_caps(app) & EXT_RADIO_CAP_WIFI_SCAN) ?
                "Intrusion detection ON" : "Waiting for ESP32 WiFi");
    } else {
        widget_add_string_element(app->widget_main, 64, 26, AlignCenter, AlignTop, FontSecondary,
            "Engine Disabled");

        widget_add_string_element(app->widget_main, 64, 40, AlignCenter, AlignTop, FontSecondary,
            "Requires ESP32 WiFi");
        widget_add_string_element(app->widget_main, 64, 52, AlignCenter, AlignTop, FontSecondary,
            "board connected");
    }
}

void flock_bridge_scene_wips_on_enter(void* context) {
    FlockBridgeApp* app = context;

    flock_bridge_wips_draw(app);
    // Counters change while the screen is open: redraw periodically
    flock_bridge_scene_refresh_timer_start(app);

    view_dispatcher_switch_to_view(app->view_dispatcher, FlockBridgeViewMain);
}

bool flock_bridge_scene_wips_on_event(void* context, SceneManagerEvent event) {
    FlockBridgeApp* app = context;
    bool consumed = false;

    if (event.type == SceneManagerEventTypeCustom) {
        if (event.event == FlockBridgeEventRefreshStatus) {
            flock_bridge_wips_draw(app);
            consumed = true;
        } else if (event.event == FlockBridgeEventWipsAlert) {
            // Refresh display and alert on WIPS detection
            flock_bridge_wips_draw(app);
            notification_message(app->notifications, &sequence_blink_red_100);
            notification_message(app->notifications, &sequence_double_vibro);
            consumed = true;
        }
    }

    return consumed;
}

void flock_bridge_scene_wips_on_exit(void* context) {
    FlockBridgeApp* app = context;
    flock_bridge_scene_refresh_timer_stop(app);
    widget_reset(app->widget_main);
}
