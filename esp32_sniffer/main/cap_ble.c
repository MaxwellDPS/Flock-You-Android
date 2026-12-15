/*
 * BLE capture: passive scanning with the NimBLE host. Receive only.
 *
 * "Passive" means the controller listens for advertisements and never sends a
 * scan request. The build also leaves out the NimBLE central, peripheral and
 * broadcaster roles (sdkconfig.defaults), so there is no code to advertise or
 * connect.
 *
 * WiFi and BLE share one radio. The share given to BLE is the scan window as
 * a percentage of the scan interval (`ble_window_pct`); the ESP-IDF software
 * coexistence arbiter hands the radio to BLE for those windows and back to
 * WiFi for the rest.
 */
#include "sniffer.h"

#include <string.h>

#include "host/ble_hs.h"
#include "host/util/util.h"
#include "nimble/nimble_port.h"
#include "nimble/nimble_port_freertos.h"
#include "sp_records.h"
#include "sp_thin.h"

#if CONFIG_ESP_COEX_SW_COEXIST_ENABLE
#include "esp_coexist.h"
#endif

#if MYNEWT_VAL(BLE_EXT_ADV)
#define HAVE_EXT 1
#else
#define HAVE_EXT 0
#endif

#define BLE_SETS 128 /* x4 = 512 distinct advertisements */
static sp_thin_slot_t s_slots[BLE_SETS * SP_THIN_WAYS];
static sp_thin_t s_thin;

static volatile bool s_synced;
static volatile bool s_running;
static bool s_inited;
static bool s_want_ext;
static uint32_t s_thin_ms;
static uint8_t s_window_pct;

bool ble_cap_supported(void)
{
    return s_inited;
}

bool ble_cap_ready(void)
{
    return s_synced;
}

bool ble_cap_has_ext(void)
{
    return HAVE_EXT;
}

static void forward(const ble_addr_t *addr, uint8_t props, int8_t rssi, int8_t tx_power,
                    uint8_t prim_phy, uint8_t sec_phy, uint8_t sid, const uint8_t *data, size_t len)
{
    static uint8_t rec[SP_BLE_HDR + 255]; /* only the NimBLE host task runs this */
    uint8_t written[6];
    uint8_t held = 0;

    g_cap.ble_rx = g_cap.ble_rx + 1;
    if (len > 255) {
        len = 255;
    }
    /* NimBLE keeps addresses least significant byte first; the protocol wants
     * them as written (AA:BB:.. first). */
    for (int i = 0; i < 6; i++) {
        written[i] = addr->val[5 - i];
    }
    uint64_t key = sp_hash64(SP_HASH_INIT, written, 6);
    key = sp_hash64(key, &addr->type, 1);
    key = sp_hash64(key, data, len);
    uint32_t ts = now_ms();
    if (!sp_thin_check(&s_thin, key, ts, s_thin_ms, &held)) {
        return;
    }
    size_t n = sp_rec_ble(rec, ts, written, addr->type, props, rssi, tx_power, prim_phy, sec_phy,
                          sid, held, data, len);
    txq_push(SP_T_BLE_ADV, SP_CLS_BLE, false, rec, n);
}

#if HAVE_EXT
/* Reassembly of an extended advertisement that the controller delivers in
 * fragments (data_status INCOMPLETE ... COMPLETE/TRUNCATED). Fragments of one
 * advertisement arrive back to back; anything else in between ends the
 * reassembly and what was collected is sent marked partial. Only the NimBLE
 * host task touches this. */
static struct {
    bool active;
    bool overflow;
    ble_addr_t addr;
    uint8_t sid;
    uint8_t props;
    int8_t rssi;
    int8_t tx_power;
    uint8_t prim_phy;
    uint8_t sec_phy;
    size_t len;
    uint8_t buf[255];
} s_frag;

static bool frag_same(const struct ble_gap_ext_disc_desc *d)
{
    return s_frag.active && s_frag.sid == d->sid && ble_addr_cmp(&s_frag.addr, &d->addr) == 0;
}

