/**
 * Passive listeners - ISO 15693 UID reporting (FlockMsgTypeNfcVConfig, 0x24)
 *
 * FOUNDATION PLACEHOLDER: enabling answers "not implemented".
 *
 * Background: the NFC scanner (scanners/nfc/nfc_scanner.c) already polls every
 * technology of the SDK scanner, ISO 15693 included, and reports an NFC-V tag
 * as FlockMsgTypeNfcScanResult with type = V - but WITHOUT a UID (only
 * ISO 14443-A cards get their UID read), so tags cannot be told apart.
 *
 * To implement (NFC agent): while enabled, read the UID of a detected
 * ISO 15693 tag (inventory only, no memory read) in nfc_process_detection()
 * and report it in the existing FlockNfcDetection (uid_len 8). Return
 * FlockPassiveListening when the NFC scanner is running,
 * FlockPassiveHardwareMissing when it is not (disabled in the Flipper
 * settings). NFC polling emits the reader field; that is the existing
 * scanner's behaviour and the only "transmission" of any passive listener.
 */

#include "passive.h"

uint8_t flock_passive_nfc_config(FlockBridgeApp* app, bool enable) {
    UNUSED(app);
    if (!enable) return FlockPassiveStopped;
    return FlockPassiveNotImplemented;
}
