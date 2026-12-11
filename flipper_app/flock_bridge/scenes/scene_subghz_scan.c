#include "scenes.h"

#define TAG "SceneSubGhzScan"

// ============================================================================
// Sub-GHz Scan Scene
// ============================================================================

static void flock_bridge_subghz_scan_draw(FlockBridgeApp* app) {
    char buf[48];

    widget_reset(app->widget_main);

    // Title with status indicator
    snprintf(buf, sizeof(buf), "Sub-GHz [%s]", app->subghz_ready ? "ON" : "OFF");
    widget_add_string_element(app->widget_main, 64, 0, AlignCenter, AlignTop, FontPrimary, buf);

    // Show detection count prominently
    snprintf(buf, sizeof(buf), "RF Detections: %lu", (unsigned long)app->subghz_detection_count);
    widget_add_string_element(app->widget_main, 64, 14, AlignCenter, AlignTop, FontSecondary, buf);

    // Show scanner status
    if (app->subghz_ready) {
        SchedulerStats stats;
        memset(&stats, 0, sizeof(stats));
        uint32_t freq = 0;
        if (app->detection_scheduler) {
            detection_scheduler_get_stats(app->detection_scheduler, &stats);
            freq = detection_scheduler_get_current_frequency(app->detection_scheduler);
        }

        // Which radios are receiving
        const char* radio = "none";
        if (stats.using_internal_subghz && stats.using_external_subghz) {
            radio = "CC1101 + Ext";
        } else if (stats.using_internal_subghz) {
            radio = "CC1101";
        } else if (stats.using_external_subghz) {
            radio = "External";
        }
        snprintf(buf, sizeof(buf), "Radio: %s", radio);
        widget_add_string_element(app->widget_main, 64, 26, AlignCenter, AlignTop, FontSecondary, buf);

        // Frequency currently tuned (hops through 300-928 MHz)
        snprintf(buf, sizeof(buf), "Freq: %lu.%02lu MHz",
            (unsigned long)(freq / 1000000), (unsigned long)((freq % 1000000) / 10000));
        widget_add_string_element(app->widget_main, 64, 38, AlignCenter, AlignTop, FontSecondary, buf);

        // Show external radio status
        snprintf(buf, sizeof(buf), "Ext Radio: %s",
            flock_scene_ext_radio_connected(app) ? "Connected" : "None");
        widget_add_string_element(app->widget_main, 64, 50, AlignCenter, AlignTop, FontSecondary, buf);
    } else {
        widget_add_string_element(app->widget_main, 64, 28, AlignCenter, AlignTop, FontSecondary,
            "Scanner Disabled");
        widget_add_string_element(app->widget_main, 64, 42, AlignCenter, AlignTop, FontSecondary,
            "(enable in Settings)");
    }
}

void flock_bridge_scene_subghz_scan_on_enter(void* context) {
    FlockBridgeApp* app = context;

    flock_bridge_subghz_scan_draw(app);
    // Counters change while the screen is open: redraw periodically
    flock_bridge_scene_refresh_timer_start(app);

    view_dispatcher_switch_to_view(app->view_dispatcher, FlockBridgeViewMain);
}

bool flock_bridge_scene_subghz_scan_on_event(void* context, SceneManagerEvent event) {
    FlockBridgeApp* app = context;
    bool consumed = false;

    if (event.type == SceneManagerEventTypeCustom) {
        if (event.event == FlockBridgeEventRefreshStatus) {
            flock_bridge_subghz_scan_draw(app);
            consumed = true;
        }
    }

    return consumed;
}

void flock_bridge_scene_subghz_scan_on_exit(void* context) {
    FlockBridgeApp* app = context;
    flock_bridge_scene_refresh_timer_stop(app);
    widget_reset(app->widget_main);
}
