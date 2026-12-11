#include "scenes.h"
#include "../helpers/bt_serial.h"
#include <furi_hal_power.h>

#define TAG "SceneMain"

// ============================================================================
// Main Scene - Navigation Menu
// ============================================================================

// Menu item indices for main menu
typedef enum {
    MainMenuItemStatus,
    MainMenuItemSubGhz,
    MainMenuItemBle,
    MainMenuItemWifi,
    MainMenuItemIr,
    MainMenuItemNfc,
    MainMenuItemWips,
    MainMenuItemConnection,
    MainMenuItemSettings,
} MainMenuItem;

static void flock_bridge_main_menu_callback(void* context, uint32_t index) {
    FlockBridgeApp* app = context;

    switch (index) {
    case MainMenuItemStatus:
        scene_manager_next_scene(app->scene_manager, FlockBridgeSceneStatus);
        break;
    case MainMenuItemSubGhz:
        scene_manager_next_scene(app->scene_manager, FlockBridgeSceneSubGhzScan);
        break;
    case MainMenuItemBle:
        scene_manager_next_scene(app->scene_manager, FlockBridgeSceneBleScan);
        break;
    case MainMenuItemWifi:
        scene_manager_next_scene(app->scene_manager, FlockBridgeSceneWifiScan);
        break;
    case MainMenuItemIr:
        scene_manager_next_scene(app->scene_manager, FlockBridgeSceneIrScan);
        break;
    case MainMenuItemNfc:
        scene_manager_next_scene(app->scene_manager, FlockBridgeSceneNfcScan);
        break;
    case MainMenuItemWips:
        scene_manager_next_scene(app->scene_manager, FlockBridgeSceneWips);
        break;
    case MainMenuItemConnection:
        scene_manager_next_scene(app->scene_manager, FlockBridgeSceneConnection);
        break;
    case MainMenuItemSettings:
        scene_manager_next_scene(app->scene_manager, FlockBridgeSceneSettings);
        break;
    default:
        break;
    }
}

// Label of one menu item (with its live counter / state)
static void flock_bridge_main_item_label(
    FlockBridgeApp* app, MainMenuItem item, char* buf, size_t size) {

    switch (item) {
    case MainMenuItemStatus: {
        // Detection count summary
        uint32_t total_det = app->subghz_detection_count + app->ble_scan_count +
                             app->nfc_detection_count + app->ir_detection_count;
        snprintf(buf, size, "Status (%lu detections)", (unsigned long)total_det);
        break;
    }
    case MainMenuItemSubGhz:
        snprintf(buf, size, "Sub-GHz  [%s] %lu",
            app->radio_settings.enable_subghz ? "ON" : "--",
            (unsigned long)app->subghz_detection_count);
        break;
    case MainMenuItemBle:
        snprintf(buf, size, "BLE Scan [%s] %lu",
            app->radio_settings.enable_ble ? "ON" : "--",
            (unsigned long)app->ble_scan_count);
        break;
    case MainMenuItemWifi:
        snprintf(buf, size, "WiFi     [%s] %lu",
            app->radio_settings.enable_wifi ? "ON" : "--",
            (unsigned long)app->wifi_scan_count);
        break;
    case MainMenuItemIr:
        snprintf(buf, size, "IR Scan  [%s] %lu",
            app->radio_settings.enable_ir ? "ON" : "--",
            (unsigned long)app->ir_detection_count);
        break;
    case MainMenuItemNfc:
        snprintf(buf, size, "NFC Scan [%s] %lu",
            app->radio_settings.enable_nfc ? "ON" : "--",
            (unsigned long)app->nfc_detection_count);
        break;
    case MainMenuItemWips:
        snprintf(buf, size, "WIPS Monitor (%lu alerts)", (unsigned long)app->wips_alert_count);
        break;
    case MainMenuItemConnection: {
        // Show BT advertising status too
        const char* conn_mode = "None";
        if (app->bt_connected) conn_mode = "BT Connected";
        else if (app->usb_connected) conn_mode = "USB";
        else if (app->bt_serial && flock_bt_serial_is_advertising(app->bt_serial)) conn_mode = "BT Ready";
        snprintf(buf, size, "Connection [%s]", conn_mode);
        break;
    }
    case MainMenuItemSettings:
    default:
        snprintf(buf, size, "Settings");
        break;
    }
}

