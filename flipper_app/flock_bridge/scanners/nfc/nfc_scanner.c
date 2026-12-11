#include "nfc_scanner.h"
#include <lib/nfc/nfc.h>
#include <lib/nfc/nfc_scanner.h>
#include <lib/nfc/protocols/nfc_protocol.h>
#include <lib/nfc/protocols/iso14443_3a/iso14443_3a.h>
#include <lib/nfc/protocols/iso14443_3a/iso14443_3a_poller_sync.h>
#include <string.h>
#include <stdlib.h>

#define TAG "FlockNfcScanner"

// ============================================================================
// Card History for Deduplication
// ============================================================================

#define MAX_UID_HISTORY 32
#define UID_COOLDOWN_MS 5000  // Pause between reads; the SDK scanner is re-armed after it

// A card left in the field is seen again after every cooldown. It is the same
// presence as long as it is re-seen within this gap; a card that was away
// longer is reported again when it returns.
#define NFC_PRESENCE_GAP_MS (3 * UID_COOLDOWN_MS)
// A card that stays in the field is reported again at this interval, so the
// phone can tell it is still there without getting a report every cooldown.
#define NFC_PRESENT_REREPORT_MS 60000

// Protocols remembered from one SDK scanner event
#define NFC_PENDING_PROTOCOLS_MAX 8

typedef struct {
    uint8_t uid[10];
    uint8_t uid_len;          // 0 = no usable UID (not read, or random); matched by type/card_type
    uint8_t nfc_type;         // FlockNfcType
    uint8_t card_type;        // FlockNfcCardType
    uint32_t first_seen;
    uint32_t last_seen;
    uint32_t last_reported;
    uint8_t detection_count;
    bool valid;
} UidHistoryEntry;

// ============================================================================
// Scanner Structure
// ============================================================================

struct FlockNfcScanner {
    FlockNfcScannerConfig config;
    FlockNfcScannerStats stats;

    // SDK NFC instances
    Nfc* nfc;
    NfcScanner* sdk_scanner;

    // State
    bool running;
    bool sdk_scanning;   // nfc_scanner_start() done and not stopped (owner thread only)

    // The SDK scanner sits in its "complete" state after a detection (and
    // keeps re-reporting it) until stopped. Its callback only records the
    // detected protocols. flock_nfc_scanner_tick(), on the owner's thread,
    // then stops the SDK scanner (it cannot be stopped from its own callback:
    // stop joins the SDK worker thread), reads the UID, reports the card once
    // and restarts the SDK scanner after UID_COOLDOWN_MS.
    volatile bool detected;      // SDK scanner reported; protocols are pending
    bool processed;              // tick has handled the pending detection (owner thread only)
    uint32_t detected_at;        // start of the cooldown
    NfcProtocol pending_protocols[NFC_PENDING_PROTOCOLS_MAX];
    uint8_t pending_count;

    // Card history (owner thread only)
    UidHistoryEntry uid_history[MAX_UID_HISTORY];

    // Sync
    FuriMutex* mutex;
};

// ============================================================================
// Card/Type Name Tables
// ============================================================================

const char* flock_nfc_scanner_get_card_name(FlockNfcCardType type) {
    switch (type) {
    case FlockNfcCardMifareClassic1K: return "MIFARE Classic 1K";
    case FlockNfcCardMifareClassic4K: return "MIFARE Classic 4K";
    case FlockNfcCardMifareUltralight: return "MIFARE Ultralight";
    case FlockNfcCardMifareDESFire: return "MIFARE DESFire";
    case FlockNfcCardMifarePlus: return "MIFARE Plus";
    case FlockNfcCardNTAG213: return "NTAG213";
    case FlockNfcCardNTAG215: return "NTAG215";
    case FlockNfcCardNTAG216: return "NTAG216";
    case FlockNfcCardPayment: return "Payment Card";
    case FlockNfcCardTransit: return "Transit Card";
    case FlockNfcCardAccess: return "Access Card";
    case FlockNfcCardPhone: return "Phone/Emulated";
    default: return "Unknown";
    }
}

const char* flock_nfc_scanner_get_type_name(FlockNfcType type) {
    switch (type) {
    case FlockNfcTypeA: return "ISO14443A";
    case FlockNfcTypeB: return "ISO14443B";
    case FlockNfcTypeF: return "FeliCa";
    case FlockNfcTypeV: return "ISO15693";
    default: return "Unknown";
    }
}