static void frag_append(const uint8_t *data, size_t len)
{
    size_t room = sizeof(s_frag.buf) - s_frag.len;
    if (len > room) {
        len = room;
        s_frag.overflow = true;
    }
    memcpy(s_frag.buf + s_frag.len, data, len);
    s_frag.len += len;
}

static void frag_flush(bool partial)
{
    if (!s_frag.active) {
        return;
    }
    s_frag.active = false;
    uint8_t props = s_frag.props | ((partial || s_frag.overflow) ? SP_BP_PARTIAL : 0);
    forward(&s_frag.addr, props, s_frag.rssi, s_frag.tx_power, s_frag.prim_phy, s_frag.sec_phy,
            s_frag.sid, s_frag.buf, s_frag.len);
}

static void frag_start(const struct ble_gap_ext_disc_desc *d, uint8_t props)
{
    s_frag.active = true;
    s_frag.overflow = false;
    s_frag.addr = d->addr;
    s_frag.sid = d->sid;
    s_frag.props = props;
    s_frag.rssi = d->rssi;
    s_frag.tx_power = d->tx_power;
    s_frag.prim_phy = d->prim_phy;
    s_frag.sec_phy = d->sec_phy;
    s_frag.len = 0;
    frag_append(d->data, d->length_data);
}
#endif

static int gap_event(struct ble_gap_event *event, void *arg)
{
    (void)arg;
    if (!s_running) {
        return 0;
    }
    switch (event->type) {
#if HAVE_EXT
    case BLE_GAP_EVENT_EXT_DISC: {
        const struct ble_gap_ext_disc_desc *d = &event->ext_disc;
        /* props uses the HCI bit layout, which is also the protocol's:
         * connectable, scannable, directed, scan response, legacy. */
        uint8_t props = d->props & 0x1F;
        if (!s_want_ext && !(props & SP_BP_LEGACY)) {
            break;
        }
        if (d->data_status == BLE_GAP_EXT_ADV_DATA_STATUS_INCOMPLETE) {
            if (frag_same(d)) {
                frag_append(d->data, d->length_data);
            } else {
                frag_flush(true); /* another advertisement interrupted that one */
                frag_start(d, props);
            }
            break;
        }
        bool truncated = d->data_status == BLE_GAP_EXT_ADV_DATA_STATUS_TRUNCATED;
        if (frag_same(d)) {
            frag_append(d->data, d->length_data);
            frag_flush(truncated);
            break;
        }
        frag_flush(true);
        forward(&d->addr, props | (truncated ? SP_BP_PARTIAL : 0), d->rssi, d->tx_power,
                d->prim_phy, d->sec_phy, d->sid, d->data, d->length_data);
        break;
    }
#else
    case BLE_GAP_EVENT_DISC: {
        const struct ble_gap_disc_desc *d = &event->disc;
        uint8_t props = SP_BP_LEGACY;
        switch (d->event_type) {
        case BLE_HCI_ADV_RPT_EVTYPE_ADV_IND:
            props |= SP_BP_CONNECTABLE | SP_BP_SCANNABLE;
            break;
        case BLE_HCI_ADV_RPT_EVTYPE_DIR_IND:
            props |= SP_BP_CONNECTABLE | SP_BP_DIRECTED;
            break;
        case BLE_HCI_ADV_RPT_EVTYPE_SCAN_IND:
            props |= SP_BP_SCANNABLE;
            break;
        case BLE_HCI_ADV_RPT_EVTYPE_SCAN_RSP:
            props |= SP_BP_SCAN_RSP; /* not expected: nothing asks for one */
            break;
        default:
            break;
        }
        forward(&d->addr, props, d->rssi, 127, 1, 0, 255, d->data, d->length_data);
        break;
    }
#endif
    default:
        break;
    }
    return 0;
}

static int scan_begin(void);

static void on_sync(void)
{
    ble_hs_util_ensure_addr(0);
    s_synced = true;
    /* After a host/controller reset the scan is gone although capture is
     * still on: start it again, or STATS would go on with BLE silently dead. */
    if (s_running) {
        if (scan_begin() != 0) {
            s_running = false;
            txq_log("ble: scan did not restart after a controller reset");
        } else {
            txq_log("ble: scan restarted after a controller reset");
        }
    }
}

