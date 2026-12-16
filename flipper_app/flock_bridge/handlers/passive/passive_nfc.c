/**
 * Passive listeners - ISO 15693 UID reporting (FlockMsgTypeNfcVConfig, 0x27)
 *
 * The NFC scanner (scanners/nfc/nfc_scanner.c) polls every technology of the
 * SDK scanner, ISO 15693 included, whether this listener is on or not, and
 * reports an NFC-V tag as FlockMsgTypeNfcScanResult with type = V. This
 * switch makes it read the tag's UID as well (one INVENTORY request, no
 * memory read) and report it (uid_len 8, most significant byte first), so
 * tags can be told apart. The UID is then the dedupe key: a tag is reported
 * when it appears, when it returns after being away, and every 60 s while it
 * stays in the field, like every other card.
 *
 * Replies:
 *   listening         the NFC scanner is polling and UID reporting is on
 *   hardware missing  the NFC scanner is not running (NFC scanning is off)
 *   stopped           answer to a stop; always succeeds
 *
 * Range is that of the Flipper's NFC antenna: a few centimetres, not the
 * metre-class range of a long-range ISO 15693 gate reader.
 *
 * NFC polling emits the reader field. That is the existing scanner's
 * behaviour and the only emission of any passive listener; this switch adds
 * one request per detected tag and no polling of its own.
 */

#include "passive.h"
#include "../../scanners/nfc/nfc_scanner.h"

#define TAG "FlockPassiveNfc"

uint8_t flock_passive_nfc_config(FlockBridgeApp* app, bool enable) {
    UNUSED(app);
    FlockNfcScanner* scanner = flock_nfc_scanner_get_instance();

    if (!enable) {
        flock_nfc_scanner_set_nfcv_uid(scanner, false);
        return FlockPassiveStopped;
    }

    if (!scanner || !flock_nfc_scanner_is_running(scanner)) {
        FURI_LOG_W(TAG, "NFC-V listener: NFC scanner not running");
        return FlockPassiveHardwareMissing;
    }

    flock_nfc_scanner_set_nfcv_uid(scanner, true);
    return FlockPassiveListening;
}