// ============================================================================
// Protocol to Card Type Mapping
// ============================================================================

static FlockNfcCardType protocol_to_card_type(NfcProtocol protocol) {
    switch (protocol) {
    case NfcProtocolMfClassic:
        return FlockNfcCardMifareClassic1K;  // Can't distinguish 1K/4K without more data
    case NfcProtocolMfUltralight:
        return FlockNfcCardMifareUltralight;
    case NfcProtocolMfDesfire:
        return FlockNfcCardMifareDESFire;
    case NfcProtocolMfPlus:
        return FlockNfcCardMifarePlus;
    case NfcProtocolIso14443_3a:
    case NfcProtocolIso14443_4a:
        return FlockNfcCardUnknown;  // Generic ISO14443A
    case NfcProtocolIso14443_3b:
    case NfcProtocolIso14443_4b:
        return FlockNfcCardPayment;  // ISO14443B often payment
    case NfcProtocolFelica:
        return FlockNfcCardTransit;  // FeliCa often transit
    case NfcProtocolIso15693_3:
    case NfcProtocolSlix:
        return FlockNfcCardAccess;  // ISO15693 often access cards
    default:
        return FlockNfcCardUnknown;
    }
}

static FlockNfcType protocol_to_nfc_type(NfcProtocol protocol) {
    switch (protocol) {
    case NfcProtocolIso14443_3a:
    case NfcProtocolIso14443_4a:
    case NfcProtocolMfUltralight:
    case NfcProtocolMfClassic:
    case NfcProtocolMfPlus:
    case NfcProtocolMfDesfire:
        return FlockNfcTypeA;
    case NfcProtocolIso14443_3b:
    case NfcProtocolIso14443_4b:
        return FlockNfcTypeB;
    case NfcProtocolFelica:
        return FlockNfcTypeF;
    case NfcProtocolIso15693_3:
    case NfcProtocolSlix:
        return FlockNfcTypeV;
    default:
        return FlockNfcTypeUnknown;
    }
}

// ============================================================================
// Card Identification
// ============================================================================

FlockNfcCardType flock_nfc_scanner_identify_card(uint8_t sak, const uint8_t* atqa, uint8_t uid_len) {
    // SAK (Select Acknowledge) byte tells us the card type
    // https://www.nxp.com/docs/en/application-note/AN10833.pdf

    if (!atqa) return FlockNfcCardUnknown;

    // MIFARE Classic 1K
    if (sak == 0x08) {
        return FlockNfcCardMifareClassic1K;
    }

    // MIFARE Classic 4K
    if (sak == 0x18) {
        return FlockNfcCardMifareClassic4K;
    }

    // MIFARE Ultralight / NTAG
    if (sak == 0x00) {
        // Need to check ATQA to differentiate
        if (atqa[0] == 0x44 && atqa[1] == 0x00) {
            // Could be Ultralight or NTAG
            // Would need to read page 0 to determine exact type
            return FlockNfcCardMifareUltralight;
        }
    }

    // MIFARE DESFire
    if (sak == 0x20) {
        // Could also be MIFARE Plus in SL3 or payment card
        // Check if 7-byte UID (random) - likely payment
        if (uid_len == 7) {
            return FlockNfcCardPayment;
        }
        return FlockNfcCardMifareDESFire;
    }

    // MIFARE Plus
    if (sak == 0x10 || sak == 0x11) {
        return FlockNfcCardMifarePlus;
    }

    // Phone/emulated card (usually has SAK with bit 6 set)
    if (sak & 0x40) {
        return FlockNfcCardPhone;
    }

    return FlockNfcCardUnknown;
}

// ============================================================================
// NFC Scanner Callback (SDK scanner worker thread)
// ============================================================================
// Only records what was detected. Reading the UID needs the Nfc instance the
// SDK scanner is still using, so the rest happens in flock_nfc_scanner_tick().

