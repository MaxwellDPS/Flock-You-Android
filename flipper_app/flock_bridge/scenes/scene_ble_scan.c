#include "scenes.h"

#define TAG "SceneBleScan"

// ============================================================================
// BLE Scan Scene
// ============================================================================
// The Flipper's own radio cannot receive BLE advertisements (no scan API for
// apps; the RF test mode only counts test packets). BLE detection therefore
// works only with an external radio that reports BLE scanning, and this
// screen says which of the two is the case.

static void flock_bridge_ble_scan_draw(FlockBridgeApp* app) {
    char buf[48];

    widget_reset(app->widget_main);

    bool enabled = app->radio_settings.enable_ble;
    bool source = app->detection_scheduler &&
                  detection_scheduler_can_ble_scan(app->detection_scheduler);

    // Title with status indicator
    snprintf(buf, sizeof(buf), "BLE Scanner [%s]", (enabled && source) ? "ON" : "OFF");
    widget_add_string_element(app->widget_main, 64, 0, AlignCenter, AlignTop, FontPrimary, buf);

    // Show device count prominently
    snprintf(buf, sizeof(buf), "Devices Found: %lu", (unsigned long)app->ble_scan_count);
    widget_add_string_element(app->widget_main, 64, 14, AlignCenter, AlignTop, FontSecondary, buf);

    if (!enabled) {
        widget_add_string_element(app->widget_main, 64, 26, AlignCenter, AlignTop, FontSecondary,
            "Scanner Disabled");
        widget_add_string_element(app->widget_main, 64, 40, AlignCenter, AlignTop, FontSecondary,
            "(enable in Settings)");
    } else if (source) {
        widget_add_string_element(app->widget_main, 64, 26, AlignCenter, AlignTop, FontSecondary,
            "Ext radio: scanning");
        widget_add_string_element(app->widget_main, 64, 38, AlignCenter, AlignTop, FontSecondary,
            "AirTag/Tile/SmartTag");
        widget_add_string_element(app->widget_main, 64, 50, AlignCenter, AlignTop, FontSecondary,
            "Popup spam / following");
    } else {
        widget_add_string_element(app->widget_main, 64, 26, AlignCenter, AlignTop, FontSecondary,
            "No BLE scan source");
        widget_add_string_element(app->widget_main, 64, 38, AlignCenter, AlignTop, FontSecondary,
            "Flipper radio can't scan");
        widget_add_string_element(app->widget_main, 64, 50, AlignCenter, AlignTop, FontSecondary,
            "Needs ext. BLE radio");
    }
}

void flock_bridge_scene_ble_scan_on_enter(void* context) {
    FlockBridgeApp* app = context;

    flock_bridge_ble_scan_draw(app);
    // Counters change while the screen is open: redraw periodically
    flock_bridge_scene_refresh_timer_start(app);

    view_dispatcher_switch_to_view(app->view_dispatcher, FlockBridgeViewMain);
}

bool flock_bridge_scene_ble_scan_on_event(void* context, SceneManagerEvent event) {
    FlockBridgeApp* app = context;
    bool consumed = false;

    if (event.type == SceneManagerEventTypeCustom) {
        if (event.event == FlockBridgeEventRefreshStatus) {
            flock_bridge_ble_scan_draw(app);
            consumed = true;
        }
    }

    return consumed;
}

void flock_bridge_scene_ble_scan_on_exit(void* context) {
    FlockBridgeApp* app = context;
    flock_bridge_scene_refresh_timer_stop(app);
    widget_reset(app->widget_main);
}
