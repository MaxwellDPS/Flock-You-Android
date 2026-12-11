#include "scenes.h"

#define TAG "SceneConnection"

// ============================================================================
// Connection Scene
// ============================================================================
// usb_connected / bt_connected / connection_mode are maintained by the
// transport state callbacks in flock_bridge.c; this screen only displays them
// (single-word reads) and picks up changes on the periodic refresh.

static void flock_bridge_connection_draw(FlockBridgeApp* app) {
    char buf[48];

    widget_reset(app->widget_main);

    // Title with active mode
    const char* mode_str = "--";
    switch (app->connection_mode) {
    case FlockConnectionBluetooth:
        mode_str = "BT";
        break;
    case FlockConnectionUsb:
        mode_str = "USB";
        break;
    default:
        break;
    }
    snprintf(buf, sizeof(buf), "Connection [%s]", mode_str);
    widget_add_string_element(app->widget_main, 64, 0, AlignCenter, AlignTop, FontPrimary, buf);

    // USB connection status
    snprintf(buf, sizeof(buf), "USB CDC: %s",
        app->usb_connected ? "CONNECTED" : "Not connected");
    widget_add_string_element(app->widget_main, 64, 14, AlignCenter, AlignTop, FontSecondary, buf);

    // Bluetooth connection status
    snprintf(buf, sizeof(buf), "Bluetooth: %s",
        app->bt_connected ? "CONNECTED" : "Advertising...");
    widget_add_string_element(app->widget_main, 64, 26, AlignCenter, AlignTop, FontSecondary, buf);

    // External radio status
    snprintf(buf, sizeof(buf), "Ext Radio: %s",
        flock_scene_ext_radio_connected(app) ? "CONNECTED" : "None");
    widget_add_string_element(app->widget_main, 64, 38, AlignCenter, AlignTop, FontSecondary, buf);

    // Message throughput
    snprintf(buf, sizeof(buf), "TX:%lu  RX:%lu msgs",
        (unsigned long)app->messages_sent, (unsigned long)app->messages_received);
    widget_add_string_element(app->widget_main, 64, 50, AlignCenter, AlignTop, FontSecondary, buf);
}

void flock_bridge_scene_connection_on_enter(void* context) {
    FlockBridgeApp* app = context;

    flock_bridge_connection_draw(app);
    // Counters change while the screen is open: redraw periodically
    flock_bridge_scene_refresh_timer_start(app);

    view_dispatcher_switch_to_view(app->view_dispatcher, FlockBridgeViewMain);
}

bool flock_bridge_scene_connection_on_event(void* context, SceneManagerEvent event) {
    FlockBridgeApp* app = context;
    bool consumed = false;

    if (event.type == SceneManagerEventTypeCustom) {
        if (event.event == FlockBridgeEventRefreshStatus) {
            flock_bridge_connection_draw(app);
            consumed = true;
        }
    }

    return consumed;
}

void flock_bridge_scene_connection_on_exit(void* context) {
    FlockBridgeApp* app = context;
    flock_bridge_scene_refresh_timer_stop(app);
    widget_reset(app->widget_main);
}