static void nfc_scanner_callback(NfcScannerEvent event, void* context) {
    FlockNfcScanner* scanner = context;
    if (!scanner || !scanner->running) return;

    if (event.type == NfcScannerEventTypeDetected) {
        furi_mutex_acquire(scanner->mutex, FuriWaitForever);

        if (!scanner->detected) {
            size_t count = event.data.protocol_num;
            if (count > NFC_PENDING_PROTOCOLS_MAX) count = NFC_PENDING_PROTOCOLS_MAX;
            for (size_t i = 0; i < count; i++) {
                scanner->pending_protocols[i] = event.data.protocols[i];
            }
            scanner->pending_count = (uint8_t)count;
            scanner->processed = false;
            scanner->detected_at = furi_get_tick();
            scanner->detected = true;
        }

        furi_mutex_release(scanner->mutex);
    }
}

// ============================================================================
// Detection processing (owner thread, SDK scanner stopped)
// ============================================================================

// How specific a protocol is. One card is reported once, as its most specific
// protocol (e.g. MIFARE Classic rather than its ISO14443-3A base layer).
static uint8_t protocol_specificity(NfcProtocol protocol) {
    switch (protocol) {
    case NfcProtocolMfUltralight:
    case NfcProtocolMfClassic:
    case NfcProtocolMfPlus:
    case NfcProtocolMfDesfire:
    case NfcProtocolSlix:
        return 3;
    case NfcProtocolIso14443_4a:
    case NfcProtocolIso14443_4b:
        return 2;
    case NfcProtocolIso14443_3a:
    case NfcProtocolIso14443_3b:
    case NfcProtocolIso15693_3:
    case NfcProtocolFelica:
        return 1;
    default:
        return 0;
    }
}

static UidHistoryEntry* nfc_history_find(
    FlockNfcScanner* scanner,
    const uint8_t* uid,
    uint8_t uid_len,
    uint8_t nfc_type,
    uint8_t card_type) {

    for (int i = 0; i < MAX_UID_HISTORY; i++) {
        UidHistoryEntry* e = &scanner->uid_history[i];
        if (!e->valid || e->uid_len != uid_len) continue;
        if (uid_len > 0) {
            if (memcmp(e->uid, uid, uid_len) == 0) return e;
        } else if (e->nfc_type == nfc_type && e->card_type == card_type) {
            // No usable UID: the best available identity is "a card of this kind"
            return e;
        }
    }
    return NULL;
}

static UidHistoryEntry* nfc_history_add(
    FlockNfcScanner* scanner,
    const uint8_t* uid,
    uint8_t uid_len,
    uint8_t nfc_type,
    uint8_t card_type,
    uint32_t now) {

    // Free slot, else the least recently seen entry
    UidHistoryEntry* slot = NULL;
    uint32_t oldest_age = 0;
    for (int i = 0; i < MAX_UID_HISTORY; i++) {
        UidHistoryEntry* e = &scanner->uid_history[i];
        if (!e->valid) {
            slot = e;
            break;
        }
        uint32_t age = now - e->last_seen;
        if (!slot || age > oldest_age) {
            slot = e;
            oldest_age = age;
        }
    }

    memset(slot, 0, sizeof(*slot));
    if (uid_len > 0) memcpy(slot->uid, uid, uid_len);
    slot->uid_len = uid_len;
    slot->nfc_type = nfc_type;
    slot->card_type = card_type;
    slot->first_seen = now;
    slot->valid = true;
    return slot;
}