static void flock_bridge_main_header(FlockBridgeApp* app, char* buf, size_t size) {
    // Header with connection and battery status
    snprintf(buf, size, "Flock Bridge [%s] %d%%",
        (app->usb_connected || app->bt_connected) ? "OK" : "--",
        furi_hal_power_get_pct());
}

// Update header and labels in place: the cursor stays where it is
static void flock_bridge_main_refresh(FlockBridgeApp* app) {
    char buf[48];

    flock_bridge_main_header(app, buf, sizeof(buf));
    submenu_set_header(app->submenu_main, buf);

    for (uint32_t item = MainMenuItemStatus; item < MainMenuItemSettings; item++) {
        flock_bridge_main_item_label(app, (MainMenuItem)item, buf, sizeof(buf));
        submenu_change_item_label(app->submenu_main, item, buf);
    }
}

void flock_bridge_scene_main_on_enter(void* context) {
    FlockBridgeApp* app = context;
    char buf[48];

    submenu_reset(app->submenu_main);

    flock_bridge_main_header(app, buf, sizeof(buf));
    submenu_set_header(app->submenu_main, buf);

    for (uint32_t item = MainMenuItemStatus; item <= MainMenuItemSettings; item++) {
        flock_bridge_main_item_label(app, (MainMenuItem)item, buf, sizeof(buf));
        submenu_add_item(app->submenu_main, buf, item, flock_bridge_main_menu_callback, app);
    }

    // Returning from a sub-scene: put the cursor back on the item it was on
    submenu_set_selected_item(
        app->submenu_main,
        scene_manager_get_scene_state(app->scene_manager, FlockBridgeSceneMain));

    // Counters and connection state change while the menu is open
    flock_bridge_scene_refresh_timer_start(app);

    view_dispatcher_switch_to_view(app->view_dispatcher, FlockBridgeViewMenu);
}

bool flock_bridge_scene_main_on_event(void* context, SceneManagerEvent event) {
    FlockBridgeApp* app = context;
    bool consumed = false;

    if (event.type == SceneManagerEventTypeCustom) {
        switch (event.event) {
        case FlockBridgeEventRefreshStatus:
            flock_bridge_main_refresh(app);
            consumed = true;
            break;

        // Connection state (usb_connected / bt_connected / connection_mode)
        // is owned by the transport state callbacks in flock_bridge.c, which
        // update it under app->mutex and give the user feedback. It is not
        // written here: this scene only displays it (periodic refresh above).

        // Detection events - yellow blink
        case FlockBridgeEventSubGhzDetection:
            notification_message(app->notifications, &sequence_blink_yellow_10);
            consumed = true;
            break;
        case FlockBridgeEventBleScanComplete:
            notification_message(app->notifications, &sequence_blink_yellow_10);
            consumed = true;
            break;
        case FlockBridgeEventNfcDetection:
            notification_message(app->notifications, &sequence_blink_yellow_10);
            consumed = true;
            break;
        case FlockBridgeEventIrDetection:
            notification_message(app->notifications, &sequence_blink_yellow_10);
            consumed = true;
            break;
        case FlockBridgeEventWifiScanComplete:
            notification_message(app->notifications, &sequence_blink_magenta_10);
            consumed = true;
            break;

        // WIPS alert - red blink with haptic feedback for security alerts
        case FlockBridgeEventWipsAlert:
            flock_bridge_main_refresh(app);
            notification_message(app->notifications, &sequence_blink_red_100);
            notification_message(app->notifications, &sequence_double_vibro);
            consumed = true;
            break;

        default:
            break;
        }
    } else if (event.type == SceneManagerEventTypeBack) {
        // Allow back to exit
    }

    return consumed;
}

void flock_bridge_scene_main_on_exit(void* context) {
    FlockBridgeApp* app = context;
    flock_bridge_scene_refresh_timer_stop(app);
    // Remember the cursor for when the user comes back
    scene_manager_set_scene_state(
        app->scene_manager, FlockBridgeSceneMain, submenu_get_selected_item(app->submenu_main));
    submenu_reset(app->submenu_main);
}
