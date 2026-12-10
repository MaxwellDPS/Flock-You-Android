#include "sp_start.h"

#include <string.h>

void sp_start_defaults(sp_start_cfg_t *cfg)
{
    memset(cfg, 0, sizeof(*cfg));
    cfg->dwell_ms = 250;
    cfg->snaplen = 256;
    cfg->beacon_thin_ms = 1000;
    cfg->data_thin_ms = 1000;
    cfg->ble_ext = true;
    cfg->ble_thin_ms = 500;
    /* ble_window_pct depends on `wifi`; set at the end of the parse. */
}

uint8_t sp_wifi_freq_to_chan(uint16_t mhz)
{
    if (mhz == 2484) {
        return 14;
    }
    if (mhz >= 2412 && mhz <= 2472 && (mhz - 2407) % 5 == 0) {
        return (uint8_t)((mhz - 2407) / 5);
    }
    if (mhz >= 5160 && mhz <= 5885 && mhz % 5 == 0) {
        return (uint8_t)((mhz - 5000) / 5);
    }
    return 0;
}

uint16_t sp_wifi_chan_to_freq(uint8_t chan, bool is_5g)
{
    if (is_5g) {
        return (chan >= 32 && chan <= 177) ? (uint16_t)(5000 + 5 * chan) : 0;
    }
    if (chan == 14) {
        return 2484;
    }
    return (chan >= 1 && chan <= 13) ? (uint16_t)(2407 + 5 * chan) : 0;
}

/* Decimal number, all of [s, s+n). False if empty, not digits or > max. */
static bool parse_u32(const char *s, size_t n, uint32_t max, uint32_t *out)
{
    uint64_t v = 0;
    if (n == 0 || n > 10) {
        return false;
    }
    for (size_t i = 0; i < n; i++) {
        if (s[i] < '0' || s[i] > '9') {
            return false;
        }
        v = v * 10 + (uint64_t)(s[i] - '0');
    }
    if (v > max) {
        return false;
    }
    *out = (uint32_t)v;
    return true;
}

static bool parse_bool(const char *s, size_t n, bool *out)
{
    if (n != 1 || (s[0] != '0' && s[0] != '1')) {
        return false;
    }
    *out = s[0] == '1';
    return true;
}

static bool parse_range(const char *s, size_t n, uint32_t lo, uint32_t hi, uint32_t *out)
{
    return parse_u32(s, n, hi, out) && *out >= lo;
}

static bool key_is(const char *k, size_t klen, const char *name)
{
    return strlen(name) == klen && memcmp(k, name, klen) == 0;
}

static bool is_space(char c)
{
    return c == ' ' || c == '\t' || c == '\r' || c == '\n';
}

int sp_start_parse(const uint8_t *payload, size_t len, sp_start_cfg_t *cfg, const char **bad_key)
{
    const char *p = (const char *)payload;
    size_t i = 0;
    bool window_set = false;
    const char *bad = NULL;
    uint32_t v;

    sp_start_defaults(cfg);

    while (i < len && bad == NULL) {
        while (i < len && is_space(p[i])) {
            i++;
        }
        size_t tok = i;
        while (i < len && !is_space(p[i])) {
            i++;
        }
        size_t eq = tok;
        while (eq < i && p[eq] != '=') {
            eq++;
        }
        if (eq == i) {
            continue; /* no '=': ignored */
        }
        const char *k = p + tok;
        size_t klen = eq - tok;
        const char *val = p + eq + 1;
        size_t vlen = i - eq - 1;

        if (key_is(k, klen, "wifi")) {
            if (!parse_bool(val, vlen, &cfg->wifi)) bad = "wifi";
        } else if (key_is(k, klen, "ble")) {
            if (!parse_bool(val, vlen, &cfg->ble)) bad = "ble";
        } else if (key_is(k, klen, "ble_ext")) {
            if (!parse_bool(val, vlen, &cfg->ble_ext)) bad = "ble_ext";
        } else if (key_is(k, klen, "ieee154")) {
            if (!parse_bool(val, vlen, &cfg->ieee154)) bad = "ieee154";
        } else if (key_is(k, klen, "nrf24")) {
            if (!parse_bool(val, vlen, &cfg->nrf24)) bad = "nrf24";
        } else if (key_is(k, klen, "dwell_ms")) {
            if (parse_range(val, vlen, 50, 5000, &v)) cfg->dwell_ms = (uint16_t)v; else bad = "dwell_ms";
        } else if (key_is(k, klen, "snaplen")) {
            if (parse_range(val, vlen, 64, 512, &v)) cfg->snaplen = (uint16_t)v; else bad = "snaplen";
        } else if (key_is(k, klen, "beacon_thin_ms")) {
            if (!parse_u32(val, vlen, SP_MAX_THIN_MS, &cfg->beacon_thin_ms)) bad = "beacon_thin_ms";
        } else if (key_is(k, klen, "data_thin_ms")) {
            if (!parse_u32(val, vlen, SP_MAX_THIN_MS, &cfg->data_thin_ms)) bad = "data_thin_ms";
        } else if (key_is(k, klen, "ble_thin_ms")) {
            if (!parse_u32(val, vlen, SP_MAX_THIN_MS, &cfg->ble_thin_ms)) bad = "ble_thin_ms";
        } else if (key_is(k, klen, "ble_window_pct")) {
            if (parse_range(val, vlen, 1, 100, &v)) {
                cfg->ble_window_pct = (uint8_t)v;
                window_set = true;
            } else {
                bad = "ble_window_pct";
            }
        } else if (key_is(k, klen, "channels") || key_is(k, klen, "subghz")) {
            bool chans = key_is(k, klen, "channels");
            const char *name = chans ? "channels" : "subghz";
            uint8_t n = 0;
            size_t s = 0;
            /* empty value = empty list */
            while (vlen > 0 && s <= vlen && bad == NULL) {
                size_t e = s;
                while (e < vlen && val[e] != ',') {
                    e++;
                }
                if (!parse_u32(val + s, e - s, 0xFFFFFFFFu, &v)) {
                    bad = name;
                } else if (chans) {
                    if (n >= SP_MAX_CHANNELS || v > 0xFFFF || sp_wifi_freq_to_chan((uint16_t)v) == 0) {
                        bad = name;
                    } else {
                        cfg->channels[n++] = (uint16_t)v;
                    }
                } else {
                    if (n >= SP_MAX_SUBGHZ || v == 0) {
                        bad = name;
                    } else {
                        cfg->subghz[n++] = v;
                    }
                }
                s = e + 1;
            }
            if (chans) {
                cfg->n_channels = n;
            } else {
                cfg->n_subghz = n;
            }
        }
        /* any other key: ignored */
    }

    if (bad != NULL) {
        if (bad_key) {
            *bad_key = bad;
        }
        return SP_ST_BAD_ARG;
    }
    if (!window_set) {
        cfg->ble_window_pct = cfg->wifi ? 30 : 100;
    }
    return SP_ST_OK;
}