// Called with the SDK scanner stopped, so the Nfc instance is free for a poller.
static void nfc_process_detection(FlockNfcScanner* scanner) {
    // Take the pending protocols
    NfcProtocol protocols[NFC_PENDING_PROTOCOLS_MAX];
    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    uint8_t count = scanner->pending_count;
    memcpy(protocols, scanner->pending_protocols, sizeof(protocols));
    FlockNfcScanCallback callback = scanner->config.callback;
    void* callback_context = scanner->config.callback_context;
    furi_mutex_release(scanner->mutex);

    if (count == 0) return;

    // One card -> one detection: its most specific protocol
    NfcProtocol best = protocols[0];
    for (uint8_t i = 1; i < count; i++) {
        if (protocol_specificity(protocols[i]) > protocol_specificity(best)) {
            best = protocols[i];
        }
    }

    uint32_t now = furi_get_tick();

    FlockNfcDetectionExtended detection = {0};
    detection.base.type = (uint8_t)protocol_to_nfc_type(best);
    detection.card_type = protocol_to_card_type(best);

    // UID / SAK / ATQA: available for ISO14443-A cards through the SDK's
    // synchronous 3A poller (anticollision + select only, no data is read).
    // Other technologies are reported without a UID.
    bool uid_usable = false;
    if (detection.base.type == FlockNfcTypeA) {
        Iso14443_3aData data = {0};
        Iso14443_3aError error = iso14443_3a_poller_sync_read(scanner->nfc, &data);
        if (error == Iso14443_3aErrorNone) {
            size_t uid_len = 0;
            const uint8_t* uid = iso14443_3a_get_uid(&data, &uid_len);
            if (uid && uid_len > 0 && uid_len <= sizeof(detection.base.uid)) {
                memcpy(detection.base.uid, uid, uid_len);
                detection.base.uid_len = (uint8_t)uid_len;
            }
            detection.base.sak = iso14443_3a_get_sak(&data);
            iso14443_3a_get_atqa(&data, detection.base.atqa);

            if (detection.card_type == FlockNfcCardMifareClassic1K && detection.base.sak == 0x18) {
                detection.card_type = FlockNfcCardMifareClassic4K;
            }

            // A 4-byte UID starting with 0x08 is a random ID (ISO14443-3):
            // phones and some payment cards generate a new one for every
            // activation, so it identifies nothing. It is still reported, but
            // not used as the dedupe key.
            bool random_uid = (detection.base.uid_len == 4 && detection.base.uid[0] == 0x08);
            uid_usable = detection.base.uid_len > 0 && !random_uid;
        } else {
            // Card left the field before it could be read: report without UID
            FURI_LOG_D(TAG, "NFC UID read failed (error %d)", (int)error);
        }
    }

    // Type name: the card name, or the technology when the card is unknown
    const char* name = (detection.card_type != FlockNfcCardUnknown) ?
        flock_nfc_scanner_get_card_name(detection.card_type) :
        flock_nfc_scanner_get_type_name((FlockNfcType)detection.base.type);
    strncpy((char*)detection.base.type_name, name, sizeof(detection.base.type_name) - 1);

    // Dedupe: report a card when it is new, when it returns after being away,
    // and every NFC_PRESENT_REREPORT_MS while it stays in the field.
    uint8_t key_len = uid_usable ? detection.base.uid_len : 0;
    UidHistoryEntry* entry = nfc_history_find(
        scanner, detection.base.uid, key_len, detection.base.type, (uint8_t)detection.card_type);

    bool is_new = (entry == NULL);
    bool report = true;
    if (entry) {
        bool still_present = (now - entry->last_seen) < furi_ms_to_ticks(NFC_PRESENCE_GAP_MS);
        bool reported_recently =
            (now - entry->last_reported) < furi_ms_to_ticks(NFC_PRESENT_REREPORT_MS);
        report = !(still_present && reported_recently);
    } else {
        entry = nfc_history_add(
            scanner, detection.base.uid, key_len, detection.base.type,
            (uint8_t)detection.card_type, now);
    }

    entry->last_seen = now;
    if (entry->detection_count < 255) entry->detection_count++;
    if (report) entry->last_reported = now;

    detection.first_seen = entry->first_seen;
    detection.last_seen = now;
    detection.detection_count = entry->detection_count;

    if (!report) {
        FURI_LOG_D(TAG, "NFC card still present - not re-reported");
        return;
    }

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    scanner->stats.total_detections++;
    if (is_new && uid_usable) scanner->stats.unique_uids++;
    if (detection.card_type == FlockNfcCardPhone) {
        scanner->stats.phones_detected++;
    } else if (detection.card_type != FlockNfcCardUnknown) {
        scanner->stats.cards_detected++;
    } else {
        scanner->stats.tags_detected++;
    }
    furi_mutex_release(scanner->mutex);

    // Callback outside the mutex
    if (callback) {
        callback(&detection, callback_context);
    }

    FURI_LOG_I(TAG, "NFC detected: %s (%s, UID len %u)",
        flock_nfc_scanner_get_card_name(detection.card_type),
        flock_nfc_scanner_get_type_name((FlockNfcType)detection.base.type),
        detection.base.uid_len);
}

// ============================================================================
// Public API
// ============================================================================