static void on_reset(int reason)
{
    s_synced = false;
#if HAVE_EXT
    s_frag.active = false;
#endif
    if (s_running) {
        txq_log("ble: controller reset (reason %d), scan restarts on resync", reason);
    }
}

static void host_task(void *arg)
{
    (void)arg;
    nimble_port_run();
    nimble_port_freertos_deinit();
}

void ble_cap_init(void)
{
    sp_thin_init(&s_thin, s_slots, BLE_SETS);
    if (nimble_port_init() != ESP_OK) {
        txq_log("ble: controller did not start");
        return;
    }
    s_inited = true;
    ble_hs_cfg.sync_cb = on_sync;
    ble_hs_cfg.reset_cb = on_reset;
    nimble_port_freertos_init(host_task);
#if CONFIG_ESP_COEX_SW_COEXIST_ENABLE
    esp_coex_preference_set(ESP_COEX_PREFER_BALANCE);
#endif
}

/* Starts the scan with the stored settings (ble_cap_start, or on_sync after
 * a reset). Returns the NimBLE error, 0 on success. */
static int scan_begin(void)
{
    /* Scan interval and window are in units of 0.625 ms. */
    uint16_t itvl = (uint16_t)(SNIFFER_BLE_SCAN_ITVL_MS * 1000 / 625);
    uint16_t window = (uint16_t)((uint32_t)itvl * s_window_pct / 100);
    int rc;

    if (window < 4) {
        window = 4; /* 2.5 ms, the smallest the specification allows */
    }

#if HAVE_EXT
    /* With long-range scanning on, the BLE share is split: three quarters on
     * the 1M PHY, one quarter on the coded PHY. */
    struct ble_gap_ext_disc_params uncoded = {.itvl = itvl, .window = window, .passive = 1};
    struct ble_gap_ext_disc_params coded = {.itvl = itvl, .window = window, .passive = 1};
    bool use_coded = s_want_ext && window >= 16;
    if (use_coded) {
        coded.window = window / 4;
        uncoded.window = window - coded.window;
    }
    rc = ble_gap_ext_disc(BLE_OWN_ADDR_PUBLIC, 0, 0, 0, BLE_HCI_SCAN_FILT_NO_WL, 0, &uncoded,
                          use_coded ? &coded : NULL, gap_event, NULL);
    if (rc != 0 && use_coded) {
        txq_log("ble: coded PHY scan refused (rc %d), scanning 1M only", rc);
        uncoded.window = window;
        rc = ble_gap_ext_disc(BLE_OWN_ADDR_PUBLIC, 0, 0, 0, BLE_HCI_SCAN_FILT_NO_WL, 0, &uncoded,
                              NULL, gap_event, NULL);
    }
#else
    const struct ble_gap_disc_params params = {
        .itvl = itvl,
        .window = window,
        .filter_policy = BLE_HCI_SCAN_FILT_NO_WL,
        .limited = 0,
        .passive = 1,
        .filter_duplicates = 0,
    };
    rc = ble_gap_disc(BLE_OWN_ADDR_PUBLIC, BLE_HS_FOREVER, &params, gap_event, NULL);
#endif
    return rc;
}

int ble_cap_start(const sp_start_cfg_t *cfg)
{
    s_thin_ms = cfg->ble_thin_ms;
    s_want_ext = cfg->ble_ext;
    s_window_pct = cfg->ble_window_pct;
    sp_thin_clear(&s_thin);
#if HAVE_EXT
    s_frag.active = false;
#endif
    s_running = true;
    int rc = scan_begin();
    if (rc != 0) {
        s_running = false;
        txq_log("ble: scan did not start (rc %d)", rc);
        return SP_ST_INTERNAL;
    }
    return SP_ST_OK;
}

void ble_cap_stop(void)
{
    if (!s_running) {
        return;
    }
    s_running = false;
    ble_gap_disc_cancel();
}