FlockNfcScanner* flock_nfc_scanner_alloc(void) {
    FlockNfcScanner* scanner = malloc(sizeof(FlockNfcScanner));
    if (!scanner) return NULL;

    memset(scanner, 0, sizeof(FlockNfcScanner));

    scanner->mutex = furi_mutex_alloc(FuriMutexTypeNormal);

    // Default config
    scanner->config.detect_cards = true;
    scanner->config.detect_tags = true;
    scanner->config.detect_phones = true;
    scanner->config.continuous_poll = true;

    // Allocate NFC instance
    scanner->nfc = nfc_alloc();
    if (!scanner->nfc) {
        FURI_LOG_E(TAG, "Failed to allocate NFC");
        flock_nfc_scanner_free(scanner);
        return NULL;
    }

    // Allocate SDK NFC scanner
    scanner->sdk_scanner = nfc_scanner_alloc(scanner->nfc);
    if (!scanner->sdk_scanner) {
        FURI_LOG_E(TAG, "Failed to allocate NFC scanner");
        flock_nfc_scanner_free(scanner);
        return NULL;
    }

    FURI_LOG_I(TAG, "NFC scanner allocated");
    return scanner;
}

void flock_nfc_scanner_free(FlockNfcScanner* scanner) {
    if (!scanner) return;

    flock_nfc_scanner_stop(scanner);

    if (scanner->sdk_scanner) {
        nfc_scanner_free(scanner->sdk_scanner);
    }
    if (scanner->nfc) {
        nfc_free(scanner->nfc);
    }
    if (scanner->mutex) {
        furi_mutex_free(scanner->mutex);
    }

    free(scanner);
    FURI_LOG_I(TAG, "NFC scanner freed");
}

void flock_nfc_scanner_configure(FlockNfcScanner* scanner, const FlockNfcScannerConfig* config) {
    if (!scanner || !config) return;

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    memcpy(&scanner->config, config, sizeof(FlockNfcScannerConfig));
    furi_mutex_release(scanner->mutex);
}

// start / stop / tick must all be called from the same (owner) thread.

static void nfc_sdk_start(FlockNfcScanner* scanner) {
    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    scanner->detected = false;
    scanner->processed = false;
    scanner->pending_count = 0;
    furi_mutex_release(scanner->mutex);

    nfc_scanner_start(scanner->sdk_scanner, nfc_scanner_callback, scanner);
    scanner->sdk_scanning = true;
}

static void nfc_sdk_stop(FlockNfcScanner* scanner) {
    // nfc_scanner_stop() must only be called on a started scanner (it joins
    // the SDK worker; the worker's callback takes scanner->mutex, so the
    // mutex is not held here)
    if (scanner->sdk_scanning) {
        nfc_scanner_stop(scanner->sdk_scanner);
        scanner->sdk_scanning = false;
    }
}

bool flock_nfc_scanner_start(FlockNfcScanner* scanner) {
    if (!scanner || scanner->running) return false;
    if (!scanner->sdk_scanner) return false;

    FURI_LOG_I(TAG, "Starting NFC scanner");

    scanner->running = true;
    nfc_sdk_start(scanner);

    return true;
}

void flock_nfc_scanner_stop(FlockNfcScanner* scanner) {
    if (!scanner || !scanner->running) return;

    FURI_LOG_I(TAG, "Stopping NFC scanner");

    nfc_sdk_stop(scanner);

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    scanner->running = false;
    scanner->detected = false;
    furi_mutex_release(scanner->mutex);
}

void flock_nfc_scanner_tick(FlockNfcScanner* scanner) {
    if (!scanner || !scanner->running || !scanner->detected) return;

    if (!scanner->processed) {
        // New detection: free the Nfc instance, identify and report the card,
        // then start the cooldown.
        nfc_sdk_stop(scanner);
        nfc_process_detection(scanner);
        scanner->processed = true;
        scanner->detected_at = furi_get_tick();
        return;
    }

    if ((furi_get_tick() - scanner->detected_at) < furi_ms_to_ticks(UID_COOLDOWN_MS)) {
        return;
    }

    FURI_LOG_D(TAG, "NFC cooldown over - restarting scanner");
    nfc_sdk_start(scanner);  // clears `detected`
}

bool flock_nfc_scanner_is_running(FlockNfcScanner* scanner) {
    if (!scanner) return false;
    return scanner->running;
}

void flock_nfc_scanner_get_stats(FlockNfcScanner* scanner, FlockNfcScannerStats* stats) {
    if (!scanner || !stats) return;

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    memcpy(stats, &scanner->stats, sizeof(FlockNfcScannerStats));
    furi_mutex_release(scanner->mutex);
}
